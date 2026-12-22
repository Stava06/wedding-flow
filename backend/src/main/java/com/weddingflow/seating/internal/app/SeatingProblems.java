package com.weddingflow.seating.internal.app;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.weddingflow.seating.internal.domain.SeatingTable;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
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

    /**
     * D-123: a household (or the members chosen) needs {@code needed} seats at the table, which has
     * {@code freeSeats}; nothing moved.
     */
    static DomainProblem notEnoughSeats(UUID table, UUID household, int capacity, int freeSeats, int needed) {
        return new DomainProblem(ProblemType.NOT_ENOUGH_SEATS,
                "The table has " + freeSeats + " free seats; the household needs " + needed + ".",
                Map.of("tableId", table, "householdId", household, "capacity", capacity, "freeSeats", freeSeats,
                        "needed", needed));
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

    /** D-111: no non-infant member of the infant's household is seated at the table. */
    public static DomainProblem infantWithoutFamily(UUID guest, UUID household, UUID table) {
        return new DomainProblem(ProblemType.INFANT_WITHOUT_FAMILY,
                "An infant can only be seated at a table where someone from their household is seated.",
                Map.of("guestId", guest, "householdId", household, "tableId", table));
    }

    /** D-98: another table of the plan has this number. */
    static DomainProblem numberTaken(int number) {
        return new DomainProblem(ProblemType.TABLE_NUMBER_TAKEN, "Another table has this number.",
                Map.of("number", number));
    }

    /** {@code deleteEmptyTables}: some listed tables have guests (D-95: removing respects seated guests). */
    static DomainProblem tablesNotEmpty(Collection<UUID> tables) {
        return new DomainProblem(ProblemType.TABLE_NOT_EMPTY, "Some of the tables have guests seated.",
                Map.of("tableIds", List.copyOf(tables)));
    }

    /** D-96: none of the group's guests is attending and unseated. */
    static DomainProblem noGuestsToSeat(int notAttending, int alreadySeated) {
        return new DomainProblem(ProblemType.NO_GUESTS_TO_SEAT,
                "None of the group's guests is attending and not yet seated.",
                Map.of("notAttending", notAttending, "alreadySeated", alreadySeated));
    }

    /** D-96: one household needs more seats than the largest table. */
    static DomainProblem householdTooLarge(UUID household, int seatsNeeded) {
        return new DomainProblem(ProblemType.HOUSEHOLD_TOO_LARGE,
                "A household needs more seats than the largest table has.",
                Map.of("householdId", household, "seatsNeeded", seatsNeeded, "maxCapacity",
                        SeatingTable.CAPACITY_MAX));
    }

    /**
     * D-118: the hall's table limit ({@code maxTables}) would be exceeded by {@code requested} new
     * tables; nothing is created.
     */
    static DomainProblem hallTableLimitReached(int maxTables, int tables, int requested) {
        return new DomainProblem(ProblemType.HALL_TABLE_LIMIT_REACHED,
                "The hall holds at most " + maxTables + " tables. Raise the hall's table limit in the venue setup.",
                Map.of("maxTables", maxTables, "tables", tables, "requested", requested));
    }

    /** D-118: the hall's table limit can't be set below the plan's current table count. */
    static DomainProblem hallTableLimitBelowTables(int maxTables, int tables) {
        return new DomainProblem(ProblemType.HALL_TABLE_LIMIT_BELOW_TABLES,
                "The plan has " + tables + " tables, more than this limit. Remove empty tables first.",
                Map.of("maxTables", maxTables, "tables", tables));
    }

    /** SEAT-11, SEAT-16: the plan's caps on tables (150) and venue items (30). */
    static DomainProblem limitReached(String what, int max) {
        return FieldErrors.single("", FieldErrorCode.LIMIT_REACHED,
                "A seating plan has at most " + max + " " + what + ".");
    }

    /** CONCURRENCY §10. */
    static void requireVersion(long expected, long actual) {
        if (expected != actual) {
            throw new DomainProblem(ProblemType.STALE_VERSION, "The resource was changed by someone else.",
                    Map.of("currentVersion", actual));
        }
    }
}
