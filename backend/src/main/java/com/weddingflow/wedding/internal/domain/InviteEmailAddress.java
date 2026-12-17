package com.weddingflow.wedding.internal.domain;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import com.weddingflow.shared.TextInput;

/**
 * The address a co-owner invite goes to (API.md §A4: at most 320 characters, one {@code @}, a
 * dotted domain; no full RFC 5322 parsing). Stored lower-cased; acceptance compares it with the
 * signed-in user's verified email, case-insensitively (D-26).
 */
public final class InviteEmailAddress {

    private static final Pattern SHAPE = Pattern.compile("[^@\\s<>,;\"]+@[^@\\s<>,;\"]+\\.[^@\\s<>,;\".]+");

    private InviteEmailAddress() {
    }

    public static Optional<String> normalize(String raw) {
        String value = TextInput.normalize(raw);
        if (value == null || value.length() > 320 || TextInput.hasForbiddenControlCharacters(value, false)
                || !SHAPE.matcher(value).matches()) {
            return Optional.empty();
        }
        return Optional.of(value.toLowerCase(Locale.ROOT));
    }
}
