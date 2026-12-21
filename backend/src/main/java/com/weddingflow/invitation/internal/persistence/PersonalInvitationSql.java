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

import com.weddingflow.invitation.internal.persistence.InvitationSql.SealedToken;

/**
 * Statements of {@code invitation.personal_invitation} (V16, D-106): one adult's own link. The
 * token and delivery columns follow {@code invitation.invitation} exactly (INV-2, INV-3, INV-6,
 * LLD §5.2), so these statements mirror {@link InvitationSql}'s. Every write by the couple or the
 * public RSVP runs under the household invitation's L2 (CONCURRENCY §5a); the delivery outcome
 * updates are conditional on {@code send_request_id}, as for household invitations. Constant SQL,
 * scoped by {@code wedding_id}. Token material is read only by {@link #tokenOf} and never logged.
 */
@Repository
public class PersonalInvitationSql {

    private final JdbcClient jdbc;

    PersonalInvitationSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The facts behind {@code PersonalInvitation} (API.md §B6); no token material. */
    public record PersonalRow(UUID id, UUID householdId, UUID guestId, String deliveryStatus, Instant lastSentAt,
                              String lastFailureCode, Instant firstOpenedAt, Instant lastRespondedAt,
                              Instant revokedAt, Instant anonymizedAt, int tokenGeneration, long rsvpVersion) {

        /** INV-6, PRV-2: the link is dead (revoked, or anonymized for good). */
        public boolean linkDead() {
            return revokedAt != null || anonymizedAt != null;
        }

        /** D-86: the last email was cancelled because the stored link can't be decrypted. */
        public boolean linkUnreadable() {
            return "FAILED".equals(deliveryStatus) && "LINK_UNREADABLE".equals(lastFailureCode);
        }
    }

    private static final String ROW = """
            SELECT id, household_id, guest_id, delivery_status, last_sent_at, last_failure_code, first_opened_at,
                   last_responded_at, revoked_at, anonymized_at, token_generation, rsvp_version
              FROM invitation.personal_invitation
            """;

    /** D-106: a new personal link, issued the first time the couple reveals, sends or regenerates it (L2 held). */
    public void insert(UUID id, UUID wedding, UUID household, UUID guest, byte[] tokenHash, byte[] tokenCiphertext,
                       String tokenKid, Instant now) {
        jdbc.sql("""
                INSERT INTO invitation.personal_invitation
                       (id, wedding_id, household_id, guest_id, token_hash, token_ciphertext, token_kid, token_issued_at,
                        created_at, updated_at)
                VALUES (:id, :wedding, :household, :guest, :hash, :ciphertext, :kid, :now, :now, :now)
                """)
                .param("id", id)
                .param("wedding", wedding)
                .param("household", household)
                .param("guest", guest)
                .param("hash", tokenHash)
                .param("ciphertext", tokenCiphertext)
                .param("kid", tokenKid)
                .param("now", utc(now))
                .update();
    }

    public List<PersonalRow> all(UUID wedding) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query((rs, n) -> row(rs))
                .list();
    }

    public List<PersonalRow> ofHousehold(UUID wedding, UUID household) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND household_id = :household ORDER BY id")
                .param("wedding", wedding)
                .param("household", household)
                .query((rs, n) -> row(rs))
                .list();
    }

    public Optional<PersonalRow> find(UUID wedding, UUID id) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", wedding)
                .param("id", id)
                .query((rs, n) -> row(rs))
                .optional();
    }

    public Optional<PersonalRow> findByGuest(UUID wedding, UUID guest) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND guest_id = :guest")
                .param("wedding", wedding)
                .param("guest", guest)
                .query((rs, n) -> row(rs))
                .optional();
    }

    /**
     * {@code FOR UPDATE} on one person's link (revoke, regenerate, reveal), after the household
     * invitation's L2 (CONCURRENCY §5a, §16).
     */
    public Optional<PersonalRow> lockByGuest(UUID wedding, UUID guest) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND guest_id = :guest FOR UPDATE")
                .param("wedding", wedding)
                .param("guest", guest)
                .query((rs, n) -> row(rs))
                .optional();
    }

    /** {@code FOR UPDATE} on the given persons' links, ascending id, after the households' L2 (CONCURRENCY §8, §5a). */
    public List<PersonalRow> lockForSend(UUID wedding, Collection<UUID> guests) {
        return jdbc.sql(ROW + " WHERE wedding_id = :wedding AND guest_id = ANY (:guests) ORDER BY id FOR UPDATE")
                .param("wedding", wedding)
                .param("guests", guests.stream().sorted().toArray(UUID[]::new))
                .query((rs, n) -> row(rs))
                .list();
    }

    public void markSending(UUID wedding, UUID id, UUID requestId, Instant now) {
        jdbc.sql("""
                UPDATE invitation.personal_invitation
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

    public Optional<SealedToken> tokenOf(UUID wedding, UUID id) {
        return jdbc.sql("""
                SELECT token_kid, token_ciphertext, token_generation FROM invitation.personal_invitation
                 WHERE wedding_id = :wedding AND id = :id AND token_hash IS NOT NULL
                """)
                .param("wedding", wedding)
                .param("id", id)
                .query((rs, n) -> new SealedToken(rs.getString(1), rs.getBytes(2), rs.getInt(3)))
                .optional();
    }

    /** INV-6: token columns nulled, {@code revoked_at} set; a pending send goes back to {@code NOT_SENT}. */
    public void revoke(UUID wedding, UUID id, Instant now) {
        jdbc.sql("""
                UPDATE invitation.personal_invitation
                   SET token_hash = NULL, token_ciphertext = NULL, token_kid = NULL, revoked_at = :now,
                       send_request_id = CASE WHEN delivery_status = 'SENDING' THEN NULL ELSE send_request_id END,
                       delivery_status = CASE WHEN delivery_status = 'SENDING' THEN 'NOT_SENT' ELSE delivery_status END,
                       updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id AND revoked_at IS NULL AND anonymized_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    /** INV-6, D-86: as {@code InvitationSql.regenerate}; never on an anonymized link (PRV-2). */
    public int regenerate(UUID wedding, UUID id, byte[] tokenHash, byte[] tokenCiphertext, String tokenKid,
                          Instant now) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation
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

    public int markSent(UUID wedding, UUID id, UUID requestId, Instant at) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation
                   SET delivery_status = 'SENT', last_sent_at = :at, updated_at = :at
                 WHERE wedding_id = :wedding AND id = :id AND delivery_status = 'SENDING' AND send_request_id = :request
                """)
                .param("at", utc(at))
                .param("wedding", wedding)
                .param("id", id)
                .param("request", requestId)
                .update();
    }

    public int markFailed(UUID wedding, UUID id, UUID requestId, String failureCode, Instant at) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation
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

    public int markNotSent(UUID wedding, UUID id, UUID requestId, Instant at) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation
                   SET delivery_status = 'NOT_SENT', send_request_id = NULL, updated_at = :at
                 WHERE wedding_id = :wedding AND id = :id AND delivery_status = 'SENDING' AND send_request_id = :request
                """)
                .param("at", utc(at))
                .param("wedding", wedding)
                .param("id", id)
                .param("request", requestId)
                .update();
    }

    /** INV-7: as {@code InvitationSql.stopSending}, for personal links (ascending id). */
    public List<UUID> stopSending(UUID wedding, Instant now) {
        List<UUID> ids = jdbc.sql("""
                SELECT id FROM invitation.personal_invitation WHERE wedding_id = :wedding AND delivery_status = 'SENDING'
                 ORDER BY id FOR UPDATE
                """)
                .param("wedding", wedding)
                .query(UUID.class)
                .list();
        if (!ids.isEmpty()) {
            jdbc.sql("""
                    UPDATE invitation.personal_invitation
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

    // ---- the public RSVP ------------------------------------------------------------------------

    /** What a personal token resolves to (TENANCY §4.1): ids and the generation, never token material. */
    public record ResolvedPersonalToken(UUID weddingId, UUID personalInvitationId, UUID invitationId, UUID householdId,
                                        UUID guestId, int tokenGeneration) {
    }

    public Optional<ResolvedPersonalToken> resolve(byte[] tokenHash) {
        return jdbc.sql("""
                SELECT wedding_id, personal_invitation_id, invitation_id, household_id, guest_id, token_generation
                  FROM invitation.resolve_personal_invitation_token(:hash)
                """)
                .param("hash", tokenHash)
                .query((rs, n) -> new ResolvedPersonalToken(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                        rs.getInt(6)))
                .optional();
    }

    public int markOpened(UUID wedding, UUID id, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation SET first_opened_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id AND first_opened_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    /** CONCURRENCY §5a, under the household's L2: this link's {@code rsvp_version + 1} and {@code RESPONDED}. */
    public long recordResponse(UUID wedding, UUID id, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation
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

    /**
     * CONCURRENCY §5a: {@code rsvp_version + 1} on the personal links of the given guests (their
     * scope changed through another link, a move or a deletion), so their open forms get
     * {@code stale-rsvp}. The caller holds the households' L2.
     */
    public int bumpVersions(UUID wedding, Collection<UUID> guests, Instant now) {
        if (guests.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                UPDATE invitation.personal_invitation SET rsvp_version = rsvp_version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = ANY (:guests)
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("guests", guests.stream().sorted().toArray(UUID[]::new))
                .update();
    }

    /** As {@link #bumpVersions}, for every personal link of the given households (a move, D-27). */
    public int bumpHouseholdVersions(UUID wedding, Collection<UUID> households, Instant now) {
        if (households.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                UPDATE invitation.personal_invitation SET rsvp_version = rsvp_version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND household_id = ANY (:households)
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("households", households.stream().sorted().toArray(UUID[]::new))
                .update();
    }

    // ---- life with the household and the guest --------------------------------------------------

    /** The switch turned off, or the guest moved to a household without it: the links go for good. Returns their ids. */
    public List<UUID> deleteOfHousehold(UUID wedding, UUID household) {
        return jdbc.sql("""
                DELETE FROM invitation.personal_invitation WHERE wedding_id = :wedding AND household_id = :household
                RETURNING id
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query(UUID.class)
                .list();
    }

    /** GST-9: a deleted guest's link goes with it (the deferred FK to the guest needs it). Returns its id. */
    public Optional<UUID> deleteOfGuest(UUID wedding, UUID guest) {
        return jdbc.sql("""
                DELETE FROM invitation.personal_invitation WHERE wedding_id = :wedding AND guest_id = :guest
                RETURNING id
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .query(UUID.class)
                .optional();
    }

    /** D-100/D-106: the moved guests' links follow them to {@code target} (its switch is on; L2 held). */
    public int moveTo(UUID wedding, Collection<UUID> guests, UUID target, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation SET household_id = :target, updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = ANY (:guests) AND household_id <> :target
                """)
                .param("target", target)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("guests", guests.stream().sorted().toArray(UUID[]::new))
                .update();
    }

    /** As {@link #deleteOfHousehold}, for the moved guests (their target has no personal links). Returns the ids. */
    public List<UUID> deleteOfGuests(UUID wedding, Collection<UUID> guests) {
        return jdbc.sql("""
                DELETE FROM invitation.personal_invitation WHERE wedding_id = :wedding AND guest_id = ANY (:guests)
                RETURNING id
                """)
                .param("wedding", wedding)
                .param("guests", guests.stream().sorted().toArray(UUID[]::new))
                .query(UUID.class)
                .list();
    }

    /** PRV-3, D-77: an erased guest's link stops working for good. Returns its id when it changed. */
    public Optional<UUID> anonymizeOfGuest(UUID wedding, UUID guest, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation
                   SET token_hash = NULL, token_ciphertext = NULL, token_kid = NULL,
                       anonymized_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = :guest AND anonymized_at IS NULL
                RETURNING id
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("guest", guest)
                .query(UUID.class)
                .optional();
    }

    /** D-77, D-78, D-80, D-83: the household was anonymized; every personal link of it stops for good. */
    public List<UUID> anonymizeOfHousehold(UUID wedding, UUID household, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation
                   SET token_hash = NULL, token_ciphertext = NULL, token_kid = NULL,
                       anonymized_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND household_id = :household AND anonymized_at IS NULL
                RETURNING id
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("household", household)
                .query(UUID.class)
                .list();
    }

    /** PRV-2 (retention): every personal link of the wedding stops for good. */
    public int anonymizeAll(UUID wedding, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.personal_invitation
                   SET token_hash = NULL, token_ciphertext = NULL, token_kid = NULL,
                       anonymized_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND anonymized_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .update();
    }

    private static PersonalRow row(ResultSet rs) throws SQLException {
        return new PersonalRow(rs.getObject("id", UUID.class), rs.getObject("household_id", UUID.class),
                rs.getObject("guest_id", UUID.class), rs.getString("delivery_status"), instant(rs, "last_sent_at"),
                rs.getString("last_failure_code"), instant(rs, "first_opened_at"), instant(rs, "last_responded_at"),
                instant(rs, "revoked_at"), instant(rs, "anonymized_at"), rs.getInt("token_generation"),
                rs.getLong("rsvp_version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
