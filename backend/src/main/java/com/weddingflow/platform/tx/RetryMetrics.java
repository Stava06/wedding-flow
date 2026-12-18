package com.weddingflow.platform.tx;

import org.springframework.context.event.EventListener;
import org.springframework.resilience.retry.MethodRetryEvent;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Counts retried failures (LLD §7.2): {@code db.retries{cause, sqlstate}}, with
 * {@code cause="sqlstate"} for a database error and {@code cause="concurrent-move"} (sqlstate
 * {@code none}) for {@link ConcurrentMoveDetected}. Every meter carries the same tag keys. The
 * concurrency tests read it to assert that no {@code 40P01} happened (CONCURRENCY §0.4).
 */
@Component
class RetryMetrics {

    private final MeterRegistry registry;

    RetryMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @EventListener
    void onRetry(MethodRetryEvent event) {
        Throwable failure = event.getFailure();
        if (!TransientDbErrorPredicate.isTransient(failure)) {
            return;
        }
        boolean move = SqlStates.sqlState(failure).isEmpty();
        registry.counter("db.retries",
                "cause", move ? "concurrent-move" : "sqlstate",
                "sqlstate", move ? "none" : SqlStates.sqlState(failure).orElseThrow()).increment();
    }
}
