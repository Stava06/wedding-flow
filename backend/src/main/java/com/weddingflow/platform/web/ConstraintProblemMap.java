package com.weddingflow.platform.web;

import java.util.Map;
import java.util.Objects;

import com.weddingflow.shared.ProblemType;

/**
 * A module's unique-constraint names and the Problems they mean (LLD §10): a {@code 23505} whose
 * constraint is registered here becomes that Problem instead of the generic {@code conflict}
 * (logged as a bug). Each module declares one bean for its own constraints.
 */
public interface ConstraintProblemMap {

    /** Constraint (or unique index) name → Problem. */
    Map<String, ConstraintProblem> problems();

    /** The Problem for one constraint: its type, a safe {@code detail} and extension members. */
    record ConstraintProblem(ProblemType type, String detail, Map<String, Object> extensions) {

        public ConstraintProblem {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(detail, "detail");
            extensions = Map.copyOf(extensions);
        }
    }
}
