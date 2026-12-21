package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2, CONCURRENCY §13; D-19, D-111): a guest's {@code needsSeat}
 * changed, or the guest became or stopped being an {@link AgeGroup#INFANT}, published after the
 * guest's L4 {@code FOR NO KEY UPDATE}. {@code seating} (slice 7.8) re-checks the table's capacity
 * and may refuse with {@code capacity-exceeded}, and (D-111 amendment, 2026-12-21) re-checks the
 * {@code INFANT_WITHOUT_FAMILY} attention flags at the guest's table in the end phase.
 *
 * @param infant the guest's age group is {@code INFANT} after the change
 */
public record GuestSeatRequirementChanged(WeddingId weddingId, HouseholdId householdId, GuestId guestId,
                                          boolean needsSeat, boolean infant, Instant occurredAt) {
}
