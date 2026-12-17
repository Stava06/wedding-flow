package com.weddingflow.shared;

import java.util.Objects;
import java.util.UUID;

/** Typed id used at module API boundaries and in events (LLD §1.2, §2.1). */
public record MealOptionId(UUID value) {

    public MealOptionId {
        Objects.requireNonNull(value, "value");
    }

    public static MealOptionId of(UUID value) {
        return new MealOptionId(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
