package com.weddingflow.platform.tx;

import org.springframework.context.annotation.Configuration;
import org.springframework.resilience.annotation.EnableResilientMethods;

/** Turns on Spring Framework 7's {@code @Retryable} for {@link RetryOnTransientDbError} (LLD §7.2). */
@Configuration(proxyBeanMethods = false)
@EnableResilientMethods
class ResilienceConfiguration {
}
