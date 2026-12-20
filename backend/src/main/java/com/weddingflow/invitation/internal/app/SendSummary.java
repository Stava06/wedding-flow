package com.weddingflow.invitation.internal.app;

import java.util.List;
import java.util.UUID;

/**
 * The result of {@code sendInvitations} (API.md §B6), stored as the idempotency row's body and
 * replayed as is (API.md §A6): ids and reasons only, no PII (TM-I10).
 */
public record SendSummary(UUID requestId, List<UUID> queued, List<Skipped> skipped) {

    public SendSummary {
        queued = List.copyOf(queued);
        skipped = List.copyOf(skipped);
    }

    public record Skipped(UUID invitationId, SkipReason reason) {
    }

    public enum SkipReason { REVOKED, NO_CONTACT_EMAIL, ALREADY_SENDING }
}
