package com.weddingflow.guest;

import java.time.Instant;
import java.util.List;

import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2; D-80): published <b>first</b> by {@code deleteGuest} and
 * {@code bulkDeleteGuests}, before {@code guest} takes L3, and only when the deletion may leave a
 * household with erased members and no un-erased one. {@code invitation} takes L2 on those
 * households' invitations at once (ascending id), so that revoking a link after the deletion
 * ({@link HouseholdAnonymized}) keeps the lock order L2 → L3 → L4.
 */
public record GuestDeletionStarting(WeddingId weddingId, List<HouseholdId> householdIds, Instant occurredAt) {

    public GuestDeletionStarting {
        householdIds = List.copyOf(householdIds);
    }
}
