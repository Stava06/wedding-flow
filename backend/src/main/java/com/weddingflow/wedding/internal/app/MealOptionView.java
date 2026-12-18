package com.weddingflow.wedding.internal.app;

import java.util.UUID;

import com.weddingflow.wedding.internal.domain.MealOption;

/** API.md §B3 {@code MealOption}. */
public record MealOptionView(UUID id, String name, int sortOrder, boolean retired, long version) {

    static MealOptionView of(MealOption option) {
        return new MealOptionView(option.id(), option.name(), option.sortOrder(), option.retired(), option.version());
    }
}
