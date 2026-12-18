package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import com.weddingflow.support.PostgresTestContainer;

/**
 * The one-shot {@code migrate} step (ADR-008, MIGRATIONS §5.3): {@code MigrationCommand} migrates an
 * empty database as {@code wf_owner} with Flyway's settings from {@code application.yml}, exits 0,
 * is safe to run again, and fails (non-zero exit through the exception) when the owner can't
 * connect. It needs none of the runtime secrets: they aren't set in this JVM's environment and
 * are not passed. Runs against its own database in the shared container, created like the
 * bootstrap script creates {@code weddingflow}, so the shared test database is untouched.
 */
class MigrationCommandIT {

    private final String database = "migrate_it_" + UUID.randomUUID().toString().replace("-", "");

    @BeforeEach
    void createEmptyDatabase() throws Exception {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + database + " OWNER wf_owner");
            s.execute("REVOKE ALL ON DATABASE " + database + " FROM PUBLIC");
            s.execute("GRANT CONNECT ON DATABASE " + database + " TO wf_app, wf_readonly");
        }
    }

    @AfterEach
    void dropDatabase() throws Exception {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void migratesAnEmptyDatabaseAndIsSafeToRunAgain() throws Exception {
        int migrations = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/migration/**/V*__*.sql").length;
        assertThat(migrations).isPositive();

        assertThat(MigrationCommand.run(ownerArgs(PostgresTestContainer.OWNER_PASSWORD))).isZero();
        assertThat(appliedMigrations()).isEqualTo(migrations);

        assertThat(MigrationCommand.run(ownerArgs(PostgresTestContainer.OWNER_PASSWORD))).isZero();
        assertThat(appliedMigrations()).isEqualTo(migrations);
    }

    @Test
    void failsWhenTheOwnerCannotConnect() throws Exception {
        assertThatThrownBy(() -> MigrationCommand.run(ownerArgs("not-the-owner-password")))
                .isInstanceOf(RuntimeException.class);
        assertThat(historyTableExists()).isFalse();
    }

    private String[] ownerArgs(String password) {
        String url = PostgresTestContainer.weddingflowJdbcUrl().replaceAll("/[^/]+$", "/" + database);
        return new String[] {
                "--spring.flyway.url=" + url + "?ApplicationName=wf-migrate",
                "--spring.flyway.password=" + password,
        };
    }

    private Connection connectAsOwner() throws Exception {
        String url = PostgresTestContainer.weddingflowJdbcUrl().replaceAll("/[^/]+$", "/" + database);
        return DriverManager.getConnection(url, "wf_owner", PostgresTestContainer.OWNER_PASSWORD);
    }

    private int appliedMigrations() throws Exception {
        try (Connection c = connectAsOwner(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FILTER (WHERE success), count(*) FILTER (WHERE NOT success)"
                     + " FROM platform.flyway_schema_history WHERE type = 'SQL'")) {
            rs.next();
            assertThat(rs.getInt(2)).as("failed migrations").isZero();
            return rs.getInt(1);
        }
    }

    private boolean historyTableExists() throws Exception {
        try (Connection c = connectAsOwner(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT to_regclass('platform.flyway_schema_history') IS NOT NULL")) {
            rs.next();
            return rs.getBoolean(1);
        }
    }
}
