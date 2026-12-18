package com.weddingflow.shared;

import java.util.Objects;
import java.util.UUID;

/** Typed id used at module API boundaries and in events (LLD §1.2, §2.1). */
public record GuestId(UUID value) {

    public GuestId {
        Objects.requireNonNull(value, "value");
    }

    public static GuestId of(UUID value) {
        return new GuestId(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
