package com.weddingflow.platform.web;

import java.util.Objects;
import java.util.Set;

/**
 * A parsed JSON Merge Patch (RFC 7396, API.md §A5): the typed body plus the names of the members
 * that were present. A present member whose value is {@code null} clears an optional field; an
 * absent member leaves the field unchanged. Records alone can't tell the two apart.
 */
public record MergePatch<T>(T body, Set<String> present) {

    public MergePatch {
        Objects.requireNonNull(body, "body");
        present = Set.copyOf(present);
    }

    public boolean has(String member) {
        return present.contains(member);
    }
}
