package com.weddingflow.wedding.internal.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.PublicWeddingDetails;
import com.weddingflow.wedding.WeddingQueries;

/**
 * Every hand-written statement of the {@code wedding} schema (LLD §1.2): the access probe, the
 * lock-protocol statements (L1, L1a; CONCURRENCY §0.2, §12), conditional lifecycle updates
 * (LLD §5.1), co-owner invites and the definer functions (TENANCY §4.2, §4.3). Constant SQL with
 * bind parameters only (TENANCY §3.5); only {@code wedding.*}, {@code platform.ctx_*} and this
 * module's own functions are referenced (LLD §11.2 R6).
 */
@Repository
public class WeddingSql {

    private final JdbcClient jdbc;

    WeddingSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- access (WeddingAccess.require) -------------------------------------------------------

    public record AccessRow(WeddingStatus status, ZoneId zone, Optional<WeddingRole> role) {
    }

    /** One probe per request: the wedding's status and zone, and the caller's role if a member. */
    public Optional<AccessRow> access(UUID weddingId, UUID userId) {
        return jdbc.sql("""
                SELECT w.status, w.time_zone, m.role
                  FROM wedding.wedding w
                  JOIN wedding.wedding_member m ON m.wedding_id = w.id AND m.user_id = :user
                 WHERE w.id = :wedding
                """)
                .param("wedding", weddingId)
                .param("user", userId)
                .query((rs, row) -> new AccessRow(WeddingStatus.valueOf(rs.getString(1)), ZoneId.of(rs.getString(2)),
                        Optional.of(WeddingRole.valueOf(rs.getString(3)))))
                .optional();
    }

    // ---- L1: wedding row locks ----------------------------------------------------------------

    public record LockedWedding(WeddingStatus status, String displayName, long version) {
    }

    /** L1 {@code FOR NO KEY UPDATE}: membership changes, meal-option cap (CONC §12). */
    public Optional<LockedWedding> lockForUpdate(UUID weddingId) {
        return jdbc.sql("""
                SELECT status, display_name, version FROM wedding.wedding
                 WHERE id = :wedding FOR NO KEY UPDATE
                """)
                .param("wedding", weddingId)
                .query((rs, row) -> new LockedWedding(WeddingStatus.valueOf(rs.getString(1)), rs.getString(2),
                        rs.getLong(3)))
                .optional();
    }

    /** L1 {@code FOR UPDATE}: wedding deletion (LLD §6.7). */
    public Optional<LockedWedding> lockForDeletion(UUID weddingId) {
        return jdbc.sql("SELECT status, display_name, version FROM wedding.wedding WHERE id = :wedding FOR UPDATE")
                .param("wedding", weddingId)
                .query((rs, row) -> new LockedWedding(WeddingStatus.valueOf(rs.getString(1)), rs.getString(2),
                        rs.getLong(3)))
                .optional();
    }

    public Optional<LockedWedding> current(UUID weddingId) {
        return jdbc.sql("SELECT status, display_name, version FROM wedding.wedding WHERE id = :wedding")
                .param("wedding", weddingId)
                .query((rs, row) -> new LockedWedding(WeddingStatus.valueOf(rs.getString(1)), rs.getString(2),
                        rs.getLong(3)))
                .optional();
    }

    /**
     * The caller's role, read by a fresh statement. Membership changes call it after L1 so the
     * actor's own role is re-checked against what committed before the lock was granted
     * (CONCURRENCY §12): a check made before L1 may be stale.
     */
    public Optional<WeddingRole> memberRole(UUID weddingId, UUID userId) {
        return jdbc.sql("SELECT role FROM wedding.wedding_member WHERE wedding_id = :wedding AND user_id = :user")
                .param("wedding", weddingId)
                .param("user", userId)
                .query((rs, row) -> WeddingRole.valueOf(rs.getString(1)))
                .optional();
    }

    public long countOwners(UUID weddingId) {
        return jdbc.sql("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = :wedding AND role = 'OWNER'")
                .param("wedding", weddingId)
                .query(Long.class)
                .single();
    }

    // ---- lifecycle (LLD §5.1) ------------------------------------------------------------------

    /** {@code cancelWedding}: {@code PLANNING → CANCELLED} only at the client's version; takes L1. */
    public int cancel(UUID weddingId, long expectedVersion, Instant now) {
        return jdbc.sql("""
                UPDATE wedding.wedding
                   SET status = 'CANCELLED', cancelled_at = :now, version = version + 1, updated_at = :now
                 WHERE id = :wedding AND status = 'PLANNING' AND version = :version
                """)
                .param("now", utc(now))
                .param("wedding", weddingId)
                .param("version", expectedVersion)
                .update();
    }

    /** The lifecycle job's transitions: {@code PLANNING → COMPLETED}, {@code COMPLETED → ARCHIVED}; takes L1. */
    public int transition(UUID weddingId, WeddingStatus from, WeddingStatus to, Instant now) {
        String sql = switch (to) {
            case COMPLETED -> """
                    UPDATE wedding.wedding
                       SET status = 'COMPLETED', completed_at = :now, version = version + 1, updated_at = :now
                     WHERE id = :wedding AND status = :from
                    """;
            case ARCHIVED -> """
                    UPDATE wedding.wedding
                       SET status = 'ARCHIVED', archived_at = :now, version = version + 1, updated_at = :now
                     WHERE id = :wedding AND status = :from
                    """;
            default -> throw new IllegalArgumentException("not a job transition: " + to);
        };
        return jdbc.sql(sql)
                .param("now", utc(now))
                .param("wedding", weddingId)
                .param("from", from.name())
                .update();
    }

    public record DueTransition(UUID weddingId, WeddingStatus from, WeddingStatus to) {
    }

    public List<DueTransition> lifecycleDue() {
        return jdbc.sql("SELECT wedding_id, from_status, to_status FROM wedding.lifecycle_due()")
                .query((rs, row) -> new DueTransition(rs.getObject(1, UUID.class),
                        WeddingStatus.valueOf(rs.getString(2)), WeddingStatus.valueOf(rs.getString(3))))
                .list();
    }

    public List<UUID> retentionDue() {
        return jdbc.sql("SELECT wedding_id FROM wedding.retention_due()").query(UUID.class).list();
    }

    /** Exactly one {@code WeddingRetentionDue} per wedding, even when two runs overlap (CONC §11). */
    public int markRetentionPublished(UUID weddingId, Instant now) {
        return jdbc.sql("""
                UPDATE wedding.wedding SET retention_published_at = :now
                 WHERE id = :wedding AND retention_published_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", weddingId)
                .update();
    }

    public LocalDate retentionAnchor(UUID weddingId) {
        return jdbc.sql("""
                SELECT CASE WHEN status = 'CANCELLED'
                            THEN LEAST((cancelled_at AT TIME ZONE time_zone)::date, event_date)
                            ELSE event_date END
                  FROM wedding.wedding WHERE id = :wedding
                """)
                .param("wedding", weddingId)
                .query(LocalDate.class)
                .single();
    }

    /** Deletes the wedding; meal options, members and invites go with it by cascade (LLD §6.7). */
    public int deleteWedding(UUID weddingId) {
        return jdbc.sql("DELETE FROM wedding.wedding WHERE id = :wedding").param("wedding", weddingId).update();
    }

    // ---- GET /users/me ---------------------------------------------------------------------------

    public record WeddingOfUser(UUID id, String displayName, LocalDate eventDate, WeddingStatus status,
                                WeddingRole role, UUID workspaceId) {
    }

    /** The weddings the user is a member of, sorted by event date, then id (API.md §B1). */
    public List<WeddingOfUser> weddingsOf(UUID userId) {
        return jdbc.sql("""
                SELECT w.id, w.display_name, w.event_date, w.status, m.role, w.workspace_id
                  FROM wedding.wedding_member m
                  JOIN wedding.wedding w ON w.id = m.wedding_id
                 WHERE m.user_id = :user
                 ORDER BY w.event_date, w.id
                """)
                .param("user", userId)
                .query((rs, row) -> new WeddingOfUser(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, LocalDate.class), WeddingStatus.valueOf(rs.getString(4)),
                        WeddingRole.valueOf(rs.getString(5)), rs.getObject(6, UUID.class)))
                .list();
    }

    // ---- L1a: co-owner invites (IAM-6, LLD §5.4) -------------------------------------------------

    public record InviteRow(UUID id, String email, WeddingRole role, Instant expiresAt, Instant createdAt,
                            UUID invitedBy) {
    }

    /** Open invites (pending or expired, neither accepted nor revoked), oldest first. */
    public List<InviteRow> openInvites(UUID weddingId) {
        return jdbc.sql("""
                SELECT id, email, role, expires_at, created_at, invited_by_user_id
                  FROM wedding.member_invite
                 WHERE wedding_id = :wedding AND accepted_at IS NULL AND revoked_at IS NULL
                 ORDER BY created_at, id
                """)
                .param("wedding", weddingId)
                .query((rs, row) -> inviteRow(rs))
                .list();
    }

    public Optional<InviteRow> openInvite(UUID weddingId, UUID inviteId) {
        return jdbc.sql("""
                SELECT id, email, role, expires_at, created_at, invited_by_user_id
                  FROM wedding.member_invite
                 WHERE wedding_id = :wedding AND id = :id AND accepted_at IS NULL AND revoked_at IS NULL
                """)
                .param("wedding", weddingId)
                .param("id", inviteId)
                .query((rs, row) -> inviteRow(rs))
                .optional();
    }

    public boolean inviteExists(UUID weddingId, UUID inviteId) {
        return jdbc.sql("SELECT count(*) FROM wedding.member_invite WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", weddingId)
                .param("id", inviteId)
                .query(Long.class)
                .single() > 0;
    }

    /** Revokes every open invite of the wedding (cancellation, archiving); wipes the token columns. */
    public List<UUID> revokeOpenInvites(UUID weddingId, Instant now) {
        return jdbc.sql("""
                UPDATE wedding.member_invite
                   SET revoked_at = :now, token_hash = NULL, token_ciphertext = NULL, token_kid = NULL
                 WHERE wedding_id = :wedding AND accepted_at IS NULL AND revoked_at IS NULL
                RETURNING id
                """)
                .param("now", utc(now))
                .param("wedding", weddingId)
                .query(UUID.class)
                .list();
    }

    /** A new invite to the same address revokes the open one, pending or expired (LLD §5.4). */
    public List<UUID> revokeOpenInvitesTo(UUID weddingId, String email, Instant now) {
        return jdbc.sql("""
                UPDATE wedding.member_invite
                   SET revoked_at = :now, token_hash = NULL, token_ciphertext = NULL, token_kid = NULL
                 WHERE wedding_id = :wedding AND email = :email AND accepted_at IS NULL AND revoked_at IS NULL
                RETURNING id
                """)
                .param("now", utc(now))
                .param("wedding", weddingId)
                .param("email", email)
                .query(UUID.class)
                .list();
    }

    public int revokeInvite(UUID weddingId, UUID inviteId, Instant now) {
        return jdbc.sql("""
                UPDATE wedding.member_invite
                   SET revoked_at = :now, token_hash = NULL, token_ciphertext = NULL, token_kid = NULL
                 WHERE wedding_id = :wedding AND id = :id AND accepted_at IS NULL AND revoked_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", weddingId)
                .param("id", inviteId)
                .update();
    }

    /** Expiry is {@code now() + 7 days} of the same transaction as {@code created_at} (the V6 CHECK). */
    public InviteRow insertInvite(UUID id, UUID weddingId, String email, WeddingRole role, byte[] tokenHash,
                                  byte[] tokenCiphertext, String tokenKid, UUID invitedBy) {
        return jdbc.sql("""
                INSERT INTO wedding.member_invite
                       (id, wedding_id, email, role, token_hash, token_ciphertext, token_kid, expires_at,
                        invited_by_user_id)
                VALUES (:id, :wedding, :email, :role, :hash, :ciphertext, :kid, now() + interval '7 days', :by)
                RETURNING id, email, role, expires_at, created_at, invited_by_user_id
                """)
                .param("id", id)
                .param("wedding", weddingId)
                .param("email", email)
                .param("role", role.name())
                .param("hash", tokenHash)
                .param("ciphertext", tokenCiphertext)
                .param("kid", tokenKid)
                .param("by", invitedBy)
                .query((rs, row) -> inviteRow(rs))
                .single();
    }

    public record ResolvedInvite(UUID weddingId, UUID inviteId) {
    }

    /** TENANCY §4.2: the only lookup by token hash. */
    public Optional<ResolvedInvite> resolveInviteToken(byte[] tokenHash) {
        return jdbc.sql("SELECT wedding_id, invite_id FROM wedding.resolve_member_invite_token(:hash)")
                .param("hash", tokenHash)
                .query((rs, row) -> new ResolvedInvite(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .optional();
    }

    public Optional<WeddingStatus> status(UUID weddingId) {
        return jdbc.sql("SELECT status FROM wedding.wedding WHERE id = :wedding")
                .param("wedding", weddingId)
                .query((rs, row) -> WeddingStatus.valueOf(rs.getString(1)))
                .optional();
    }

    /** Single use (IAM-6): the conditional update wipes the token; a second acceptance matches 0 rows. */
    public Optional<WeddingRole> acceptInvite(UUID weddingId, UUID inviteId, String email, UUID userId, Instant now) {
        return jdbc.sql("""
                UPDATE wedding.member_invite
                   SET accepted_at = :now, accepted_by_user_id = :user,
                       token_hash = NULL, token_ciphertext = NULL, token_kid = NULL
                 WHERE wedding_id = :wedding AND id = :id AND email = :email
                   AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at > now()
                RETURNING role
                """)
                .param("now", utc(now))
                .param("user", userId)
                .param("wedding", weddingId)
                .param("id", inviteId)
                .param("email", email)
                .query((rs, row) -> WeddingRole.valueOf(rs.getString(1)))
                .optional();
    }

    public Optional<String> inviteEmail(UUID weddingId, UUID inviteId) {
        return jdbc.sql("SELECT email FROM wedding.member_invite WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", weddingId)
                .param("id", inviteId)
                .query(String.class)
                .optional();
    }

    public record MemberUpsert(WeddingRole role, boolean inserted, boolean changed) {
    }

    /**
     * Adds the accepting user, or keeps the higher of the two roles if they are already a member
     * (LLD §5.4). The insert's FK to the wedding takes only {@code FOR KEY SHARE} (CONC §0.2).
     */
    public MemberUpsert addOrPromoteMember(UUID weddingId, UUID userId, WeddingRole role, Instant now) {
        Optional<WeddingRole> existing = jdbc.sql("""
                SELECT role FROM wedding.wedding_member
                 WHERE wedding_id = :wedding AND user_id = :user FOR NO KEY UPDATE
                """)
                .param("wedding", weddingId)
                .param("user", userId)
                .query((rs, row) -> WeddingRole.valueOf(rs.getString(1)))
                .optional();
        if (existing.isEmpty()) {
            int inserted = jdbc.sql("""
                    INSERT INTO wedding.wedding_member (wedding_id, user_id, role, created_at, updated_at)
                    VALUES (:wedding, :user, :role, :now, :now)
                    ON CONFLICT (wedding_id, user_id) DO NOTHING
                    """)
                    .param("wedding", weddingId)
                    .param("user", userId)
                    .param("role", role.name())
                    .param("now", utc(now))
                    .update();
            if (inserted == 1) {
                return new MemberUpsert(role, true, true);
            }
            // A concurrent acceptance added the user first: fall through to the role comparison.
            return addOrPromoteMember(weddingId, userId, role, now);
        }
        if (existing.get().atLeast(role)) {
            return new MemberUpsert(existing.get(), false, false);
        }
        jdbc.sql("""
                UPDATE wedding.wedding_member SET role = :role, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND user_id = :user
                """)
                .param("role", role.name())
                .param("now", utc(now))
                .param("wedding", weddingId)
                .param("user", userId)
                .update();
        return new MemberUpsert(role, false, true);
    }

    public record RenderableInvite(String email, WeddingRole role, Instant expiresAt, boolean open,
                                   byte[] tokenCiphertext, String tokenKid, WeddingStatus weddingStatus,
                                   String weddingName) {
    }

    /** What the {@code MEMBER_INVITE} renderer needs, read at send time (LLD §3.2, HLD §6.3). */
    public Optional<RenderableInvite> renderableInvite(UUID weddingId, UUID inviteId) {
        return jdbc.sql("""
                SELECT v.email, v.role, v.expires_at, (v.accepted_at IS NULL AND v.revoked_at IS NULL),
                       v.token_ciphertext, v.token_kid, w.status, w.display_name
                  FROM wedding.member_invite v
                  JOIN wedding.wedding w ON w.id = v.wedding_id
                 WHERE v.wedding_id = :wedding AND v.id = :id
                """)
                .param("wedding", weddingId)
                .param("id", inviteId)
                .query((rs, row) -> new RenderableInvite(rs.getString(1), WeddingRole.valueOf(rs.getString(2)),
                        rs.getObject(3, OffsetDateTime.class).toInstant(), rs.getBoolean(4), rs.getBytes(5),
                        rs.getString(6), WeddingStatus.valueOf(rs.getString(7)), rs.getString(8)))
                .optional();
    }

    /** {@code WeddingQueries.publicDetails}: what a guest may see (invitation email, RSVP page). */
    public Optional<PublicWeddingDetails> publicDetails(UUID weddingId) {
        return jdbc.sql("""
                SELECT display_name, partner1_name, partner2_name, event_date, start_time, time_zone, venue_name,
                       venue_address, locale, invitation_message, status, rsvp_deadline
                  FROM wedding.wedding WHERE id = :wedding
                """)
                .param("wedding", weddingId)
                .query((rs, row) -> new PublicWeddingDetails(rs.getString(1), rs.getString(2),
                        Optional.ofNullable(rs.getString(3)), rs.getObject(4, LocalDate.class),
                        Optional.ofNullable(rs.getObject(5, LocalTime.class)), ZoneId.of(rs.getString(6)),
                        Optional.ofNullable(rs.getString(7)), Optional.ofNullable(rs.getString(8)),
                        Locale.forLanguageTag(rs.getString(9)), Optional.ofNullable(rs.getString(10)),
                        WeddingStatus.valueOf(rs.getString(11)), Optional.ofNullable(rs.getObject(12, LocalDate.class))))
                .optional();
    }

    /** {@code WeddingQueries.guestReplyTo}: the couple's contact email, when set (D-85). */
    public Optional<String> contactEmail(UUID weddingId) {
        return jdbc.sql("SELECT contact_email FROM wedding.wedding WHERE id = :wedding AND contact_email IS NOT NULL")
                .param("wedding", weddingId)
                .query(String.class)
                .optional();
    }

    /** {@code WeddingQueries.mealOptions}: every option, retired ones included, in display order. */
    public List<WeddingQueries.MealOptionRef> mealOptionRefs(UUID weddingId) {
        return jdbc.sql("""
                SELECT id, name, retired_at IS NULL FROM wedding.meal_option WHERE wedding_id = :wedding
                 ORDER BY sort_order, lower(name), id
                """)
                .param("wedding", weddingId)
                .query((rs, row) -> new WeddingQueries.MealOptionRef(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getBoolean(3)))
                .list();
    }

    public int purgeClosedInvites() {
        return jdbc.sql("SELECT wedding.purge_closed_member_invites()").query(Integer.class).single();
    }

    private static InviteRow inviteRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new InviteRow(rs.getObject("id", UUID.class), rs.getString("email"),
                WeddingRole.valueOf(rs.getString("role")),
                rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("invited_by_user_id", UUID.class));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
