package com.weddingflow.platform.ratelimit;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/**
 * 429 {@code rate-limited} (API.md §A8); the global handler adds {@code Retry-After} with
 * {@link #retryAfterSeconds()}. Thrown before any work, so a refused request changes nothing.
 */
public final class RateLimitExceeded extends DomainProblem {

    public static final String DETAIL = "Too many requests. Please try again later.";

    private final long retryAfterSeconds;

    public RateLimitExceeded(long retryAfterSeconds) {
        super(ProblemType.RATE_LIMITED, DETAIL);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
