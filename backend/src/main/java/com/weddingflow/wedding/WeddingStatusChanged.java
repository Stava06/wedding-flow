package com.weddingflow.wedding;

import java.time.Instant;

import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingStatus;

/**
 * Durable event (LLD §4.1): a lifecycle transition committed, by the owner's cancellation or the
 * lifecycle job. {@code invitation} (slice 7.4) cancels queued invitation emails on
 * {@code COMPLETED}, {@code CANCELLED} and {@code ARCHIVED}.
 */
public record WeddingStatusChanged(WeddingId weddingId, WeddingStatus from, WeddingStatus to, Instant occurredAt) {
}
