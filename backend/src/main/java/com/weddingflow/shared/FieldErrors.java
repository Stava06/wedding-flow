package com.weddingflow.shared;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Builds 400 {@code validation-failed} Problems with {@code errors[] = {pointer, code, detail}}
 * (API.md §A4), codes from {@link FieldErrorCode} only (PROBLEM_TYPES §5). Collect several with
 * {@link #add} and {@link #throwIfAny}, or throw one with {@link #single}.
 */
public final class FieldErrors {

    private static final String DETAIL = "The request is invalid.";

    private final List<Map<String, Object>> errors = new ArrayList<>();

    public FieldErrors add(String pointer, FieldErrorCode code) {
        errors.add(item(pointer, code, "Invalid value."));
        return this;
    }

    public boolean isEmpty() {
        return errors.isEmpty();
    }

    /** The collected {@code {pointer, code, detail}} items, in order (the CSV import reports them per row). */
    public List<Map<String, Object>> items() {
        return List.copyOf(errors);
    }

    public void throwIfAny() {
        if (!errors.isEmpty()) {
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, DETAIL, Map.of("errors", List.copyOf(errors)));
        }
    }

    /** One field error; the top-level {@code code} stays {@code VALIDATION_FAILED}. */
    public static DomainProblem single(String pointer, FieldErrorCode code, String detail) {
        return new DomainProblem(ProblemType.VALIDATION_FAILED, detail,
                Map.of("errors", List.of(item(pointer, code, detail))));
    }

    /**
     * One field error whose code is also the Problem's top-level {@code code} (API.md: "400
     * {@code code = ALREADY_MEMBER}", {@code CONFIRMATION_MISMATCH}, {@code VERSION_REQUIRED}).
     */
    public static DomainProblem named(String pointer, FieldErrorCode code, String detail) {
        return new DomainProblem(ProblemType.VALIDATION_FAILED, detail,
                Map.of("code", code.name(), "errors", List.of(item(pointer, code, detail))));
    }

    public static Map<String, Object> item(String pointer, FieldErrorCode code, String detail) {
        return Map.of("pointer", pointer, "code", code.name(), "detail", detail);
    }
}
