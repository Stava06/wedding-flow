package com.weddingflow.platform.tx;

/**
 * Retryable signal (LLD §7.2): a re-checked row lock matched 0 rows because a concurrent move
 * committed in between. Not a {@code DomainProblem}; carries no ids or PII. After the last
 * attempt it maps to 503 {@code temporarily-unavailable}.
 */
public final class ConcurrentMoveDetected extends RuntimeException {

    public ConcurrentMoveDetected() {
        super("concurrent move detected", null, false, false);
    }
}
