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
 *
 * <p>{@code newlyAttending} (D-124): the listed guests whose answer became attending with this
 * submission (no answer or a decline before), so {@code seating} can seat a late attendee with
 * their family. A re-submission that keeps an attending answer doesn't list the guest, so a guest
 * the couple left unseated on purpose isn't seated again. A publication stored before D-124 has
 * no such field and reads as empty.
 */
public record RsvpSubmitted(WeddingId weddingId, InvitationId invitationId, HouseholdId householdId,
                            UUID submissionId, Set<GuestId> guestIds, Instant occurredAt,
                            Set<GuestId> newlyAttending) {

    public RsvpSubmitted {
        Objects.requireNonNull(weddingId, "weddingId");
        guestIds = Set.copyOf(guestIds);
        newlyAttending = newlyAttending == null ? Set.of() : Set.copyOf(newlyAttending);
    }

    /** Without late attendees: nobody's answer became attending. */
    public RsvpSubmitted(WeddingId weddingId, InvitationId invitationId, HouseholdId householdId,
                         UUID submissionId, Set<GuestId> guestIds, Instant occurredAt) {
        this(weddingId, invitationId, householdId, submissionId, guestIds, occurredAt, Set.of());
    }
}
