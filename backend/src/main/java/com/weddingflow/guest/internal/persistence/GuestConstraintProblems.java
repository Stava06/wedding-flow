package com.weddingflow.guest.internal.persistence;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.weddingflow.platform.web.ConstraintProblemMap;
import com.weddingflow.shared.ProblemType;

/** The {@code guest} schema's unique constraints that are domain conflicts (LLD §10, PROBLEM_TYPES §2.2). */
@Component
class GuestConstraintProblems implements ConstraintProblemMap {

    @Override
    public Map<String, ConstraintProblem> problems() {
        return Map.of(
                "uq_tag_name", new ConstraintProblem(ProblemType.NAME_TAKEN,
                        "A tag with this name already exists.", Map.of("field", "name")),
                // D-116
                "uq_relation_type_name", new ConstraintProblem(ProblemType.NAME_TAKEN,
                        "A relation type with this name already exists.", Map.of("field", "name")),
                "uq_guest_link_pair", new ConstraintProblem(ProblemType.CONFLICT,
                        "These two guests are already linked.", Map.of("code", "LINK_EXISTS")));
    }
}
