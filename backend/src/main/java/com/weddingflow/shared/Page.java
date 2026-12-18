package com.weddingflow.shared;

import java.util.List;
import java.util.Objects;

/**
 * One page of an offset-paginated list (API.md §A3, LLD §2.1): the items, the 0-based page
 * number, the page size and the total number of items that match.
 */
public record Page<T>(List<T> items, int page, int size, long totalItems) {

    public Page {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (page < 0 || size < 1 || totalItems < 0) {
            throw new IllegalArgumentException("invalid page");
        }
    }
}
