package com.weddingflow.guest;

import java.time.Instant;

import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2, CONCURRENCY §7; D-35): published <b>first</b>, before
 * {@code guest} locks anything. {@code invitation} takes L2 on the household's invitation at once
 * and deletes it (and cancels its queued mail) in the end-of-transaction phase.
 */
public record HouseholdDeleted(WeddingId weddingId, HouseholdId householdId, Instant occurredAt) {

    /** End-of-transaction order of {@code invitation}'s deletion (LLD §4.2). */
    public static final int INVITATION_END_PHASE_ORDER = 1;
}
