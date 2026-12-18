package com.weddingflow.shared;

import java.time.ZoneId;
import java.util.Objects;

/**
 * Result of {@code WeddingAccess.require} (LLD §2.1): the wedding the request is bound to, the
 * caller and their role, and the wedding's status and time zone as read in the same transaction.
 */
public record WeddingContext(WeddingId weddingId, UserId userId, WeddingRole role, WeddingStatus status,
                             ZoneId zone) {

    public WeddingContext {
        Objects.requireNonNull(weddingId, "weddingId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(zone, "zone");
    }
}
