package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.weddingflow.support.AbstractPostgresIT;

/**
 * MIGRATIONS_AND_ENVIRONMENTS §5.2 test 1: an empty database, all migrations, then the Spring
 * context starts with {@code ddl-auto: validate}; plus the runtime-role check of TENANCY §7.
 */
class ApplicationContextIT extends AbstractPostgresIT {

    @Autowired
    Flyway flyway;

    @Autowired
    DataSource dataSource;

    @Autowired
    Environment environment;

    @Test
    void cleanMigrateAppliesEveryMigrationAndLeavesNothingPending() throws IOException {
        MigrationInfo[] applied = flyway.info().applied();

        assertThat(applied).isNotEmpty();
        assertThat(applied).allSatisfy(info -> assertThat(info.getState()).isEqualTo(MigrationState.SUCCESS));
        // The newest applied version is the newest migration on the classpath (not hard-coded,
        // so every new migration is covered without editing this test).
        assertThat(applied[applied.length - 1].getVersion().getVersion()).isEqualTo(latestMigrationVersion());
        assertThat(flyway.info().pending()).isEmpty();
    }

    private static String latestMigrationVersion() throws IOException {
        Pattern name = Pattern.compile("V(\\d+)__.+\\.sql");
        Resource[] scripts = new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/**/V*__*.sql");
        assertThat(scripts).isNotEmpty();
        return String.valueOf(Arrays.stream(scripts)
                .map(Resource::getFilename)
                .map(name::matcher)
                .filter(Matcher::matches)
                .mapToInt(m -> Integer.parseInt(m.group(1)))
                .max().orElseThrow());
    }

    @Test
    void flywayRanAsTheOwnerRole() {
        assertThat(flyway.info().applied()).allSatisfy(info -> assertThat(info.getInstalledBy()).isEqualTo("wf_owner"));
    }

    @Test
    void contextStartedWithHibernateValidateAndOpenInViewOff() {
        assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(environment.getProperty("spring.jpa.open-in-view", Boolean.class)).isFalse();
        assertThat(environment.getProperty("spring.flyway.clean-disabled", Boolean.class)).isTrue();
    }

    @Test
    void runtimeDataSourceConnectsAsWfApp() {
        JdbcClient jdbc = JdbcClient.create(dataSource);

        assertThat(jdbc.sql("SELECT current_user").query(String.class).single()).isEqualTo("wf_app");
        assertThat(jdbc.sql("SELECT session_user").query(String.class).single()).isEqualTo("wf_app");
        assertThat(jdbc.sql("SELECT current_setting('application_name')").query(String.class).single())
                .isEqualTo("wf-app");
    }

    /** Bootstrap's ALTER ROLE wf_app SET … defaults reach the runtime pool (TENANCY §5.1). */
    @Test
    void runtimeSessionsCarryTheWfAppSafetySettings() {
        Map<String, String> settings = JdbcClient.create(dataSource)
                .sql("""
                        SELECT name, setting FROM pg_catalog.pg_settings
                         WHERE name IN ('statement_timeout', 'lock_timeout', 'idle_in_transaction_session_timeout')
                        """)
                .query((rs, row) -> Map.entry(rs.getString(1), rs.getString(2)))
                .list().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        assertThat(settings).containsExactlyInAnyOrderEntriesOf(Map.of(
                "statement_timeout", "15000",
                "lock_timeout", "5000",
                "idle_in_transaction_session_timeout", "60000"));
    }

    /**
     * MIGRATIONS §5.4: pgjdbc's {@code logServerErrorDetail=false} keeps the server's DETAIL line
     * (which holds the duplicate key's values, i.e. possibly PII) out of exception messages, which
     * the app may log. Pinned by configuration and by behaviour.
     */
    @Test
    void runtimeConnectionsDropServerErrorDetailFromExceptions() {
        assertThat(environment.getProperty("spring.datasource.url")).contains("logServerErrorDetail=false");

        String subject = "pii-canary-" + java.util.UUID.randomUUID();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        String insert = "INSERT INTO identity.app_user (issuer, subject) VALUES ('https://iss.example', :subject)";
        jdbc.sql(insert).param("subject", subject).update();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql(insert).param("subject", subject).update())
                .satisfies(e -> {
                    String messages = java.util.stream.Stream.iterate(e, t -> t != null && t.getCause() != t, Throwable::getCause)
                            .map(Throwable::getMessage)
                            .collect(java.util.stream.Collectors.joining(" | "));
                    assertThat(messages).contains("uq_app_user_issuer_subject").doesNotContain(subject);
                });
    }
}
