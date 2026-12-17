package com.weddingflow.platform.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;

/**
 * Catalog checks for every migration (V1 platform baseline, V2 identity, V3 audit, V4 notification, V5 notification quota, …), derived from
 * TENANCY_AND_SECURITY §5 and §7 (T4, T5 FK part, T6, T7/T7b for the definer functions, T11, T12, T13)
 * and the context-function contract of §3.1. Renamed from {@code V1CatalogIT} with V2: the
 * matrix below grows with each migration. Extends the Spring base class so that Flyway has migrated the database first; the checks
 * themselves use plain JDBC as the superuser (catalog reads only) and as the runtime roles.
 *
 * <p>Every check that enumerates objects is closed-world: a new table or function in a module
 * schema fails here until its expected grants are added. That is intended (TENANCY §5.2: no
 * default privileges, every grant explicit).
 */
class CatalogIT extends AbstractPostgresIT {

    private static final List<String> MODULE_SCHEMAS = List.of(
            "platform", "identity", "wedding", "guest", "invitation", "seating", "notification", "audit");

    private static final List<String> TABLE_PRIVILEGES = List.of(
            "SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN");

    /** Roles checked in the privilege matrix; "public" is the PUBLIC pseudo-role. */
    private static final List<String> GRANTEE_ROLES = List.of("wf_app", "wf_readonly", "keycloak", "public");

    private static final Set<String> SIUD = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");

    /** TENANCY §5.3 rows, per migration. Missing role = no privilege at all. */
    private static final Map<String, Map<String, Set<String>>> TABLE_MATRIX = Map.ofEntries(
            // V1
            Map.entry("platform.spring_session", Map.of("wf_app", Set.of("SELECT", "INSERT", "UPDATE", "DELETE"))),
            Map.entry("platform.spring_session_attributes", Map.of("wf_app", Set.of("SELECT", "INSERT", "UPDATE", "DELETE"))),
            Map.entry("platform.event_publication", Map.of(
                    "wf_app", Set.of("SELECT", "INSERT", "UPDATE", "DELETE"),
                    "wf_readonly", Set.of("SELECT"))),
            Map.entry("platform.idempotency_key", Map.of("wf_app", Set.of("SELECT", "INSERT", "UPDATE"))),
            Map.entry("platform.flyway_schema_history", Map.of("wf_readonly", Set.of("SELECT"))),
            // V2
            Map.entry("identity.app_user", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("identity.workspace", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("identity.workspace_member", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            // V3: append-only for the app (PRV-5, T12)
            Map.entry("audit.audit_entry", Map.of("wf_app", Set.of("INSERT"), "wf_readonly", Set.of("SELECT"))),
            // V4: email_attempt is append-only for the app (D only by cascade, as the owner)
            Map.entry("notification.email_message", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("notification.email_attempt", Map.of(
                    "wf_app", Set.of("SELECT", "INSERT"), "wf_readonly", Set.of("SELECT"))));

    /**
     * Sequences and their grants (USAGE, SELECT, UPDATE). The design uses application-generated
     * UUIDv7 keys, so there are none; a sequence created by a future migration (for example by an
     * identity column) fails the closed-world check until it is listed here with its grants.
     */
    private static final Map<String, Map<String, Set<String>>> SEQUENCE_MATRIX = Map.of();

    /** TENANCY §5.3 "Functions": EXECUTE grantees per function. */
    private static final Map<String, Set<String>> FUNCTION_EXECUTE = Map.of(
            "platform.ctx_wedding_id()", Set.of("wf_app", "wf_readonly"),
            "platform.ctx_user_id()", Set.of("wf_app", "wf_readonly"),
            "platform.purge_expired_idempotency_keys()", Set.of("wf_app"),
            // V3
            "audit.purge_expired_audit_entries()", Set.of("wf_app"),
            // V4 (TENANCY §4.3)
            "notification.claim_due_emails(integer,interval)", Set.of("wf_app"),
            "notification.reap_dead_emails()", Set.of("wf_app"),
            "notification.sent_count_today()", Set.of("wf_app"),
            "notification.purge_finished_emails()", Set.of("wf_app"));

    // ---------------------------------------------------------------------------------------
    // T4: role attributes (D-21) and ownership
    // ---------------------------------------------------------------------------------------

    @Test
    void rolesHaveTheD21Attributes() throws SQLException {
        record Role(boolean superuser, boolean bypassRls, boolean inherit, boolean createRole,
                    boolean createDb, boolean replication, boolean login) { }

        Map<String, Role> roles = new HashMap<>();
        try (Connection c = PostgresTestContainer.connectAsSuperuser();
             ResultSet rs = c.createStatement().executeQuery("""
                     SELECT rolname, rolsuper, rolbypassrls, rolinherit, rolcreaterole, rolcreatedb,
                            rolreplication, rolcanlogin
                       FROM pg_catalog.pg_roles
                      WHERE rolname IN ('wf_owner', 'wf_app', 'wf_readonly', 'keycloak')
                     """)) {
            while (rs.next()) {
                roles.put(rs.getString(1), new Role(rs.getBoolean(2), rs.getBoolean(3), rs.getBoolean(4),
                        rs.getBoolean(5), rs.getBoolean(6), rs.getBoolean(7), rs.getBoolean(8)));
            }
        }

        // superuser, bypassRls, inherit, createRole, createDb, replication, login
        assertThat(roles).containsExactlyInAnyOrderEntriesOf(Map.of(
                "wf_owner", new Role(false, true, true, false, false, false, true),
                "wf_app", new Role(false, false, false, false, false, false, true),
                "wf_readonly", new Role(false, false, false, false, false, false, true),
                "keycloak", new Role(false, false, true, false, false, false, true)));
    }

    @Test
    void wfOwnerOwnsTheDatabaseAndEverySchemaRelationAndFunction() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT pg_catalog.pg_get_userbyid(datdba) FROM pg_catalog.pg_database
                     WHERE datname = 'weddingflow'
                    """)).containsExactly("wf_owner");

            assertThat(strings(c, """
                    SELECT nspname || ' owned by ' || pg_catalog.pg_get_userbyid(nspowner)
                      FROM pg_catalog.pg_namespace WHERE nspname = ANY (?)
                    """, MODULE_SCHEMAS))
                    .containsExactlyInAnyOrderElementsOf(MODULE_SCHEMAS.stream().map(s -> s + " owned by wf_owner").toList());

            assertThat(strings(c, """
                    SELECT n.nspname || '.' || cl.relname || ' owned by ' || pg_catalog.pg_get_userbyid(cl.relowner)
                      FROM pg_catalog.pg_class cl JOIN pg_catalog.pg_namespace n ON n.oid = cl.relnamespace
                     WHERE n.nspname = ANY (?) AND cl.relowner <> 'wf_owner'::regrole
                    """, MODULE_SCHEMAS)).isEmpty();

            assertThat(strings(c, """
                    SELECT p.oid::regprocedure::text || ' owned by ' || pg_catalog.pg_get_userbyid(p.proowner)
                      FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
                     WHERE n.nspname = ANY (?) AND p.proowner <> 'wf_owner'::regrole
                    """, MODULE_SCHEMAS)).isEmpty();
        }
    }

    /** T4: "no relation or function is owned by wf_app" (nor by wf_readonly), anywhere in the database. */
    @Test
    void runtimeRolesOwnNothing() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT 'relation ' || oid::regclass::text FROM pg_catalog.pg_class
                     WHERE relowner IN ('wf_app'::regrole, 'wf_readonly'::regrole)
                    UNION ALL
                    SELECT 'function ' || oid::regprocedure::text FROM pg_catalog.pg_proc
                     WHERE proowner IN ('wf_app'::regrole, 'wf_readonly'::regrole)
                    UNION ALL
                    SELECT 'schema ' || nspname FROM pg_catalog.pg_namespace
                     WHERE nspowner IN ('wf_app'::regrole, 'wf_readonly'::regrole)
                    """)).isEmpty();
        }
    }

    // ---------------------------------------------------------------------------------------
    // TENANCY §5.2: database and schema privileges
    // ---------------------------------------------------------------------------------------

    @Test
    void databasePrivilegesMatchTenancy52() throws SQLException {
        Map<String, Set<String>> expected = Map.of(
                "wf_app", Set.of("CONNECT"),
                "wf_readonly", Set.of("CONNECT"),
                "keycloak", Set.of(),
                "public", Set.of());

        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            for (String role : GRANTEE_ROLES) {
                for (String privilege : List.of("CONNECT", "CREATE", "TEMPORARY")) {
                    assertThat(bool(c, "SELECT pg_catalog.has_database_privilege(?, 'weddingflow', ?)", role, privilege))
                            .as("%s %s on database weddingflow", role, privilege)
                            .isEqualTo(expected.get(role).contains(privilege));
                }
            }
        }
    }

    @Test
    void schemaPrivilegesMatchTenancy52() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            for (String role : GRANTEE_ROLES) {
                boolean runtime = role.equals("wf_app") || role.equals("wf_readonly");
                for (String schema : MODULE_SCHEMAS) {
                    assertThat(bool(c, "SELECT pg_catalog.has_schema_privilege(?, ?, 'USAGE')", role, schema))
                            .as("%s USAGE on schema %s", role, schema).isEqualTo(runtime);
                    assertThat(bool(c, "SELECT pg_catalog.has_schema_privilege(?, ?, 'CREATE')", role, schema))
                            .as("%s CREATE on schema %s", role, schema).isFalse();
                }
                for (String privilege : List.of("USAGE", "CREATE")) {
                    assertThat(bool(c, "SELECT pg_catalog.has_schema_privilege(?, 'public', ?)", role, privilege))
                            .as("%s %s on schema public", role, privilege).isFalse();
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // T6: the table privilege matrix, exactly (TENANCY §5.3)
    // ---------------------------------------------------------------------------------------

    @Test
    void everyTableInTheModuleSchemasIsInTheMatrix() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT n.nspname || '.' || cl.relname
                      FROM pg_catalog.pg_class cl JOIN pg_catalog.pg_namespace n ON n.oid = cl.relnamespace
                     WHERE n.nspname = ANY (?) AND cl.relkind IN ('r', 'p', 'v', 'm', 'f')
                    """, MODULE_SCHEMAS)).containsExactlyInAnyOrderElementsOf(TABLE_MATRIX.keySet());
        }
    }

    /** Closed world for sequences too (PR #18 review): none may appear without its grants. */
    @Test
    void everySequenceInTheModuleSchemasIsInTheMatrixWithExactGrants() throws SQLException {
        List<String> mismatches = new ArrayList<>();
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT n.nspname || '.' || cl.relname
                      FROM pg_catalog.pg_class cl JOIN pg_catalog.pg_namespace n ON n.oid = cl.relnamespace
                     WHERE n.nspname = ANY (?) AND cl.relkind = 'S'
                    """, MODULE_SCHEMAS)).containsExactlyInAnyOrderElementsOf(SEQUENCE_MATRIX.keySet());
            for (var sequence : SEQUENCE_MATRIX.entrySet()) {
                for (String role : GRANTEE_ROLES) {
                    Set<String> granted = sequence.getValue().getOrDefault(role, Set.of());
                    for (String privilege : List.of("USAGE", "SELECT", "UPDATE")) {
                        boolean actual = bool(c, "SELECT pg_catalog.has_sequence_privilege(?, ?, ?)",
                                role, sequence.getKey(), privilege);
                        if (actual != granted.contains(privilege)) {
                            mismatches.add("%s %s on %s".formatted(role, privilege, sequence.getKey()));
                        }
                    }
                }
            }
        }
        assertThat(mismatches).isEmpty();
    }

    @Test
    void tablePrivilegesMatchTheMatrixExactly() throws SQLException {
        List<String> mismatches = new ArrayList<>();
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            for (var table : TABLE_MATRIX.entrySet()) {
                for (String role : GRANTEE_ROLES) {
                    Set<String> granted = table.getValue().getOrDefault(role, Set.of());
                    for (String privilege : TABLE_PRIVILEGES) {
                        boolean expected = granted.contains(privilege);
                        boolean actual = bool(c, "SELECT pg_catalog.has_table_privilege(?, ?, ?)",
                                role, table.getKey(), privilege);
                        if (actual != expected) {
                            mismatches.add("%s %s on %s: expected %s".formatted(role, privilege, table.getKey(), expected));
                        }
                    }
                    // No column-level grants beyond the table-level ones.
                    for (String privilege : List.of("SELECT", "INSERT", "UPDATE", "REFERENCES")) {
                        boolean expected = granted.contains(privilege);
                        boolean actual = bool(c, "SELECT pg_catalog.has_any_column_privilege(?, ?, ?)",
                                role, table.getKey(), privilege);
                        if (actual != expected) {
                            mismatches.add("%s column %s on %s: expected %s".formatted(role, privilege, table.getKey(), expected));
                        }
                    }
                }
            }
        }
        assertThat(mismatches).isEmpty();
    }

    @Test
    void functionExecutePrivilegesMatchTenancy53() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT p.oid::regprocedure::text
                      FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
                     WHERE n.nspname = ANY (?)
                    """, MODULE_SCHEMAS)).containsExactlyInAnyOrderElementsOf(FUNCTION_EXECUTE.keySet());

            for (var function : FUNCTION_EXECUTE.entrySet()) {
                for (String role : GRANTEE_ROLES) {
                    assertThat(bool(c, "SELECT pg_catalog.has_function_privilege(?, ?, 'EXECUTE')", role, function.getKey()))
                            .as("%s EXECUTE on %s", role, function.getKey())
                            .isEqualTo(function.getValue().contains(role));
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // T7 / T7b: SECURITY DEFINER hardening (TENANCY §4, §4.3); §3.1 context functions
    // ---------------------------------------------------------------------------------------

    @Test
    void definerFunctionsAreHardened() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            List<String> definers = strings(c, """
                    SELECT p.oid::regprocedure::text
                      FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
                     WHERE n.nspname = ANY (?) AND p.prosecdef
                    """, MODULE_SCHEMAS);
            assertThat(definers).contains(
                    "platform.purge_expired_idempotency_keys()",
                    "audit.purge_expired_audit_entries()",
                    "notification.claim_due_emails(integer,interval)",
                    "notification.reap_dead_emails()",
                    "notification.sent_count_today()",
                    "notification.purge_finished_emails()");

            assertThat(strings(c, """
                    SELECT p.oid::regprocedure::text
                      FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
                     WHERE n.nspname = ANY (?) AND p.prosecdef
                       AND (   p.proconfig IS NULL
                            OR NOT ('search_path=pg_catalog, pg_temp' = ANY (p.proconfig))
                            OR p.proowner <> 'wf_owner'::regrole
                            OR pg_catalog.has_function_privilege('public', p.oid, 'EXECUTE')
                            OR pg_catalog.has_function_privilege('wf_readonly', p.oid, 'EXECUTE'))
                    """, MODULE_SCHEMAS)).as("definer functions violating TENANCY §4").isEmpty();

            // T7b (catalog part): no time-typed argument, so a caller can't move the cutoff.
            // The only allowed exception is notification.claim_due_emails' clamped p_lease (V4).
            assertThat(strings(c, """
                    SELECT p.oid::regprocedure::text
                      FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
                     WHERE n.nspname = ANY (?) AND p.prosecdef
                       AND EXISTS (SELECT 1 FROM pg_catalog.unnest(p.proargtypes::oid[]) t(oid)
                                    WHERE t.oid IN ('timestamptz'::regtype, 'timestamp'::regtype,
                                                    'date'::regtype, 'interval'::regtype))
                       AND p.oid::regprocedure::text <> 'notification.claim_due_emails(integer,interval)'
                    """, MODULE_SCHEMAS)).isEmpty();
        }
    }

    /** TENANCY §3.1: invoker, STABLE, no SET clause, so the planner can inline them. */
    @Test
    void contextFunctionsAreInlinableInvokerFunctions() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT p.proname || ' secdef=' || p.prosecdef || ' volatile=' || p.provolatile::text
                           || ' config=' || coalesce(p.proconfig::text, 'none')
                      FROM pg_catalog.pg_proc p
                     WHERE p.pronamespace = 'platform'::regnamespace AND p.proname LIKE 'ctx\\_%'
                    """)).containsExactlyInAnyOrder(
                    "ctx_user_id secdef=false volatile=s config=none",
                    "ctx_wedding_id secdef=false volatile=s config=none");
        }
    }

    /** TENANCY §3.1: missing or empty context = NULL (no rows), malformed = 22P02 (fails closed). */
    @Test
    void contextFunctionsFailClosed() throws SQLException {
        UUID wedding = UUID.randomUUID();
        try (Connection c = PostgresTestContainer.connectAsApp()) {
            c.setAutoCommit(false);
            assertThat(scalar(c, "SELECT platform.ctx_wedding_id()::text")).isNull();
            assertThat(scalar(c, "SELECT platform.ctx_user_id()::text")).isNull();

            scalar(c, "SELECT set_config('app.wedding_id', '" + wedding + "', true)");
            assertThat(scalar(c, "SELECT platform.ctx_wedding_id()::text")).isEqualTo(wedding.toString());
            c.commit();

            // After the transaction the setting still exists, as '' (observed behaviour, §3.1).
            assertThat(scalar(c, "SELECT current_setting('app.wedding_id', true)")).isIn("", null);
            assertThat(scalar(c, "SELECT platform.ctx_wedding_id()::text")).isNull();

            scalar(c, "SELECT set_config('app.wedding_id', '', true)");
            assertThat(scalar(c, "SELECT platform.ctx_wedding_id()::text")).isNull();
            c.commit();

            scalar(c, "SELECT set_config('app.wedding_id', 'not-a-uuid', true)");
            assertThatThrownBy(() -> scalar(c, "SELECT platform.ctx_wedding_id()"))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("22P02"));
            c.rollback();
        }
    }

    @Test
    void purgeFunctionDeletesOnlyExpiredKeys() throws SQLException {
        UUID wedding = UUID.randomUUID();
        try (Connection owner = PostgresTestContainer.connectAsSuperuser()) {
            try (PreparedStatement insert = owner.prepareStatement("""
                    INSERT INTO platform.idempotency_key
                           (wedding_id, idem_key, user_id, endpoint, request_hash, response_status,
                            created_at, expires_at)
                    VALUES (?, ?, ?, 'POST /test', '\\x00'::bytea, 202, now() + ?::interval,
                            now() + ?::interval)
                    """)) {
                addKey(insert, wedding, "expired", "-25 hours", "-1 hour");
                addKey(insert, wedding, "live", "-1 hour", "+23 hours");
                insert.executeBatch();
            }
        }

        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThat(Integer.parseInt(scalar(app, "SELECT platform.purge_expired_idempotency_keys()::text")))
                    .isGreaterThanOrEqualTo(1);
            assertThat(strings(app, "SELECT idem_key FROM platform.idempotency_key WHERE wedding_id = ?::uuid",
                    wedding.toString())).containsExactly("live");

            // wf_app has no DELETE: purging goes through the function only.
            assertThatThrownBy(() -> scalar(app, "DELETE FROM platform.idempotency_key WHERE wedding_id = '"
                    + wedding + "' RETURNING 1"))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
        }
    }

    // ---------------------------------------------------------------------------------------
    // T5 (FK part): cross-schema FKs are deferrable and NO ACTION (D-20)
    // ---------------------------------------------------------------------------------------

    @Test
    void crossSchemaForeignKeysAreDeferredAndNoAction() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT con.conname
                      FROM pg_catalog.pg_constraint con
                      JOIN pg_catalog.pg_class src ON src.oid = con.conrelid
                      JOIN pg_catalog.pg_class tgt ON tgt.oid = con.confrelid
                     WHERE con.contype = 'f'
                       AND src.relnamespace <> tgt.relnamespace
                       AND NOT (con.condeferrable AND con.condeferred AND con.confdeltype = 'a')
                    """)).isEmpty();
        }
    }

    // ---------------------------------------------------------------------------------------
    // T11: no escalation from wf_app
    // ---------------------------------------------------------------------------------------

    @Test
    void wfAppIsMemberOfNoRoleAndCannotSetRole() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT roleid::regrole::text FROM pg_catalog.pg_auth_members
                     WHERE member = 'wf_app'::regrole
                    """)).isEmpty();
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThatThrownBy(() -> app.createStatement().execute("SET ROLE wf_owner"))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
        }
    }

    // ---------------------------------------------------------------------------------------
    // T12: the audit log is append-only for the app (PRV-5)
    // ---------------------------------------------------------------------------------------

    /**
     * T12 by behaviour, on top of the matrix above: as {@code wf_app}, INSERT works, while
     * SELECT, UPDATE, DELETE and TRUNCATE on {@code audit.audit_entry} fail with 42501, also on a
     * row that exists. {@code RETURNING} needs SELECT, so it fails too.
     */
    @Test
    void auditEntryIsAppendOnlyForTheApp() throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            try (PreparedStatement insert = app.prepareStatement("""
                    INSERT INTO audit.audit_entry (id, actor_kind, action) VALUES (?, 'SYSTEM', 'ACCOUNT_DELETED')
                    """)) {
                insert.setObject(1, id);
                assertThat(insert.executeUpdate()).isEqualTo(1);
            }

            for (String sql : List.of(
                    "SELECT 1 FROM audit.audit_entry WHERE id = '" + id + "'",
                    "SELECT count(*) FROM audit.audit_entry",
                    "UPDATE audit.audit_entry SET action = 'WEDDING_DELETED' WHERE id = '" + id + "' RETURNING 1",
                    "DELETE FROM audit.audit_entry WHERE id = '" + id + "' RETURNING 1",
                    "INSERT INTO audit.audit_entry (actor_kind, action) VALUES ('SYSTEM', 'ACCOUNT_DELETED') RETURNING id",
                    "TRUNCATE audit.audit_entry")) {
                assertThatThrownBy(() -> app.createStatement().execute(sql))
                        .as(sql)
                        .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
            }
        }
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(su, "SELECT action FROM audit.audit_entry WHERE id = ?", id))
                    .containsExactly("ACCOUNT_DELETED");
        }
    }

    // ---------------------------------------------------------------------------------------
    // T13: the operator role
    // ---------------------------------------------------------------------------------------

    @Test
    void readonlyRoleCannotWriteNorReadSessionsButCanSetContext() throws SQLException {
        try (Connection ro = PostgresTestContainer.connectAsReadonly()) {
            assertThatThrownBy(() -> ro.createStatement().execute("""
                    INSERT INTO platform.event_publication (id, listener_id, event_type, serialized_event, publication_date)
                    VALUES (gen_random_uuid(), 'l', 't', '{}', now())
                    """))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("25006"));

            assertThatThrownBy(() -> ro.createStatement().executeQuery("SELECT 1 FROM platform.spring_session"))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));

            String wedding = UUID.randomUUID().toString();
            assertThat(scalar(ro, "SELECT set_config('app.wedding_id', '" + wedding + "', false)")).isEqualTo(wedding);
            assertThat(scalar(ro, "SELECT platform.ctx_wedding_id()::text")).isEqualTo(wedding);
        }
    }

    // ---------------------------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------------------------

    private static void addKey(PreparedStatement insert, UUID wedding, String key, String createdOffset,
                               String expiresOffset) throws SQLException {
        insert.setObject(1, wedding);
        insert.setString(2, key);
        insert.setObject(3, UUID.randomUUID());
        insert.setString(4, createdOffset);
        insert.setString(5, expiresOffset);
        insert.addBatch();
    }

    private static String scalar(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static boolean bool(Connection c, String sql, Object... params) throws SQLException {
        List<String> values = strings(c, sql, params);
        assertThat(values).hasSize(1);
        return "t".equals(values.getFirst()) || "true".equals(values.getFirst());
    }

    private static List<String> strings(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                if (params[i] instanceof List<?> list) {
                    ps.setArray(i + 1, c.createArrayOf("text", list.toArray()));
                } else {
                    ps.setObject(i + 1, params[i]);
                }
            }
            List<String> result = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(rs.getString(1));
                }
            }
            return result;
        }
    }
}
