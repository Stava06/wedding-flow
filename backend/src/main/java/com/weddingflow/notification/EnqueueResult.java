package com.weddingflow.notification;

/** Outcome of {@link OutboundEmails#enqueue(EmailRequest)}. */
public enum EnqueueResult {
    /** A new row was queued. */
    ENQUEUED,
    /** {@link EmailRequest.Keyed}: a row with the same idempotency key already exists; nothing changed. */
    ALREADY_ENQUEUED,
    /** {@link EmailRequest.Coalesced}: the pending row with the same coalescing key was pushed back. */
    COALESCED
}
