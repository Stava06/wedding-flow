package com.weddingflow.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} jobs (LLD §4.5: each module's {@code internal.jobs} triggers). On
 * by default; {@code weddingflow.scheduling.enabled=false} switches off every task registered
 * through {@code @EnableScheduling} ({@code @Scheduled} methods and {@code SchedulingConfigurer}
 * tasks), for example in a one-off migration container.
 *
 * <p>Not covered: Spring Session JDBC's expired-session cleanup (every minute) runs on the
 * session repository's own scheduler, independent of this switch. If it ever has to stop too,
 * set {@code spring.session.jdbc.cleanup-cron=-}.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "weddingflow.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfiguration {
}
