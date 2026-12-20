package com.weddingflow.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * One PostgreSQL container per test JVM (MIGRATIONS_AND_ENVIRONMENTS §5.2), started on first use
 * and removed by Testcontainers when the JVM exits.
 *
 * <p>The container runs the <em>same</em> bootstrap script as Compose and the demo VM
 * ({@code backend/db/bootstrap/01-roles-and-databases.sh}), so the roles {@code wf_owner},
 * {@code wf_app}, {@code wf_readonly} and {@code keycloak} and the {@code weddingflow} database
 * exist exactly as they do elsewhere. Passwords are random per run and passed as container
 * environment variables, like {@code .env} does for Compose.
 */
public final class PostgresTestContainer {

    /** Same pinned tag as compose.yaml (ADR-002: PostgreSQL 18). */
    public static final String IMAGE = "postgres:18.7-alpine";
    public static final String DATABASE = "weddingflow";

    public static final String SUPERUSER = "postgres";
    public static final String SUPERUSER_PASSWORD = testPassword("postgres");
    public static final String OWNER_PASSWORD = testPassword("owner");
    public static final String APP_PASSWORD = testPassword("app");
    public static final String READONLY_PASSWORD = testPassword("readonly");
    public static final String KEYCLOAK_PASSWORD = testPassword("keycloak");

    /**
     * The bootstrap script lives outside {@code src/main/resources} so it never ships in the
     * application jar. Maven runs tests with the module directory ({@code backend/}) as the
     * working directory.
     */
    private static final java.nio.file.Path BOOTSTRAP_SCRIPT =
            java.nio.file.Path.of("db", "bootstrap", "01-roles-and-databases.sh").toAbsolutePath();

    private static final PostgreSQLContainer CONTAINER = start();

    private PostgresTestContainer() {
    }

    private static String testPassword(String role) {
        return "test-" + role + "-" + UUID.randomUUID();
    }

    @SuppressWarnings("resource") // lives for the whole JVM; Testcontainers' reaper removes it
    private static PostgreSQLContainer start() {
        if (!java.nio.file.Files.isRegularFile(BOOTSTRAP_SCRIPT)) {
            throw new IllegalStateException("Bootstrap script not found at " + BOOTSTRAP_SCRIPT
                    + "; run the tests with backend/ as the working directory");
        }
        PostgreSQLContainer container = new PostgreSQLContainer(DockerImageName.parse(IMAGE))
                .withDatabaseName("postgres")
                .withUsername(SUPERUSER)
                .withPassword(SUPERUSER_PASSWORD)
                .withEnv("WF_OWNER_PASSWORD", OWNER_PASSWORD)
                .withEnv("WF_APP_PASSWORD", APP_PASSWORD)
                .withEnv("WF_READONLY_PASSWORD", READONLY_PASSWORD)
                .withEnv("KEYCLOAK_DB_PASSWORD", KEYCLOAK_PASSWORD)
                // Copied, not bind-mounted: works the same on Colima, Docker Desktop and CI.
                .withCopyFileToContainer(
                        MountableFile.forHostPath(BOOTSTRAP_SCRIPT, 0755),
                        "/docker-entrypoint-initdb.d/01-roles-and-databases.sh");
        container.start();
        return container;
    }

    /** JDBC URL of the {@code weddingflow} database, without parameters. */
    public static String weddingflowJdbcUrl() {
        return "jdbc:postgresql://%s:%d/%s".formatted(
                CONTAINER.getHost(), CONTAINER.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), DATABASE);
    }

    public static Connection connectAsSuperuser() throws SQLException {
        return DriverManager.getConnection(weddingflowJdbcUrl(), SUPERUSER, SUPERUSER_PASSWORD);
    }

    public static Connection connectAsApp() throws SQLException {
        return DriverManager.getConnection(weddingflowJdbcUrl(), "wf_app", APP_PASSWORD);
    }

    /** The migration role ({@code BYPASSRLS}); for the D-21 backfill test (TENANCY T9) only. */
    public static Connection connectAsOwner() throws SQLException {
        return DriverManager.getConnection(weddingflowJdbcUrl(), "wf_owner", OWNER_PASSWORD);
    }

    public static Connection connectAsReadonly() throws SQLException {
        return DriverManager.getConnection(weddingflowJdbcUrl(), "wf_readonly", READONLY_PASSWORD);
    }

    /**
     * Test only: sets the RLS context for the rest of a direct {@code wf_app} session (TENANCY §3),
     * so schema tests can exercise constraints under row-level security. Session-level on purpose:
     * these connections run in autocommit and are closed by the test. Application code may only
     * use {@code set_config(…, true)} (ArchitectureTest R11); {@code null} clears a value.
     */
    public static void actAs(Connection app, UUID user, UUID wedding) throws SQLException {
        try (var ps = app.prepareStatement(
                "SELECT set_config('app.user_id', ?, false), set_config('app.wedding_id', ?, false)")) {
            ps.setString(1, user == null ? "" : user.toString());
            ps.setString(2, wedding == null ? "" : wedding.toString());
            ps.execute();
        }
    }

    /**
     * Test only: a {@code JdbcClient} as the container superuser, which is not subject to RLS, for
     * asserting stored state across users and weddings. Never for the code under test.
     */
    public static org.springframework.jdbc.core.simple.JdbcClient superuserJdbc() {
        return org.springframework.jdbc.core.simple.JdbcClient.create(
                new org.springframework.jdbc.datasource.SimpleDriverDataSource(
                        new org.postgresql.Driver(), weddingflowJdbcUrl(), SUPERUSER, SUPERUSER_PASSWORD));
    }
}
