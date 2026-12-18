package com.weddingflow.guest.internal.jobs;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.weddingflow.guest.internal.app.ImportService;

/**
 * Hourly purge of import previews past their 24 h (LLD §4.5, §5.5) through the definer function
 * {@code guest.purge_expired_import_batches()}. Set-based, so overlapping runs only find less to
 * do (CONCURRENCY §11). Off the hour.
 */
@Component
class ImportPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(ImportPurgeJob.class);

    private final ImportService imports;

    ImportPurgeJob(ImportService imports) {
        this.imports = imports;
    }

    @Scheduled(cron = "${weddingflow.guest.import-purge-cron:0 23 * * * *}", zone = "UTC")
    void purge() {
        int purged = imports.purgeExpired();
        if (purged > 0) {
            log.info("import preview purge deleted={}", purged);
        }
    }
}
