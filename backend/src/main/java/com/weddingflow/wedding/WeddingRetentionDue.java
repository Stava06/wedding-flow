package com.weddingflow.wedding;

import java.time.Instant;
import java.time.LocalDate;

import com.weddingflow.shared.WeddingId;

/**
 * Durable event (LLD §4.1, §6.9; PRV-2, D-11, D-23): the wedding's guest PII is due for
 * anonymization. Published at most once per wedding. Consumers ({@code guest}, {@code invitation})
 * arrive with their slices.
 */
public record WeddingRetentionDue(WeddingId weddingId, LocalDate anchorDate, Instant occurredAt) {
}
