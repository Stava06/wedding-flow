package com.weddingflow.platform.idempotency;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Hourly purge of expired {@code Idempotency-Key} rows (24 h, API.md §A6, DATABASE_DESIGN §4.6)
 * through the definer function {@code platform.purge_expired_idempotency_keys()} (TENANCY §4.3).
 * Set-based, so overlapping runs only find less to do (CONCURRENCY §11). Off the hour.
 */
@Component
class IdempotencyPurgeJob {

    private final JdbcClient jdbc;

    IdempotencyPurgeJob(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Scheduled(cron = "${weddingflow.idempotency.purge-cron:0 13 * * * *}", zone = "UTC")
    void purge() {
        jdbc.sql("SELECT platform.purge_expired_idempotency_keys()").query(Integer.class).single();
    }
}
