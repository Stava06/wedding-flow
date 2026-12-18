package com.weddingflow.platform.idempotency;

import java.util.regex.Pattern;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;

/**
 * An {@code Idempotency-Key} header value (API.md §A6): 1–255 characters of
 * {@code [A-Za-z0-9._:-]}. The IETF draft defines the header as a Structured Field String, so the
 * quoted form {@code "…"} is accepted too and the quotes are stripped. Anything else → 400
 * {@code validation-failed} at {@code #/header/Idempotency-Key}.
 */
public record IdempotencyKey(String value) {

    public static final String HEADER = "Idempotency-Key";
    static final String POINTER = "#/header/" + HEADER;
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._:-]{1,255}");

    public IdempotencyKey {
        if (value == null || !VALID.matcher(value).matches()) {
            throw FieldErrors.single(POINTER, FieldErrorCode.INVALID_FORMAT,
                    "The Idempotency-Key must be 1-255 characters of A-Z, a-z, 0-9, '.', '_', ':' or '-'.");
        }
    }

    /** D-33: a missing header → 400 with {@code IDEMPOTENCY_KEY_REQUIRED}. */
    public static IdempotencyKey parse(String header) {
        if (header == null || header.isBlank()) {
            throw FieldErrors.named(POINTER, FieldErrorCode.IDEMPOTENCY_KEY_REQUIRED,
                    "The Idempotency-Key header is required.");
        }
        String value = header.strip();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        return new IdempotencyKey(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
