package com.weddingflow.shared;

import java.util.Objects;
import java.util.UUID;

/** Typed id used at module API boundaries and in events (LLD §1.2, §2.1). */
public record WorkspaceId(UUID value) {

    public WorkspaceId {
        Objects.requireNonNull(value, "value");
    }

    public static WorkspaceId of(UUID value) {
        return new WorkspaceId(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
