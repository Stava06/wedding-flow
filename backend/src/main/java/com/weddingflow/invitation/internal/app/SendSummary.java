package com.weddingflow.invitation.internal.app;

import java.util.List;
import java.util.UUID;

/**
 * The result of {@code sendInvitations} (API.md §B6), stored as the idempotency row's body and
 * replayed as is (API.md §A6): ids and reasons only, no PII (TM-I10). {@code queuedGuests} (D-106):
 * the guests whose personal link was queued; a skipped personal link carries its {@code guestId}
 * and the household invitation's id. A body stored before D-106 has neither (read as empty/null).
 */
public record SendSummary(UUID requestId, List<UUID> queued, List<Skipped> skipped, List<UUID> queuedGuests) {

    public SendSummary {
        queued = List.copyOf(queued);
        skipped = List.copyOf(skipped);
        queuedGuests = queuedGuests == null ? List.of() : List.copyOf(queuedGuests);
    }

    public SendSummary(UUID requestId, List<UUID> queued, List<Skipped> skipped) {
        this(requestId, queued, skipped, List.of());
    }

    /** {@code guestId}: the person of a skipped personal link (D-106); {@code null} for a household link. */
    public record Skipped(UUID invitationId, SkipReason reason, UUID guestId) {

        public Skipped(UUID invitationId, SkipReason reason) {
            this(invitationId, reason, null);
        }
    }

    /**
     * Why an invitation wasn't queued. {@code LINK_UNREADABLE} (D-86): its last email was cancelled
     * because the stored link can't be decrypted, so another send would fail the same way; only a
     * regenerate helps (which clears the state, LLD §5.2). {@code NOT_ELIGIBLE} (D-106, personal
     * links only): the household's switch is off, or the person isn't an un-erased adult who isn't
     * a plus-one. {@code NO_CONTACT_EMAIL} for a personal link: the person has no email address.
     */
    public enum SkipReason { REVOKED, LINK_UNREADABLE, NO_CONTACT_EMAIL, ALREADY_SENDING, NOT_ELIGIBLE }
}
