package com.weddingflow.guest.internal.domain;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.TextInput;

/**
 * The name search {@code q} of {@code searchGuests} and {@code searchHouseholds} (API.md §A3,
 * G-4, D-66): 2–100 characters after the §A4 normalization, matched as a substring of the
 * normalized name key (GST-6), so "Leví" finds "Levi". It arrives in a POST body, never in a URL.
 */
public record SearchTerm(String key) {

    public static final int MIN = 2;
    public static final int MAX = 100;

    /** Validates the raw body value; problems are reported under {@code /q}. */
    public static SearchTerm of(String raw) {
        String value = TextInput.normalize(raw);
        if (value == null || value.isEmpty()) {
            throw FieldErrors.single("/q", FieldErrorCode.REQUIRED, "A search term is required.");
        }
        if (TextInput.hasForbiddenControlCharacters(value, false)) {
            throw FieldErrors.single("/q", FieldErrorCode.INVALID_CHARACTERS,
                    "The search term contains control characters.");
        }
        int length = value.codePointCount(0, value.length());
        if (length > MAX) {
            throw FieldErrors.single("/q", FieldErrorCode.TOO_LONG, "The search term is too long.");
        }
        String key = NormalizedKeys.text(value);
        if (length < MIN || key.codePointCount(0, key.length()) < MIN) {
            throw FieldErrors.single("/q", FieldErrorCode.TOO_SHORT, "The search term is too short.");
        }
        return new SearchTerm(key);
    }

    /** {@code true} when {@code text}'s normalized form contains this term. */
    public boolean matches(String text) {
        String normalized = NormalizedKeys.text(text);
        return normalized != null && normalized.contains(key);
    }
}
