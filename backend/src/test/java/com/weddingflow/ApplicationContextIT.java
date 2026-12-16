package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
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
    void cleanMigrateAppliesEveryMigrationAndLeavesNothingPending() {
        MigrationInfo[] applied = flyway.info().applied();

        assertThat(applied).isNotEmpty();
        assertThat(applied).allSatisfy(info -> assertThat(info.getState()).isEqualTo(MigrationState.SUCCESS));
        assertThat(applied[applied.length - 1].getVersion().getVersion()).isEqualTo("1");
        assertThat(flyway.info().pending()).isEmpty();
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
}
