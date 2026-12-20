package com.weddingflow.seating.internal.persistence;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.weddingflow.platform.web.ConstraintProblemMap;
import com.weddingflow.shared.ProblemType;

/**
 * The {@code seating} schema's unique constraints that are domain conflicts (LLD §10,
 * PROBLEM_TYPES §2.2). The assignment service maps {@code uq_seat_assignment_plan_guest} itself,
 * with the guest's id; this entry is the backstop for any other path.
 */
@Component
class SeatingConstraintProblems implements ConstraintProblemMap {

    @Override
    public Map<String, ConstraintProblem> problems() {
        return Map.of(
                SeatingSql.TABLE_NAME_INDEX, new ConstraintProblem(ProblemType.NAME_TAKEN,
                        "A table with this name already exists.", Map.of("field", "name")),
                SeatingSql.ONE_SEAT_PER_GUEST, new ConstraintProblem(ProblemType.GUEST_ALREADY_SEATED,
                        "The guest is already seated.", Map.of()));
    }
}
