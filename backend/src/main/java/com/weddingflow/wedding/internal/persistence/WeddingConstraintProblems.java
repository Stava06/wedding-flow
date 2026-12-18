package com.weddingflow.wedding.internal.persistence;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.weddingflow.platform.web.ConstraintProblemMap;
import com.weddingflow.shared.ProblemType;

/** The {@code wedding} schema's unique constraints that are domain conflicts (LLD §10, PROBLEM_TYPES §2.2). */
@Component
class WeddingConstraintProblems implements ConstraintProblemMap {

    @Override
    public Map<String, ConstraintProblem> problems() {
        return Map.of(
                "uq_meal_option_active_name", new ConstraintProblem(ProblemType.NAME_TAKEN,
                        "An active meal option with this name already exists.", Map.of("field", "name")),
                "uq_member_invite_open_email", new ConstraintProblem(ProblemType.INVITE_PENDING,
                        "An invite to this address is already pending.", Map.of()));
    }
}
