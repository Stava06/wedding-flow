package com.weddingflow.shared;

/**
 * The closed vocabulary of {@code errors[].code} in a {@code validation-failed} Problem and of
 * {@code ImportRow.errors[].code} (PROBLEM_TYPES §5, UX gap G-2). The SPA translates every one;
 * adding a value is additive, renaming or removing one is breaking (API.md §A15). Bean Validation
 * constraint names are never exposed: {@code platform.web} maps them onto these.
 */
public enum FieldErrorCode {
    REQUIRED,
    TOO_SHORT,
    TOO_LONG,
    TOO_FEW_ITEMS,
    TOO_MANY_ITEMS,
    OUT_OF_RANGE,
    INVALID_FORMAT,
    INVALID_EMAIL,
    INVALID_PHONE,
    INVALID_TIME_ZONE,
    INVALID_CURRENCY,
    INVALID_CHARACTERS,
    UNKNOWN_VALUE,
    UNKNOWN_PROPERTY,
    MALFORMED_BODY,
    DUPLICATE_VALUE,
    DATE_IN_PAST,
    DEADLINE_AFTER_EVENT,
    NEEDS_SEAT_REQUIRED,
    MOVE_TARGET_IS_SOURCE,
    LIMIT_REACHED,
    TOO_MANY_PLUS_ONES,
    /** D-106: only an adult who isn't a plus-one may bring plus-ones. */
    ADULTS_ONLY,
    /** D-116: a built-in relation and a relation type at once; a guest has at most one. */
    MUTUALLY_EXCLUSIVE,
    MEAL_NOT_ACTIVE,
    ONLY_WHEN_ATTENDING,
    VERSION_REQUIRED,
    IDEMPOTENCY_KEY_REQUIRED,
    CONFIRMATION_MISMATCH,
    ALREADY_MEMBER,
    CSV_ENCODING,
    CSV_HEADER,
    CSV_TOO_MANY_ROWS,
    CHECK_VIOLATION
}
