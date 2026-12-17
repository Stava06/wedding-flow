package com.weddingflow.notification.internal.jobs;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.weddingflow.notification.internal.app.EmailDispatcher;

/**
 * Schedules for the email worker (HLD §10, LLD §6 jobs table). Triggers only: the work and its
 * transactions are in {@link EmailDispatcher} (LLD §11.2 R8). Overlapping runs across instances
 * are safe (claims use {@code SKIP LOCKED}, every write is conditional). Scheduling is the
 * platform's ({@code SchedulingConfiguration}); {@code weddingflow.scheduling.enabled=false}
 * switches these off with every other job. With
 * {@code spring.threads.virtual.enabled} the scheduler runs these on virtual threads.
 */
@Component
class EmailJobs {

    private final EmailDispatcher dispatcher;

    EmailJobs(EmailDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Scheduled(fixedDelayString = "${weddingflow.notification.poll-interval}",
            initialDelayString = "${weddingflow.notification.poll-interval}")
    void dispatch() {
        dispatcher.dispatchDue();
    }

    /** Daily, 03:27 UTC (off the hour, ten minutes after the audit purge). */
    @Scheduled(cron = "0 27 3 * * *", zone = "UTC")
    void purge() {
        dispatcher.purgeFinished();
    }
}
