package com.weddingflow.identity.internal.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.identity.UserProfile;
import com.weddingflow.identity.UserSummary;
import com.weddingflow.identity.WorkspaceKind;
import com.weddingflow.identity.WorkspaceRole;
import com.weddingflow.identity.WorkspaceSummary;
import com.weddingflow.identity.internal.domain.OidcIdentity;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WorkspaceId;

/**
 * All SQL of the {@code identity} schema (LLD §1.2: set-based writes and the provisioning upsert
 * go through {@code JdbcClient}). Statements are constants with bind parameters only (TENANCY
 * §3.5) and reference only {@code identity.*} (LLD §11.2 R6).
 */
@Repository
public class IdentityRepository {

    private final JdbcClient jdbc;

    IdentityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- provisioning (CONCURRENCY §1) ------------------------------------------------------

    /** {@code ON CONFLICT (issuer, subject) DO NOTHING}: a concurrent first login waits, then skips. */
    public void insertUserIfAbsent(UUID newId, OidcIdentity identity) {
        jdbc.sql("""
                INSERT INTO identity.app_user (id, issuer, subject, email, email_verified, display_name, locale)
                VALUES (:id, :issuer, :subject, :email, :verified, :name, :locale)
                ON CONFLICT (issuer, subject) DO NOTHING
                """)
                .param("id", newId)
                .param("issuer", identity.subject().issuer())
                .param("subject", identity.subject().subject())
                .param("email", identity.email().orElse(null))
                .param("verified", identity.emailVerified())
                .param("name", identity.displayName().orElse(null))
                .param("locale", identity.locale().tag())
                .update();
    }

    /** A new statement, so a fresh snapshot: sees a row a concurrent transaction just committed. */
    public Optional<UUID> findUserId(String issuer, String subject) {
        return jdbc.sql("SELECT id FROM identity.app_user WHERE issuer = :issuer AND subject = :subject")
                .param("issuer", issuer)
                .param("subject", subject)
                .query(UUID.class)
                .optional();
    }

    public void insertPersonalWorkspaceIfAbsent(UUID newId, UUID userId, String name) {
        jdbc.sql("""
                INSERT INTO identity.workspace (id, kind, name, personal_for_user_id)
                VALUES (:id, 'PERSONAL', :name, :userId)
                ON CONFLICT (personal_for_user_id) DO NOTHING
                """)
                .param("id", newId)
                .param("name", name)
                .param("userId", userId)
                .update();
    }

    public Optional<UUID> findPersonalWorkspaceId(UUID userId) {
        return jdbc.sql("SELECT id FROM identity.workspace WHERE personal_for_user_id = :userId")
                .param("userId", userId)
                .query(UUID.class)
                .optional();
    }

    public void insertOwnerMembershipIfAbsent(UUID workspaceId, UUID userId) {
        jdbc.sql("""
                INSERT INTO identity.workspace_member (workspace_id, user_id, role)
                VALUES (:workspaceId, :userId, 'OWNER')
                ON CONFLICT DO NOTHING
                """)
                .param("workspaceId", workspaceId)
                .param("userId", userId)
                .update();
    }

    /** Profile copy refreshed at each login (LLD §6.1); the key columns never change. */
    public void refreshProfile(UUID userId, OidcIdentity identity, Instant loginAt) {
        OffsetDateTime at = loginAt.atOffset(ZoneOffset.UTC);
        jdbc.sql("""
                UPDATE identity.app_user
                   SET email = :email, email_verified = :verified, display_name = :name, locale = :locale,
                       last_login_at = :at, updated_at = :at
                 WHERE id = :id
                """)
                .param("email", identity.email().orElse(null))
                .param("verified", identity.emailVerified())
                .param("name", identity.displayName().orElse(null))
                .param("locale", identity.locale().tag())
                .param("at", at)
                .param("id", userId)
                .update();
    }

    // ---- queries ----------------------------------------------------------------------------

    public Optional<UserProfile> findProfile(UUID userId) {
        return jdbc.sql("""
                SELECT id, display_name, email, email_verified, locale
                  FROM identity.app_user WHERE id = :id
                """)
                .param("id", userId)
                .query((rs, row) -> new UserProfile(
                        new UserId(rs.getObject("id", UUID.class)),
                        Optional.ofNullable(rs.getString("display_name")),
                        Optional.ofNullable(rs.getString("email")),
                        rs.getBoolean("email_verified"),
                        rs.getString("locale")))
                .optional();
    }

    public List<WorkspaceSummary> findWorkspacesOf(UUID userId) {
        return jdbc.sql("""
                SELECT w.id, w.name, w.kind, m.role
                  FROM identity.workspace_member m
                  JOIN identity.workspace w ON w.id = m.workspace_id
                 WHERE m.user_id = :userId
                 ORDER BY w.kind, w.name, w.id
                """)
                .param("userId", userId)
                .query((rs, row) -> new WorkspaceSummary(
                        new WorkspaceId(rs.getObject("id", UUID.class)),
                        rs.getString("name"),
                        WorkspaceKind.valueOf(rs.getString("kind")),
                        WorkspaceRole.valueOf(rs.getString("role"))))
                .list();
    }

    /** Member lists (UserDirectory): name and lower-cased email of the given users. */
    public Map<UserId, UserSummary> findSummaries(Collection<UUID> userIds) {
        return jdbc.sql("""
                SELECT id, display_name, lower(email) AS email
                  FROM identity.app_user WHERE id = ANY (:ids)
                """)
                .param("ids", userIds.toArray(UUID[]::new))
                .query((rs, row) -> new UserSummary(
                        new UserId(rs.getObject("id", UUID.class)),
                        Optional.ofNullable(rs.getString("display_name")),
                        Optional.ofNullable(rs.getString("email"))))
                .list().stream()
                .collect(Collectors.toMap(UserSummary::id, summary -> summary));
    }
}
