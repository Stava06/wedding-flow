package com.weddingflow.guest.internal.web;

import java.net.URI;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.weddingflow.guest.internal.app.PageRequest;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestSort;
import com.weddingflow.guest.internal.persistence.GuestSql.HouseholdSort;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;

/** Query-parameter and response helpers of the guest controllers (API.md §A3). */
final class WebParams {

    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 100;

    private static final Map<String, HouseholdSort[]> HOUSEHOLD_SORTS = Map.of(
            "displayName", new HouseholdSort[] {HouseholdSort.DISPLAY_NAME_ASC, HouseholdSort.DISPLAY_NAME_DESC},
            "createdAt", new HouseholdSort[] {HouseholdSort.CREATED_AT_ASC, HouseholdSort.CREATED_AT_DESC});

    private static final Map<String, GuestSort[]> GUEST_SORTS = Map.of(
            "lastName", new GuestSort[] {GuestSort.LAST_NAME_ASC, GuestSort.LAST_NAME_DESC},
            "firstName", new GuestSort[] {GuestSort.FIRST_NAME_ASC, GuestSort.FIRST_NAME_DESC},
            "householdName", new GuestSort[] {GuestSort.HOUSEHOLD_NAME_ASC, GuestSort.HOUSEHOLD_NAME_DESC},
            "createdAt", new GuestSort[] {GuestSort.CREATED_AT_ASC, GuestSort.CREATED_AT_DESC});

    private WebParams() {
    }

    static PageRequest page(Integer page, Integer size) {
        int p = page == null ? 0 : page;
        int s = size == null ? DEFAULT_SIZE : size;
        if (p < 0) {
            throw FieldErrors.single("#/query/page", FieldErrorCode.OUT_OF_RANGE, "page must be 0 or more.");
        }
        if (s < 1 || s > MAX_SIZE) {
            throw FieldErrors.single("#/query/size", FieldErrorCode.OUT_OF_RANGE, "size must be between 1 and 100.");
        }
        return new PageRequest(p, s);
    }

    static HouseholdSort householdSort(String raw) {
        return sort(raw, "displayName", HOUSEHOLD_SORTS);
    }

    static GuestSort guestSort(String raw) {
        return sort(raw, "lastName", GUEST_SORTS);
    }

    /** {@code sort=<field>[,asc|desc]} (Spring Data syntax, one field); unknown → 400 {@code UNKNOWN_VALUE}. */
    private static <S> S sort(String raw, String defaultField, Map<String, S[]> allowed) {
        if (raw == null || raw.isBlank()) {
            return allowed.get(defaultField)[0];
        }
        String[] parts = raw.split(",", -1);
        S[] options = allowed.get(parts[0].strip());
        if (options == null || parts.length > 2) {
            throw FieldErrors.single("#/query/sort", FieldErrorCode.UNKNOWN_VALUE, "Unknown sort.");
        }
        if (parts.length == 1 || parts[1].strip().equalsIgnoreCase("asc")) {
            return options[0];
        }
        if (parts[1].strip().equalsIgnoreCase("desc")) {
            return options[1];
        }
        throw FieldErrors.single("#/query/sort", FieldErrorCode.UNKNOWN_VALUE, "Unknown sort direction.");
    }

    static <T> Set<T> set(Collection<T> values) {
        return values == null ? Set.of() : new HashSet<>(values);
    }

    static <E extends Enum<E>> Set<String> names(List<E> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        Set<String> names = new HashSet<>();
        EnumSet.copyOf(values).forEach(v -> names.add(v.name()));
        return names;
    }

    /** {@code version} is required on every versioned command (API.md §A5). */
    static long version(Long version, String pointer) {
        if (version == null) {
            throw FieldErrors.named(pointer, FieldErrorCode.VERSION_REQUIRED, "The request must contain the version.");
        }
        return version;
    }

    static <T> T required(T value, String pointer) {
        if (value == null) {
            throw FieldErrors.single(pointer, FieldErrorCode.REQUIRED, "Required.");
        }
        return value;
    }

    /** {@code Location} of a created resource: {@code …/<collection>/{id}}. */
    static URI location(UUID weddingId, String collection, UUID id) {
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/weddings/{weddingId}/" + collection + "/{id}")
                .buildAndExpand(weddingId, id).toUri();
    }

}
