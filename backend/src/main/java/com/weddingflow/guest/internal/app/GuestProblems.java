package com.weddingflow.guest.internal.app;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/** The {@code guest} module's domain Problems (PROBLEM_TYPES §2). Details never carry PII. */
final class GuestProblems {

    private GuestProblems() {
    }

    static DomainProblem notFound() {
        return new DomainProblem(ProblemType.NOT_FOUND, "Not found.");
    }

    /** CONCURRENCY §10: compare the request's version with the loaded one before any change. */
    static void requireVersion(long expected, long actual) {
        if (expected != actual) {
            throw new DomainProblem(ProblemType.STALE_VERSION, "The resource was changed by someone else.",
                    Map.of("currentVersion", actual));
        }
    }

    /** {@code moveGuests}: some guests changed or moved since the client read them (D-27). */
    static DomainProblem staleGuests(Collection<UUID> staleIds) {
        return new DomainProblem(ProblemType.STALE_VERSION, "Some guests were changed by someone else.",
                Map.of("staleIds", List.copyOf(staleIds.stream().map(UUID::toString).sorted().toList())));
    }

    /** API.md §B4: erased or anonymized guests and households are read-only except deletion. */
    static DomainProblem anonymized() {
        return new DomainProblem(ProblemType.CONFLICT, "Anonymized records can't be edited.",
                Map.of("code", "ANONYMIZED"));
    }

    static DomainProblem allowanceBelowPlusOnes() {
        return new DomainProblem(ProblemType.CONFLICT,
                "The allowance can't be lower than the number of plus-ones already named.",
                Map.of("code", "ALLOWANCE_BELOW_PLUS_ONES"));
    }
}
