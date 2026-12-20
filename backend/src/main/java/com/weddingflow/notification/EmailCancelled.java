package com.weddingflow.notification;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.shared.EmailMessageId;
import com.weddingflow.shared.WeddingId;

/**
 * Durable event (HLD §6.1, LLD §4): the kind's {@link EmailContentProvider} cancelled the message
 * at render time ({@link RenderOutcome.Cancel}). Published in the same transaction as the
 * {@code CANCELLED} status (LLD §7.5), so the owning module can leave its own "sending" state
 * (for {@code INVITATION}: {@code SENDING → NOT_SENT}, CONCURRENCY §15.3). Not published by
 * {@link OutboundEmails#cancel} or {@code cancelAll}: their caller already knows. Ids only; the
 * cancel's reason code stays in {@code email_message.last_error_code} (LLD §11.2 R10).
 */
public record EmailCancelled(WeddingId weddingId, EmailMessageId messageId, EmailKind kind, UUID contentRef,
                             Optional<UUID> requestRef, Instant occurredAt) {
}
