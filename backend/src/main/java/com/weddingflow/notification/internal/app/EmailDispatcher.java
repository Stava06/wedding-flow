package com.weddingflow.notification.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.MeterRegistry;

import com.weddingflow.notification.EmailAddresses;
import com.weddingflow.notification.EmailCancelled;
import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailDispatched;
import com.weddingflow.notification.EmailFailed;
import com.weddingflow.notification.EmailFailureCode;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.notification.internal.persistence.AttemptOutcome;
import com.weddingflow.notification.internal.persistence.ClaimedEmail;
import com.weddingflow.notification.internal.persistence.EmailQueueRepository;
import com.weddingflow.notification.internal.persistence.EmailQueueRepository.TerminalStatus;
import com.weddingflow.notification.internal.persistence.MessageRef;
import com.weddingflow.notification.internal.persistence.QueuedEmail;
import com.weddingflow.notification.internal.persistence.ReapedEmail;
import com.weddingflow.notification.internal.transport.EmailTransport;
import com.weddingflow.notification.internal.transport.OutgoingEmail;
import com.weddingflow.notification.internal.transport.SendResult;
import com.weddingflow.shared.EmailMessageId;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;

/**
 * The email worker (LLD §7.5, HLD §10, CONCURRENCY §14). One pass:
 * <ol>
 *   <li><b>Reap</b> (one transaction, no wedding): {@code reap_dead_emails()} and one
 *       {@code EmailFailed(permanent, MAX_ATTEMPTS)} per row, in that transaction.</li>
 *   <li><b>Claim</b> (autocommit): {@code claim_due_emails} with {@code SKIP LOCKED}, at most the
 *       batch size and the daily quota left.</li>
 *   <li>Per message: <b>render</b> in a transaction bound to its wedding through the kind's
 *       {@link EmailContentProvider} ({@code Cancel} → {@code CANCELLED} and {@link EmailCancelled}
 *       there and then);
 *       <b>re-check the claim</b> (a guarded update that also extends the lease, in a short
 *       transaction bound to the wedding) and skip the message if it was lost;
 *       <b>send</b> outside any transaction; <b>record</b> in a new transaction bound to the
 *       wedding: the attempt row, the status ({@code SENT} / {@code PENDING} with backoff /
 *       {@code FAILED}) and {@link EmailDispatched} or {@link EmailFailed}, together.</li>
 * </ol>
 * Failure codes: the detailed code (e.g. {@code SMTP_550_5.1.1}, {@code RENDER_ERROR}) is kept in
 * {@code email_message.last_error_code} and {@code email_attempt.error_code}; a permanent
 * {@link EmailFailed} carries only the closed {@link EmailFailureCode} (PROBLEM_TYPES §6, LLD
 * §3.6), and exhausted retries are {@code MAX_ATTEMPTS}.
 * Every write after the claim is guarded by {@code status = 'SENDING' AND attempts = :attempt},
 * so a worker that lost its claim (lease expired and re-claimed, reaped, or deleted by
 * {@code cancelAll}) changes nothing and publishes nothing.
 *
 * <p><b>Claim re-check before each send.</b> A pass over a batch can outlive the claim-time
 * lease (20 rows with slow SMTP replies take minutes), and another instance may then re-claim a
 * row at the tail of the batch. So {@code findClaimed} only returns a row whose lease hasn't
 * expired, and right before the send {@code renewClaim} confirms the claim and extends the lease
 * from now; a row that fails either check is skipped without sending or recording anything.
 *
 * <p><b>Daily quota.</b> {@code sent_count_today()} counts only {@code SENT} attempts (V5), so
 * failures that never reached the provider don't use it up. The check isn't atomic across
 * instances: each instance reads the count and then claims, so during a rolling deploy two
 * instances can overshoot the quota by up to one batch. That is acceptable for the
 * single-instance demo (ADR-006); the provider enforces its own cap anyway.
 *
 * <p><b>Rejected credentials pause the worker</b> (owner decision on the #33 review). When the
 * transport reports {@link SendResult.CredentialsRejected} (an SMTP 5xx AUTH reply, an
 * authentication requirement, or an AUTH failure without a reply), the pass stops at once: the
 * affected message and every message claimed but not yet processed in this pass go back to
 * {@code PENDING} without using up an attempt ({@code releaseClaim}), nothing is recorded,
 * published or counted against the quota, and the worker skips its passes for
 * {@code credentials-pause}, then tries again. It logs one ERROR per pause, without credentials
 * or PII. No message ever fails because of credentials, so nobody has to re-send once the
 * operator fixes the configuration. The pause is in-process state: each instance pauses on its
 * own (fine for the single-instance demo, ADR-006); another instance with the same bad
 * credentials pauses itself on its next send.
 *
 * <p>Delivery is at-least-once: a crash after the provider accepted a message and before the
 * outcome is recorded resends it after the lease expires. Transports pass the message id as the
 * provider idempotency key where the provider supports one (HLD §6.3, risk R5).
 *
 * <p>Logs carry ids, kinds and codes only: never the recipient, subject or body (THREAT_MODEL,
 * HLD §9.1).
 *
 * <p><b>Metrics</b> (OPERATIONS §7.3): every recorded outcome counts once in
 * {@value #OUTCOMES}{@code {kind, outcome, reason}}: {@code outcome} is {@code sent}, {@code retry}
 * (a transient failure with attempts left), {@code failed} (permanent, including the reaper's) or
 * {@code cancelled} (at render); {@code reason} is the closed {@link EmailFailureCode} of a
 * {@code failed} outcome and {@code none} otherwise. A lost claim records nothing and counts
 * nothing. The count is taken inside the recording transaction, so a commit failure after it
 * over-counts by one (accepted for a metric).
 */
@Service
public class EmailDispatcher {

    private static final Logger log = LoggerFactory.getLogger(EmailDispatcher.class);

    /** Recorded email outcomes (OPERATIONS §7.3). */
    static final String OUTCOMES = "weddingflow.email.outcomes";

    private final EmailQueueRepository repository;
    private final Map<EmailKind, EmailContentProvider> providers;
    private final Optional<EmailTransport> transport;
    private final TenantContext tenantContext;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final NotificationProperties properties;
    private final MeterRegistry meters;
    private final ReentrantLock running = new ReentrantLock();
    private long lastSendNanos;
    /** Until when passes are skipped after rejected credentials; {@code null} when not paused. */
    private Instant pausedUntil;

    EmailDispatcher(EmailQueueRepository repository, List<EmailContentProvider> providers,
                    Optional<EmailTransport> transport, TenantContext tenantContext,
                    PlatformTransactionManager transactionManager, ApplicationEventPublisher events, Clock clock,
                    NotificationProperties properties, MeterRegistry meters) {
        this.repository = repository;
        this.providers = byKind(providers);
        this.transport = transport;
        this.tenantContext = tenantContext;
        this.transactions = new TransactionTemplate(transactionManager);
        this.events = events;
        this.clock = clock;
        this.properties = properties;
        this.meters = meters;
        if (transport.isEmpty()) {
            log.warn("No EmailTransport is configured: queued emails stay PENDING until one is");
        }
    }

    private static Map<EmailKind, EmailContentProvider> byKind(List<EmailContentProvider> providers) {
        Map<EmailKind, EmailContentProvider> byKind = new EnumMap<>(EmailKind.class);
        for (EmailContentProvider provider : providers) {
            for (EmailKind kind : provider.kinds()) {
                if (byKind.putIfAbsent(kind, provider) != null) {
                    throw new IllegalStateException("more than one EmailContentProvider for " + kind);
                }
            }
        }
        return byKind;
    }

    /**
     * One worker pass. Returns the number of messages claimed, or 0 when another pass of this
     * instance is already running (it will see the same rows).
     */
    public int dispatchDue() {
        if (!running.tryLock()) {
            return 0;
        }
        try {
            reapDead();
            if (transport.isEmpty() || isPaused()) {
                return 0;
            }
            int quotaLeft = properties.dailyQuota() - repository.sentCountToday();
            if (quotaLeft <= 0) {
                log.info("email daily quota of {} reached; queued emails wait for the next UTC day",
                        properties.dailyQuota());
                return 0;
            }
            List<ClaimedEmail> claimed = repository.claimDue(Math.min(properties.batchSize(), quotaLeft),
                    properties.lease());
            for (int i = 0; i < claimed.size(); i++) {
                ClaimedEmail email = claimed.get(i);
                try {
                    Optional<SendResult.CredentialsRejected> rejected = process(email);
                    if (rejected.isPresent()) {
                        pause(rejected.get(), email, claimed.subList(i + 1, claimed.size()));
                        break;
                    }
                } catch (RuntimeException e) {
                    // The claim stays until its lease expires; then the row is retried or reaped.
                    log.warn("email {} attempt {} not recorded: {}", email.id(), email.attempt(),
                            e.getClass().getSimpleName());
                }
            }
            return claimed.size();
        } finally {
            running.unlock();
        }
    }

    /** Daily purge of finished rows (HLD §10); the 90-day cutoff is fixed in the function. */
    public int purgeFinished() {
        int purged = repository.purgeFinished();
        log.info("email purge removed {} finished messages", purged);
        return purged;
    }

    // ---- credentials pause ----------------------------------------------------------------------

    private boolean isPaused() {
        if (pausedUntil == null) {
            return false;
        }
        if (clock.instant().isBefore(pausedUntil)) {
            return true;
        }
        pausedUntil = null;
        log.info("email worker resumes after the credentials pause");
        return false;
    }

    /** Releases the affected message and the rest of the batch, then pauses (one ERROR log). */
    private void pause(SendResult.CredentialsRejected rejected, ClaimedEmail affected, List<ClaimedEmail> rest) {
        int released = 0;
        for (ClaimedEmail email : concat(affected, rest)) {
            try {
                if (Boolean.TRUE.equals(inWedding(email, () -> repository.releaseClaim(email.id(), email.attempt())))) {
                    released++;
                }
            } catch (RuntimeException e) {
                // Its lease expires and it is claimed again later (using up that attempt).
                log.warn("email {} claim not released: {}", email.id(), e.getClass().getSimpleName());
            }
        }
        pausedUntil = clock.instant().plus(properties.credentialsPause());
        log.error("email transport credentials rejected ({}): worker paused for {}; {} claimed messages back to "
                        + "PENDING without using an attempt. Check the SMTP credentials and configuration",
                rejected.code(), properties.credentialsPause(), released);
    }

    private static List<ClaimedEmail> concat(ClaimedEmail first, List<ClaimedEmail> rest) {
        List<ClaimedEmail> all = new ArrayList<>(rest.size() + 1);
        all.add(first);
        all.addAll(rest);
        return all;
    }

    // ---- reap ---------------------------------------------------------------------------------

    void reapDead() {
        transactions.executeWithoutResult(status -> {
            for (ReapedEmail reaped : repository.reapDead()) {
                log.warn("email {} failed: MAX_ATTEMPTS (reaped)", reaped.id());
                count(reaped.kind(), "failed", EmailFailureCode.MAX_ATTEMPTS.name());
                events.publishEvent(new EmailFailed(WeddingId.of(reaped.weddingId()), EmailMessageId.of(reaped.id()),
                        reaped.kind(), reaped.contentRef(), reaped.requestRef(), true,
                        Optional.of(EmailFailureCode.MAX_ATTEMPTS), clock.instant()));
            }
        });
    }

    // ---- per message --------------------------------------------------------------------------

    /** Processes one claimed message; returns the rejection when the credentials were rejected. */
    private Optional<SendResult.CredentialsRejected> process(ClaimedEmail claimed) {
        Prepared prepared;
        try {
            prepared = inWedding(claimed, () -> render(claimed));
        } catch (RuntimeException e) {
            // The provider (or its transaction) failed; its writes rolled back. Retry later.
            log.warn("email {} render failed: {}", claimed.id(), e.getClass().getSimpleName());
            record(claimed, SendResult.Failed.transientFailure("RENDER_ERROR"));
            return Optional.empty();
        }
        switch (prepared) {
            case Prepared.Done done -> { }
            case Prepared.Failure failure -> record(claimed, failure.result());
            case Prepared.Ready ready -> {
                if (!Boolean.TRUE.equals(inWedding(claimed,
                        () -> repository.renewClaim(claimed.id(), claimed.attempt(), properties.lease())))) {
                    lost(claimed);
                    break;
                }
                throttle();
                SendResult result = send(ready.email());
                if (result instanceof SendResult.CredentialsRejected rejected) {
                    return Optional.of(rejected);
                }
                record(claimed, result);
            }
        }
        return Optional.empty();
    }

    private Prepared render(ClaimedEmail claimed) {
        Optional<QueuedEmail> found = repository.findClaimed(claimed.id(), claimed.attempt());
        if (found.isEmpty()) {
            return new Prepared.Done();       // deleted by cancelAll, or the claim was lost or expired
        }
        QueuedEmail email = found.get();
        EmailContentProvider provider = providers.get(email.kind());
        if (provider == null) {
            // A deployment bug (the kind's module isn't wired), not a provider outage: retrying for
            // ~15 h can't help, so the message fails at once and the operator is told loudly.
            log.error("email {} has no EmailContentProvider for kind {}: failing it as PROVIDER_ERROR",
                    email.id(), email.kind());
            return new Prepared.Failure(
                    SendResult.Failed.permanentFailure("NO_CONTENT_PROVIDER", EmailFailureCode.PROVIDER_ERROR));
        }
        RenderOutcome outcome = provider.render(new RenderRequest(WeddingId.of(email.weddingId()), email.kind(),
                email.contentRef(), email.contentVersion(), email.locale()));
        return switch (outcome) {
            case RenderOutcome.Cancel cancel -> {
                repository.markFinished(email.id(), email.attempt(), TerminalStatus.CANCELLED, cancel.reasonCode())
                        .ifPresent(ref -> {
                            repository.insertAttempt(email.weddingId(), email.id(), email.attempt(),
                                    AttemptOutcome.CANCELLED, cancel.reasonCode(), null);
                            events.publishEvent(new EmailCancelled(WeddingId.of(email.weddingId()),
                                    EmailMessageId.of(email.id()), ref.kind(), ref.contentRef(), ref.requestRef(),
                                    clock.instant()));
                            count(ref.kind(), "cancelled", "none");
                        });
                log.info("email {} cancelled at render: {}", email.id(), cancel.reasonCode());
                yield new Prepared.Done();
            }
            case RenderOutcome.Render render -> {
                if (!isSingleLine(render.subject()) || !render.replyTo().map(EmailAddresses::isValid).orElse(true)) {
                    log.warn("email {} rendered invalid headers", email.id());
                    yield new Prepared.Failure(
                            SendResult.Failed.permanentFailure("RENDER_INVALID", EmailFailureCode.PROVIDER_ERROR));
                }
                yield new Prepared.Ready(new OutgoingEmail(email.id(), properties.from(), email.recipient(),
                        render.replyTo(), render.subject(), render.text(), render.html()));
            }
        };
    }

    private SendResult send(OutgoingEmail email) {
        try {
            return transport.orElseThrow().send(email);
        } catch (RuntimeException e) {
            // A transport must classify failures itself; an exception is treated as transient.
            log.warn("email {} transport error: {}", email.messageId(), e.getClass().getSimpleName());
            return SendResult.Failed.transientFailure("TRANSPORT_ERROR");
        }
    }

    private void record(ClaimedEmail claimed, SendResult result) {
        inWedding(claimed, () -> {
            switch (result) {
                case SendResult.Accepted accepted -> repository
                        .markSent(claimed.id(), claimed.attempt(), accepted.providerMessageId())
                        .ifPresentOrElse(ref -> {
                            repository.insertAttempt(claimed.weddingId(), claimed.id(), claimed.attempt(),
                                    AttemptOutcome.SENT, null, accepted.providerMessageId());
                            events.publishEvent(new EmailDispatched(WeddingId.of(claimed.weddingId()),
                                    EmailMessageId.of(claimed.id()), ref.kind(), ref.contentRef(), ref.requestRef(),
                                    accepted.providerMessageId(), clock.instant()));
                            log.info("email {} sent (attempt {})", claimed.id(), claimed.attempt());
                            count(ref.kind(), "sent", "none");
                        }, () -> lost(claimed));
                case SendResult.Failed failed -> recordFailure(claimed, failed);
                case SendResult.CredentialsRejected rejected ->
                        throw new IllegalStateException("rejected credentials are never recorded");
            }
            return null;
        });
    }

    /**
     * The detailed code goes to {@code last_error_code} and the attempt row; the event carries
     * only the closed G-2 code (PROBLEM_TYPES §6): the transport's permanent code, or
     * {@code MAX_ATTEMPTS} when a transient failure used up the last attempt. In that case the
     * message's {@code last_error_code} is {@code MAX_ATTEMPTS} too, like the reaper's, and the
     * attempt row keeps the transient code that ended it.
     */
    private void recordFailure(ClaimedEmail claimed, SendResult.Failed failed) {
        Optional<EmailFailureCode> closedCode = failed.permanentCode()
                .or(() -> RetryPolicy.attemptsLeft(claimed.attempt())
                        ? Optional.empty() : Optional.of(EmailFailureCode.MAX_ATTEMPTS));
        boolean permanent = closedCode.isPresent();
        Optional<MessageRef> updated = permanent
                ? repository.markFinished(claimed.id(), claimed.attempt(), TerminalStatus.FAILED,
                        failed.permanent() ? failed.code() : EmailFailureCode.MAX_ATTEMPTS.name())
                : repository.markRetry(claimed.id(), claimed.attempt(), failed.code(),
                        RetryPolicy.backoffAfter(claimed.attempt()));
        updated.ifPresentOrElse(ref -> {
            repository.insertAttempt(claimed.weddingId(), claimed.id(), claimed.attempt(),
                    failed.permanent() ? AttemptOutcome.PERMANENT_FAILURE : AttemptOutcome.TRANSIENT_FAILURE,
                    failed.code(), null);
            events.publishEvent(new EmailFailed(WeddingId.of(claimed.weddingId()), EmailMessageId.of(claimed.id()),
                    ref.kind(), ref.contentRef(), ref.requestRef(), permanent, closedCode, clock.instant()));
            log.info("email {} attempt {} failed: {} ({})", claimed.id(), claimed.attempt(), failed.code(),
                    closedCode.map(code -> "permanent, " + code).orElse("will retry"));
            count(ref.kind(), permanent ? "failed" : "retry", closedCode.map(Enum::name).orElse("none"));
        }, () -> lost(claimed));
    }

    /** Low-cardinality tags only: the kind, the outcome and a closed code (never ids or addresses). */
    private void count(EmailKind kind, String outcome, String reason) {
        meters.counter(OUTCOMES, "kind", kind.name(), "outcome", outcome, "reason", reason).increment();
    }

    private static void lost(ClaimedEmail claimed) {
        log.info("email {} attempt {}: claim lost (deleted, reaped or re-claimed); outcome dropped",
                claimed.id(), claimed.attempt());
    }

    private <T> T inWedding(ClaimedEmail claimed, java.util.function.Supplier<T> work) {
        return tenantContext.callAs(WeddingId.of(claimed.weddingId()), () -> transactions.execute(status -> work.get()));
    }

    private void throttle() {
        long interval = properties.sendInterval().toNanos();
        if (interval > 0 && lastSendNanos != 0) {
            long wait = lastSendNanos + interval - System.nanoTime();
            if (wait > 0) {
                try {
                    TimeUnit.NANOSECONDS.sleep(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        lastSendNanos = System.nanoTime();
    }

    private static boolean isSingleLine(String value) {
        return !value.isBlank() && value.length() <= 998 && value.chars().noneMatch(c -> c == '\r' || c == '\n');
    }

    /** The result of the render step. */
    private sealed interface Prepared {
        record Done() implements Prepared { }
        record Failure(SendResult.Failed result) implements Prepared { }
        record Ready(OutgoingEmail email) implements Prepared { }
    }
}
