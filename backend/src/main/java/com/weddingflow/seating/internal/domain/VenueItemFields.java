package com.weddingflow.seating.internal.domain;

import java.util.Objects;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.TextInput;

/**
 * A venue item's editable fields, validated (API.md §B9, DATABASE_DESIGN §4.5). {@code label} is
 * optional; {@code rotation} is 0–359 degrees clockwise about the centre (D-108).
 */
public record VenueItemFields(VenueItemKind kind, String label, int posX, int posY, int width, int height,
                              int rotation) {

    public static final int LABEL_MAX = 50;
    public static final int SIZE_MIN = 10;
    public static final int SIZE_MAX = 5_000;

    public VenueItemFields {
        Objects.requireNonNull(kind, "kind");
    }

    public static VenueItemFields of(VenueItemKind kind, String rawLabel, Integer posX, Integer posY, Integer width,
                                     Integer height, Integer rotation) {
        FieldErrors errors = new FieldErrors();
        if (kind == null) {
            errors.add("/kind", FieldErrorCode.REQUIRED);
        }
        String label = rawLabel == null ? null : TextInput.normalize(rawLabel);
        if (label != null && label.isEmpty()) {
            label = null;   // a blank label is no label
        }
        if (label != null) {
            if (label.codePointCount(0, label.length()) > LABEL_MAX) {
                errors.add("/label", FieldErrorCode.TOO_LONG);
            } else if (TextInput.hasForbiddenControlCharacters(label, false)) {
                errors.add("/label", FieldErrorCode.INVALID_CHARACTERS);
            }
        }
        TableFields.checkPosition(posX, "/posX", errors);
        TableFields.checkPosition(posY, "/posY", errors);
        checkSize(width, "/width", errors);
        checkSize(height, "/height", errors);
        TableFields.checkRotation(rotation, "/rotation", errors);
        errors.throwIfAny();
        return new VenueItemFields(kind, label, posX, posY, width, height, rotation);
    }

    private static void checkSize(Integer value, String pointer, FieldErrors errors) {
        if (value == null) {
            errors.add(pointer, FieldErrorCode.REQUIRED);
        } else if (value < SIZE_MIN || value > SIZE_MAX) {
            errors.add(pointer, FieldErrorCode.OUT_OF_RANGE);
        }
    }
}
