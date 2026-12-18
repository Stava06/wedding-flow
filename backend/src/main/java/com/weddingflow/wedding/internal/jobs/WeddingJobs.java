package com.weddingflow.wedding.internal.jobs;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.internal.app.WeddingLifecycleService;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * The {@code wedding} module's scheduled jobs (LLD §4.5): lifecycle (hourly), retention trigger
 * and invite purge (daily). No advisory lock (CONC §11): discovery runs through definer functions,
 * and every per-wedding write is a conditional update in its own short transaction bound to that
 * wedding, so overlapping runs are harmless. One wedding's failure is logged (ids only) and the
 * loop goes on; the next run retries it. Lifecycle and retention also run once at start-up, for
 * the restore runbook (LLD §6.9, D-31).
 */
@Component
class WeddingJobs {

    private static final Logger log = LoggerFactory.getLogger(WeddingJobs.class);

    private final WeddingLifecycleService lifecycle;
    private final TenantContext tenant;
    private final boolean runOnStartup;

    WeddingJobs(WeddingLifecycleService lifecycle, TenantContext tenant,
                @Value("${weddingflow.wedding.jobs.run-on-startup:true}") boolean runOnStartup) {
        this.lifecycle = lifecycle;
        this.tenant = tenant;
        this.runOnStartup = runOnStartup;
    }

    @EventListener(ApplicationReadyEvent.class)
    void afterStartup() {
        if (runOnStartup) {
            runLifecycle();
            runRetention();
        }
    }

    @Scheduled(cron = "${weddingflow.wedding.jobs.lifecycle-cron:0 7 * * * *}", zone = "UTC")
    void runLifecycle() {
        int done = 0;
        for (WeddingSql.DueTransition due : lifecycle.lifecycleDue()) {
            try {
                if (tenant.callAs(WeddingId.of(due.weddingId()), () -> lifecycle.transition(due))) {
                    done++;
                }
            } catch (RuntimeException e) {
                log.error("wedding lifecycle transition failed wedding_id={} to={}", due.weddingId(), due.to(), e);
            }
        }
        if (done > 0) {
            log.info("wedding lifecycle job transitions={}", done);
        }
    }

    @Scheduled(cron = "${weddingflow.wedding.jobs.retention-cron:0 37 2 * * *}", zone = "UTC")
    void runRetention() {
        int published = 0;
        for (UUID id : lifecycle.retentionDue()) {
            WeddingId wedding = WeddingId.of(id);
            try {
                if (tenant.callAs(wedding, () -> lifecycle.publishRetentionDue(wedding))) {
                    published++;
                }
            } catch (RuntimeException e) {
                log.error("wedding retention trigger failed wedding_id={}", id, e);
            }
        }
        if (published > 0) {
            log.info("wedding retention job published={}", published);
        }
    }

    @Scheduled(cron = "${weddingflow.wedding.jobs.invite-purge-cron:0 47 3 * * *}", zone = "UTC")
    void purgeInvites() {
        int purged = lifecycle.purgeClosedInvites();
        if (purged > 0) {
            log.info("member invite purge deleted={}", purged);
        }
    }
}
