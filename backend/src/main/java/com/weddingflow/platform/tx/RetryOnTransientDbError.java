package com.weddingflow.platform.tx;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.resilience.annotation.Retryable;

/**
 * Retries a whole write use case on a transient database error (LLD §7.2, CONCURRENCY §0.3):
 * {@code 40P01} deadlock and {@code 40001} serialization failure, or {@link ConcurrentMoveDetected};
 * 3 attempts in total with about 10 ms and 50 ms jittered backoff. Never {@code 55P03}
 * (D-36: 503 and the SPA retries once), {@code 57014}, constraint violations or a
 * {@code DomainProblem}.
 *
 * <p>Spring's retry advice is always applied outside {@code @Transactional}, so each attempt is
 * a new transaction on a fresh snapshot. Only on public {@code @Transactional} methods of
 * {@code ..internal..app..} classes (ArchUnit R12).
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Retryable(predicate = TransientDbErrorPredicate.class, maxRetries = 2, delay = 10, multiplier = 5,
        jitter = 5, maxDelay = 200)
public @interface RetryOnTransientDbError {
}
