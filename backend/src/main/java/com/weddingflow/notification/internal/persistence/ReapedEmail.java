package com.weddingflow.notification.internal.persistence;

import java.util.Optional;
import java.util.UUID;

import com.weddingflow.notification.EmailKind;

/** A row returned by {@code reap_dead_emails} (D-40 Δ1): ids and the kind only. */
public record ReapedEmail(UUID id, UUID weddingId, EmailKind kind, UUID contentRef, Optional<UUID> requestRef) {
}
