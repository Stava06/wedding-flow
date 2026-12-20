package com.weddingflow.notification;

import static com.weddingflow.support.PostgresTestContainer.actAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;

/**
 * V4 and V5 (DATABASE_DESIGN §4.7, TENANCY §4.3): the queue tables' constraints and indexes, and the
 * behaviour of the four definer functions, including T7b (clamped arguments, fixtures just
 * inside each time boundary untouched, a row claimed 6 times ends {@code FAILED}). Writes run as
 * {@code wf_app}; fixtures that need a past time are written as the superuser (time is
 * controlled through data, never through a function argument). Grants are checked in
 * {@code CatalogIT}.
 */
class NotificationSchemaIT extends AbstractPostgresIT {

    @BeforeEach
    void emptyQueue() throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            su.createStatement().execute("DELETE FROM notification.email_message");
        }
    }

    // ---- constraints ---------------------------------------------------------------------------

    @Test
    void messageChecksRejectInvalidRows() throws SQLException {
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            UUID w = UUID.randomUUID();
            actAs(app, null, w);
            String base = "INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, recipient_email, "
                    + "locale, idempotency_key, coalesce_key, status, attempts, claimed_until, finished_at) VALUES ";
            assertSqlState(app, "23514", base + "(gen_random_uuid(), '" + w + "', 'SPAM', gen_random_uuid(), "
                    + "'a@b.test', 'en', 'k1', NULL, 'PENDING', 0, NULL, NULL)");
            assertSqlState(app, "23514", base + "(gen_random_uuid(), '" + w + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'fr', 'k2', NULL, 'PENDING', 0, NULL, NULL)");
            // neither key
            assertSqlState(app, "23514", base + "(gen_random_uuid(), '" + w + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'en', NULL, NULL, 'PENDING', 0, NULL, NULL)");
            // 7 attempts
            assertSqlState(app, "23514", base + "(gen_random_uuid(), '" + w + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'en', 'k3', NULL, 'PENDING', 7, NULL, NULL)");
            // SENDING without a lease
            assertSqlState(app, "23514", base + "(gen_random_uuid(), '" + w + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'en', 'k4', NULL, 'SENDING', 1, NULL, NULL)");
            // terminal without finished_at, live with finished_at
            assertSqlState(app, "23514", base + "(gen_random_uuid(), '" + w + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'en', 'k5', NULL, 'CANCELLED', 0, NULL, NULL)");
            assertSqlState(app, "23514", base + "(gen_random_uuid(), '" + w + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'en', 'k6', NULL, 'PENDING', 0, NULL, now())");
            // over-long address
            assertSqlState(app, "23514", base + "(gen_random_uuid(), '" + w + "', 'INVITATION', gen_random_uuid(), "
                    + "repeat('a', 314) || '@b.test', 'en', 'k7', NULL, 'PENDING', 0, NULL, NULL)");
        }
    }

    @Test
    void idempotencyKeyIsUniqueAndOnlyOnePendingRowPerCoalesceKey() throws SQLException {
        UUID wedding = UUID.randomUUID();
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            actAs(app, null, wedding);            // V11: reads of the queue are tenant-scoped
            insertKeyed(app, wedding, "inv:dup");
            assertSqlState(app, "23505", keyedInsert(wedding, "inv:dup"));

            String coalesced = "INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, "
                    + "recipient_email, locale, coalesce_key, status, attempts, claimed_until) VALUES (gen_random_uuid(), '"
                    + wedding + "', 'RSVP_CONFIRMATION', gen_random_uuid(), 'a@b.test', 'en', 'rsvp-confirm:x', ";
            execute(app, coalesced + "'PENDING', 0, NULL)");
            assertSqlState(app, "23505", coalesced + "'PENDING', 0, NULL)");
            // A claimed row no longer occupies the key: a new pending one is allowed (CONCURRENCY §14).
            execute(app, coalesced + "'SENDING', 1, now() + interval '1 minute')");
        }
    }

    @Test
    void attemptsBelongToTheirMessagesWeddingAndCascadeOnDelete() throws SQLException {
        UUID wedding = UUID.randomUUID();
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            actAs(app, null, wedding);
            UUID message = insertKeyed(app, wedding, "inv:attempts");
            // Composite FK: the attempt's wedding must be the message's. As wf_app the RLS WITH CHECK
            // rejects another wedding first (V11); the superuser shows the FK still holds on its own.
            assertSqlState(app, "42501", "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome) "
                    + "VALUES (gen_random_uuid(), '" + message + "', 1, 'SENT')");
            try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
                assertSqlState(su, "23503", "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome) "
                        + "VALUES (gen_random_uuid(), '" + message + "', 1, 'SENT')");
            }
            execute(app, "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome) "
                    + "VALUES ('" + wedding + "', '" + message + "', 1, 'TRANSIENT_FAILURE')");
            assertSqlState(app, "23505", "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome) "
                    + "VALUES ('" + wedding + "', '" + message + "', 1, 'SENT')");
            assertSqlState(app, "23514", "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome) "
                    + "VALUES ('" + wedding + "', '" + message + "', 7, 'SENT')");
            assertSqlState(app, "23514", "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome) "
                    + "VALUES ('" + wedding + "', '" + message + "', 2, 'BOUNCED')");

            // wf_app can't delete attempts directly, but deleting the message (cancelAll) cascades.
            assertSqlState(app, "42501", "DELETE FROM notification.email_attempt WHERE message_id = '" + message + "'");
            assertThat(scalar(app, "WITH d AS (DELETE FROM notification.email_message WHERE wedding_id = '" + wedding
                    + "' RETURNING 1) SELECT count(*)::text FROM d")).isEqualTo("1");
            assertThat(scalar(app, "SELECT count(*)::text FROM notification.email_attempt WHERE message_id = '"
                    + message + "'")).isEqualTo("0");
        }
    }

    @Test
    void indexesServeTheDesignedQueries() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(c, """
                    SELECT replace(indexdef, ' ON notification.', ' ON ') FROM pg_catalog.pg_indexes
                     WHERE schemaname = 'notification'
                    """)).containsExactlyInAnyOrder(
                    "CREATE UNIQUE INDEX pk_email_message ON email_message USING btree (id)",
                    "CREATE UNIQUE INDEX uq_email_message_wedding_id_id ON email_message USING btree (wedding_id, id)",
                    "CREATE UNIQUE INDEX uq_email_message_idempotency_key ON email_message USING btree (idempotency_key)",
                    "CREATE UNIQUE INDEX uq_email_message_pending_coalesce_key ON email_message USING btree (coalesce_key) "
                            + "WHERE (status = 'PENDING'::text)",
                    "CREATE INDEX ix_email_message_pending_not_before ON email_message USING btree (not_before) "
                            + "WHERE (status = 'PENDING'::text)",
                    "CREATE INDEX ix_email_message_sending_claimed_until ON email_message USING btree (claimed_until) "
                            + "WHERE (status = 'SENDING'::text)",
                    "CREATE INDEX ix_email_message_finished_at ON email_message USING btree (finished_at)",
                    "CREATE INDEX ix_email_message_wedding_id_content_ref ON email_message USING btree (wedding_id, content_ref)",
                    "CREATE UNIQUE INDEX pk_email_attempt ON email_attempt USING btree (id)",
                    "CREATE UNIQUE INDEX uq_email_attempt_message_id_attempt_no ON email_attempt USING btree (message_id, attempt_no)",
                    "CREATE INDEX ix_email_attempt_attempted_at ON email_attempt USING btree (attempted_at)",
                    "CREATE INDEX ix_email_attempt_wedding_id_message_id ON email_attempt USING btree (wedding_id, message_id)");
        }
    }

    @Test
    void readonlyRoleCanReadButNotWriteTheQueue() throws SQLException {
        try (Connection ro = PostgresTestContainer.connectAsReadonly()) {
            assertThat(scalar(ro, "SELECT count(*)::text FROM notification.email_message")).isNotNull();
            assertSqlState(ro, "25006", keyedInsert(UUID.randomUUID(), "inv:ro"));
            assertSqlState(ro, "42501", "SELECT * FROM notification.claim_due_emails(1, interval '1 minute')");
        }
    }

    // ---- T7b: definer functions ------------------------------------------------------------------

    @Test
    void claimIsClampedToOneHundredRowsAndAFifteenMinuteLease() throws SQLException {
        UUID wedding = UUID.randomUUID();
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            execute(su, "INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, recipient_email, locale, "
                    + "idempotency_key) SELECT gen_random_uuid(), '" + wedding + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'en', 'bulk:' || g FROM generate_series(1, 120) g");
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            actAs(app, null, wedding);            // V11: reads of the queue are tenant-scoped
            assertThat(scalar(app, "SELECT count(*)::text FROM notification.claim_due_emails(1000000, interval '10 years')"))
                    .isEqualTo("100");
            assertThat(scalar(app, """
                    SELECT bool_and(claimed_until <= now() + interval '15 minutes')::text
                      FROM notification.email_message WHERE status = 'SENDING'
                    """)).isEqualTo("true");
            // The lower clamps: limit ≥ 1, lease ≥ 1 minute.
            assertThat(scalar(app, "SELECT count(*)::text FROM notification.claim_due_emails(-5, interval '-1 day')"))
                    .isEqualTo("1");
            assertThat(scalar(app, """
                    SELECT bool_and(claimed_until >= now() + interval '59 seconds')::text
                      FROM notification.email_message WHERE status = 'SENDING'
                    """)).isEqualTo("true");
        }
    }

    /**
     * Regression (CI on PR #30): with {@code id IN (SELECT … LIMIT n FOR UPDATE SKIP LOCKED)} the
     * subquery could be rescanned and claim more than {@code n} rows. Every claim must return at
     * most {@code p_limit} rows, whatever plan the table size leads to.
     */
    @Test
    void aClaimNeverExceedsItsLimit() throws SQLException {
        UUID wedding = UUID.randomUUID();
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            execute(su, "INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, recipient_email, locale, "
                    + "idempotency_key) SELECT gen_random_uuid(), '" + wedding + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'en', 'limit:' || g FROM generate_series(1, 3) g");
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThat(scalar(app, "SELECT count(*)::text FROM notification.claim_due_emails(2, interval '1 minute')"))
                    .isEqualTo("2");
            assertThat(scalar(app, "SELECT count(*)::text FROM notification.claim_due_emails(2, interval '1 minute')"))
                    .isEqualTo("1");
        }
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            execute(su, "DELETE FROM notification.email_message");
            execute(su, "INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, recipient_email, locale, "
                    + "idempotency_key) SELECT gen_random_uuid(), '" + wedding + "', 'INVITATION', gen_random_uuid(), "
                    + "'a@b.test', 'en', 'limit:' || g FROM generate_series(1, 500) g");
            execute(su, "ANALYZE notification.email_message");
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            for (int limit : new int[] {1, 2, 7, 50, 100}) {
                assertThat(scalar(app, "SELECT count(*)::text FROM notification.claim_due_emails(" + limit
                        + ", interval '1 minute')")).as("limit %d", limit).isEqualTo(String.valueOf(limit));
            }
        }
    }

    @Test
    void claimTakesOnlyDueRowsAndExpiredLeasesAndCountsTheAttempt() throws SQLException {
        UUID wedding = UUID.randomUUID();
        UUID due;
        UUID notYet;
        UUID leased;
        UUID expired;
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            due = fixture(su, wedding, "PENDING", 0, "now() - interval '1 second'", null);
            notYet = fixture(su, wedding, "PENDING", 0, "now() + interval '1 minute'", null);
            leased = fixture(su, wedding, "SENDING", 1, "now() - interval '1 hour'", "now() + interval '1 minute'");
            expired = fixture(su, wedding, "SENDING", 2, "now() - interval '1 hour'", "now() - interval '1 second'");
            fixture(su, wedding, "SENDING", 6, "now() - interval '1 hour'", "now() - interval '1 second'");
            fixture(su, wedding, "PENDING", 6, "now() - interval '1 hour'", null);
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            actAs(app, null, wedding);            // V11: reads of the queue are tenant-scoped
            assertThat(strings(app, "SELECT id::text || ':' || attempts FROM notification.claim_due_emails(100, interval '2 minutes')"))
                    .containsExactlyInAnyOrder(due + ":1", expired + ":3");
            assertThat(scalar(app, "SELECT status FROM notification.email_message WHERE id = '" + notYet + "'")).isEqualTo("PENDING");
            assertThat(scalar(app, "SELECT attempts::text FROM notification.email_message WHERE id = '" + leased + "'")).isEqualTo("1");
        }
    }

    /** T7b: a row claimed 6 times without an outcome ends FAILED and is never claimed again. */
    @Test
    void aMessageClaimedSixTimesWithoutAnOutcomeIsReapedAndNeverClaimedAgain() throws SQLException {
        UUID wedding = UUID.randomUUID();
        UUID message;
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            message = fixture(su, wedding, "PENDING", 0, "now() - interval '1 second'", null);
        }
        try (Connection app = PostgresTestContainer.connectAsApp();
             Connection su = PostgresTestContainer.connectAsSuperuser()) {
            actAs(app, null, wedding);            // V11: reads of the queue are tenant-scoped
            for (int claim = 1; claim <= 6; claim++) {
                assertThat(strings(app, "SELECT attempts::text FROM notification.claim_due_emails(10, interval '1 minute')"))
                        .containsExactly(String.valueOf(claim));
                assertThat(strings(app, "SELECT id::text FROM notification.reap_dead_emails()")).isEmpty();
                // The worker "crashes": the lease expires.
                execute(su, "UPDATE notification.email_message SET claimed_until = now() - interval '1 second' WHERE id = '"
                        + message + "'");
            }
            assertThat(strings(app, "SELECT id::text FROM notification.claim_due_emails(10, interval '1 minute')")).isEmpty();
            assertThat(strings(app, "SELECT id::text || ' ' || wedding_id || ' ' || kind FROM notification.reap_dead_emails()"))
                    .containsExactly(message + " " + wedding + " INVITATION");
            assertThat(scalar(app, "SELECT status || ' ' || last_error_code || ' ' || (finished_at IS NOT NULL) "
                    + "FROM notification.email_message WHERE id = '" + message + "'")).isEqualTo("FAILED MAX_ATTEMPTS true");
            assertThat(strings(app, "SELECT id::text FROM notification.reap_dead_emails()")).isEmpty();
            assertThat(strings(app, "SELECT id::text FROM notification.claim_due_emails(10, interval '1 minute')")).isEmpty();
        }
    }

    @Test
    void purgeDeletesOnlyFinishedRowsOlderThanNinetyDays() throws SQLException {
        UUID wedding = UUID.randomUUID();
        UUID old;
        UUID justInside;
        UUID pending;
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            old = finished(su, wedding, "SENT", "now() - interval '91 days'");
            finished(su, wedding, "FAILED", "now() - interval '90 days 1 minute'");
            finished(su, wedding, "CANCELLED", "now() - interval '100 days'");
            justInside = finished(su, wedding, "SENT", "now() - interval '89 days'");
            pending = fixture(su, wedding, "PENDING", 0, "now() - interval '200 days'", null);
            execute(su, "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome) VALUES ('"
                    + wedding + "', '" + old + "', 1, 'SENT')");
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            actAs(app, null, wedding);            // V11: reads of the queue are tenant-scoped
            assertThat(scalar(app, "SELECT notification.purge_finished_emails()::text")).isEqualTo("3");
            assertThat(strings(app, "SELECT id::text FROM notification.email_message WHERE wedding_id = '" + wedding + "'"))
                    .containsExactlyInAnyOrder(justInside.toString(), pending.toString());
            assertThat(scalar(app, "SELECT count(*)::text FROM notification.email_attempt WHERE message_id = '" + old + "'"))
                    .isEqualTo("0");
            assertThat(scalar(app, "SELECT notification.purge_finished_emails()::text")).isEqualTo("0");
        }
    }

    /** V5: only today's SENT attempts count; failures and cancellations never used the provider's quota. */
    @Test
    void sentCountTodayCountsTodaysRealSendsOnly() throws SQLException {
        UUID wedding = UUID.randomUUID();
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            UUID message = fixture(su, wedding, "PENDING", 0, "now()", null);
            UUID other = fixture(su, wedding, "PENDING", 0, "now()", null);
            String attempt = "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome, "
                    + "error_code, attempted_at) VALUES ('" + wedding + "', '" + message + "', ";
            execute(su, attempt + "1, 'TRANSIENT_FAILURE', 'RENDER_ERROR', now())");
            execute(su, attempt + "2, 'TRANSIENT_FAILURE', 'SMTP_CONNECT', now())");
            execute(su, attempt + "3, 'PERMANENT_FAILURE', 'NO_CONTENT_PROVIDER', now())");
            execute(su, attempt + "4, 'CANCELLED', 'INVITE_NOT_PENDING', now())");
            execute(su, attempt + "5, 'SENT', NULL, now())");
            // Yesterday (UTC) doesn't count.
            execute(su, attempt + "6, 'SENT', NULL, date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC' "
                    + "- interval '1 second')");
            execute(su, "INSERT INTO notification.email_attempt (wedding_id, message_id, attempt_no, outcome) VALUES ('"
                    + wedding + "', '" + other + "', 1, 'SENT')");
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThat(scalar(app, "SELECT notification.sent_count_today()::text")).isEqualTo("2");
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static String keyedInsert(UUID wedding, String key) {
        return "INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, recipient_email, locale, "
                + "idempotency_key) VALUES (gen_random_uuid(), '" + wedding + "', 'INVITATION', gen_random_uuid(), "
                + "'a@b.test', 'en', '" + key + "')";
    }

    private static UUID insertKeyed(Connection c, UUID wedding, String key) throws SQLException {
        return UUID.fromString(scalar(c, keyedInsert(wedding, key) + " RETURNING id::text"));
    }

    private static UUID fixture(Connection c, UUID wedding, String status, int attempts, String notBefore,
                                String claimedUntil) throws SQLException {
        return UUID.fromString(scalar(c, "INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, "
                + "recipient_email, locale, idempotency_key, status, attempts, not_before, claimed_until) VALUES ("
                + "gen_random_uuid(), '" + wedding + "', 'INVITATION', gen_random_uuid(), 'a@b.test', 'en', "
                + "'fx:' || gen_random_uuid(), '" + status + "', " + attempts + ", " + notBefore + ", "
                + (claimedUntil == null ? "NULL" : claimedUntil) + ") RETURNING id::text"));
    }

    private static UUID finished(Connection c, UUID wedding, String status, String finishedAt) throws SQLException {
        return UUID.fromString(scalar(c, "INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, "
                + "recipient_email, locale, idempotency_key, status, sent_at, finished_at) VALUES (gen_random_uuid(), '"
                + wedding + "', 'INVITATION', gen_random_uuid(), 'a@b.test', 'en', 'fx:' || gen_random_uuid(), '"
                + status + "', " + finishedAt + ", " + finishedAt + ") RETURNING id::text"));
    }

    private static void execute(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static String scalar(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static List<String> strings(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            List<String> result = new ArrayList<>();
            while (rs.next()) {
                result.add(rs.getString(1));
            }
            return result;
        }
    }

    private static void assertSqlState(Connection c, String sqlState, String sql) {
        assertThatThrownBy(() -> execute(c, sql))
                .as(sql)
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo(sqlState));
    }
}
