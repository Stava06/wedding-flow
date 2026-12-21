package com.weddingflow.seating.internal.persistence;

import java.util.Map;

import org.springframework.stereotype.Component;

import com.weddingflow.platform.web.ConstraintProblemMap;
import com.weddingflow.shared.ProblemType;

/**
 * The {@code seating} schema's unique constraints that are domain conflicts (LLD §10,
 * PROBLEM_TYPES §2.2). The services map them first, with ids (the assignment service the
 * one-seat constraint, the table service a taken number under L5a); these entries are the
 * backstop for any other path, such as two concurrent couple's-table flags.
 */
@Component
class SeatingConstraintProblems implements ConstraintProblemMap {

    @Override
    public Map<String, ConstraintProblem> problems() {
        return Map.of(
                SeatingSql.TABLE_NUMBER_UNIQUE, new ConstraintProblem(ProblemType.TABLE_NUMBER_TAKEN,
                        "Another table has this number.", Map.of()),
                SeatingSql.COUPLE_TABLE_INDEX, new ConstraintProblem(ProblemType.COUPLE_TABLE_EXISTS,
                        "Another table is already the couple's table.", Map.of()),
                SeatingSql.ONE_SEAT_PER_GUEST, new ConstraintProblem(ProblemType.GUEST_ALREADY_SEATED,
                        "The guest is already seated.", Map.of()),
                SuggestionSql.RULE_PAIR_UNIQUE, new ConstraintProblem(ProblemType.SEATING_RULE_EXISTS,
                        "These guests already have a rule.", Map.of()),
                SuggestionSql.PIN_SUBJECT_UNIQUE, new ConstraintProblem(ProblemType.SEATING_RULE_EXISTS,
                        "These guests already have a pin.", Map.of()),
                SuggestionSql.ONE_ACTIVE_SUGGESTION, new ConstraintProblem(ProblemType.SUGGESTION_IN_PROGRESS,
                        "A seating suggestion is already running.", Map.of()));
    }
}
