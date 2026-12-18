package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.Task;
import org.springframework.scheduling.support.ScheduledMethodRunnable;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import com.weddingflow.support.AbstractPostgresIT;

/**
 * The {@code @Scheduled} jobs are registered when scheduling is on (HLD §10, LLD §4.5). Every
 * other IT runs with {@code weddingflow.scheduling.enabled=false} and calls the services
 * directly; this one turns it on in its own context, with the email poll pushed out to an hour so
 * nothing actually runs, and closes that context afterwards so no live scheduler outlives it.
 */
@TestPropertySource(properties = {
        "weddingflow.scheduling.enabled=true",
        "weddingflow.notification.poll-interval=1h",
        // The test profile switches the wedding crons off; restore the production schedules here.
        "weddingflow.wedding.jobs.lifecycle-cron=0 7 * * * *",
        "weddingflow.wedding.jobs.retention-cron=0 37 2 * * *",
        "weddingflow.wedding.jobs.invite-purge-cron=0 47 3 * * *"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ScheduledJobsIT extends AbstractPostgresIT {

    @Autowired
    ApplicationContext context;

    @Test
    void everyModuleJobIsRegisteredWithItsSchedule() {
        Map<String, Task> tasks = context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(ScheduledTask::getTask)
                // Our @Scheduled methods only (Moments is off in application.yml).
                .filter(task -> task.getRunnable().toString().startsWith("com.weddingflow."))
                .collect(Collectors.toMap(ScheduledJobsIT::methodName, task -> task));

        assertThat(tasks).containsOnlyKeys(List.of(
                "EmailJobs.dispatch", "EmailJobs.purge", "AuditPurgeJob.purge",
                "WeddingJobs.runLifecycle", "WeddingJobs.runRetention", "WeddingJobs.purgeInvites",
                "IdempotencyPurgeJob.purge", "ImportPurgeJob.purge"));

        assertThat(tasks.get("EmailJobs.dispatch")).isInstanceOfSatisfying(FixedDelayTask.class, task -> {
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofHours(1));
            assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofHours(1));
        });
        assertThat(tasks.get("EmailJobs.purge")).isInstanceOfSatisfying(CronTask.class,
                task -> assertThat(task.getExpression()).isEqualTo("0 27 3 * * *"));
        assertThat(tasks.get("AuditPurgeJob.purge")).isInstanceOfSatisfying(CronTask.class,
                task -> assertThat(task.getExpression()).isEqualTo("0 17 3 * * *"));
        assertThat(tasks.get("WeddingJobs.runLifecycle")).isInstanceOfSatisfying(CronTask.class,
                task -> assertThat(task.getExpression()).isEqualTo("0 7 * * * *"));
        assertThat(tasks.get("WeddingJobs.runRetention")).isInstanceOfSatisfying(CronTask.class,
                task -> assertThat(task.getExpression()).isEqualTo("0 37 2 * * *"));
        assertThat(tasks.get("WeddingJobs.purgeInvites")).isInstanceOfSatisfying(CronTask.class,
                task -> assertThat(task.getExpression()).isEqualTo("0 47 3 * * *"));
        assertThat(tasks.get("IdempotencyPurgeJob.purge")).isInstanceOfSatisfying(CronTask.class,
                task -> assertThat(task.getExpression()).isEqualTo("0 13 * * * *"));
        assertThat(tasks.get("ImportPurgeJob.purge")).isInstanceOfSatisfying(CronTask.class,
                task -> assertThat(task.getExpression()).isEqualTo("0 23 * * * *"));
    }

    private static String methodName(Task task) {
        Runnable runnable = task.getRunnable();
        if (runnable instanceof ScheduledMethodRunnable method) {
            return method.getMethod().getDeclaringClass().getSimpleName() + "." + method.getMethod().getName();
        }
        // Spring may wrap the method runnable (outcome tracking); its toString names the method.
        String name = runnable.toString();
        String[] parts = name.split("\\.");
        return parts[parts.length - 2] + "." + parts[parts.length - 1];
    }
}
