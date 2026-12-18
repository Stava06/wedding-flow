package com.weddingflow.guest.internal.domain;

import java.util.regex.Pattern;

import com.weddingflow.guest.AgeGroup;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.TextInput;

/**
 * Field rules of API.md §A4 and §B4 for households, guests and tags, applied after the A4 string
 * normalization (trimmed, NFC, no control characters except a line feed in {@code notes}). Limits
 * repeat the DB CHECKs (DATABASE_DESIGN §4.3), so a {@code 23514} can only mean a bug. Each method
 * returns the normalized value (or {@code null}) and records any problem in {@code errors} under
 * the given JSON pointer, with the closed codes of PROBLEM_TYPES §5.
 */
public final class Fields {

    public static final int NAME_MAX = 100;
    public static final int HOUSEHOLD_NAME_MAX = 200;
    public static final int NOTES_MAX = 2000;
    public static final int EMAIL_MAX = 320;
    public static final int TAG_NAME_MAX = 50;
    public static final int ALLOWANCE_MAX = 10;

    /** E.164 (GST-1, API.md §A4). */
    public static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{1,14}");
    /** One {@code @}, a dotted domain, no whitespace or list separators (API.md §A4). */
    private static final Pattern EMAIL = Pattern.compile("[^@\\s<>,;\"]+@[^@\\s<>,;\"]+\\.[^@\\s<>,;\".]+");

    private Fields() {
    }

    /** A required single-line text: missing or blank → {@code REQUIRED}. */
    public static String required(String raw, String pointer, int max, FieldErrors errors) {
        String value = TextInput.normalize(raw);
        if (value == null || value.isEmpty()) {
            errors.add(pointer, FieldErrorCode.REQUIRED);
            return null;
        }
        return checked(value, pointer, max, false, errors);
    }

    /** An optional text: blank becomes {@code null}. */
    public static String optional(String raw, String pointer, int max, boolean multiline, FieldErrors errors) {
        String value = TextInput.normalize(raw);
        if (value == null || value.isEmpty()) {
            return null;
        }
        return checked(value, pointer, max, multiline, errors);
    }

    /**
     * A tag name: required, at most {@value #TAG_NAME_MAX} characters, and no {@code ;} (D-73):
     * {@code ;} separates tags in the CSV {@code tags} column, so a name containing it couldn't
     * survive an export and re-import. Reported as {@code INVALID_CHARACTERS}.
     */
    public static String tagName(String raw, String pointer, FieldErrors errors) {
        String name = required(raw, pointer, TAG_NAME_MAX, errors);
        if (name != null && name.indexOf(TAG_SEPARATOR) >= 0) {
            errors.add(pointer, FieldErrorCode.INVALID_CHARACTERS);
            return null;
        }
        return name;
    }

    /** The separator of the CSV {@code tags} column (API.md §B5), forbidden in tag names (D-73). */
    public static final char TAG_SEPARATOR = ';';

    public static String email(String raw, String pointer, FieldErrors errors) {
        String value = TextInput.normalize(raw);
        if (value == null || value.isEmpty()) {
            return null;
        }
        if (value.length() > EMAIL_MAX || TextInput.hasForbiddenControlCharacters(value, false)
                || !EMAIL.matcher(value).matches()) {
            errors.add(pointer, FieldErrorCode.INVALID_EMAIL);
            return null;
        }
        return value;
    }

    public static String phone(String raw, String pointer, FieldErrors errors) {
        String value = TextInput.normalize(raw);
        if (value == null || value.isEmpty()) {
            return null;
        }
        if (!E164.matcher(value).matches()) {
            errors.add(pointer, FieldErrorCode.INVALID_PHONE);
            return null;
        }
        return value;
    }

    public static int allowance(Integer raw, String pointer, FieldErrors errors) {
        if (raw == null) {
            return 0;
        }
        if (raw < 0 || raw > ALLOWANCE_MAX) {
            errors.add(pointer, FieldErrorCode.OUT_OF_RANGE);
            return 0;
        }
        return raw;
    }

    /** D-19: {@code needsSeat} omitted → {@code true}, except infants → {@code false}; {@code false} only for infants. */
    public static boolean needsSeat(AgeGroup ageGroup, Boolean raw, String pointer,
                                    FieldErrors errors) {
        boolean infant = ageGroup == AgeGroup.INFANT;
        if (raw == null) {
            return !infant;
        }
        if (!raw && !infant) {
            errors.add(pointer, FieldErrorCode.NEEDS_SEAT_REQUIRED);
            return true;
        }
        return raw;
    }

    private static String checked(String value, String pointer, int max, boolean multiline, FieldErrors errors) {
        if (value.codePointCount(0, value.length()) > max) {
            errors.add(pointer, FieldErrorCode.TOO_LONG);
            return null;
        }
        if (TextInput.hasForbiddenControlCharacters(value, multiline)) {
            errors.add(pointer, FieldErrorCode.INVALID_CHARACTERS);
            return null;
        }
        return value;
    }
}
