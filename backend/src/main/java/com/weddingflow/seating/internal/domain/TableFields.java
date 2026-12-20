package com.weddingflow.seating.internal.domain;

import java.util.Objects;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.TextInput;

/** A table's editable fields, validated (API.md §B9, DATABASE_DESIGN §4.5). */
public record TableFields(String name, int capacity, TableShape shape, int posX, int posY) {

    public TableFields {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(shape, "shape");
    }

    /**
     * Validates raw input; {@code null} for a required value is {@code REQUIRED}. Every problem is
     * collected under its JSON pointer and thrown at once (400 {@code validation-failed}).
     */
    public static TableFields of(String rawName, Integer capacity, TableShape shape, Integer posX, Integer posY) {
        FieldErrors errors = new FieldErrors();
        String name = TextInput.normalize(rawName);
        if (name == null || name.isEmpty()) {
            errors.add("/name", FieldErrorCode.REQUIRED);
        } else if (name.codePointCount(0, name.length()) > SeatingTable.NAME_MAX) {
            errors.add("/name", FieldErrorCode.TOO_LONG);
        } else if (TextInput.hasForbiddenControlCharacters(name, false)) {
            errors.add("/name", FieldErrorCode.INVALID_CHARACTERS);
        }
        if (capacity == null) {
            errors.add("/capacity", FieldErrorCode.REQUIRED);
        } else if (capacity < SeatingTable.CAPACITY_MIN || capacity > SeatingTable.CAPACITY_MAX) {
            errors.add("/capacity", FieldErrorCode.OUT_OF_RANGE);
        }
        if (shape == null) {
            errors.add("/shape", FieldErrorCode.REQUIRED);
        }
        checkPosition(posX, "/posX", errors);
        checkPosition(posY, "/posY", errors);
        errors.throwIfAny();
        return new TableFields(name, capacity, shape, posX, posY);
    }

    private static void checkPosition(Integer value, String pointer, FieldErrors errors) {
        if (value == null) {
            errors.add(pointer, FieldErrorCode.REQUIRED);
        } else if (Math.abs((long) value) > SeatingTable.POSITION_LIMIT) {
            errors.add(pointer, FieldErrorCode.OUT_OF_RANGE);
        }
    }
}
