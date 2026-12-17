package com.weddingflow.wedding;

import java.time.Instant;
import java.util.Optional;

import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;

/**
 * Durable event (LLD §4.1): someone joined a wedding, changed role or left. No consumer in the
 * MVP (NTF-3 later). {@code role} is empty for {@link Change#REMOVED}.
 */
public record MembershipChanged(WeddingId weddingId, UserId userId, Optional<WeddingRole> role, Change change,
                                Instant occurredAt) {

    public enum Change { ADDED, ROLE_CHANGED, REMOVED }
}
