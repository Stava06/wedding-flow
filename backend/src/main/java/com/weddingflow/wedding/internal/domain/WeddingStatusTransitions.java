package com.weddingflow.wedding.internal.domain;

import java.util.Set;

import com.weddingflow.shared.WeddingStatus;

/**
 * Legal lifecycle transitions (LLD §5.1, WED-3, D-23): {@code PLANNING → COMPLETED → ARCHIVED}
 * and {@code PLANNING → CANCELLED}; nothing else, and no way back. Deletion is not a state.
 */
public final class WeddingStatusTransitions {

    private WeddingStatusTransitions() {
    }

    public static boolean isAllowed(WeddingStatus from, WeddingStatus to) {
        return switch (from) {
            case PLANNING -> Set.of(WeddingStatus.COMPLETED, WeddingStatus.CANCELLED).contains(to);
            case COMPLETED -> to == WeddingStatus.ARCHIVED;
            case ARCHIVED, CANCELLED -> false;
        };
    }
}
