package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2; PRV-3): a guest's personal data was replaced by placeholders.
 * {@code invitation} nulls the guest's dietary notes and scrubs the household's RSVP history
 * (slice 7.5); {@code seating} holds no guest PII.
 */
public record GuestErased(WeddingId weddingId, HouseholdId householdId, GuestId guestId, Instant occurredAt) {
}
