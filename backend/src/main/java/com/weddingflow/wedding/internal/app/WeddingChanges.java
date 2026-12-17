package com.weddingflow.wedding.internal.app;

import java.util.function.Function;

import com.weddingflow.wedding.internal.domain.WeddingDetails;

/**
 * A merge patch of the wedding details (API.md §A5): every field the patch contained, with its
 * new value ({@code null} clears an optional field). The web layer builds it from the request.
 */
public record WeddingChanges(Function<WeddingDetails, WeddingDetails> apply, long version) {
}
