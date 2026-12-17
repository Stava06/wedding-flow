package com.weddingflow.audit;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Only ids and counts: the type makes free text (and so PII) impossible to put in an entry
 * (LLD §3.7, TM-I10). Keys are short camelCase names such as {@code "householdId"} or
 * {@code "guests"}; counts are non-negative. The maps are copied and sorted by key.
 */
public record AuditDetails(Map<String, UUID> ids, Map<String, Integer> counts) {

    private static final Pattern KEY = Pattern.compile("[a-z][A-Za-z0-9]{0,63}");

    private static final AuditDetails NONE = new AuditDetails(Map.of(), Map.of());

    public AuditDetails {
        ids = copy(ids, "ids");
        counts = copy(counts, "counts");
        counts.forEach((key, count) -> {
            if (count < 0) {
                throw new IllegalArgumentException("count '" + key + "' must not be negative");
            }
        });
    }

    public static AuditDetails none() {
        return NONE;
    }

    public boolean isEmpty() {
        return ids.isEmpty() && counts.isEmpty();
    }

    private static <V> SortedMap<String, V> copy(Map<String, V> source, String name) {
        Objects.requireNonNull(source, name);
        SortedMap<String, V> copy = new TreeMap<>();
        source.forEach((key, value) -> {
            if (key == null || !KEY.matcher(key).matches()) {
                throw new IllegalArgumentException(name + " key must match " + KEY.pattern());
            }
            copy.put(key, Objects.requireNonNull(value, name + " value"));
        });
        return Collections.unmodifiableSortedMap(copy);
    }
}
