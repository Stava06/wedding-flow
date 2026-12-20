package com.weddingflow.identity;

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
 * V2 (DATABASE_DESIGN §4.1): the identity tables' keys, constraints and indexes behave as
 * designed. Writes run as {@code wf_app}, the runtime role. Grants are checked in
 * {@code CatalogIT}.
 */
class IdentitySchemaIT extends AbstractPostgresIT {

    @Test
    void appUserIdDefaultsToUuidV7AndIssuerSubjectIsUnique() throws SQLException {
        String subject = "schema-" + UUID.randomUUID();
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            UUID id = UUID.fromString(single(app,
                    "INSERT INTO identity.app_user (issuer, subject) VALUES ('https://iss', ?) RETURNING id::text", subject));
            assertThat(id.version()).isEqualTo(7);
            assertThat(single(app, "SELECT locale || '/' || email_verified FROM identity.app_user WHERE id = ?::uuid",
                    id.toString())).isEqualTo("en/false");

            assertSqlState(app, "23505", "INSERT INTO identity.app_user (issuer, subject) VALUES ('https://iss', ?)", subject);
            // Same subject at another issuer is a different identity.
            single(app, "INSERT INTO identity.app_user (issuer, subject) VALUES ('https://other', ?) RETURNING 1", subject);
        }
    }

    @Test
    void appUserChecksRejectOutOfRangeValues() throws SQLException {
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            String sub = "checks-" + UUID.randomUUID();
            assertSqlState(app, "23514", "INSERT INTO identity.app_user (issuer, subject) VALUES ('', ?)", sub);
            assertSqlState(app, "23514", "INSERT INTO identity.app_user (issuer, subject, locale) VALUES ('i', ?, 'fr')", sub);
            assertSqlState(app, "23514", "INSERT INTO identity.app_user (issuer, subject, email) VALUES ('i', ?, repeat('a', 321))", sub);
            assertSqlState(app, "23514", "INSERT INTO identity.app_user (issuer, subject, display_name) VALUES ('i', ?, repeat('a', 201))", sub);
            assertSqlState(app, "23514", "INSERT INTO identity.app_user (issuer, subject) VALUES ('i', repeat('s', 256) || ?)", sub);
        }
    }

    @Test
    void personalWorkspaceIsOnePerUserAndKindMatchesTheOwnerColumn() throws SQLException {
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            String user = newUser(app);
            PostgresTestContainer.actAs(app, UUID.fromString(user), null);
            single(app, "INSERT INTO identity.workspace (name, personal_for_user_id) VALUES ('W', ?::uuid) RETURNING 1", user);
            assertSqlState(app, "23505", "INSERT INTO identity.workspace (name, personal_for_user_id) VALUES ('W2', ?::uuid)", user);
            // V11: another user's personal workspace fails the RLS WITH CHECK before any constraint.
            assertSqlState(app, "42501", "INSERT INTO identity.workspace (name, personal_for_user_id) VALUES ('W', ?::uuid)", newUser(app));
        }
        // The CHECKs and the FK are role-independent; RLS (checked first) would mask them for wf_app.
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            // PERSONAL needs an owner column; no other kind exists in the MVP.
            assertSqlState(su, "23514", "INSERT INTO identity.workspace (name, personal_for_user_id) VALUES ('W', NULL::uuid) -- ?", "x");
            assertSqlState(su, "23514", "INSERT INTO identity.workspace (kind, name, personal_for_user_id) VALUES ('PLANNER', 'W', ?::uuid)", newUser(su));
            assertSqlState(su, "23514", "INSERT INTO identity.workspace (name, personal_for_user_id) VALUES ('', ?::uuid)", newUser(su));
            assertSqlState(su, "23503", "INSERT INTO identity.workspace (name, personal_for_user_id) VALUES ('W', ?::uuid)", UUID.randomUUID().toString());
        }
    }

    @Test
    void membershipRoleIsCheckedAndRowsCascadeFromTheWorkspace() throws SQLException {
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            String user = newUser(app);
            PostgresTestContainer.actAs(app, UUID.fromString(user), null);
            String workspace = single(app,
                    "INSERT INTO identity.workspace (name, personal_for_user_id) VALUES ('W', ?::uuid) RETURNING id::text", user);
            assertSqlState(app, "23514",
                    "INSERT INTO identity.workspace_member (workspace_id, user_id, role) VALUES ('" + workspace + "', ?::uuid, 'ADMIN')", user);
            single(app, "INSERT INTO identity.workspace_member (workspace_id, user_id, role) VALUES ('" + workspace
                    + "', ?::uuid, 'OWNER') RETURNING 1", user);

            // workspace → app_user is NO ACTION: the user can't go while their workspace exists.
            assertSqlState(app, "23503", "DELETE FROM identity.app_user WHERE id = ?::uuid", user);

            single(app, "DELETE FROM identity.workspace WHERE id = ?::uuid RETURNING 1", workspace);
            assertThat(single(app, "SELECT count(*)::text FROM identity.workspace_member WHERE user_id = ?::uuid", user))
                    .isEqualTo("0");
        }
    }

    @Test
    void indexesServeTheDesignedQueries() throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser()) {
            List<String> indexes = new ArrayList<>();
            try (ResultSet rs = c.createStatement().executeQuery("""
                    SELECT indexdef FROM pg_catalog.pg_indexes WHERE schemaname = 'identity' ORDER BY indexname
                    """)) {
                while (rs.next()) {
                    indexes.add(rs.getString(1).replaceAll(" ON identity\\.", " ON "));
                }
            }
            assertThat(indexes).containsExactlyInAnyOrder(
                    "CREATE INDEX ix_app_user_lower_email ON app_user USING btree (lower(email))",
                    "CREATE INDEX ix_workspace_member_user_id ON workspace_member USING btree (user_id)",
                    "CREATE UNIQUE INDEX pk_app_user ON app_user USING btree (id)",
                    "CREATE UNIQUE INDEX pk_workspace ON workspace USING btree (id)",
                    "CREATE UNIQUE INDEX pk_workspace_member ON workspace_member USING btree (workspace_id, user_id)",
                    "CREATE UNIQUE INDEX uq_app_user_issuer_subject ON app_user USING btree (issuer, subject)",
                    "CREATE UNIQUE INDEX uq_workspace_personal_for_user_id ON workspace USING btree (personal_for_user_id)");
        }
    }

    private static String newUser(Connection app) throws SQLException {
        return single(app, "INSERT INTO identity.app_user (issuer, subject) VALUES ('https://iss', ?) RETURNING id::text",
                "u-" + UUID.randomUUID());
    }

    private static String single(Connection c, String sql, String param) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getString(1);
            }
        }
    }

    private static void assertSqlState(Connection c, String sqlState, String sql, String param) {
        assertThatThrownBy(() -> {
            try (PreparedStatement ps = c.prepareStatement(sql.contains("?") ? sql : sql)) {
                if (ps.getParameterMetaData().getParameterCount() > 0) {
                    ps.setString(1, param);
                }
                ps.execute();
            }
        }).isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo(sqlState));
    }
}
