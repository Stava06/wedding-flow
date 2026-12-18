package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2, CONCURRENCY §13; D-19): an infant's {@code needsSeat} changed,
 * published after the guest's L4 {@code FOR NO KEY UPDATE}. {@code seating} (slice 7.8) re-checks
 * the table's capacity and may refuse with {@code capacity-exceeded}.
 */
public record GuestSeatRequirementChanged(WeddingId weddingId, GuestId guestId, boolean needsSeat,
                                          Instant occurredAt) {
}
