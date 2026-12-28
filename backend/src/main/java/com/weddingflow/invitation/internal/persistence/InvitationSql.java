package com.weddingflow.invitation.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Statements of the {@code invitation} schema: the household's invitation is created, locked (L2,
 * CONCURRENCY §0.2) and deleted with its household (slice 7.3, D-34); listed, sent, revealed,
 * revoked and regenerated (slice 7.4, API.md §B6), with the delivery facts of LLD §5.2. Constant
 * SQL, scoped by {@code wedding_id}. Token material is read only by {@link #tokenOf} (reveal and
 * render, decrypted in memory by the caller) and never logged.
 */
@Repository
public class InvitationSql {

    private final JdbcClient jdbc;

    InvitationSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** INV-1: the household's one invitation (D-07), with its token's hash and sealed form. */
    public void insert(UUID id, UUID wedding, UUID household, byte[] tokenHash, byte[] tokenCiphertext,
                       String tokenKid, Instant now) {
        jdbc.sql("""
                INSERT INTO invitation.invitation
                       (id, wedding_id, household_id, token_hash, token_ciphertext, token_kid, token_issued_at,
                        created_at, updated_at)
                VALUES (:id, :wedding, :household, :hash, :ciphertext, :kid, :now, :now, :now)
                """)
                .param("id", id)
                .param("wedding", wedding)
                .param("household", household)
                .param("hash", tokenHash)
                .param("ciphertext", tokenCiphertext)
                .param("kid", tokenKid)
                .param("now", utc(now))
                .update();
    }

    /** L2 {@code FOR UPDATE} on a household's invitation, before it is deleted (CONCURRENCY §7). */
    public Optional<UUID> lockForDeletion(UUID wedding, UUID household) {
        return jdbc.sql("""
                SELECT id FROM invitation.invitation WHERE wedding_id = :wedding AND household_id = :household
                   FOR UPDATE
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query(UUID.class)
                .optional();
    }

    /**
     * L2 {@code FOR NO KEY UPDATE} on the invitations of the given households, ascending id, and
     * {@code rsvp_version + 1} (D-27, LLD §6.6): an open RSVP form of any of them gets
     * {@code stale-rsvp}.
     */
    public int bumpRsvpVersions(UUID wedding, Collection<UUID> households, Instant now) {
        UUID[] ids = households.stream().sorted().toArray(UUID[]::new);
        List<UUID> locked = jdbc.sql("""
                SELECT id FROM invitation.invitation WHERE wedding_id = :wedding AND household_id = ANY (:households)
                 ORDER BY id FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("households", ids)
                .query(UUID.class)
                .list();
        if (locked.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                UPDATE invitation.invitation SET rsvp_version = rsvp_version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND id = ANY (:ids)
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("ids", locked.toArray(UUID[]::new))
                .update();
    }

    public int delete(UUID wedding, UUID invitation) {
        return jdbc.sql("DELETE FROM invitation.invitation WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", wedding)
                .param("id", invitation)
                .update();
    }

    /** L2 {@code FOR NO KEY UPDATE} on a household's invitation (guest erasure, D-77): its link may be revoked later in the transaction. */
    public Optional<UUID> lockForUpdate(UUID wedding, UUID household) {
        return jdbc.sql("""
                SELECT id FROM invitation.invitation WHERE wedding_id = :wedding AND household_id = :household
                   FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query(UUID.class)
                .optional();
    }

    /**
     * L2 {@code FOR NO KEY UPDATE} on several households' invitations, ascending id (guest deletion,
     * D-80): their links may be revoked later in the transaction.
     */
    public List<UUID> lockForUpdate(UUID wedding, Collection<UUID> households) {
        return jdbc.sql("""
                SELECT id FROM invitation.invitation WHERE wedding_id = :wedding AND household_id = ANY (:households)
                 ORDER BY id FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("households", households.stream().sorted().toArray(UUID[]::new))
                .query(UUID.class)
                .list();
    }

    /**
     * D-77: the household's link stops working for good, as retention does it (PRV-2): the token
     * columns nulled and {@code anonymized_at} set, which a later regeneration (slice 7.4) must
     * refuse. Guarded, so a repeat changes nothing. Returns the invitation id when it changed.
     */
    public Optional<UUID> anonymize(UUID wedding, UUID household, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.invitation
                   SET token_hash = NULL, token_ciphertext = NULL, token_kid = NULL,
                       anonymized_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND household_id = :household AND anonymized_at IS NULL
                RETURNING id
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("household", household)
                .query(UUID.class)
                .optional();
    }

    /** L2 {@code FOR UPDATE} on every invitation of the wedding, ascending id (wedding deletion, LLD §6.7). */
    public List<UUID> lockAllForDeletion(UUID wedding) {
        return jdbc.sql("SELECT id FROM invitation.invitation WHERE wedding_id = :wedding ORDER BY id FOR UPDATE")
                .param("wedding", wedding)
                .query(UUID.class)
                .list();
    }

    public int deleteAll(UUID wedding) {
        return jdbc.sql("DELETE FROM invitation.invitation WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .update();
    }

    /** PRV-2: the links stop working for good (token material nulled, {@code anonymized_at} set). */
    public int anonymizeAll(UUID wedding, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.invitation
                   SET token_hash = NULL, token_ciphertext = NULL, token_kid = NULL,
                       anonymized_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND anonymized_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .update();
    }

    // ---- slice 7.4: list, send, reveal, revoke, regenerate, delivery outcome ------------------

    /** The facts behind {@code Invitation} (API.md §B6); no token material. */
    /** {@code personalLinks}: the household's switch "each adult answers separately" (D-106). */
    public record InvitationRow(UUID id, UUID householdId, String deliveryStatus, Instant lastSentAt,
                                String lastFailureCode, Instant firstOpenedAt, Instant lastRespondedAt,
                                Instant revokedAt, Instant anonymizedAt, int tokenGeneration, long rsvpVersion,
                                boolean personalLinks) {

        /** INV-6, PRV-2: the link is dead (revoked, or anonymized for good). */
        public boolean linkDead() {
            return revokedAt != null || anonymizedAt != null;
        }

        /**
         * D-86: the last email was cancelled because the stored link can't be decrypted. Sending
         * again can't help until a regenerate, which clears this state ({@code regenerate}).
         */
        public boolean linkUnreadable() {
            return "FAILED".equals(deliveryStatus) && "LINK_UNREADABLE".equals(lastFailureCode);
        }
    }

    private static final String ROW = """
            SELECT id, household_id, delivery_status, last_sent_at, last_failure_code, first_opened_at,
                   last_responded_at, revoked_at, anonymized_at, token_generation, rsvp_version, personal_links
              FROM invitation.invitation
            """;

    public List<InvitationRow> all(UUID wedding) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query((rs, n) -> row(rs))
                .list();
    }

    /** One display state's invitations and how many of them were ever answered (D-44). */
    public record StateCount(String state, int invitations, int everResponded) {
    }

    /**
     * J3, DSH-3: the wedding's invitations grouped by display state, derived in SQL exactly as
     * {@code DisplayState.of} does ({@code REVOKED > RESPONDED > OPENED > delivery_status}, INV-3).
     * States with no invitation are absent.
     */
    public List<StateCount> displayStateCounts(UUID wedding) {
        return jdbc.sql("""
                SELECT CASE WHEN revoked_at IS NOT NULL OR anonymized_at IS NOT NULL THEN 'REVOKED'
                            WHEN last_responded_at IS NOT NULL THEN 'RESPONDED'
                            WHEN first_opened_at IS NOT NULL THEN 'OPENED'
                            ELSE delivery_status END AS state,
                       count(*),
                       count(*) FILTER (WHERE last_responded_at IS NOT NULL)
                  FROM invitation.invitation WHERE wedding_id = :wedding
                 GROUP BY 1
                """)
                .param("wedding", wedding)
                .query((rs, n) -> new StateCount(rs.getString(1), rs.getInt(2), rs.getInt(3)))
                .list();
    }

    public Optional<InvitationRow> find(UUID wedding, UUID id) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", wedding)
                .param("id", id)
                .query((rs, n) -> row(rs))
                .optional();
    }

    /** L2 {@code FOR UPDATE} on one invitation (revoke, regenerate; CONCURRENCY §16). */
    public Optional<InvitationRow> lock(UUID wedding, UUID id) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND id = :id FOR UPDATE")
                .param("wedding", wedding)
                .param("id", id)
                .query((rs, n) -> row(rs))
                .optional();
    }

    /** L2 {@code FOR UPDATE} on the invitations to send, ascending id (CONCURRENCY §8 step 2). */
    public List<InvitationRow> lockForSend(UUID wedding, Collection<UUID> ids) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND id = ANY (:ids) ORDER BY id FOR UPDATE")
                .param("wedding", wedding)
                .param("ids", ids.stream().sorted().toArray(UUID[]::new))
                .query((rs, n) -> row(rs))
                .list();
    }

    /**
     * CONCURRENCY §8 step 3, LLD §5.2: {@code → SENDING} for this request; a re-send clears
     * {@code last_failure_code} in the same update (G-2). L2 is held.
     */
    public void markSending(UUID wedding, UUID id, UUID requestId, Instant now) {
        jdbc.sql("""
                UPDATE invitation.invitation
                   SET delivery_status = 'SENDING', send_request_id = :request, last_failure_code = NULL,
                       updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id
                """)
                .param("request", requestId)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    /** The sealed token of a live link, for reveal and render; empty when the link is dead. */
    public record SealedToken(String keyId, byte[] ciphertext, int generation) {

        @Override
        public String toString() {
            return "SealedToken[keyId=" + keyId + ", generation=" + generation + "]";
        }
    }

    public Optional<SealedToken> tokenOf(UUID wedding, UUID id) {
        return jdbc.sql("""
                SELECT token_kid, token_ciphertext, token_generation FROM invitation.invitation
                 WHERE wedding_id = :wedding AND id = :id AND token_hash IS NOT NULL
                """)
                .param("wedding", wedding)
                .param("id", id)
                .query((rs, n) -> new SealedToken(rs.getString(1), rs.getBytes(2), rs.getInt(3)))
                .optional();
    }

    /** INV-6: token columns nulled, {@code revoked_at} set; a pending send goes back to {@code NOT_SENT} (LLD §3.4). */
    public void revoke(UUID wedding, UUID id, Instant now) {
        jdbc.sql("""
                UPDATE invitation.invitation
                   SET token_hash = NULL, token_ciphertext = NULL, token_kid = NULL, revoked_at = :now,
                """ + LEAVE_SENDING + """
                 WHERE wedding_id = :wedding AND id = :id AND revoked_at IS NULL AND anonymized_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    /**
     * INV-6, CONCURRENCY §16: one {@code UPDATE} with the new hash and ciphertext,
     * {@code token_generation + 1} and {@code revoked_at} cleared; a pending send goes back to
     * {@code NOT_SENT} (LLD §3.4), and so does a {@code FAILED} one whose link was unreadable
     * (D-86, {@code LINK_UNREADABLE} cleared): the new link can be sent, which the bulk send skips
     * until then. Never on an anonymized invitation (PRV-2, D-77). The {@code CASE} tests the same
     * predicate as {@link InvitationRow#linkUnreadable()}, so the SQL and the Java can't drift apart.
     */
    public int regenerate(UUID wedding, UUID id, byte[] tokenHash, byte[] tokenCiphertext, String tokenKid,
                          Instant now) {
        return jdbc.sql("""
                UPDATE invitation.invitation
                   SET token_hash = :hash, token_ciphertext = :ciphertext, token_kid = :kid,
                       token_generation = token_generation + 1, token_issued_at = :now, revoked_at = NULL,
                       send_request_id = CASE WHEN delivery_status = 'SENDING' THEN NULL ELSE send_request_id END,
                       delivery_status = CASE WHEN delivery_status = 'SENDING'
                                                   OR (delivery_status = 'FAILED' AND last_failure_code = 'LINK_UNREADABLE')
                                              THEN 'NOT_SENT' ELSE delivery_status END,
                       last_failure_code = CASE WHEN delivery_status = 'FAILED' AND last_failure_code = 'LINK_UNREADABLE'
                                                THEN NULL ELSE last_failure_code END,
                       updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id AND anonymized_at IS NULL
                """)
                .param("hash", tokenHash)
                .param("ciphertext", tokenCiphertext)
                .param("kid", tokenKid)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    /** {@code SENDING → NOT_SENT} (LLD §5.2); other states unchanged. Ends a {@code SET} list. */
    private static final String LEAVE_SENDING = """
                   send_request_id = CASE WHEN delivery_status = 'SENDING' THEN NULL ELSE send_request_id END,
                   delivery_status = CASE WHEN delivery_status = 'SENDING' THEN 'NOT_SENT' ELSE delivery_status END,
                   updated_at = :now
            """;

    /**
     * {@code SENDING → SENT} for the request that queued the email (HLD §6.1): a stale or repeated
     * outcome matches no row.
     */
    public int markSent(UUID wedding, UUID id, UUID requestId, Instant at) {
        return jdbc.sql("""
                UPDATE invitation.invitation
                   SET delivery_status = 'SENT', last_sent_at = :at, updated_at = :at
                 WHERE wedding_id = :wedding AND id = :id AND delivery_status = 'SENDING' AND send_request_id = :request
                """)
                .param("at", utc(at))
                .param("wedding", wedding)
                .param("id", id)
                .param("request", requestId)
                .update();
    }

    /** {@code SENDING → FAILED} with the G-2 code (PROBLEM_TYPES §6), for the request that queued it. */
    public int markFailed(UUID wedding, UUID id, UUID requestId, String failureCode, Instant at) {
        return jdbc.sql("""
                UPDATE invitation.invitation
                   SET delivery_status = 'FAILED', last_failure_code = :code, updated_at = :at
                 WHERE wedding_id = :wedding AND id = :id AND delivery_status = 'SENDING' AND send_request_id = :request
                """)
                .param("code", failureCode)
                .param("at", utc(at))
                .param("wedding", wedding)
                .param("id", id)
                .param("request", requestId)
                .update();
    }

    /**
     * {@code SENDING → NOT_SENT} for the request whose email the renderer cancelled
     * ({@code EmailCancelled}, CONCURRENCY §15.3): e.g. an unreadable link, or the wedding left
     * {@code PLANNING} after {@link #stopSending} had already run. A stale or repeated event, or one
     * for an invitation that revoke or regenerate already reset, matches no row.
     */
    public int markNotSent(UUID wedding, UUID id, UUID requestId, Instant at) {
        return jdbc.sql("""
                UPDATE invitation.invitation
                   SET delivery_status = 'NOT_SENT', send_request_id = NULL, updated_at = :at
                 WHERE wedding_id = :wedding AND id = :id AND delivery_status = 'SENDING' AND send_request_id = :request
                """)
                .param("at", utc(at))
                .param("wedding", wedding)
                .param("id", id)
                .param("request", requestId)
                .update();
    }

    /**
     * INV-7: the wedding left {@code PLANNING}. L2 {@code FOR UPDATE} on its {@code SENDING}
     * invitations, ascending id, then {@code → NOT_SENT}. Returns their ids (their queued emails
     * are cancelled next, L8).
     */
    public List<UUID> stopSending(UUID wedding, Instant now) {
        List<UUID> ids = jdbc.sql("""
                SELECT id FROM invitation.invitation WHERE wedding_id = :wedding AND delivery_status = 'SENDING'
                 ORDER BY id FOR UPDATE
                """)
                .param("wedding", wedding)
                .query(UUID.class)
                .list();
        if (!ids.isEmpty()) {
            jdbc.sql("""
                    UPDATE invitation.invitation
                       SET delivery_status = 'NOT_SENT', send_request_id = NULL, updated_at = :now
                     WHERE wedding_id = :wedding AND id = ANY (:ids) AND delivery_status = 'SENDING'
                    """)
                    .param("now", utc(now))
                    .param("wedding", wedding)
                    .param("ids", ids.toArray(UUID[]::new))
                    .update();
        }
        return ids;
    }

    // ---- slice 7.5: the public RSVP, D-86 ---------------------------------------------------------

    /** What the token resolves to (TENANCY §4.1): ids and the generation, never token material. */
    public record ResolvedToken(UUID weddingId, UUID invitationId, UUID householdId, int tokenGeneration) {
    }

    /**
     * RSVP-1, D-22: the definer lookup by the token's SHA-256 (no tenant context needed; revoked
     * and anonymized links have no hash, so they don't resolve).
     */
    public Optional<ResolvedToken> resolve(byte[] tokenHash) {
        return jdbc.sql("""
                SELECT wedding_id, invitation_id, household_id, token_generation
                  FROM invitation.resolve_invitation_token(:hash)
                """)
                .param("hash", tokenHash)
                .query((rs, n) -> new ResolvedToken(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getInt(4)))
                .optional();
    }

    public Optional<InvitationRow> findByHousehold(UUID wedding, UUID household) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND household_id = :household")
                .param("wedding", wedding)
                .param("household", household)
                .query((rs, n) -> row(rs))
                .optional();
    }

    /** INV-3 {@code OPENED}: set once by the first successful page load, never reset (LLD §5.2). */
    public int markOpened(UUID wedding, UUID id, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.invitation SET first_opened_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id AND first_opened_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    /**
     * CONCURRENCY §5 step 8, under L2: {@code rsvp_version + 1}, {@code last_responded_at} (INV-3
     * {@code RESPONDED}); a household that answers without opening first is opened too.
     */
    public long recordResponse(UUID wedding, UUID id, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.invitation
                   SET rsvp_version = rsvp_version + 1, last_responded_at = :now,
                       first_opened_at = coalesce(first_opened_at, :now), updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id
                RETURNING rsvp_version
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .query(Long.class)
                .single();
    }

    // ---- D-106: personal links ------------------------------------------------------------------

    /** The household's switch "each adult answers separately", under L2 (CONCURRENCY §5a). */
    public void setPersonalLinks(UUID wedding, UUID id, boolean enabled, Instant now) {
        jdbc.sql("""
                UPDATE invitation.invitation SET personal_links = :enabled, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id
                """)
                .param("enabled", enabled)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    /**
     * CONCURRENCY §5a, under L2: a personal link answered for one member, so the household form is
     * stale ({@code rsvp_version + 1}) and the household counts as answered
     * ({@code last_responded_at}, D-44 as built for D-106). {@code first_opened_at} is left alone:
     * the household's own link wasn't opened. D-125: also a member's recorded answer, for the
     * same reason.
     */
    public long recordMemberResponse(UUID wedding, UUID id, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.invitation
                   SET rsvp_version = rsvp_version + 1, last_responded_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id
                RETURNING rsvp_version
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .query(Long.class)
                .single();
    }

    private static InvitationRow row(ResultSet rs) throws SQLException {
        return new InvitationRow(rs.getObject("id", UUID.class), rs.getObject("household_id", UUID.class),
                rs.getString("delivery_status"), instant(rs, "last_sent_at"), rs.getString("last_failure_code"),
                instant(rs, "first_opened_at"), instant(rs, "last_responded_at"), instant(rs, "revoked_at"),
                instant(rs, "anonymized_at"), rs.getInt("token_generation"), rs.getLong("rsvp_version"),
                rs.getBoolean("personal_links"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
