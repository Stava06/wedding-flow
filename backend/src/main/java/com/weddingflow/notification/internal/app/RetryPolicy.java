package com.weddingflow.notification.internal.app;

import java.time.Duration;
import java.util.List;

/**
 * HLD §10: at most 6 attempts, with exponential backoff between them (1 min, 5 min, 30 min, 2 h,
 * 12 h). The limit is also a DB CHECK and the claim function's filter (V4).
 */
final class RetryPolicy {

    static final int MAX_ATTEMPTS = 6;

    private static final List<Duration> BACKOFF = List.of(
            Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(30), Duration.ofHours(2),
            Duration.ofHours(12));

    private RetryPolicy() {
    }

    static boolean attemptsLeft(int attempt) {
        return attempt < MAX_ATTEMPTS;
    }

    /** The delay before the next attempt after {@code attempt} (1-based) failed transiently. */
    static Duration backoffAfter(int attempt) {
        if (attempt < 1 || attempt >= MAX_ATTEMPTS) {
            throw new IllegalArgumentException("no retry after attempt " + attempt);
        }
        return BACKOFF.get(attempt - 1);
    }
}
