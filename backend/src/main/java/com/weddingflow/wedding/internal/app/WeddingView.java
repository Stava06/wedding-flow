package com.weddingflow.wedding.internal.app;

import java.time.Instant;
import java.util.UUID;

import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.internal.domain.Wedding;
import com.weddingflow.wedding.internal.domain.WeddingDetails;

/** A wedding as the caller sees it, with their role (API.md §B3 {@code Wedding}). */
public record WeddingView(UUID id, WeddingDetails details, WeddingStatus status, Instant completedAt,
                          Instant archivedAt, Instant cancelledAt, WeddingRole myRole, long version,
                          Instant createdAt, Instant updatedAt) {

    static WeddingView of(Wedding wedding, WeddingRole role) {
        return new WeddingView(wedding.id(), wedding.details(), wedding.status(), wedding.completedAt(),
                wedding.archivedAt(), wedding.cancelledAt(), role, wedding.version(), wedding.createdAt(),
                wedding.updatedAt());
    }
}
