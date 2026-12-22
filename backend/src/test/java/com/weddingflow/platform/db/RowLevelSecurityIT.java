package com.weddingflow.platform.db;

import static com.weddingflow.support.PostgresTestContainer.actAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Slice 7.6 (V11): row-level security isolates weddings in the database itself, even when a
 * query forgets its {@code wedding_id} filter (TENANCY_AND_SECURITY §3, §7 T2, T5, T8, T9).
 *
 * <p>Two weddings, A and B, are filled through the real API so that every wedding-owned table the
 * MVP writes holds rows of both. The checks then run for <em>every</em> table of the module
 * schemas that carries the tenant key, read from the catalog, so a table added later is covered
 * without editing this test. Statements run as {@code wf_app} on direct connections, with the
 * context set the way {@code set_config} sets it at runtime.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RowLevelSecurityIT extends AbstractPostgresIT {

    private static final List<String> MODULE_SCHEMAS = List.of(
            "platform", "identity", "wedding", "guest", "invitation", "seating", "notification", "audit");

    /** Tables the fixture must fill for both weddings, so that no check below passes vacuously. */
    private static final Set<String> FILLED = Set.of(
            "wedding.wedding", "wedding.wedding_member", "wedding.meal_option", "wedding.member_invite",
            "guest.household", "guest.guest", "guest.tag", "guest.guest_tag", "guest.import_batch",
            "guest.relation_type", "guest.guest_link",
            "invitation.invitation", "invitation.rsvp_submission", "invitation.rsvp_response",
            "invitation.personal_invitation",
            "seating.seating_plan", "seating.seating_table", "seating.seat_assignment",
            "seating.venue_item", "seating.seating_rule", "seating.seating_pin", "seating.seating_suggestion",
            "notification.email_message", "notification.email_attempt", "platform.idempotency_key", "audit.audit_entry");

    @Autowired
    MockMvc mvc;


    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    @Autowired
    TenantContext tenant;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    JdbcClient jdbc;

    private UUID weddingA;
    private UUID weddingB;
    private User ownerA;

    @BeforeAll
    void twoFilledWeddings() throws Exception {
        WeddingApi api = new WeddingApi(mvc, json);
        ownerA = api.signIn("rls-a");
        weddingA = fill(api, ownerA, "10.251.0.1");
        weddingB = fill(api, api.signIn("rls-b"), "10.251.0.2");
    }

    // ---------------------------------------------------------------------------------------
    // T5: the catalog (every tenant table has ENABLE + FORCE and a policy; nothing else does)
    // ---------------------------------------------------------------------------------------

    @Test
    void everyTenantTableHasForcedRowLevelSecurityAndAPolicy() throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            List<String> unprotected = strings(su, """
                    SELECT n.nspname || '.' || c.relname
                      FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                     WHERE c.relkind IN ('r', 'p') AND n.nspname = ANY(?)
                       AND (EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a WHERE a.attrelid = c.oid
                                      AND a.attname = 'wedding_id' AND NOT a.attisdropped)
                            OR c.oid = 'wedding.wedding'::regclass)
                       AND NOT (c.relrowsecurity AND c.relforcerowsecurity
                                AND EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid = c.oid))
                    """, MODULE_SCHEMAS);
            assertThat(unprotected).as("tables with a wedding_id but without FORCE RLS and a policy").isEmpty();

            // RLS is on exactly where TENANCY §3 puts it: the tenant tables plus the user-keyed identity tables.
            List<String> withRls = strings(su, """
                    SELECT n.nspname || '.' || c.relname
                      FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                     WHERE c.relkind IN ('r', 'p') AND n.nspname = ANY(?) AND c.relrowsecurity
                    """, MODULE_SCHEMAS);
            assertThat(withRls).containsAll(tenantTables(su))
                    .contains("identity.workspace", "identity.workspace_member")
                    .doesNotContain("identity.app_user", "platform.spring_session", "platform.spring_session_attributes",
                            "platform.event_publication", "platform.flyway_schema_history");
            assertThat(withRls).hasSize(tenantTables(su).size() + 2);

            // Policies name the runtime roles; none applies to PUBLIC (oid 0), so any other role is denied.
            assertThat(strings(su, """
                    SELECT p.polname FROM pg_catalog.pg_policy p
                      JOIN pg_catalog.pg_class c ON c.oid = p.polrelid
                      JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = ANY(?) AND 0::oid = ANY(p.polroles)
                    """, MODULE_SCHEMAS)).isEmpty();
        }
    }

    // ---------------------------------------------------------------------------------------
    // T2: reads, writes and moves across weddings are blocked for every tenant table
    // ---------------------------------------------------------------------------------------

    @Test
    void theFixtureFilledEveryTableUnderTestForBothWeddings() throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            for (String table : FILLED) {
                assertThat(count(su, table, weddingA)).as("%s rows of A", table).isPositive();
                assertThat(count(su, table, weddingB)).as("%s rows of B", table).isPositive();
            }
        }
    }

    @Test
    void withoutAContextTheAppSeesNoTenantRows() throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             Connection app = PostgresTestContainer.connectAsApp()) {
            for (String table : readableTenantTables(su)) {
                assertThat(scalarLong(app, "SELECT count(*) FROM " + table)).as(table).isZero();
            }
        }
    }

    @Test
    void underWeddingAAnUnfilteredQuerySeesExactlyAsRows() throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             Connection app = PostgresTestContainer.connectAsApp()) {
            actAs(app, ownerA.id(), weddingA);
            for (String table : readableTenantTables(su)) {
                String key = keyOf(table);
                assertThat(scalarLong(app, "SELECT count(*) FROM " + table + " WHERE " + key + " IS DISTINCT FROM '"
                        + weddingA + "'")).as("%s rows of other weddings", table).isZero();
                assertThat(scalarLong(app, "SELECT count(*) FROM " + table))
                        .as("%s rows of A", table).isEqualTo(count(su, table, weddingA));
            }
        }
    }

    @Test
    void underWeddingAInsertingARowOfBIsRejected() throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             Connection app = PostgresTestContainer.connectAsApp()) {
            actAs(app, ownerA.id(), weddingA);
            Map<String, Long> rowsOfB = rowCounts(su, weddingB);
            inRolledBackTransaction(app, () -> {
                for (String table : tenantTables(su)) {
                    String row = rowOf(su, table, weddingB);
                    if (row == null || !privilege(su, table, "INSERT")) {
                        continue;
                    }
                    String columns = String.join(", ", insertableColumns(su, table));
                    assertRejected(app, "42501", "INSERT INTO " + table + " (" + columns + ") SELECT " + columns
                            + " FROM json_populate_record(NULL::" + table + ", '" + row.replace("'", "''")
                            + "'::json)", table);
                }
            });
            assertThat(rowCounts(su, weddingB)).isEqualTo(rowsOfB);
        }
    }

    @Test
    void underWeddingAUpdatesAndDeletesOfBTouchNothingAndAsRowsCannotMoveToB() throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             Connection app = PostgresTestContainer.connectAsApp()) {
            actAs(app, ownerA.id(), weddingA);
            Map<String, Long> rowsOfA = rowCounts(su, weddingA);
            Map<String, Long> rowsOfB = rowCounts(su, weddingB);
            // One transaction that is always rolled back: a regressed policy fails the assertions
            // below but can't change the fixture the other tests share.
            inRolledBackTransaction(app, () -> {
                for (String table : tenantTables(su)) {
                    String key = keyOf(table);
                    if (privilege(su, table, "UPDATE")) {
                        assertThat(attempt(app, "UPDATE " + table + " SET " + key + " = " + key + " WHERE " + key
                                + " = '" + weddingB + "'")).as("%s update of B", table).isZero();
                        if (rowsOfA.get(table) > 0) {
                            assertRejected(app, "42501", "UPDATE " + table + " SET " + key + " = '" + weddingB
                                    + "' WHERE " + key + " = '" + weddingA + "'", table);
                        }
                    }
                    if (privilege(su, table, "DELETE")) {
                        assertThat(attempt(app, "DELETE FROM " + table + " WHERE " + key + " = '" + weddingB + "'"))
                                .as("%s delete of B", table).isZero();
                    }
                }
            });
            assertThat(rowCounts(su, weddingB)).isEqualTo(rowsOfB);
            assertThat(rowCounts(su, weddingA)).isEqualTo(rowsOfA);
        }
    }

    // ---------------------------------------------------------------------------------------
    // The runtime path: the app's pool, the transaction hook and the in-transaction bind
    // ---------------------------------------------------------------------------------------

    /** A repository query that "forgets" its wedding filter still only sees the bound wedding. */
    @Test
    void theAppPoolUnderAContextSeesOnlyThatWeddingAndNothingLeaksToTheNextTransaction() throws SQLException {
        long guestsOfA;
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            guestsOfA = count(su, "guest.guest", weddingA);
        }
        String unfiltered = "SELECT count(*) FROM guest.guest";
        Long underA = tenant.callAs(WeddingId.of(weddingA),
                () -> transactions.execute(status -> jdbc.sql(unfiltered).query(Long.class).single()));
        assertThat(underA).isEqualTo(guestsOfA);
        // T8: the next transaction on the pool, with no context, sees nothing.
        for (int i = 0; i < 5; i++) {
            Long none = transactions.execute(status -> jdbc.sql(unfiltered).query(Long.class).single());
            assertThat(none).isZero();
        }
        // Bound inside an already open transaction (listeners): applied at once, restored afterwards.
        String seen = transactions.execute(status -> {
            long before = jdbc.sql(unfiltered).query(Long.class).single();
            Long during = tenant.callAs(WeddingId.of(weddingA), () -> jdbc.sql(unfiltered).query(Long.class).single());
            long after = jdbc.sql(unfiltered).query(Long.class).single();
            return before + "/" + during + "/" + after;
        });
        assertThat(seen).isEqualTo("0/" + guestsOfA + "/0");
        assertThat(tenant.wedding()).isEmpty();
    }

    // ---------------------------------------------------------------------------------------
    // T9: the migration role bypasses RLS (backfills work); the app without context touches nothing
    // ---------------------------------------------------------------------------------------

    @Test
    void aBackfillAsTheOwnerTouchesEveryRowAndTheSameStatementAsTheAppTouchesNone() throws SQLException {
        String backfill = "UPDATE guest.tag SET name = name WHERE wedding_id IN ('" + weddingA + "', '" + weddingB + "')";
        long tags;
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            tags = count(su, "guest.tag", weddingA) + count(su, "guest.tag", weddingB);
        }
        try (Connection owner = PostgresTestContainer.connectAsOwner()) {
            owner.setAutoCommit(false);
            assertThat(update(owner, backfill)).isEqualTo(tags);
            owner.rollback();
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            inRolledBackTransaction(app, () -> assertThat(attempt(app, backfill)).isZero());
        }
    }

    // ---- fixture -------------------------------------------------------------------------------

    /** One wedding with a row in every table the MVP writes, through the real API. */
    private UUID fill(WeddingApi api, User owner, String remoteAddr) throws Exception {
        UUID wedding = api.createWedding(owner).id();
        String path = "/api/v1/weddings/" + wedding;
        created(api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")));
        created(api.postJson(owner, path + "/member-invites", Map.of("email", "rls@example.test", "role", "EDITOR")));
        UUID tag = created(api.postJson(owner, path + "/tags", Map.of("name", "Family")));
        Response household = api.postJson(owner, path + "/households", Map.of("displayName", "The Levis",
                "guests", List.of(Map.of("firstName", "Dana", "tagIds", List.of(tag)))));
        created(household);
        UUID guest = UUID.fromString(household.body().get("members").get(0).get("id").asString());
        created(api.upload(owner, path + "/imports",
                "household,first_name\nThe Mizrahis,Avi\n".getBytes(StandardCharsets.UTF_8)));

        // An invitation with an address: sent (email queue + idempotency key), revealed, answered.
        Response peretz = api.postJson(owner, path + "/households", Map.of("displayName", "The Peretz",
                "contactEmail", "peretz@example.test", "guests", List.of(Map.of("firstName", "Noa"))));
        created(peretz);
        // D-116: a relation type on Dana and a link between Dana and Noa.
        UUID army = created(api.postJson(owner, path + "/relation-types", Map.of("name", "Army")));
        assertThat(api.postJson(owner, path + "/guests/bulk-relations", Map.of("guestIds", List.of(guest),
                "side", "GROOM", "relationTypeId", army)).status()).isEqualTo(200);
        UUID noaGuest = UUID.fromString(peretz.body().get("members").get(0).get("id").asString());
        created(api.postJson(owner, path + "/guest-links", Map.of("guestAId", guest, "guestBId", noaGuest)));
        String invitations = path + "/invitations";
        String invitation = api.postJson(owner, invitations + "/search", Map.of("q", "peretz"))
                .body().get("items").get(0).get("id").asString();
        assertThat(api.postJson(owner, invitations + "/send", Map.of("invitationIds", List.of(invitation)),
                Map.of("Idempotency-Key", "rls-" + wedding)).status()).isLessThan(300);
        recordSendAttempt(owner, wedding);
        Response link = api.postJson(owner, invitations + "/" + invitation + "/link", Map.of());
        String token = link.text("url").substring(link.text("url").indexOf('#') + 1);
        MockHttpServletResponse form = mvc.perform(MockMvcRequestBuilders.get("/api/v1/public/rsvp")
                .header("Authorization", "Invitation " + token)
                .with(r -> {
                    r.setRemoteAddr(remoteAddr);
                    return r;
                })).andReturn().getResponse();
        assertThat(form.getStatus()).isEqualTo(200);
        String noa = json.readTree(form.getContentAsString()).get("members").get(0).get("guestId").asString();
        MockHttpServletResponse rsvp = mvc.perform(MockMvcRequestBuilders.put("/api/v1/public/rsvp")
                .contentType("application/json")
                .content(json.writeValueAsString(Map.of("rsvpVersion", 0,
                        "answers", List.of(Map.of("guestId", noa, "attending", true)))))
                .header("Authorization", "Invitation " + token)
                .with(r -> {
                    r.setRemoteAddr(remoteAddr);
                    return r;
                })).andReturn().getResponse();
        assertThat(rsvp.getStatus()).as(rsvp.getContentAsString()).isLessThan(300);

        // D-106: personal links on, and Noa's own link issued (invitation.personal_invitation).
        assertThat(api.putJson(owner, invitations + "/" + invitation + "/personal-links", Map.of("enabled", true))
                .status()).isEqualTo(200);
        assertThat(api.postJson(owner, invitations + "/" + invitation + "/personal/" + noa + "/link", Map.of())
                .status()).isEqualTo(200);

        String seating = path + "/seating";
        UUID table = created(api.postJson(owner, seating + "/tables", Map.of("name", "Family", "capacity", 8)));
        attendance.answer(guest, RsvpStatus.ATTENDING);
        assertThat(api.postJson(owner, seating + "/assignments", Map.of("guestId", guest, "tableId", table)).status())
                .isLessThan(300);
        assertThat(api.postJson(owner, seating + "/venue-items", Map.of("kind", "DANCE_FLOOR")).status())
                .isEqualTo(201);
        assertThat(api.postJson(owner, seating + "/rules", Map.of("kind", "TOGETHER",
                "a", Map.of("type", "GUEST", "id", guest), "b", Map.of("type", "GUEST", "id", noa))).status())
                .isEqualTo(201);
        assertThat(api.postJson(owner, seating + "/pins", Map.of("subject", Map.of("type", "GUEST", "id", guest),
                "tableId", table)).status()).isEqualTo(201);
        UUID suggestion = created(api.postJson(owner, seating + "/suggestions", Map.of("mode", "FILL_EMPTY")));
        for (int i = 0; i < 200; i++) {        // let the run finish before the checks read the tables
            String status = api.get(owner, seating + "/suggestions/" + suggestion).body().get("status").asString();
            if (!status.equals("PENDING") && !status.equals("RUNNING")) {
                break;
            }
            Thread.sleep(50);
        }
        return wedding;
    }

    /**
     * The attempt the email worker would record for the queued invitation, written as {@code wf_app}
     * under the wedding's context. Not a worker pass: the worker claims the oldest due messages of
     * the whole shared test database within the daily quota, so whether this wedding's message is
     * among them depends on which test classes ran before (EmailWorkerIT covers the worker under RLS).
     */
    private static void recordSendAttempt(User owner, UUID wedding) throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             Connection app = PostgresTestContainer.connectAsApp()) {
            String message = strings(su, "SELECT id::text FROM notification.email_message WHERE wedding_id = ?::uuid",
                    wedding.toString()).getFirst();
            actAs(app, owner.id(), wedding);
            assertThat(update(app, "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome)"
                    + " VALUES ('" + wedding + "', '" + message + "', 1, 'TRANSIENT_FAILURE')")).isEqualTo(1);
        }
    }

    private static UUID created(Response response) {
        assertThat(response.status()).as("fixture call").isLessThan(300);
        return response.id();
    }

    // ---- catalog helpers -----------------------------------------------------------------------

    /** Every table of the module schemas keyed by wedding: those with {@code wedding_id}, and the wedding itself. */
    private static List<String> tenantTables(Connection su) throws SQLException {
        return strings(su, """
                SELECT n.nspname || '.' || c.relname
                  FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                 WHERE c.relkind IN ('r', 'p') AND n.nspname = ANY(?)
                   AND (EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a WHERE a.attrelid = c.oid
                                  AND a.attname = 'wedding_id' AND NOT a.attisdropped)
                        OR c.oid = 'wedding.wedding'::regclass)
                 ORDER BY 1
                """, MODULE_SCHEMAS);
    }

    private static List<String> readableTenantTables(Connection su) throws SQLException {
        List<String> readable = new ArrayList<>();
        for (String table : tenantTables(su)) {
            if (privilege(su, table, "SELECT")) {
                readable.add(table);
            }
        }
        return readable;
    }

    private static boolean privilege(Connection su, String table, String privilege) throws SQLException {
        return "t".equals(strings(su, "SELECT has_table_privilege('wf_app', ?, ?)::text", table, privilege)
                .getFirst().substring(0, 1));
    }

    private static List<String> insertableColumns(Connection su, String table) throws SQLException {
        return strings(su, """
                SELECT quote_ident(a.attname) FROM pg_catalog.pg_attribute a
                 WHERE a.attrelid = ?::regclass AND a.attnum > 0 AND NOT a.attisdropped
                   AND a.attgenerated = '' AND a.attidentity = ''
                 ORDER BY a.attnum
                """, table);
    }

    private static String keyOf(String table) {
        return table.equals("wedding.wedding") ? "id" : "wedding_id";
    }

    private static long count(Connection c, String table, UUID wedding) throws SQLException {
        return scalarLong(c, "SELECT count(*) FROM " + table + " WHERE " + keyOf(table) + " = '" + wedding + "'");
    }

    private static String rowOf(Connection su, String table, UUID wedding) throws SQLException {
        List<String> rows = strings(su, "SELECT row_to_json(t)::text FROM " + table + " t WHERE " + keyOf(table)
                + " = ?::uuid LIMIT 1", wedding.toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static long scalarLong(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static long update(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            return ps.executeUpdate();
        }
    }

    /** Statements against the shared fixture; run only inside {@link #inRolledBackTransaction}. */
    @FunctionalInterface
    private interface SqlWork {
        void run() throws SQLException;
    }

    /**
     * Runs {@code work} on {@code c} in one transaction that is always rolled back, so even a
     * write that a regressed policy lets through never reaches the fixture.
     */
    private static void inRolledBackTransaction(Connection c, SqlWork work) throws SQLException {
        c.setAutoCommit(false);
        try {
            work.run();
        } finally {
            c.rollback();
            c.setAutoCommit(true);
        }
    }

    /** Executes {@code sql} behind a savepoint and undoes it, so the transaction stays usable. */
    private static long attempt(Connection c, String sql) throws SQLException {
        Savepoint savepoint = c.setSavepoint();
        try {
            return update(c, sql);
        } finally {
            c.rollback(savepoint);
        }
    }

    /** Asserts {@code sql} fails with {@code state}; the savepoint keeps the transaction usable. */
    private static void assertRejected(Connection c, String state, String sql, String table) {
        assertThatThrownBy(() -> attempt(c, sql)).as(table)
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).as(table).isEqualTo(state));
    }

    private static Map<String, Long> rowCounts(Connection su, UUID wedding) throws SQLException {
        Map<String, Long> counts = new TreeMap<>();
        for (String table : tenantTables(su)) {
            counts.put(table, count(su, table, wedding));
        }
        return counts;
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
