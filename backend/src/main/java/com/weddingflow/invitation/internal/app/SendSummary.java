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

    /**
     * Why an invitation wasn't queued. {@code LINK_UNREADABLE} (D-86): its last email was cancelled
     * because the stored link can't be decrypted, so another send would fail the same way; only a
     * regenerate helps (which clears the state, LLD §5.2).
     */
    public enum SkipReason { REVOKED, LINK_UNREADABLE, NO_CONTACT_EMAIL, ALREADY_SENDING }
}
