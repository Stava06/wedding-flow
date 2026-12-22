package com.weddingflow.notification.internal.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import com.weddingflow.notification.EmailCancelled;
import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailDispatched;
import com.weddingflow.notification.EmailFailed;
import com.weddingflow.notification.EmailFailureCode;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.EmailRequest;
import com.weddingflow.notification.EnqueueResult;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.notification.internal.persistence.EmailQueueRepository;
import com.weddingflow.notification.internal.transport.EmailTransport;
import com.weddingflow.notification.internal.transport.OutgoingEmail;
import com.weddingflow.notification.internal.transport.SendResult;
import com.weddingflow.shared.EmailMessageId;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;

/**
 * The email queue and worker against PostgreSQL (LLD §7.5, CONCURRENCY §14, HLD §10): enqueue
 * through {@link OutboundEmails} in the caller's transaction, claim, render, send through a test
 * transport, record. Each test builds its own {@link EmailDispatcher} with a recording transport,
 * a stub content provider and a recording event publisher, on the application's real repository,
 * transaction manager and tenant context. The SMTP-to-Mailpit path is covered by the transport's
 * own IT.
 */
class EmailWorkerIT extends AbstractPostgresIT {

    private static final String FROM = "WeddingFlow <no-reply@weddingflow.invalid>";

    @Autowired
    OutboundEmails outboundEmails;

    @Autowired
    EmailQueueRepository repository;

    @Autowired
    TenantContext tenantContext;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    Clock clock;

    private final RecordingTransport transport = new RecordingTransport();
    private final List<Object> events = new CopyOnWriteArrayList<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private StubContentProvider provider;
    private TransactionTemplate transactions;

    @BeforeEach
    void setUp() throws SQLException {
        superuser("DELETE FROM notification.email_message");
        transport.reset();
        events.clear();
        provider = new StubContentProvider(tenantContext);
        transactions = new TransactionTemplate(transactionManager);
    }

    // ---- queue → claim → render → send → record -----------------------------------------------

    @Test
    void aQueuedEmailIsRenderedUnderItsWeddingSentAndRecorded() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invite = UUID.randomUUID();
        UUID request = UUID.randomUUID();

        assertThat(enqueue(new EmailRequest.Keyed(wedding, EmailKind.MEMBER_INVITE, invite, "Co.Owner@Example.test",
                Locale.of("he"), "invite:" + invite, OptionalLong.of(3), Optional.of(request))))
                .isEqualTo(EnqueueResult.ENQUEUED);
        assertThat(column("status", invite)).isEqualTo("PENDING");

        assertThat(dispatcher().dispatchDue()).isEqualTo(1);

        assertThat(transport.sent()).singleElement().satisfies(email -> {
            assertThat(email.from()).isEqualTo(FROM);
            assertThat(email.to()).isEqualTo("Co.Owner@Example.test");
            assertThat(email.replyTo()).contains("couple@example.test");
            assertThat(email.subject()).isEqualTo("Subject " + invite);
            assertThat(email.idempotencyKey()).isEqualTo("wf-email-" + email.messageId());
            assertThat(email.toString()).doesNotContain("Example.test").doesNotContain("Subject");
        });
        assertThat(provider.requests()).singleElement().satisfies(r -> {
            assertThat(r.weddingId()).isEqualTo(wedding);
            assertThat(r.kind()).isEqualTo(EmailKind.MEMBER_INVITE);
            assertThat(r.contentVersion()).hasValue(3);
            assertThat(r.locale()).isEqualTo(Locale.of("he"));
        });
        assertThat(provider.boundWeddings()).containsExactly(Optional.of(wedding));

        UUID messageId = transport.sent().getFirst().messageId();
        assertThat(column("status || ' ' || attempts || ' ' || (sent_at IS NOT NULL) || ' ' || (finished_at IS NOT NULL)"
                + " || ' ' || (claimed_until IS NULL)", invite)).isEqualTo("SENT 1 true true true");
        assertThat(attempts(messageId)).containsExactly("1 SENT null");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailDispatched.class, e -> {
            assertThat(e.weddingId()).isEqualTo(wedding);
            assertThat(e.messageId()).isEqualTo(EmailMessageId.of(messageId));
            assertThat(e.kind()).isEqualTo(EmailKind.MEMBER_INVITE);
            assertThat(e.contentRef()).isEqualTo(invite);
            assertThat(e.requestRef()).contains(request);
            assertThat(e.providerMessageId()).startsWith("provider-");
        });

        // Nothing left to do.
        assertThat(dispatcher().dispatchDue()).isZero();
        assertThat(transport.sent()).hasSize(1);
    }

    @Test
    void theSameIdempotencyKeyQueuesOneEmail() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        EmailRequest.Keyed request = keyed(wedding, invitation, "inv:" + invitation + ":r1");

        assertThat(enqueue(request)).isEqualTo(EnqueueResult.ENQUEUED);
        assertThat(enqueue(request)).isEqualTo(EnqueueResult.ALREADY_ENQUEUED);
        assertThat(superuserScalar("SELECT count(*)::text FROM notification.email_message WHERE content_ref = '"
                + invitation + "'")).isEqualTo("1");
    }

    @Test
    void theApiNeedsATransactionAndTheRequestsWeddingBound() {
        WeddingId wedding = newWedding();
        EmailRequest.Keyed request = keyed(wedding, UUID.randomUUID(), "k:" + UUID.randomUUID());

        assertThatThrownBy(() -> tenantContext.callAs(wedding, () -> outboundEmails.enqueue(request)))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> inWedding(newWedding(), () -> outboundEmails.enqueue(request)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> transactions.execute(status -> outboundEmails.cancelAll(wedding)))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---- coalescing (D-18, CONCURRENCY §14) ------------------------------------------------------

    @Test
    void quickEditsCoalesceIntoOneEmailWithinTheFifteenMinuteCap() throws SQLException {
        WeddingId wedding = newWedding();
        UUID household = UUID.randomUUID();
        EmailRequest.Coalesced request = new EmailRequest.Coalesced(wedding, EmailKind.RSVP_CONFIRMATION, household,
                "guest@example.test", Locale.ENGLISH, "rsvp-confirm:" + household);

        assertThat(enqueue(request)).isEqualTo(EnqueueResult.ENQUEUED);
        for (int edit = 0; edit < 4; edit++) {
            assertThat(enqueue(request)).isEqualTo(EnqueueResult.COALESCED);
        }
        assertThat(superuserScalar("SELECT count(*)::text FROM notification.email_message WHERE content_ref = '"
                + household + "'")).isEqualTo("1");
        assertThat(column("(not_before BETWEEN now() + interval '4 minutes' AND now() + interval '5 minutes')::text",
                household)).isEqualTo("true");
        assertThat(dispatcher().dispatchDue()).isZero();       // not due yet

        // The first edit was 14 minutes ago: the next edit can't push it past first + 15 min.
        superuser("UPDATE notification.email_message SET first_enqueued_at = now() - interval '14 minutes' "
                + "WHERE content_ref = '" + household + "'");
        assertThat(enqueue(request)).isEqualTo(EnqueueResult.COALESCED);
        assertThat(column("(not_before <= now() + interval '61 seconds')::text", household)).isEqualTo("true");

        // Once the worker has claimed it, a new edit queues a second, later email.
        superuser("UPDATE notification.email_message SET status = 'SENDING', attempts = 1, "
                + "claimed_until = now() + interval '1 minute' WHERE content_ref = '" + household + "'");
        assertThat(enqueue(request)).isEqualTo(EnqueueResult.ENQUEUED);
        assertThat(superuserStrings("SELECT status FROM notification.email_message WHERE content_ref = '" + household
                + "'")).containsExactlyInAnyOrder("SENDING", "PENDING");
    }

    // ---- retries and failures (NTF-2, HLD §10) ---------------------------------------------------

    @Test
    void aTransientFailureIsRetriedAfterTheBackoff() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        transport.thenAnswer(SendResult.Failed.transientFailure("SMTP_CONNECT"));

        assertThat(dispatcher().dispatchDue()).isEqualTo(1);

        UUID messageId = transport.sent().getFirst().messageId();
        assertThat(column("status || ' ' || attempts || ' ' || last_error_code || ' ' || (claimed_until IS NULL)",
                invitation)).isEqualTo("PENDING 1 SMTP_CONNECT true");
        assertThat(column("(not_before BETWEEN now() + interval '50 seconds' AND now() + interval '70 seconds')::text",
                invitation)).isEqualTo("true");
        assertThat(attempts(messageId)).containsExactly("1 TRANSIENT_FAILURE SMTP_CONNECT");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class, e -> {
            assertThat(e.permanent()).isFalse();
            assertThat(e.reasonCode()).isEmpty();
            assertThat(e.contentRef()).isEqualTo(invitation);
        });

        // Not due before the backoff has passed.
        assertThat(dispatcher().dispatchDue()).isZero();

        superuser("UPDATE notification.email_message SET not_before = now() - interval '1 second' WHERE id = '"
                + messageId + "'");
        assertThat(dispatcher().dispatchDue()).isEqualTo(1);
        assertThat(column("status || ' ' || attempts || ' ' || coalesce(last_error_code, '-')", invitation))
                .isEqualTo("SENT 2 -");
        assertThat(attempts(messageId)).containsExactly("1 TRANSIENT_FAILURE SMTP_CONNECT", "2 SENT null");
        assertThat(events).hasSize(2).last().isInstanceOf(EmailDispatched.class);
        // OPERATIONS §7.3: one retry, then one send; no detailed SMTP code in the tags.
        assertThat(outcomes("INVITATION", "retry", "none")).isEqualTo(1.0);
        assertThat(outcomes("INVITATION", "sent", "none")).isEqualTo(1.0);
        assertThat(meters.get(EmailDispatcher.OUTCOMES).meters()).hasSize(2);
    }

    @Test
    void aPermanentFailureFailsAtOnce() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        transport.thenAnswer(SendResult.Failed.permanentFailure("SMTP_550_5.1.1", EmailFailureCode.INVALID_RECIPIENT));

        dispatcher().dispatchDue();

        // The detailed code stays in the module's tables; the event carries the closed G-2 code.
        assertThat(column("status || ' ' || last_error_code || ' ' || (finished_at IS NOT NULL)", invitation))
                .isEqualTo("FAILED SMTP_550_5.1.1 true");
        assertThat(attempts(transport.sent().getFirst().messageId()))
                .containsExactly("1 PERMANENT_FAILURE SMTP_550_5.1.1");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class, e -> {
            assertThat(e.permanent()).isTrue();
            assertThat(e.reasonCode()).contains(EmailFailureCode.INVALID_RECIPIENT);
        });
        assertThat(outcomes("INVITATION", "failed", "INVALID_RECIPIENT")).isEqualTo(1.0);
    }

    @Test
    void theSixthFailedAttemptIsPermanent() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        superuser("UPDATE notification.email_message SET attempts = 5 WHERE content_ref = '" + invitation + "'");
        transport.thenAnswer(SendResult.Failed.transientFailure("SMTP_TIMEOUT"));

        dispatcher().dispatchDue();

        // The message records MAX_ATTEMPTS, like the reaper; the attempt keeps the transient code.
        assertThat(column("status || ' ' || attempts || ' ' || last_error_code", invitation))
                .isEqualTo("FAILED 6 MAX_ATTEMPTS");
        assertThat(attempts(transport.sent().getFirst().messageId())).containsExactly("6 TRANSIENT_FAILURE SMTP_TIMEOUT");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class, e -> {
            assertThat(e.permanent()).isTrue();
            assertThat(e.reasonCode()).contains(EmailFailureCode.MAX_ATTEMPTS);
        });
    }

    @Test
    void aRenderErrorIsRetriedWithoutSending() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        provider.fail(invitation, new IllegalStateException("source unavailable"));

        dispatcher().dispatchDue();

        assertThat(transport.sent()).isEmpty();
        assertThat(column("status || ' ' || attempts || ' ' || last_error_code", invitation))
                .isEqualTo("PENDING 1 RENDER_ERROR");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class, e -> {
            assertThat(e.permanent()).isFalse();
            assertThat(e.reasonCode()).isEmpty();
        });
    }

    @Test
    void renderedHeadersWithALineBreakFailPermanently() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        provider.answer(invitation, new RenderOutcome.Render("Hello\r\nBcc: victim@example.test", "t", "<p>h</p>",
                Optional.empty()));

        dispatcher().dispatchDue();

        assertThat(transport.sent()).isEmpty();
        assertThat(column("status || ' ' || last_error_code", invitation)).isEqualTo("FAILED RENDER_INVALID");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class, e -> {
            assertThat(e.permanent()).isTrue();
            assertThat(e.reasonCode()).contains(EmailFailureCode.PROVIDER_ERROR);
        });
    }

    @Test
    void aKindWithoutAContentProviderFailsAtOnce() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invite = UUID.randomUUID();
        enqueue(new EmailRequest.Keyed(wedding, EmailKind.MEMBER_INVITE, invite, "co-owner@example.test",
                Locale.ENGLISH, "invite:" + invite, OptionalLong.empty(), Optional.empty()));
        EmailContentProvider invitationsOnly = new EmailContentProvider() {
            @Override
            public Set<EmailKind> kinds() {
                return Set.of(EmailKind.INVITATION);
            }

            @Override
            public RenderOutcome render(RenderRequest request) {
                throw new AssertionError("not this kind");
            }
        };
        EmailDispatcher worker = new EmailDispatcher(repository, List.of(invitationsOnly),
                Optional.<EmailTransport>of(transport), tenantContext, transactionManager, events::add, clock,
                properties(20, 100), meters);

        assertThat(worker.dispatchDue()).isEqualTo(1);

        assertThat(transport.sent()).isEmpty();
        assertThat(column("status || ' ' || attempts || ' ' || last_error_code || ' ' || (finished_at IS NOT NULL)",
                invite)).isEqualTo("FAILED 1 NO_CONTENT_PROVIDER true");
        UUID messageId = UUID.fromString(column("id::text", invite));
        assertThat(attempts(messageId)).containsExactly("1 PERMANENT_FAILURE NO_CONTENT_PROVIDER");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class, e -> {
            assertThat(e.permanent()).isTrue();
            assertThat(e.reasonCode()).contains(EmailFailureCode.PROVIDER_ERROR);
        });
    }

    @Test
    void aTransportExceptionCountsAsATransientFailure() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        transport.onSend(email -> {
            throw new IllegalStateException("connection reset");
        });

        dispatcher().dispatchDue();

        assertThat(column("status || ' ' || last_error_code", invitation)).isEqualTo("PENDING TRANSPORT_ERROR");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class,
                e -> assertThat(e.reasonCode()).isEmpty());
    }

    // ---- cancellation ----------------------------------------------------------------------------

    @Test
    void anEmailCancelledBeforeSendingIsNeverSent() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));

        assertThat(inWedding(wedding, () -> outboundEmails.cancel(wedding, EmailKind.MEMBER_INVITE, invitation))).isZero();
        assertThat(inWedding(wedding, () -> outboundEmails.cancel(wedding, EmailKind.INVITATION, invitation))).isEqualTo(1);
        assertThat(inWedding(wedding, () -> outboundEmails.cancel(wedding, EmailKind.INVITATION, invitation))).isZero();

        assertThat(dispatcher().dispatchDue()).isZero();
        assertThat(transport.sent()).isEmpty();
        assertThat(column("status || ' ' || (finished_at IS NOT NULL)", invitation)).isEqualTo("CANCELLED true");
        assertThat(events).isEmpty();
    }

    @Test
    void aProviderCancelAtRenderTimeCancelsTheMessage() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invite = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        enqueue(new EmailRequest.Keyed(wedding, EmailKind.INVITATION, invite, "guest@example.test", Locale.ENGLISH,
                "invite:" + invite, OptionalLong.empty(), Optional.of(request)));
        provider.answer(invite, new RenderOutcome.Cancel("INVITE_NOT_PENDING"));

        dispatcher().dispatchDue();

        assertThat(transport.sent()).isEmpty();
        assertThat(column("status || ' ' || last_error_code", invite)).isEqualTo("CANCELLED INVITE_NOT_PENDING");
        UUID messageId = UUID.fromString(column("id::text", invite));
        assertThat(attempts(messageId)).containsExactly("1 CANCELLED INVITE_NOT_PENDING");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailCancelled.class, e -> {
            assertThat(e.messageId().value()).isEqualTo(messageId);
            assertThat(e.weddingId()).isEqualTo(wedding);
            assertThat(e.kind()).isEqualTo(EmailKind.INVITATION);
            assertThat(e.contentRef()).isEqualTo(invite);
            assertThat(e.requestRef()).contains(request);
        });
    }

    @Test
    void cancelAllDeletesEveryRowOfTheWeddingAndAnInFlightSendRecordsNothing() throws SQLException {
        WeddingId wedding = newWedding();
        WeddingId other = newWedding();
        UUID first = UUID.randomUUID();
        enqueue(keyed(wedding, first, "inv:" + first));
        UUID otherInvitation = UUID.randomUUID();
        enqueue(keyed(other, otherInvitation, "inv:" + otherInvitation));
        // While the first message is with the provider, the wedding is deleted (D-28).
        transport.onSend(email -> {
            if (email.to().equals("guest-" + first + "@example.test")) {
                assertThat(inWedding(wedding, () -> outboundEmails.cancelAll(wedding))).isEqualTo(1);
            }
            return null;
        });

        assertThat(dispatcher().dispatchDue()).isEqualTo(2);

        assertThat(superuserScalar("SELECT count(*)::text FROM notification.email_message WHERE wedding_id = '"
                + wedding + "'")).isEqualTo("0");
        assertThat(column("status", otherInvitation)).isEqualTo("SENT");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailDispatched.class,
                e -> assertThat(e.weddingId()).isEqualTo(other));
    }

    @Test
    void aWorkerThatLostItsClaimRecordsNothing() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        // The lease expired during a slow send and another worker re-claimed the row.
        transport.onSend(email -> {
            try {
                superuser("UPDATE notification.email_message SET attempts = attempts + 1 WHERE id = '"
                        + email.messageId() + "'");
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });

        dispatcher().dispatchDue();

        assertThat(column("status || ' ' || attempts", invitation)).isEqualTo("SENDING 2");
        assertThat(attempts(transport.sent().getFirst().messageId())).isEmpty();
        assertThat(events).isEmpty();
    }

    /**
     * A pass can outlive the claim-time lease: a row whose lease expired while the worker was busy
     * with an earlier row of the batch may already be re-claimed elsewhere, so it is skipped.
     */
    @Test
    void aRowWhoseLeaseExpiredDuringTheBatchIsNotSent() throws SQLException {
        WeddingId wedding = newWedding();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        enqueue(keyed(wedding, first, "inv:" + first));
        enqueue(keyed(wedding, second, "inv:" + second));
        AtomicBoolean expired = new AtomicBoolean();
        provider.onRender(request -> {
            if (expired.compareAndSet(false, true)) {
                uncheckedSuperuser("UPDATE notification.email_message SET claimed_until = now() - interval '1 second' "
                        + "WHERE status = 'SENDING' AND content_ref <> '" + request.contentRef() + "'");
            }
        });

        assertThat(dispatcher().dispatchDue()).isEqualTo(2);

        UUID rendered = provider.requests().getFirst().contentRef();
        UUID skipped = rendered.equals(first) ? second : first;
        assertThat(provider.requests()).hasSize(1);
        assertThat(transport.sent()).singleElement()
                .satisfies(email -> assertThat(email.to()).isEqualTo("guest-" + rendered + "@example.test"));
        assertThat(column("status || ' ' || attempts", skipped)).isEqualTo("SENDING 1");
        assertThat(attempts(UUID.fromString(column("id::text", skipped)))).isEmpty();
        assertThat(events).singleElement().isInstanceOf(EmailDispatched.class);

        // The expired row is claimable again and goes out on the next pass.
        provider.onRender(request -> { });
        assertThat(dispatcher().dispatchDue()).isEqualTo(1);
        assertThat(column("status || ' ' || attempts", skipped)).isEqualTo("SENT 2");
    }

    /** The claim is re-checked (and the lease extended) right before the send, after rendering. */
    @Test
    void aLeaseThatExpiresBetweenRenderAndSendSkipsTheSend() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        provider.onRender(request -> uncheckedSuperuser("UPDATE notification.email_message "
                + "SET claimed_until = now() - interval '1 second' WHERE content_ref = '" + request.contentRef() + "'"));

        assertThat(dispatcher().dispatchDue()).isEqualTo(1);

        assertThat(provider.requests()).hasSize(1);
        assertThat(transport.sent()).isEmpty();
        assertThat(column("status || ' ' || attempts", invitation)).isEqualTo("SENDING 1");
        assertThat(attempts(UUID.fromString(column("id::text", invitation)))).isEmpty();
        assertThat(events).isEmpty();
    }

    @Test
    void theClaimIsRenewedBeforeTheSend() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        enqueue(keyed(wedding, invitation, "inv:" + invitation));
        // Little lease left after rendering: the renewal gives the send a full lease from now.
        provider.onRender(request -> uncheckedSuperuser("UPDATE notification.email_message "
                + "SET claimed_until = now() + interval '1 second' WHERE content_ref = '" + request.contentRef() + "'"));
        List<String> leaseAtSend = new CopyOnWriteArrayList<>();
        transport.onSend(email -> {
            try {
                leaseAtSend.add(column("(claimed_until > now() + interval '90 seconds')::text", invitation));
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });

        dispatcher().dispatchDue();

        assertThat(leaseAtSend).containsExactly("true");
        assertThat(column("status", invitation)).isEqualTo("SENT");
    }

    // ---- rejected credentials pause the worker (#33 review) --------------------------------------

    @Test
    void rejectedCredentialsPauseTheWorkerWithoutUsingUpAttempts() throws SQLException {
        WeddingId wedding = newWedding();
        List<UUID> refs = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        for (UUID ref : refs) {
            enqueue(keyed(wedding, ref, "inv:" + ref));
        }
        transport.thenAnswer(new SendResult.CredentialsRejected("SMTP_AUTH_535_5.7.8"));
        // A clock the test moves, so the pause ends without sleeping: rows that sit due during a
        // real sleep could be picked up by another context's worker sharing the test database.
        Duration pause = Duration.ofMinutes(5);
        MutableClock time = new MutableClock(clock.instant());
        EmailDispatcher worker = new EmailDispatcher(repository, List.of(provider), Optional.<EmailTransport>of(transport),
                tenantContext, transactionManager, events::add, time, properties(20, 100, pause), meters);

        assertThat(worker.dispatchDue()).isEqualTo(3);

        // The pass stopped at the first send: one attempt reached the transport, nothing more.
        assertThat(transport.sent()).hasSize(1);
        // Every claimed message is back as it was: PENDING, no attempt used, no lease, no error.
        assertThat(superuserStrings("SELECT status || ' ' || attempts || ' ' || (claimed_until IS NULL) || ' ' "
                + "|| coalesce(last_error_code, '-') FROM notification.email_message"))
                .containsExactly("PENDING 0 true -", "PENDING 0 true -", "PENDING 0 true -");
        assertThat(superuserScalar("SELECT count(*)::text FROM notification.email_attempt")).isEqualTo("0");
        assertThat(repository.sentCountToday()).isZero();
        assertThat(events).isEmpty();

        // Paused: the next passes claim nothing, up to the end of the pause.
        assertThat(worker.dispatchDue()).isZero();
        time.advance(pause.minusSeconds(1));
        assertThat(worker.dispatchDue()).isZero();
        assertThat(transport.sent()).hasSize(1);
        assertThat(superuserStrings("SELECT status FROM notification.email_message")).containsOnly("PENDING");

        // After the pause, the next pass tries again (the credentials were fixed meanwhile).
        time.advance(Duration.ofSeconds(1));
        assertThat(worker.dispatchDue()).isEqualTo(3);
        assertThat(transport.sent()).hasSize(4);
        assertThat(superuserStrings("SELECT status || ' ' || attempts FROM notification.email_message"))
                .containsOnly("SENT 1");
        assertThat(events).hasSize(3).allMatch(EmailDispatched.class::isInstance);
    }

    // ---- concurrency, reaper, quota, purge -------------------------------------------------------

    /** CONCURRENCY §14: two workers (a rolling deploy) never claim, so never send, the same row. */
    @Test
    void concurrentWorkersNeverSendTheSameMessageTwice() throws Exception {
        List<WeddingId> weddings = List.of(newWedding(), newWedding(), newWedding());
        int messages = 60;
        for (int i = 0; i < messages; i++) {
            UUID ref = UUID.randomUUID();
            enqueue(keyed(weddings.get(i % weddings.size()), ref, "inv:" + ref));
        }
        transport.onSend(email -> {
            try {
                Thread.sleep(3);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        });
        NotificationProperties smallBatches = properties(5, 100);
        List<EmailDispatcher> workers = List.of(dispatcher(smallBatches), dispatcher(smallBatches),
                dispatcher(smallBatches));

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> runs = new ArrayList<>();
            for (EmailDispatcher worker : workers) {
                runs.add(executor.submit(() -> {
                    int claimed = 0;
                    for (int pass = 0; pass < 40; pass++) {
                        claimed += worker.dispatchDue();
                    }
                    return claimed;
                }));
            }
            int total = 0;
            for (Future<Integer> run : runs) {
                total += run.get();
            }
            assertThat(total).isEqualTo(messages);
        }

        assertThat(transport.sent()).hasSize(messages);
        assertThat(transport.sent().stream().map(OutgoingEmail::messageId).distinct()).hasSize(messages);
        assertThat(superuserStrings("SELECT status || ' ' || attempts FROM notification.email_message"))
                .hasSize(messages).containsOnly("SENT 1");
        assertThat(superuserScalar("SELECT count(*)::text FROM notification.email_attempt")).isEqualTo(String.valueOf(messages));
        assertThat(events).hasSize(messages).allMatch(EmailDispatched.class::isInstance);
    }

    @Test
    void theReaperFailsDeadMessagesAndPublishesTheirEvents() throws SQLException {
        WeddingId wedding = newWedding();
        UUID invitation = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        enqueue(new EmailRequest.Keyed(wedding, EmailKind.INVITATION, invitation, "guest@example.test", Locale.ENGLISH,
                "inv:" + invitation + ":" + request, OptionalLong.of(1), Optional.of(request)));
        superuser("UPDATE notification.email_message SET status = 'SENDING', attempts = 6, "
                + "claimed_until = now() - interval '1 second' WHERE content_ref = '" + invitation + "'");

        assertThat(dispatcher().dispatchDue()).isZero();

        assertThat(column("status || ' ' || last_error_code", invitation)).isEqualTo("FAILED MAX_ATTEMPTS");
        assertThat(events).singleElement().isInstanceOfSatisfying(EmailFailed.class, e -> {
            assertThat(e.weddingId()).isEqualTo(wedding);
            assertThat(e.kind()).isEqualTo(EmailKind.INVITATION);
            assertThat(e.contentRef()).isEqualTo(invitation);
            assertThat(e.requestRef()).contains(request);
            assertThat(e.permanent()).isTrue();
            assertThat(e.reasonCode()).contains(EmailFailureCode.MAX_ATTEMPTS);
        });
        assertThat(transport.sent()).isEmpty();
        assertThat(outcomes("INVITATION", "failed", "MAX_ATTEMPTS")).isEqualTo(1.0);
    }

    @Test
    void theDailyQuotaKeepsTheRestQueued() throws SQLException {
        WeddingId wedding = newWedding();
        for (int i = 0; i < 3; i++) {
            UUID ref = UUID.randomUUID();
            enqueue(keyed(wedding, ref, "inv:" + ref));
        }
        EmailDispatcher worker = dispatcher(properties(20, 2));

        assertThat(worker.dispatchDue()).isEqualTo(2);
        assertThat(worker.dispatchDue()).isZero();

        assertThat(transport.sent()).hasSize(2);
        assertThat(superuserStrings("SELECT status FROM notification.email_message"))
                .containsExactlyInAnyOrder("SENT", "SENT", "PENDING");
    }

    /** V5: failures that never reached the provider don't use up the daily quota. */
    @Test
    void failuresBeforeTheProviderDontUseUpTheQuota() throws SQLException {
        WeddingId wedding = newWedding();
        UUID broken = UUID.randomUUID();
        enqueue(keyed(wedding, broken, "inv:" + broken));
        superuser("UPDATE notification.email_message SET not_before = now() - interval '1 minute' WHERE content_ref = '"
                + broken + "'");
        UUID connectFails = UUID.randomUUID();
        enqueue(keyed(wedding, connectFails, "inv:" + connectFails));
        provider.fail(broken, new IllegalStateException("source unavailable"));
        transport.thenAnswer(SendResult.Failed.transientFailure("SMTP_CONNECT"));
        EmailDispatcher worker = dispatcher(properties(20, 2));

        assertThat(worker.dispatchDue()).isEqualTo(2);      // a render error and a connection failure
        assertThat(repository.sentCountToday()).isZero();

        List<UUID> next = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        for (UUID ref : next) {
            enqueue(keyed(wedding, ref, "inv:" + ref));
        }
        assertThat(worker.dispatchDue()).isEqualTo(2);      // the full quota is still there
        assertThat(repository.sentCountToday()).isEqualTo(2);
        assertThat(worker.dispatchDue()).isZero();
        assertThat(transport.sent()).hasSize(3);             // the failed connection, then two sends
    }

    @Test
    void withoutATransportNothingIsClaimed() throws SQLException {
        WeddingId wedding = newWedding();
        UUID ref = UUID.randomUUID();
        enqueue(keyed(wedding, ref, "inv:" + ref));
        EmailDispatcher worker = new EmailDispatcher(repository, List.of(provider), Optional.empty(), tenantContext,
                transactionManager, events::add, clock, properties(20, 100), meters);

        assertThat(worker.dispatchDue()).isZero();
        assertThat(column("status || ' ' || attempts", ref)).isEqualTo("PENDING 0");
    }

    @Test
    void thePurgeRemovesFinishedMessagesAfterNinetyDays() throws SQLException {
        WeddingId wedding = newWedding();
        UUID old = UUID.randomUUID();
        UUID recent = UUID.randomUUID();
        enqueue(keyed(wedding, old, "inv:" + old));
        enqueue(keyed(wedding, recent, "inv:" + recent));
        dispatcher().dispatchDue();
        superuser("UPDATE notification.email_message SET finished_at = now() - interval '91 days' WHERE content_ref = '"
                + old + "'");

        assertThat(dispatcher().purgeFinished()).isEqualTo(1);
        assertThat(superuserStrings("SELECT content_ref::text FROM notification.email_message"))
                .containsExactly(recent.toString());
    }

    @Test
    void twoProvidersForOneKindAreRejected() {
        EmailContentProvider second = new StubContentProvider(tenantContext);
        assertThatThrownBy(() -> new EmailDispatcher(repository, List.of(provider, second),
                Optional.<EmailTransport>of(transport), tenantContext, transactionManager, events::add, clock,
                properties(20, 100), meters))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("more than one EmailContentProvider");
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /** A clock the test moves by hand. */
    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private static WeddingId newWedding() {
        return WeddingId.of(UUID.randomUUID());
    }

    private static EmailRequest.Keyed keyed(WeddingId wedding, UUID contentRef, String key) {
        return new EmailRequest.Keyed(wedding, EmailKind.INVITATION, contentRef, "guest-" + contentRef + "@example.test",
                Locale.ENGLISH, key, OptionalLong.empty(), Optional.empty());
    }

    private EnqueueResult enqueue(EmailRequest request) {
        return inWedding(request.weddingId(), () -> outboundEmails.enqueue(request));
    }

    private <T> T inWedding(WeddingId wedding, Supplier<T> work) {
        return tenantContext.callAs(wedding, () -> transactions.execute(status -> work.get()));
    }

    private double outcomes(String kind, String outcome, String reason) {
        return meters.get(EmailDispatcher.OUTCOMES).tag("kind", kind).tag("outcome", outcome).tag("reason", reason)
                .counter().count();
    }

    private static NotificationProperties properties(int batchSize, int dailyQuota) {
        return properties(batchSize, dailyQuota, Duration.ofMinutes(5));
    }

    private static NotificationProperties properties(int batchSize, int dailyQuota, Duration credentialsPause) {
        return new NotificationProperties(FROM, batchSize, Duration.ofMinutes(2), dailyQuota, Duration.ZERO,
                Duration.ofSeconds(5), credentialsPause);
    }

    private EmailDispatcher dispatcher() {
        return dispatcher(properties(20, 100));
    }

    private EmailDispatcher dispatcher(NotificationProperties properties) {
        return new EmailDispatcher(repository, List.of(provider), Optional.of(transport), tenantContext,
                transactionManager, events::add, clock, properties, meters);
    }

    private static String column(String expression, UUID contentRef) throws SQLException {
        return superuserScalar("SELECT " + expression + " FROM notification.email_message WHERE content_ref = '"
                + contentRef + "'");
    }

    private static List<String> attempts(UUID messageId) throws SQLException {
        return superuserStrings("SELECT attempt_no || ' ' || outcome || ' ' || coalesce(error_code, 'null') "
                + "FROM notification.email_attempt WHERE message_id = '" + messageId + "' ORDER BY attempt_no");
    }

    private static void uncheckedSuperuser(String sql) {
        try {
            superuser(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void superuser(String sql) throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static String superuserScalar(String sql) throws SQLException {
        List<String> values = superuserStrings(sql);
        assertThat(values).hasSize(1);
        return values.getFirst();
    }

    private static List<String> superuserStrings(String sql) throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            List<String> result = new ArrayList<>();
            while (rs.next()) {
                result.add(rs.getString(1));
            }
            return result;
        }
    }
}
