package com.weddingflow.audit.internal.jobs;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.weddingflow.audit.internal.app.AuditRetention;

/**
 * Daily audit purge (D-30, LLD §4.5, HLD §10). No advisory lock (CONCURRENCY §11): the purge is a
 * set-based delete, so overlapping runs only find less to do. Runs at 03:17 UTC, off the hour.
 */
@Component
class AuditPurgeJob {

    private final AuditRetention retention;

    AuditPurgeJob(AuditRetention retention) {
        this.retention = retention;
    }

    @Scheduled(cron = "${weddingflow.audit.purge-cron:0 17 3 * * *}", zone = "UTC")
    void purge() {
        retention.purgeExpired();
    }
}
