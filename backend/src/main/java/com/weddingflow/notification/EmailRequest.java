package com.weddingflow.notification;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import com.weddingflow.shared.WeddingId;

/**
 * A request to queue one email (LLD §3.6). The recipient address is PII: {@code toString} never
 * prints it. Requests are validated on construction (address shape and length, no control
 * characters, a supported locale, key lengths), so an invalid request never reaches the database.
 */
public sealed interface EmailRequest {

    WeddingId weddingId();

    EmailKind kind();

    /** Id of the source row the provider renders from (invitation, invite, household). */
    UUID contentRef();

    String recipient();

    /** {@code en} or {@code he} (the wedding's or the guest's language). */
    Locale locale();

    /**
     * INV-4 / IAM-6: inserted with {@code ON CONFLICT (idempotency_key) DO NOTHING}, so a retried
     * request never queues a second email.
     *
     * @param idempotencyKey server-chosen, e.g. {@code inv:{invitationId}:{requestId}}
     * @param contentVersion e.g. the token generation at enqueue time; the provider cancels the
     *                       email when it no longer matches
     * @param requestRef     e.g. the send request id; carried in {@link EmailDispatched} and
     *                       {@link EmailFailed} so consumers can ignore stale outcomes
     */
    record Keyed(WeddingId weddingId, EmailKind kind, UUID contentRef, String recipient, Locale locale,
                 String idempotencyKey, OptionalLong contentVersion, Optional<UUID> requestRef)
            implements EmailRequest {

        public Keyed {
            EmailRequests.requireCommon(weddingId, kind, contentRef, recipient, locale);
            EmailRequests.requireKey(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(contentVersion, "contentVersion");
            Objects.requireNonNull(requestRef, "requestRef");
        }

        @Override
        public String toString() {
            return "Keyed[weddingId=%s, kind=%s, contentRef=%s, locale=%s, idempotencyKey=%s]"
                    .formatted(weddingId, kind, contentRef, locale, idempotencyKey);
        }
    }

    /**
     * D-18 (CONCURRENCY §14): a coalescing upsert. The email is due 5 minutes after the latest
     * request, but never later than 15 minutes after the first pending one, so quick edits produce
     * one email rendered from the final state.
     *
     * @param coalesceKey e.g. {@code rsvp-confirm:{householdId}}
     */
    record Coalesced(WeddingId weddingId, EmailKind kind, UUID contentRef, String recipient, Locale locale,
                     String coalesceKey) implements EmailRequest {

        public Coalesced {
            EmailRequests.requireCommon(weddingId, kind, contentRef, recipient, locale);
            EmailRequests.requireKey(coalesceKey, "coalesceKey");
        }

        @Override
        public String toString() {
            return "Coalesced[weddingId=%s, kind=%s, contentRef=%s, locale=%s, coalesceKey=%s]"
                    .formatted(weddingId, kind, contentRef, locale, coalesceKey);
        }
    }
}
