package com.weddingflow.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} jobs (LLD §4.5: each module's {@code internal.jobs} triggers). On
 * by default; {@code weddingflow.scheduling.enabled=false} switches every job off, for example in
 * a one-off migration container.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "weddingflow.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfiguration {
}
