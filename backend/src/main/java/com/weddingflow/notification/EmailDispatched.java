package com.weddingflow.notification;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.shared.EmailMessageId;
import com.weddingflow.shared.WeddingId;

/**
 * Durable event (HLD §6.1, LLD §4): the provider accepted the message. Published in the same
 * transaction as the {@code SENT} status (LLD §7.5). Ids only, no address (LLD §11.2 R10);
 * {@code providerMessageId} is an opaque provider id.
 */
public record EmailDispatched(WeddingId weddingId, EmailMessageId messageId, EmailKind kind, UUID contentRef,
                              Optional<UUID> requestRef, String providerMessageId, Instant occurredAt) {
}
