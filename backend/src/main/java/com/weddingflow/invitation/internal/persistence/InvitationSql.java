package com.weddingflow.invitation.internal.persistence;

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
 * Statements of the {@code invitation} schema used by slice 7.3 (D-34): the household's
 * invitation is created, locked (L2, CONCURRENCY §0.2) and deleted with its household; sending,
 * reveal and regenerate arrive with slice 7.4. Constant SQL, scoped by {@code wedding_id}; token
 * material is written, never read or logged here.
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

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
