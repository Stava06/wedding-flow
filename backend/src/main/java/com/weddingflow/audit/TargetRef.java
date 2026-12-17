package com.weddingflow.audit;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The object an action applied to (LLD §3.7): a type name such as {@code "WEDDING_MEMBER"} or
 * {@code "GUEST"} and its id. The type is an upper-case identifier, never free text.
 */
public record TargetRef(String type, UUID id) {

    private static final Pattern TYPE = Pattern.compile("[A-Z][A-Z_]{0,63}");

    public TargetRef {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(id, "id");
        if (!TYPE.matcher(type).matches()) {
            throw new IllegalArgumentException("type must match " + TYPE.pattern());
        }
    }
}
