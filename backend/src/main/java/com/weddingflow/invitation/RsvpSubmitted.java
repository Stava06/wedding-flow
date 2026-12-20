package com.weddingflow.invitation;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.InvitationId;
import com.weddingflow.shared.WeddingId;

/**
 * Durable event (LLD §3.4, §4.1; D-15): a household's RSVP was saved. Published in the RSVP's
 * transaction (CONCURRENCY §5 step 9); {@code guestIds} are the members whose answer the
 * submission wrote. {@code seating} reconciles its attention flags from current state (slice 7.8,
 * CONCURRENCY §6), so duplicate or out-of-order deliveries converge. Ids only (R10).
 */
public record RsvpSubmitted(WeddingId weddingId, InvitationId invitationId, HouseholdId householdId,
                            UUID submissionId, Set<GuestId> guestIds, Instant occurredAt) {

    public RsvpSubmitted {
        Objects.requireNonNull(weddingId, "weddingId");
        guestIds = Set.copyOf(guestIds);
    }
}
