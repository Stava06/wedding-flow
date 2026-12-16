package com.weddingflow.shared;

import java.util.Map;
import java.util.Objects;

/**
 * The only exception type mapped to a 4xx Problem by the global handler (LLD §2.1, §10).
 * {@code safeDetail} becomes the Problem's {@code detail}: never PII, ids of other weddings, SQL
 * or class names. {@code extensions} are type-specific members (PROBLEM_TYPES §2); a {@code code}
 * entry overrides the default code (sub-codes such as {@code CSRF}).
 */
public class DomainProblem extends RuntimeException {

    private final ProblemType type;
    private final Map<String, Object> extensions;

    public DomainProblem(ProblemType type, String safeDetail, Map<String, Object> extensions) {
        super(safeDetail, null, false, false);   // no stack trace: an expected outcome, not a bug
        this.type = Objects.requireNonNull(type, "type");
        this.extensions = Map.copyOf(extensions);
    }

    public DomainProblem(ProblemType type, String safeDetail) {
        this(type, safeDetail, Map.of());
    }

    public ProblemType type() {
        return type;
    }

    public String safeDetail() {
        return getMessage();
    }

    public Map<String, Object> extensions() {
        return extensions;
    }
}
