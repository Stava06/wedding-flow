package com.weddingflow.notification.internal.persistence;

import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import com.weddingflow.notification.EmailKind;

/** A claimed message as the worker needs it. {@code toString} omits the recipient (PII). */
public record QueuedEmail(UUID id, UUID weddingId, EmailKind kind, UUID contentRef, OptionalLong contentVersion,
                          Optional<UUID> requestRef, String recipient, Locale locale, int attempt) {

    @Override
    public String toString() {
        return "QueuedEmail[id=%s, weddingId=%s, kind=%s, attempt=%d]".formatted(id, weddingId, kind, attempt);
    }
}
