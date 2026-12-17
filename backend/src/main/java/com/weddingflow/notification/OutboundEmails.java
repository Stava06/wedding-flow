package com.weddingflow.notification;

import java.util.UUID;

import com.weddingflow.shared.WeddingId;

/**
 * The email queue's public API (LLD §3.6, HLD §6.3). Every method joins the caller's transaction
 * ({@code Propagation.MANDATORY}, LLD §7.1): the queue row commits atomically with the caller's
 * state change (the outbox pattern), and a call without a transaction fails loudly. The queue is
 * the last level of the global lock order (L8, CONCURRENCY §0.2).
 *
 * <p>The wedding passed in (or carried by the request) must be the wedding bound in
 * {@code TenantContext}: the rows are wedding-owned, and from slice 7.6 the RLS policies enforce
 * the same rule in the database.
 */
public interface OutboundEmails {

    /**
     * Queues one email. Nothing is rendered or sent here: the worker renders the content through
     * the kind's {@link EmailContentProvider} at send time, so no body, subject or token is ever
     * stored (D-14).
     */
    EnqueueResult enqueue(EmailRequest request);

    /**
     * {@code PENDING → CANCELLED} for every pending email of this kind and content reference
     * (revoke, regenerate, household deletion, wedding status change). A message the worker has
     * already claimed is not affected; its provider's render-time check cancels it instead.
     *
     * @return the number of cancelled messages
     */
    int cancel(WeddingId wedding, EmailKind kind, UUID contentRef);

    /**
     * D-28 (wedding deletion): deletes every email row of the wedding, in any state, with its
     * attempts. Deleted rather than cancelled, because the rows hold recipient addresses of a
     * wedding that no longer exists. A message the worker is sending finds no row when it records
     * the outcome, and publishes nothing.
     *
     * @return the number of deleted messages
     */
    int cancelAll(WeddingId wedding);
}
