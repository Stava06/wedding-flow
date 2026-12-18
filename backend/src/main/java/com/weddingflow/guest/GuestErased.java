package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2; PRV-3): a guest's personal data was replaced by placeholders,
 * after {@link GuestErasureStarting}. {@code householdAnonymized} is true when no un-erased
 * member is left, so the household was anonymized too (D-77, D-78): {@code invitation} then
 * revokes the household's link for good (the token columns nulled as retention does) and cancels
 * its queued invitation email in the end phase. From slice
 * 7.5 {@code invitation} also nulls the guest's dietary notes and scrubs the household's RSVP
 * history; {@code seating} holds no guest PII.
 */
public record GuestErased(WeddingId weddingId, HouseholdId householdId, GuestId guestId, boolean householdAnonymized,
                          Instant occurredAt) {
}
