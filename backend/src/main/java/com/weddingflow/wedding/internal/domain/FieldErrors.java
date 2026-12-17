package com.weddingflow.wedding.internal.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/** Collects domain validation errors and throws one 400 {@code validation-failed} (API.md §A4). */
public final class FieldErrors {

    private final List<Map<String, Object>> errors = new ArrayList<>();

    public FieldErrors add(String pointer, String code) {
        errors.add(Map.of("pointer", pointer, "code", code, "detail", "Invalid value."));
        return this;
    }

    public boolean isEmpty() {
        return errors.isEmpty();
    }

    public void throwIfAny() {
        if (!errors.isEmpty()) {
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, "The request is invalid.",
                    Map.of("errors", List.copyOf(errors)));
        }
    }

    /** A 400 with one field error; the top-level {@code code} stays {@code VALIDATION_FAILED}. */
    public static DomainProblem field(String pointer, String code, String detail) {
        return new DomainProblem(ProblemType.VALIDATION_FAILED, detail,
                Map.of("errors", List.of(Map.of("pointer", pointer, "code", code, "detail", detail))));
    }

    /** A 400 whose top-level {@code code} is a named sub-code (PROBLEM_TYPES §2.1), e.g. {@code ALREADY_MEMBER}. */
    public static DomainProblem single(String code, String pointer, String detail) {
        return new DomainProblem(ProblemType.VALIDATION_FAILED, detail, Map.of("code", code,
                "errors", List.of(Map.of("pointer", pointer, "code", code, "detail", detail))));
    }
}
