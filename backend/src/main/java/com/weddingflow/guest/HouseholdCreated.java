package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2; INV-1, D-34): published right after a household row is
 * inserted. {@code invitation} inserts the household's one invitation, with a new token, in the
 * same transaction.
 */
public record HouseholdCreated(WeddingId weddingId, HouseholdId householdId, Instant occurredAt) {
}
