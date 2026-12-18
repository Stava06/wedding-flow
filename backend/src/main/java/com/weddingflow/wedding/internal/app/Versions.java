package com.weddingflow.wedding.internal.app;

import java.util.Map;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/**
 * The explicit version check of CONCURRENCY §10: Hibernate compares with the version it loaded,
 * not the one the client sent, so the service compares right after loading, before any change.
 */
final class Versions {

    private Versions() {
    }

    static void require(long expected, long actual) {
        if (expected != actual) {
            throw new DomainProblem(ProblemType.STALE_VERSION, "The resource was changed by someone else.",
                    Map.of("currentVersion", actual));
        }
    }
}
