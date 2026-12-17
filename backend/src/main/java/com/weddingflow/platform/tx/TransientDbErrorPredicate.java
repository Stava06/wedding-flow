package com.weddingflow.platform.tx;

import java.lang.reflect.Method;
import java.util.Set;

import org.springframework.resilience.retry.MethodRetryPredicate;

/**
 * Which failures {@link RetryOnTransientDbError} retries (LLD §7.2): SQLSTATE {@code 40P01} and
 * {@code 40001} anywhere on the cause chain, and {@link ConcurrentMoveDetected}. Everything else,
 * in particular {@code 55P03} (D-36), {@code 57014}, {@code 23xxx} and {@code 42501}, is final.
 */
public final class TransientDbErrorPredicate implements MethodRetryPredicate {

    static final Set<String> RETRYABLE = Set.of("40P01", "40001");

    @Override
    public boolean shouldRetry(Method method, Throwable throwable) {
        return isTransient(throwable);
    }

    public static boolean isTransient(Throwable throwable) {
        for (Throwable t = throwable; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ConcurrentMoveDetected) {
                return true;
            }
        }
        return SqlStates.sqlState(throwable).map(RETRYABLE::contains).orElse(false);
    }
}
