package com.weddingflow.platform.observability;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * {@value #INCOMPLETE}: event publications not completed yet (HLD §6.4, OPERATIONS O7 and §7.3).
 * A steady non-zero value means a listener keeps failing. The gauge is read on demand (each
 * {@code /actuator/metrics} request or registry poll) with one indexed count on
 * {@code platform.event_publication}, which has no tenant data and no row-level security.
 */
@Component
class EventPublicationMetrics {

    static final String INCOMPLETE = "events.incomplete.count";

    private final JdbcClient jdbc;

    EventPublicationMetrics(JdbcClient jdbc, MeterRegistry registry) {
        this.jdbc = jdbc;
        Gauge.builder(INCOMPLETE, this, EventPublicationMetrics::incomplete)
                .description("Event publications not completed yet")
                .register(registry);
    }

    double incomplete() {
        return jdbc.sql("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL")
                .query(Long.class).single();
    }
}
