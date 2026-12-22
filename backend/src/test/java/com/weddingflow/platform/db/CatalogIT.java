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
 * Catalog checks for every migration (V1 platform baseline, V2 identity, V3 audit, V4 notification, V5 notification quota, V6 wedding, …), derived from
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
                    "wf_app", Set.of("SELECT", "INSERT"), "wf_readonly", Set.of("SELECT"))),
            // V6 wedding: meal_option is retired, never deleted; member_invite is deleted by
            // purge_closed_member_invites only (both cascade with the wedding, as the owner)
            Map.entry("wedding.wedding", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("wedding.wedding_member", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("wedding.meal_option", Map.of(
                    "wf_app", Set.of("SELECT", "INSERT", "UPDATE"), "wf_readonly", Set.of("SELECT"))),
            Map.entry("wedding.member_invite", Map.of(
                    "wf_app", Set.of("SELECT", "INSERT", "UPDATE"), "wf_readonly", Set.of("SELECT"))),
            // V7 (slice 7.3). import_batch has DELETE (wedding deletion and retention, amends §5.3).
            Map.entry("guest.household", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("guest.guest", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("guest.tag", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("guest.guest_tag", Map.of(
                    "wf_app", Set.of("SELECT", "INSERT", "DELETE"), "wf_readonly", Set.of("SELECT"))),
            Map.entry("guest.import_batch", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            // V19 (D-116).
            Map.entry("guest.relation_type", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("guest.guest_link", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            // V8 (slice 7.3, D-34).
            Map.entry("invitation.invitation", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            // V9 (slice 7.5, RSVP).
            Map.entry("invitation.rsvp_response", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("invitation.rsvp_submission", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            // V16 (D-106, personal links).
            Map.entry("invitation.personal_invitation", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            // V10 (slice 7.8).
            Map.entry("seating.seating_plan", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("seating.seating_table", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("seating.seat_assignment", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("seating.venue_item", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("seating.seating_rule", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("seating.seating_pin", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))),
            Map.entry("seating.seating_suggestion", Map.of("wf_app", SIUD, "wf_readonly", Set.of("SELECT"))));

    /**
     * Sequences and their grants (USAGE, SELECT, UPDATE). The design uses application-generated
     * UUIDv7 keys, so there are none; a sequence created by a future migration (for example by an
     * identity column) fails the closed-world check until it is listed here with its grants.
     */
    private static final Map<String, Map<String, Set<String>>> SEQUENCE_MATRIX = Map.of();

    /** TENANCY §5.3 "Functions": EXECUTE grantees per function. */
    private static final Map<String, Set<String>> FUNCTION_EXECUTE = Map.ofEntries(
            Map.entry("platform.ctx_wedding_id()", Set.of("wf_app", "wf_readonly")),
            Map.entry("platform.ctx_user_id()", Set.of("wf_app", "wf_readonly")),
            Map.entry("platform.purge_expired_idempotency_keys()", Set.of("wf_app")),
            // V3
            Map.entry("audit.purge_expired_audit_entries()", Set.of("wf_app")),
            // V4 (TENANCY §4.3)
            Map.entry("notification.claim_due_emails(integer,interval)", Set.of("wf_app")),
            Map.entry("notification.reap_dead_emails()", Set.of("wf_app")),
            Map.entry("notification.sent_count_today()", Set.of("wf_app")),
            Map.entry("notification.purge_finished_emails()", Set.of("wf_app")),
            // V6 wedding (TENANCY §4.2, §4.3; D-40 Δ3)
            Map.entry("wedding.resolve_member_invite_token(bytea)", Set.of("wf_app")),
            Map.entry("wedding.lifecycle_due()", Set.of("wf_app")),
            Map.entry("wedding.retention_due()", Set.of("wf_app")),
            Map.entry("wedding.purge_closed_member_invites()", Set.of("wf_app")),
            Map.entry("wedding.weddings_in_my_personal_workspace()", Set.of("wf_app")),
            Map.entry("wedding.co_owner_personal_workspace_id(uuid,uuid)", Set.of("wf_app")),
            Map.entry("guest.purge_expired_import_batches()", Set.of("wf_app")),
            Map.entry("invitation.resolve_invitation_token(bytea)", Set.of("wf_app")),
            // V16 (D-106)
            Map.entry("invitation.resolve_personal_invitation_token(bytea)", Set.of("wf_app")));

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
                    "notification.purge_finished_emails()",
                    "wedding.resolve_member_invite_token(bytea)",
                    "wedding.lifecycle_due()",
                    "wedding.retention_due()",
                    "wedding.purge_closed_member_invites()",
                    "wedding.weddings_in_my_personal_workspace()",
                    "wedding.co_owner_personal_workspace_id(uuid,uuid)",
                    "guest.purge_expired_import_batches()",
                    "invitation.resolve_invitation_token(bytea)",
                    "invitation.resolve_personal_invitation_token(bytea)");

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
        }
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(su, "SELECT idem_key FROM platform.idempotency_key WHERE wedding_id = ?::uuid",
                    wedding.toString())).containsExactly("live");
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {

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
    // V6 wedding: definer function behaviour (TENANCY §4.2, §4.3, T7b, T14; D-40 Δ3)
    // ---------------------------------------------------------------------------------------

    /** §4.2: only a pending, unexpired invite with the exact 32-byte hash resolves. */
    @Test
    void resolveMemberInviteTokenFindsOnlyPendingUnexpiredInvites() throws SQLException {
        UUID owner = insertUser();
        UUID wedding = insertWedding(insertWorkspace(owner), "PLANNING", "current_date + 100", "UTC");
        byte[] pending = randomHash();
        byte[] expired = randomHash();
        byte[] revoked = randomHash();
        byte[] accepted = randomHash();
        UUID pendingId = insertInvite(wedding, owner, pending, "now()", "now() + interval '7 days'", null, null);
        insertInvite(wedding, owner, expired, "now() - interval '8 days'", "now() - interval '1 day'", null, null);
        insertInvite(wedding, owner, revoked, "now()", "now() + interval '7 days'", null, "now()");
        insertInvite(wedding, owner, accepted, "now()", "now() + interval '7 days'", "now()", null);

        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThat(strings(app, "SELECT wedding_id || ' ' || invite_id FROM wedding.resolve_member_invite_token(?)",
                    (Object) pending)).containsExactly(wedding + " " + pendingId);
            for (byte[] hash : List.of(expired, revoked, accepted, randomHash(), new byte[31],
                    java.util.Arrays.copyOf(pending, 31))) {
                assertThat(strings(app, "SELECT invite_id FROM wedding.resolve_member_invite_token(?)", (Object) hash))
                        .isEmpty();
            }
            // wf_app reads member_invite directly in-module, but the lookup by token goes through the function.
            assertThat(strings(app, "SELECT invite_id FROM wedding.resolve_member_invite_token(NULL)")).isEmpty();
        }
    }

    /** §4.3 (WED-3/4, D-23): due at 00:00 the day after the event / event + 30 days, in the wedding's zone. */
    @Test
    void lifecycleDueFollowsTheWeddingsTimeZone() throws SQLException {
        UUID owner = insertUser();
        UUID workspace = insertWorkspace(owner);
        List<String> expected = new ArrayList<>();
        List<UUID> notDue = new ArrayList<>();
        for (String zone : List.of("Pacific/Kiritimati", "Pacific/Pago_Pago", "Asia/Jerusalem")) {
            String localToday = "(now() AT TIME ZONE '" + zone + "')::date";
            // The event was yesterday in the wedding's zone: midnight after it has passed there.
            expected.add(insertWedding(workspace, "PLANNING", localToday + " - 1", zone) + " PLANNING->COMPLETED");
            // The event is today there: not before tomorrow's local midnight.
            notDue.add(insertWedding(workspace, "PLANNING", localToday, zone));
            expected.add(insertWedding(workspace, "COMPLETED", localToday + " - 30", zone) + " COMPLETED->ARCHIVED");
            notDue.add(insertWedding(workspace, "COMPLETED", localToday + " - 29", zone));
        }
        notDue.add(insertWedding(workspace, "ARCHIVED", "current_date - 400", "UTC"));
        notDue.add(insertWedding(workspace, "CANCELLED", "current_date - 400", "UTC"));

        try (Connection app = PostgresTestContainer.connectAsApp()) {
            List<String> due = strings(app, "SELECT wedding_id || ' ' || from_status || '->' || to_status "
                    + "FROM wedding.lifecycle_due() WHERE wedding_id::text = ANY(?)", weddingsIn(workspace));
            assertThat(due).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(due).noneMatch(row -> notDue.stream().anyMatch(id -> row.startsWith(id.toString())));
        }
    }

    /** §4.3 (PRV-2, D-11): 12 months after the event, or after the earlier of cancellation and event; once. */
    @Test
    void retentionDueSelectsEachEndedWeddingOnceAfterTwelveMonths() throws SQLException {
        UUID owner = insertUser();
        UUID workspace = insertWorkspace(owner);
        Set<UUID> expected = Set.of(
                insertWedding(workspace, "COMPLETED", "current_date - 400", "UTC"),
                insertWedding(workspace, "ARCHIVED", "current_date - 400", "UTC"),
                // Cancelled 13 months ago for a wedding still in the future: the cancellation date counts.
                insertWedding(workspace, "CANCELLED", "current_date + 30", "UTC", "now() - interval '13 months'"),
                // Cancelled recently, but the event itself was 13 months ago: the earlier date counts.
                insertWedding(workspace, "CANCELLED", "current_date - 400", "UTC", "now()"));
        insertWedding(workspace, "COMPLETED", "current_date - 200", "UTC");
        insertWedding(workspace, "ARCHIVED", "current_date - 300", "UTC");
        insertWedding(workspace, "CANCELLED", "current_date + 30", "UTC", "now() - interval '2 months'");
        insertWedding(workspace, "PLANNING", "current_date - 400", "UTC");   // the lifecycle job's case
        UUID published = insertWedding(workspace, "COMPLETED", "current_date - 400", "UTC");
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            su.createStatement().execute("UPDATE wedding.wedding SET retention_published_at = now() WHERE id = '"
                    + published + "'");
        }

        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThat(strings(app, "SELECT wedding_id FROM wedding.retention_due() WHERE wedding_id::text = ANY(?)",
                    weddingsIn(workspace)))
                    .containsExactlyInAnyOrderElementsOf(expected.stream().map(UUID::toString).toList());
        }
    }

    /** §4.3, DATABASE_DESIGN §6: invites closed (accepted, revoked or expired) over 30 days ago go. */
    @Test
    void purgeClosedMemberInvitesDeletesOnlyLongClosedInvites() throws SQLException {
        UUID owner = insertUser();
        UUID wedding = insertWedding(insertWorkspace(owner), "PLANNING", "current_date + 100", "UTC");
        String old = "now() - interval '38 days'";
        UUID acceptedLongAgo = insertInvite(wedding, owner, null, old, "now() - interval '31 days'",
                "now() - interval '31 days'", null);
        UUID revokedLongAgo = insertInvite(wedding, owner, null, old, "now() - interval '31 days'", null,
                "now() - interval '31 days'");
        UUID expiredLongAgo = insertInvite(wedding, owner, randomHash(), old, "now() - interval '31 days'", null, null);
        UUID revokedRecently = insertInvite(wedding, owner, null, "now() - interval '5 days'", "now() + interval '2 days'",
                null, "now() - interval '5 days'");
        UUID expiredRecently = insertInvite(wedding, owner, randomHash(), "now() - interval '10 days'",
                "now() - interval '3 days'", null, null);
        UUID pending = insertInvite(wedding, owner, randomHash(), "now()", "now() + interval '7 days'", null, null);

        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThat(Integer.parseInt(scalar(app, "SELECT wedding.purge_closed_member_invites()::text")))
                    .isGreaterThanOrEqualTo(3);
        }
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(su, "SELECT id FROM wedding.member_invite WHERE wedding_id = ?", wedding))
                    .containsExactlyInAnyOrder(revokedRecently.toString(), expiredRecently.toString(), pending.toString())
                    .doesNotContain(acceptedLongAgo.toString(), revokedLongAgo.toString(), expiredLongAgo.toString());
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThatThrownBy(() -> app.createStatement().execute(
                    "DELETE FROM wedding.member_invite WHERE wedding_id = '" + wedding + "'"))
                    .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
        }
    }

    /** D-40 Δ3: keyed by app.user_id only; no context, no rows. */
    @Test
    void weddingsInMyPersonalWorkspaceReturnsOnlyTheCallersWeddings() throws SQLException {
        UUID alice = insertUser();
        UUID bob = insertUser();
        UUID aliceWorkspace = insertWorkspace(alice);
        UUID first = insertWedding(aliceWorkspace, "PLANNING", "current_date + 100", "UTC");
        UUID second = insertWedding(aliceWorkspace, "CANCELLED", "current_date + 100", "UTC", "now()");
        UUID bobs = insertWedding(insertWorkspace(bob), "PLANNING", "current_date + 100", "UTC");
        insertMember(bobs, alice, "OWNER");   // membership elsewhere doesn't count: workspace only

        try (Connection app = PostgresTestContainer.connectAsApp()) {
            app.setAutoCommit(false);
            assertThat(strings(app, "SELECT * FROM wedding.weddings_in_my_personal_workspace()")).isEmpty();
            setUser(app, alice);
            assertThat(strings(app, "SELECT * FROM wedding.weddings_in_my_personal_workspace()"))
                    .containsExactlyInAnyOrder(first.toString(), second.toString());
            setUser(app, bob);
            assertThat(strings(app, "SELECT * FROM wedding.weddings_in_my_personal_workspace()"))
                    .containsExactly(bobs.toString());
            app.rollback();
        }
    }

    /**
     * D-40 Δ3 / T14: the co-owner's personal workspace only when the target is an OWNER and the
     * caller is a member or owns the wedding's workspace; NULL in every other case.
     */
    @Test
    void coOwnerPersonalWorkspaceIdIsNullUnlessTheTargetIsAnOwnerAndTheCallerMayAsk() throws SQLException {
        UUID alice = insertUser();      // owns the workspace the wedding lives in, and is an OWNER
        UUID bob = insertUser();        // co-owner
        UUID carol = insertUser();      // EDITOR
        UUID dave = insertUser();       // not a member
        UUID bobWorkspace = insertWorkspace(bob);
        insertWorkspace(carol);
        insertWorkspace(dave);
        UUID aliceWorkspace = insertWorkspace(alice);
        UUID wedding = insertWedding(aliceWorkspace, "PLANNING", "current_date + 100", "UTC");
        insertMember(wedding, alice, "OWNER");
        insertMember(wedding, bob, "OWNER");
        insertMember(wedding, carol, "EDITOR");
        // A wedding still in Alice's workspace that she is no longer a member of.
        UUID left = insertWedding(aliceWorkspace, "PLANNING", "current_date + 100", "UTC");
        insertMember(left, bob, "OWNER");

        String sql = "SELECT wedding.co_owner_personal_workspace_id(?, ?)::text";
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            app.setAutoCommit(false);
            assertThat(strings(app, sql, wedding, bob)).containsExactly((String) null);   // no caller context

            setUser(app, alice);
            assertThat(strings(app, sql, wedding, bob)).containsExactly(bobWorkspace.toString());
            assertThat(strings(app, sql, left, bob)).as("workspace owner, not a member")
                    .containsExactly(bobWorkspace.toString());
            assertThat(strings(app, sql, wedding, carol)).as("target is an EDITOR").containsExactly((String) null);
            assertThat(strings(app, sql, wedding, dave)).as("target is not a member").containsExactly((String) null);
            assertThat(strings(app, sql, UUID.randomUUID(), bob)).as("unknown wedding").containsExactly((String) null);

            setUser(app, carol);
            assertThat(strings(app, sql, wedding, bob)).as("caller is a member").containsExactly(bobWorkspace.toString());
            assertThat(strings(app, sql, left, bob)).as("caller has no tie to that wedding")
                    .containsExactly((String) null);

            setUser(app, dave);
            assertThat(strings(app, sql, wedding, bob)).as("caller is a stranger").containsExactly((String) null);
            app.rollback();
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

    // ---- V6 fixtures (as the superuser; every test uses fresh ids, the database is shared) ----

    private static UUID insertUser() throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             PreparedStatement ps = su.prepareStatement(
                     "INSERT INTO identity.app_user (id, issuer, subject) VALUES (?, 'https://issuer.test', ?)")) {
            ps.setObject(1, id);
            ps.setString(2, "catalog-" + id);
            ps.executeUpdate();
        }
        return id;
    }

    private static UUID insertWorkspace(UUID user) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             PreparedStatement ps = su.prepareStatement(
                     "INSERT INTO identity.workspace (id, name, personal_for_user_id) VALUES (?, 'Personal', ?)")) {
            ps.setObject(1, id);
            ps.setObject(2, user);
            ps.executeUpdate();
        }
        return id;
    }

    private static UUID insertWedding(UUID workspace, String status, String eventDateSql, String zone)
            throws SQLException {
        return insertWedding(workspace, status, eventDateSql, zone, status.equals("CANCELLED") ? "now()" : null);
    }

    /** Status timestamps satisfy the CHECKs; {@code cancelledAtSql} only for CANCELLED. */
    private static UUID insertWedding(UUID workspace, String status, String eventDateSql, String zone,
                                      String cancelledAtSql) throws SQLException {
        UUID id = UUID.randomUUID();
        String completed = status.equals("COMPLETED") || status.equals("ARCHIVED") ? "now()" : "NULL";
        String archived = status.equals("ARCHIVED") ? "now()" : "NULL";
        String cancelled = status.equals("CANCELLED") ? cancelledAtSql : "NULL";
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             PreparedStatement ps = su.prepareStatement("""
                     INSERT INTO wedding.wedding (id, workspace_id, display_name, partner1_name, event_date,
                                                  time_zone, currency, status, completed_at, archived_at, cancelled_at)
                     VALUES (?, ?, 'Catalog wedding', 'Partner', %s, ?, 'ILS', ?, %s, %s, %s)
                     """.formatted(eventDateSql, completed, archived, cancelled))) {
            ps.setObject(1, id);
            ps.setObject(2, workspace);
            ps.setString(3, zone);
            ps.setString(4, status);
            ps.executeUpdate();
        }
        return id;
    }

    private static void insertMember(UUID wedding, UUID user, String role) throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             PreparedStatement ps = su.prepareStatement(
                     "INSERT INTO wedding.wedding_member (wedding_id, user_id, role) VALUES (?, ?, ?)")) {
            ps.setObject(1, wedding);
            ps.setObject(2, user);
            ps.setString(3, role);
            ps.executeUpdate();
        }
    }

    /** An invite; {@code tokenHash == null} means the token columns were wiped (accepted or revoked). */
    private static UUID insertInvite(UUID wedding, UUID invitedBy, byte[] tokenHash, String createdAtSql,
                                     String expiresAtSql, String acceptedAtSql, String revokedAtSql) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             PreparedStatement ps = su.prepareStatement("""
                     INSERT INTO wedding.member_invite (id, wedding_id, email, role, token_hash, token_ciphertext,
                                                        token_kid, created_at, expires_at, accepted_at,
                                                        accepted_by_user_id, revoked_at, invited_by_user_id)
                     VALUES (?, ?, ?, 'EDITOR', ?, ?, ?, %s, %s, %s, ?, %s, ?)
                     """.formatted(createdAtSql, expiresAtSql, acceptedAtSql == null ? "NULL" : acceptedAtSql,
                     revokedAtSql == null ? "NULL" : revokedAtSql))) {
            ps.setObject(1, id);
            ps.setObject(2, wedding);
            ps.setString(3, "invitee-" + id + "@example.test");
            ps.setBytes(4, tokenHash);
            ps.setBytes(5, tokenHash == null ? null : new byte[60]);
            ps.setString(6, tokenHash == null ? null : "test-1");
            ps.setObject(7, acceptedAtSql == null ? null : invitedBy);
            ps.setObject(8, invitedBy);
            ps.executeUpdate();
        }
        return id;
    }

    private static byte[] randomHash() {
        byte[] hash = new byte[32];
        new java.security.SecureRandom().nextBytes(hash);
        return hash;
    }

    /** Ids of a workspace's weddings, read past RLS: the definer functions' callers filter by them. */
    private static List<String> weddingsIn(UUID workspace) throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            return strings(su, "SELECT id FROM wedding.wedding WHERE workspace_id = ?", workspace);
        }
    }

    private static void setUser(Connection c, UUID user) throws SQLException {
        scalar(c, "SELECT set_config('app.user_id', '" + user + "', true)");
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
