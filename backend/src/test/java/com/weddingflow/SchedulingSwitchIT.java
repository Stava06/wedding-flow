package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import com.weddingflow.support.AbstractPostgresIT;

/**
 * {@code weddingflow.scheduling.enabled=false} (the IT default) really switches every
 * {@code @Scheduled}/{@code SchedulingConfigurer} task off: no {@link ScheduledTaskHolder} holds a
 * task, ours or a library's. Spring Modulith Moments used to enable scheduling on its own, so the
 * email worker and the purges ran in every test context (and would in a one-off migration
 * container); {@code spring.modulith.moments.enabled=false} prevents that.
 * {@link ScheduledJobsIT} covers the switched-on case.
 *
 * <p>Out of scope: Spring Session JDBC's per-minute expired-session cleanup runs on the session
 * repository's own scheduler, not through {@code @EnableScheduling}, so neither the switch nor
 * this test covers it ({@code spring.session.jdbc.cleanup-cron=-} disables it if ever needed).
 */
class SchedulingSwitchIT extends AbstractPostgresIT {

    @Autowired
    ApplicationContext context;

    @Test
    void noScheduledTaskIsRegisteredWhenSchedulingIsOff() {
        assertThat(context.getEnvironment().getProperty("weddingflow.scheduling.enabled")).isEqualTo("false");

        assertThat(context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(ScheduledTask::getTask)
                .map(task -> task.getRunnable().toString()))
                .isEmpty();
    }
}
