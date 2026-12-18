package com.weddingflow.guest.internal.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The guest-list facet filters (API.md §B4, LLD §3.3) as one id-set predicate: either "only
 * these ids" ({@code include}) or "every id except these" ({@code exclude}). Values of one filter
 * parameter combine with OR (any of), different parameters with AND (API.md §A3). Keeping the
 * result in one of the two shapes means the list query needs only {@code id = ANY(:include)} or
 * {@code id <> ALL(:exclude)}, never the full id set of the wedding.
 */
public record FacetSelection(boolean include, Set<UUID> ids) {

    /** No filter: every guest (exclude nobody). */
    public static final FacetSelection ALL = new FacetSelection(false, Set.of());
    /** Matches nobody. */
    public static final FacetSelection NONE = new FacetSelection(true, Set.of());

    public FacetSelection {
        ids = Set.copyOf(ids);
    }

    public static FacetSelection only(Set<UUID> ids) {
        return new FacetSelection(true, ids);
    }

    public static FacetSelection allExcept(Set<UUID> ids) {
        return new FacetSelection(false, ids);
    }

    /** OR of the values of one filter parameter; an empty list means the parameter is absent. */
    public static FacetSelection anyOf(List<FacetSelection> values) {
        if (values.isEmpty()) {
            return ALL;
        }
        FacetSelection result = NONE;
        for (FacetSelection value : values) {
            result = result.or(value);
        }
        return result;
    }

    public FacetSelection or(FacetSelection other) {
        if (include && other.include) {
            return only(union(ids, other.ids));
        }
        if (!include && !other.include) {
            return allExcept(intersection(ids, other.ids));
        }
        FacetSelection inc = include ? this : other;
        FacetSelection exc = include ? other : this;
        return allExcept(difference(exc.ids, inc.ids));
    }

    public FacetSelection and(FacetSelection other) {
        if (include && other.include) {
            return only(intersection(ids, other.ids));
        }
        if (!include && !other.include) {
            return allExcept(union(ids, other.ids));
        }
        FacetSelection inc = include ? this : other;
        FacetSelection exc = include ? other : this;
        return only(difference(inc.ids, exc.ids));
    }

    public boolean matches(UUID id) {
        return include == ids.contains(id);
    }

    private static Set<UUID> union(Set<UUID> a, Set<UUID> b) {
        Set<UUID> out = new HashSet<>(a);
        out.addAll(b);
        return out;
    }

    private static Set<UUID> intersection(Set<UUID> a, Set<UUID> b) {
        Set<UUID> out = new HashSet<>(a);
        out.retainAll(b);
        return out;
    }

    private static Set<UUID> difference(Set<UUID> a, Set<UUID> b) {
        Set<UUID> out = new HashSet<>(a);
        out.removeAll(b);
        return out;
    }
}
