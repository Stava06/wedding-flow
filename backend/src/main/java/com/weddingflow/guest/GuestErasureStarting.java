package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2; PRV-3, D-77): published <b>first</b> by {@code eraseGuest},
 * before {@code guest} takes L3 on the household. {@code invitation} takes L2 on the household's
 * invitation at once, so that revoking the link when the household turns out to have no other
 * member ({@link GuestErased#householdAnonymized()}) keeps the lock order L2 → L3 → L4.
 */
public record GuestErasureStarting(WeddingId weddingId, HouseholdId householdId, GuestId guestId,
                                   Instant occurredAt) {
}
