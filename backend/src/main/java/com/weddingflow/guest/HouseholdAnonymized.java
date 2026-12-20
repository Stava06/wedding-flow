package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2; D-77, D-78, D-80, D-83): the household was just anonymized because
 * no un-erased member is left, after an erasure, a deletion or a move out. Published under L3, after
 * {@link GuestErasureStarting}, {@link GuestDeletionStarting} or {@link GuestHouseholdChanged} made
 * {@code invitation} take L2 on the household's invitation: {@code invitation} revokes the link for
 * good (the token columns nulled as retention does) and cancels its queued invitation email in the
 * end phase.
 */
public record HouseholdAnonymized(WeddingId weddingId, HouseholdId householdId, Instant occurredAt) {
}
