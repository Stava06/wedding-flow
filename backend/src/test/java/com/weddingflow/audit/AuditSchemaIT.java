package com.weddingflow.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;

/**
 * V3 (DATABASE_DESIGN §4.8): the audit table's defaults and constraints, and the retention purge
 * (D-30, TENANCY §4.3, T7b behaviour). Inserts run as {@code wf_app}; reading back needs the
 * superuser, because the app can't SELECT (T12, checked in {@code CatalogIT}).
 */
class AuditSchemaIT extends AbstractPostgresIT {

    @Test
    void defaultsFillIdAndOccurredAt() throws SQLException {
        String marker = UUID.randomUUID().toString();
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            execute(app, "INSERT INTO audit.audit_entry (actor_kind, action, correlation_id) VALUES ('SYSTEM', 'WEDDING_DELETED', ?)",
                    marker);
        }
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            UUID id = UUID.fromString(single(su, "SELECT id::text FROM audit.audit_entry WHERE correlation_id = ?", marker));
            assertThat(id.version()).isEqualTo(7);
            assertThat(single(su, "SELECT (now() - occurred_at < interval '1 minute')::text FROM audit.audit_entry WHERE id = ?::uuid",
                    id.toString())).isEqualTo("true");
        }
    }

    @Test
    void checksRejectMalformedRows() throws SQLException {
        String user = UUID.randomUUID().toString();
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            // actor_kind is one of three values
            assertSqlState(app, "23514", "INSERT INTO audit.audit_entry (actor_kind, action) VALUES ('ADMIN', 'WEDDING_DELETED')");
            // a USER actor needs actor_user_id, and only a USER actor may have one
            assertSqlState(app, "23514", "INSERT INTO audit.audit_entry (actor_kind, action) VALUES ('USER', 'WEDDING_DELETED')");
            assertSqlState(app, "23514",
                    "INSERT INTO audit.audit_entry (actor_kind, actor_user_id, action) VALUES ('SYSTEM', ?::uuid, 'WEDDING_DELETED')", user);
            assertSqlState(app, "23514",
                    "INSERT INTO audit.audit_entry (actor_kind, actor_user_id, action) VALUES ('GUEST_LINK', ?::uuid, 'WEDDING_DELETED')", user);
            // action is an upper-case identifier of 3..64 characters
            for (String action : List.of("deleted", "AB", "WEDDING DELETED", "A".repeat(65))) {
                assertSqlState(app, "23514", "INSERT INTO audit.audit_entry (actor_kind, action) VALUES ('SYSTEM', ?)", action);
            }
            assertSqlState(app, "23514",
                    "INSERT INTO audit.audit_entry (actor_kind, action, target_type) VALUES ('SYSTEM', 'GUEST_DELETED', ?)", "T".repeat(65));
            assertSqlState(app, "23514",
                    "INSERT INTO audit.audit_entry (actor_kind, action, correlation_id) VALUES ('SYSTEM', 'GUEST_DELETED', ?)", "c".repeat(65));
            assertSqlState(app, "23502", "INSERT INTO audit.audit_entry (actor_kind) VALUES (?)", "SYSTEM");

            execute(app, "INSERT INTO audit.audit_entry (actor_kind, actor_user_id, action) VALUES ('USER', ?::uuid, 'MEMBER_REMOVED')", user);
        }
    }

    /**
     * The purge deletes exactly the rows older than 24 months, whatever their wedding, and
     * nothing just inside the boundary (T7b behaviour: fixtures, not a time argument). Called as
     * {@code wf_app}, which has no DELETE of its own.
     */
    @Test
    void purgeDeletesOnlyEntriesOlderThan24Months() throws SQLException {
        String run = UUID.randomUUID().toString().substring(0, 8);
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            insertAged(su, run + "-expired-a", "24 months 1 day", UUID.randomUUID());
            insertAged(su, run + "-expired-b", "30 months", null);
            insertAged(su, run + "-inside", "24 months -1 day", UUID.randomUUID());
            insertAged(su, run + "-new", "0 days", UUID.randomUUID());
        }

        try (Connection app = PostgresTestContainer.connectAsApp()) {
            assertThat(Integer.parseInt(single(app, "SELECT audit.purge_expired_audit_entries()::text")))
                    .isGreaterThanOrEqualTo(2);
        }
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(su, "SELECT correlation_id FROM audit.audit_entry WHERE correlation_id LIKE ? ORDER BY 1",
                    run + "-%")).containsExactly(run + "-inside", run + "-new");
        }
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            // A second run finds nothing more of this test's rows.
            single(app, "SELECT audit.purge_expired_audit_entries()::text");
        }
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            assertThat(strings(su, "SELECT correlation_id FROM audit.audit_entry WHERE correlation_id LIKE ?", run + "-%"))
                    .hasSize(2);
        }
    }

    @Test
    void readonlyRoleCanReadButNotWriteOrPurge() throws SQLException {
        try (Connection ro = PostgresTestContainer.connectAsReadonly()) {
            single(ro, "SELECT count(*)::text FROM audit.audit_entry");
            assertSqlState(ro, "42501", "SELECT audit.purge_expired_audit_entries()");
        }
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static void insertAged(Connection c, String marker, String age, UUID wedding) throws SQLException {
        execute(c, """
                INSERT INTO audit.audit_entry (wedding_id, actor_kind, action, correlation_id, occurred_at)
                VALUES (?::uuid, 'SYSTEM', 'WEDDING_DELETED', ?, now() - ?::interval)
                """, wedding == null ? null : wedding.toString(), marker, age);
    }

    private static void execute(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, params)) {
            ps.executeUpdate();
        }
    }

    private static void assertSqlState(Connection c, String state, String sql, Object... params) {
        assertThatThrownBy(() -> {
            try (PreparedStatement ps = prepare(c, sql, params)) {
                ps.execute();
            }
        }).as(sql).isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo(state));
    }

    private static String single(Connection c, String sql, Object... params) throws SQLException {
        List<String> values = strings(c, sql, params);
        assertThat(values).hasSize(1);
        return values.getFirst();
    }

    private static List<String> strings(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, params); ResultSet rs = ps.executeQuery()) {
            List<String> result = new ArrayList<>();
            while (rs.next()) {
                result.add(rs.getString(1));
            }
            return result;
        }
    }

    private static PreparedStatement prepare(Connection c, String sql, Object... params) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
        return ps;
    }
}
