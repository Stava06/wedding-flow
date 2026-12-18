package com.weddingflow.shared;

import java.util.Objects;
import java.util.UUID;

/** Typed id used at module API boundaries and in events (LLD §1.2, §2.1). */
public record TagId(UUID value) {

    public TagId {
        Objects.requireNonNull(value, "value");
    }

    public static TagId of(UUID value) {
        return new TagId(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
