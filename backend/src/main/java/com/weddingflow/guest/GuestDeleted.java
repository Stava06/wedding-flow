package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2, CONCURRENCY §7; GST-9): published after the guest row is locked
 * (L4 {@code FOR UPDATE}) and before it is deleted. {@code invitation} deletes the guest's answer
 * (L5, slice 7.5) and {@code seating} its seat (L7, slice 7.8), so a deleted guest never leaves an
 * answer or a seat behind.
 */
public record GuestDeleted(WeddingId weddingId, HouseholdId householdId, GuestId guestId, Reason reason,
                           Instant occurredAt) {

    public enum Reason { COUPLE, PLUS_ONE_REMOVED, HOUSEHOLD_DELETED }
}
