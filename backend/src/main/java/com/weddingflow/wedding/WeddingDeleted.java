package com.weddingflow.wedding;

import java.time.Instant;
import java.util.Optional;

import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2, §6.7; WED-6, D-28): published after {@code wedding} has locked
 * the wedding row (L1 {@code FOR UPDATE}) and before its own rows are deleted. Each module that
 * owns rows of the wedding deletes them in a plain {@code @EventListener} (immediately for its
 * upward locks, in the end-of-transaction phase for deletes below, D-35). {@code wedding}'s own
 * end-phase action (order 3) runs after the listeners'.
 */
public record WeddingDeleted(WeddingId weddingId, Optional<UserId> deletedBy, Instant occurredAt) {

    /** End-of-transaction order of {@code wedding}'s own action: after {@code invitation} (1) and {@code seating} (2). */
    public static final int WEDDING_END_PHASE_ORDER = 3;
}
