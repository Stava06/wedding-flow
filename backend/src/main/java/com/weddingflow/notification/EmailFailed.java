package com.weddingflow.notification;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.shared.EmailMessageId;
import com.weddingflow.shared.WeddingId;

/**
 * Durable event (HLD §6.1, LLD §4, §5.3): an attempt failed. {@code permanent = true} when the
 * message is now {@code FAILED} (a permanent provider error, the 6th failed attempt, or the
 * reaper's {@code MAX_ATTEMPTS}); {@code false} for a transient failure that will be retried
 * with backoff. Published in the same transaction as the status change (LLD §7.5).
 *
 * @param reasonCode the closed G-2 code (PROBLEM_TYPES §6), present exactly when
 *                   {@code permanent}. A transient failure carries none: its detailed code stays
 *                   in the {@code notification} tables, and {@code invitation} ignores
 *                   {@code permanent = false} events (LLD §3.6)
 */
public record EmailFailed(WeddingId weddingId, EmailMessageId messageId, EmailKind kind, UUID contentRef,
                          Optional<UUID> requestRef, boolean permanent, Optional<EmailFailureCode> reasonCode,
                          Instant occurredAt) {

    public EmailFailed {
        Objects.requireNonNull(reasonCode, "reasonCode");
        if (permanent != reasonCode.isPresent()) {
            throw new IllegalArgumentException("a reason code is present exactly when the failure is permanent");
        }
    }
}
