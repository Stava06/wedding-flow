package com.weddingflow.shared;

import java.util.Objects;
import java.util.UUID;

/** Typed id used at module API boundaries and in events (LLD §1.2, §2.1). */
public record HouseholdId(UUID value) {

    public HouseholdId {
        Objects.requireNonNull(value, "value");
    }

    public static HouseholdId of(UUID value) {
        return new HouseholdId(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
