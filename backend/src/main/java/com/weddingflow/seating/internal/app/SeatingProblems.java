package com.weddingflow.seating.internal.app;

import java.util.Map;
import java.util.UUID;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/** The {@code seating} module's domain Problems (PROBLEM_TYPES §2). Details carry ids and counts only, never PII. */
public final class SeatingProblems {

    private SeatingProblems() {
    }

    public static DomainProblem notFound() {
        return new DomainProblem(ProblemType.NOT_FOUND, "Not found.");
    }

    /** SEAT-5, CONCURRENCY §2 and §13. */
    public static DomainProblem capacityExceeded(UUID table, int capacity, int seatsTaken) {
        return new DomainProblem(ProblemType.CAPACITY_EXCEEDED, "The table is full.",
                Map.of("tableId", table, "capacity", capacity, "seatsTaken", seatsTaken));
    }

    /** SEAT-8. */
    static DomainProblem capacityBelowAssigned(UUID table, int seatsTaken) {
        return new DomainProblem(ProblemType.CAPACITY_BELOW_ASSIGNED,
                "The capacity can't be lower than the number of guests seated at the table.",
                Map.of("tableId", table, "seatsTaken", seatsTaken));
    }

    /** SEAT-4. */
    static DomainProblem alreadySeated(UUID guest) {
        return new DomainProblem(ProblemType.GUEST_ALREADY_SEATED, "The guest is already seated.",
                Map.of("guestId", guest));
    }

    /** SEAT-7, D-15. */
    static DomainProblem notAttending(UUID guest) {
        return new DomainProblem(ProblemType.GUEST_NOT_ATTENDING,
                "Only guests whose answer is attending can be seated.", Map.of("guestId", guest));
    }

    /** CONCURRENCY §4: {@code fromTableId} no longer holds the guest. */
    static DomainProblem seatChanged(UUID guest) {
        return new DomainProblem(ProblemType.SEAT_CHANGED, "The guest's seat was changed by someone else.",
                Map.of("guestId", guest));
    }

    /** CONCURRENCY §10. */
    static void requireVersion(long expected, long actual) {
        if (expected != actual) {
            throw new DomainProblem(ProblemType.STALE_VERSION, "The resource was changed by someone else.",
                    Map.of("currentVersion", actual));
        }
    }
}
