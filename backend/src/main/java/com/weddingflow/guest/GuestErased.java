package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2; PRV-3): a guest's personal data was replaced by placeholders,
 * after {@link GuestErasureStarting}. {@code householdAnonymized} means "no un-erased member is
 * left", so the household is anonymized (D-77, D-78). It is true even when the household was
 * already anonymized before this erasure: it reports the household's state, not a change.
 * {@link HouseholdAnonymized}, published just before this event, fires only on the actual change
 * and is what revokes the link; nothing should revoke on this flag. From slice 7.5
 * {@code invitation} also nulls the guest's dietary notes and scrubs the household's RSVP
 * history on this event; {@code seating} holds no guest PII.
 */
public record GuestErased(WeddingId weddingId, HouseholdId householdId, GuestId guestId, boolean householdAnonymized,
                          Instant occurredAt) {
}
