package com.weddingflow.notification.internal.persistence;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.EmailRequest;

/**
 * All SQL of the {@code notification} schema (LLD §1.2: the queue is {@code JdbcClient} only).
 * Statements are constants with bind parameters (TENANCY §3.5) and reference only
 * {@code notification.*} (LLD §11.2 R6). Cross-wedding work goes through the definer functions
 * of V4 (TENANCY §4.3); everything else runs under the bound wedding.
 *
 * <p>Every worker write is guarded by {@code status = 'SENDING' AND attempts = :attempt}: a worker
 * whose lease expired and whose row was re-claimed (attempts + 1), reaped, or deleted by
 * {@code cancelAll} updates nothing and publishes nothing.
 */
@Repository
public class EmailQueueRepository {

    private final JdbcClient jdbc;

    EmailQueueRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- OutboundEmails (caller's transaction, L8) -------------------------------------------

    /** INV-4: {@code ON CONFLICT (idempotency_key) DO NOTHING}. Returns whether a row was inserted. */
    public boolean insertKeyed(UUID id, EmailRequest.Keyed request) {
        return jdbc.sql("""
                INSERT INTO notification.email_message
                       (id, wedding_id, kind, content_ref, content_version, request_ref, recipient_email, locale,
                        idempotency_key)
                VALUES (:id, :weddingId, :kind, :contentRef, :contentVersion, :requestRef, :recipient, :locale,
                        :idempotencyKey)
                ON CONFLICT (idempotency_key) DO NOTHING
                """)
                .param("id", id)
                .param("weddingId", request.weddingId().value())
                .param("kind", request.kind().name())
                .param("contentRef", request.contentRef())
                .param("contentVersion", request.contentVersion().isPresent()
                        ? request.contentVersion().getAsLong() : null, java.sql.Types.BIGINT)
                .param("requestRef", request.requestRef().orElse(null), java.sql.Types.OTHER)
                .param("recipient", request.recipient())
                .param("locale", request.locale().getLanguage())
                .param("idempotencyKey", request.idempotencyKey())
                .update() == 1;
    }

    /**
     * D-18 / CONCURRENCY §14: the coalescing upsert. The partial unique index on
     * {@code coalesce_key WHERE status = 'PENDING'} is the arbiter; a row already claimed by the
     * worker no longer matches it, so a new pending row is inserted. Returns {@code true} when a
     * row was inserted, {@code false} when the pending one was pushed back.
     */
    public boolean upsertCoalesced(UUID id, EmailRequest.Coalesced request) {
        return jdbc.sql("""
                INSERT INTO notification.email_message
                       (id, wedding_id, kind, content_ref, recipient_email, locale, coalesce_key,
                        not_before, first_enqueued_at)
                VALUES (:id, :weddingId, :kind, :contentRef, :recipient, :locale, :coalesceKey,
                        now() + interval '5 minutes', now())
                ON CONFLICT (coalesce_key) WHERE status = 'PENDING'
                DO UPDATE SET not_before      = LEAST(now() + interval '5 minutes',
                                                      notification.email_message.first_enqueued_at
                                                        + interval '15 minutes'),
                              recipient_email = EXCLUDED.recipient_email,
                              locale          = EXCLUDED.locale,
                              updated_at      = now()
                RETURNING (xmax = 0) AS inserted
                """)
                .param("id", id)
                .param("weddingId", request.weddingId().value())
                .param("kind", request.kind().name())
                .param("contentRef", request.contentRef())
                .param("recipient", request.recipient())
                .param("locale", request.locale().getLanguage())
                .param("coalesceKey", request.coalesceKey())
                .query(Boolean.class)
                .single();
    }

    public int cancelPending(UUID weddingId, EmailKind kind, UUID contentRef) {
        return jdbc.sql("""
                UPDATE notification.email_message
                   SET status = 'CANCELLED', last_error_code = 'CANCELLED_BY_REQUEST',
                       finished_at = now(), updated_at = now()
                 WHERE wedding_id = :weddingId AND kind = :kind AND content_ref = :contentRef
                   AND status = 'PENDING'
                """)
                .param("weddingId", weddingId)
                .param("kind", kind.name())
                .param("contentRef", contentRef)
                .update();
    }

    /** D-28: the attempts go with their messages through the FK cascade. */
    public int deleteAllOfWedding(UUID weddingId) {
        return jdbc.sql("DELETE FROM notification.email_message WHERE wedding_id = :weddingId")
                .param("weddingId", weddingId)
                .update();
    }

    // ---- worker: cross-wedding definer functions (TENANCY §4.3) -------------------------------

    public List<ClaimedEmail> claimDue(int limit, Duration lease) {
        return jdbc.sql("""
                SELECT id, wedding_id, attempts
                  FROM notification.claim_due_emails(:limit, make_interval(secs => :leaseSeconds))
                """)
                .param("limit", limit)
                .param("leaseSeconds", (double) lease.toSeconds())
                .query((rs, row) -> new ClaimedEmail(
                        rs.getObject("id", UUID.class), rs.getObject("wedding_id", UUID.class), rs.getInt("attempts")))
                .list();
    }

    public List<ReapedEmail> reapDead() {
        return jdbc.sql("SELECT id, wedding_id, kind, content_ref, request_ref FROM notification.reap_dead_emails()")
                .query((rs, row) -> new ReapedEmail(
                        rs.getObject("id", UUID.class),
                        rs.getObject("wedding_id", UUID.class),
                        EmailKind.valueOf(rs.getString("kind")),
                        rs.getObject("content_ref", UUID.class),
                        Optional.ofNullable(rs.getObject("request_ref", UUID.class))))
                .list();
    }

    public int sentCountToday() {
        return jdbc.sql("SELECT notification.sent_count_today()").query(Integer.class).single();
    }

    public int purgeFinished() {
        return jdbc.sql("SELECT notification.purge_finished_emails()").query(Integer.class).single();
    }

    // ---- worker: per message, under the message's wedding -------------------------------------

    /**
     * The claimed message, if this worker still holds the claim: same attempt and the lease not
     * yet expired (an expired lease may already be re-claimed by another instance).
     */
    public Optional<QueuedEmail> findClaimed(UUID id, int attempt) {
        return jdbc.sql("""
                SELECT id, wedding_id, kind, content_ref, content_version, request_ref, recipient_email, locale
                  FROM notification.email_message
                 WHERE id = :id AND status = 'SENDING' AND attempts = :attempt AND claimed_until > now()
                """)
                .param("id", id)
                .param("attempt", attempt)
                .query((rs, row) -> {
                    long version = rs.getLong("content_version");
                    OptionalLong contentVersion = rs.wasNull() ? OptionalLong.empty() : OptionalLong.of(version);
                    return new QueuedEmail(
                            rs.getObject("id", UUID.class),
                            rs.getObject("wedding_id", UUID.class),
                            EmailKind.valueOf(rs.getString("kind")),
                            rs.getObject("content_ref", UUID.class),
                            contentVersion,
                            Optional.ofNullable(rs.getObject("request_ref", UUID.class)),
                            rs.getString("recipient_email"),
                            Locale.of(rs.getString("locale")),
                            attempt);
                })
                .optional();
    }

    /**
     * Right before the send: confirms this worker still holds an unexpired claim and extends the
     * lease by {@code lease} from now, so that, with the configured SMTP timeouts, a send normally
     * finishes inside it (a pass over a batch can outlive the claim-time lease; a server that
     * trickles replies can still outlast it, the at-least-once residual described above). {@code false}: the claim is gone, don't send. The lease is
     * clamped like {@code claim_due_emails}' (1–15 minutes).
     */
    public boolean renewClaim(UUID id, int attempt, Duration lease) {
        return jdbc.sql("""
                UPDATE notification.email_message
                   SET claimed_until = now() + LEAST(GREATEST(make_interval(secs => :leaseSeconds),
                                                              interval '1 minute'), interval '15 minutes'),
                       updated_at = now()
                 WHERE id = :id AND status = 'SENDING' AND attempts = :attempt AND claimed_until > now()
                """)
                .param("leaseSeconds", (double) lease.toSeconds())
                .param("id", id)
                .param("attempt", attempt)
                .update() == 1;
    }

    /**
     * Puts a claimed message back as it was before the claim: {@code PENDING}, the attempt not
     * used up, the lease released. Used when the transport's credentials were rejected, which is
     * not the message's fault. Guarded like every worker write; returns whether it applied. A
     * stale worker that still holds the previous attempt number can't write afterwards either:
     * every guard also requires {@code SENDING}, and the next claim moves {@code attempts} on.
     */
    public boolean releaseClaim(UUID id, int attempt) {
        return jdbc.sql("""
                UPDATE notification.email_message
                   SET status = 'PENDING', attempts = attempts - 1, claimed_until = NULL, updated_at = now()
                 WHERE id = :id AND status = 'SENDING' AND attempts = :attempt
                """)
                .param("id", id)
                .param("attempt", attempt)
                .update() == 1;
    }

    public Optional<MessageRef> markSent(UUID id, int attempt, String providerMessageId) {
        return jdbc.sql("""
                UPDATE notification.email_message
                   SET status = 'SENT', provider_message_id = :providerMessageId, last_error_code = NULL,
                       claimed_until = NULL, sent_at = now(), finished_at = now(), updated_at = now()
                 WHERE id = :id AND status = 'SENDING' AND attempts = :attempt
                RETURNING kind, content_ref, request_ref
                """)
                .param("providerMessageId", providerMessageId)
                .param("id", id)
                .param("attempt", attempt)
                .query(EmailQueueRepository::messageRef)
                .optional();
    }

    /** Transient failure with attempts left: back to {@code PENDING}, due after the backoff. */
    public Optional<MessageRef> markRetry(UUID id, int attempt, String errorCode, Duration backoff) {
        return jdbc.sql("""
                UPDATE notification.email_message
                   SET status = 'PENDING', last_error_code = :errorCode, claimed_until = NULL,
                       not_before = now() + make_interval(secs => :backoffSeconds), updated_at = now()
                 WHERE id = :id AND status = 'SENDING' AND attempts = :attempt
                RETURNING kind, content_ref, request_ref
                """)
                .param("errorCode", errorCode)
                .param("backoffSeconds", (double) backoff.toSeconds())
                .param("id", id)
                .param("attempt", attempt)
                .query(EmailQueueRepository::messageRef)
                .optional();
    }

    /** Terminal: {@code FAILED} or {@code CANCELLED}. */
    public Optional<MessageRef> markFinished(UUID id, int attempt, TerminalStatus status, String errorCode) {
        return jdbc.sql("""
                UPDATE notification.email_message
                   SET status = :status, last_error_code = :errorCode, claimed_until = NULL,
                       finished_at = now(), updated_at = now()
                 WHERE id = :id AND status = 'SENDING' AND attempts = :attempt
                RETURNING kind, content_ref, request_ref
                """)
                .param("status", status.name())
                .param("errorCode", errorCode)
                .param("id", id)
                .param("attempt", attempt)
                .query(EmailQueueRepository::messageRef)
                .optional();
    }

    public void insertAttempt(UUID weddingId, UUID messageId, int attempt, AttemptOutcome outcome,
                              String errorCode, String providerMessageId) {
        jdbc.sql("""
                INSERT INTO notification.email_attempt
                       (wedding_id, message_id, attempt_no, outcome, error_code, provider_message_id)
                VALUES (:weddingId, :messageId, :attempt, :outcome, :errorCode, :providerMessageId)
                """)
                .param("weddingId", weddingId)
                .param("messageId", messageId)
                .param("attempt", attempt)
                .param("outcome", outcome.name())
                .param("errorCode", errorCode, java.sql.Types.VARCHAR)
                .param("providerMessageId", providerMessageId, java.sql.Types.VARCHAR)
                .update();
    }

    private static MessageRef messageRef(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new MessageRef(EmailKind.valueOf(rs.getString("kind")), rs.getObject("content_ref", UUID.class),
                Optional.ofNullable(rs.getObject("request_ref", UUID.class)));
    }

    /** Terminal statuses the worker sets itself ({@code SENT} has its own method). */
    public enum TerminalStatus { FAILED, CANCELLED }
}
