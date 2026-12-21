package com.weddingflow.seating.internal.domain;

import java.util.Objects;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.TextInput;

/**
 * A table's editable fields, validated (API.md §B9, DATABASE_DESIGN §4.5). {@code name} is the
 * couple's custom name, or {@code null} for an automatic one (D-97): the name then follows the
 * groups seated at the table and is computed when the table is read ({@link TableNames}).
 */
public record TableFields(String name, int capacity, TableShape shape, int posX, int posY, boolean coupleTable,
                          int rotation) {

    /** Degrees clockwise about the shape's centre, 0–359 (D-108). */
    public static final int ROTATION_MAX = 359;

    public TableFields {
        Objects.requireNonNull(shape, "shape");
    }

    /**
     * Validates raw input. A {@code null} name means automatic; a blank one is {@code REQUIRED}
     * (send {@code null} to reset). {@code null} for another required value is {@code REQUIRED}.
     * Every problem is collected under its JSON pointer and thrown at once (400
     * {@code validation-failed}). {@code rotation} is 0–359 (D-108); a round table keeps its angle
     * (the SPA draws it unrotated).
     */
    public static TableFields of(String rawName, Integer capacity, TableShape shape, Integer posX, Integer posY,
                                 boolean coupleTable, Integer rotation) {
        FieldErrors errors = new FieldErrors();
        TableFields fields = of(rawName, capacity, shape, posX, posY, coupleTable, rotation, "", errors);
        errors.throwIfAny();
        return fields;
    }

    /**
     * As {@link #of(String, Integer, TableShape, Integer, Integer, boolean, Integer)}, collecting the problems
     * under {@code prefix} (for example {@code /tables/3}) instead of throwing; {@code null} when
     * the input is invalid. For requests that carry several tables (the restore, D-110).
     */
    public static TableFields of(String rawName, Integer capacity, TableShape shape, Integer posX, Integer posY,
                                 boolean coupleTable, Integer rotation, String prefix, FieldErrors errors) {
        int before = errors.items().size();
        String name = rawName == null ? null : TextInput.normalize(rawName);
        if (rawName != null) {
            if (name == null || name.isEmpty()) {
                errors.add(prefix + "/name", FieldErrorCode.REQUIRED);
            } else if (name.codePointCount(0, name.length()) > SeatingTable.NAME_MAX) {
                errors.add(prefix + "/name", FieldErrorCode.TOO_LONG);
            } else if (TextInput.hasForbiddenControlCharacters(name, false)) {
                errors.add(prefix + "/name", FieldErrorCode.INVALID_CHARACTERS);
            }
        }
        checkCapacity(capacity, prefix + "/capacity", errors);
        if (shape == null) {
            errors.add(prefix + "/shape", FieldErrorCode.REQUIRED);
        }
        checkPosition(posX, prefix + "/posX", errors);
        checkPosition(posY, prefix + "/posY", errors);
        checkRotation(rotation, prefix + "/rotation", errors);
        return errors.items().size() > before ? null
                : new TableFields(name, capacity, shape, posX, posY, coupleTable, rotation);
    }

    /** {@code number} 1–9999 (D-98). */
    public static void checkNumber(Integer number, String pointer, FieldErrors errors) {
        if (number == null) {
            errors.add(pointer, FieldErrorCode.REQUIRED);
        } else if (number < SeatingTable.NUMBER_MIN || number > SeatingTable.NUMBER_MAX) {
            errors.add(pointer, FieldErrorCode.OUT_OF_RANGE);
        }
    }

    public static void checkCapacity(Integer capacity, String pointer, FieldErrors errors) {
        if (capacity == null) {
            errors.add(pointer, FieldErrorCode.REQUIRED);
        } else if (capacity < SeatingTable.CAPACITY_MIN || capacity > SeatingTable.CAPACITY_MAX) {
            errors.add(pointer, FieldErrorCode.OUT_OF_RANGE);
        }
    }

    public static void checkPosition(Integer value, String pointer, FieldErrors errors) {
        if (value == null) {
            errors.add(pointer, FieldErrorCode.REQUIRED);
        } else if (Math.abs((long) value) > SeatingTable.POSITION_LIMIT) {
            errors.add(pointer, FieldErrorCode.OUT_OF_RANGE);
        }
    }

    /** {@code rotation} 0–359 (D-108): a whole number of degrees, never normalized silently. */
    public static void checkRotation(Integer value, String pointer, FieldErrors errors) {
        if (value == null) {
            errors.add(pointer, FieldErrorCode.REQUIRED);
        } else if (value < 0 || value > ROTATION_MAX) {
            errors.add(pointer, FieldErrorCode.OUT_OF_RANGE);
        }
    }

    public boolean automaticName() {
        return name == null;
    }
}
