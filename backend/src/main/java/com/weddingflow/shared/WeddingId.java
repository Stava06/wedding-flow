package com.weddingflow.shared;

import java.util.Objects;
import java.util.UUID;

/** Typed id used at module API boundaries and in events (LLD §1.2, §2.1). */
public record WeddingId(UUID value) {

    public WeddingId {
        Objects.requireNonNull(value, "value");
    }

    public static WeddingId of(UUID value) {
        return new WeddingId(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
