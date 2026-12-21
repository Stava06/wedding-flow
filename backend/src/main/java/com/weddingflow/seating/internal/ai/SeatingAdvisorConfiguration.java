package com.weddingflow.seating.internal.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;

import tools.jackson.databind.json.JsonMapper;

/**
 * Picks the {@link SeatingAdvisor} (D-101, SEAT-18): the Claude API when {@code ANTHROPIC_API_KEY}
 * is set, otherwise the disabled advisor, so the feature is off and nothing is ever sent. The key
 * is read from the environment through {@code weddingflow.seating.ai.api-key} only and never
 * logged. The client keeps the SDK's default retries (2, with backoff) for 429 and 5xx.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SeatingAiProperties.class)
class SeatingAdvisorConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SeatingAdvisorConfiguration.class);
    /** The SDK retries 429/5xx/timeouts; one retry keeps the worst case (2 × timeout) under stale-after. */
    static final int MAX_RETRIES = 1;

    @Bean
    SeatingAdvisor seatingAdvisor(SeatingAiProperties properties, JsonMapper json) {
        if (!properties.hasKey()) {
            log.info("AI seating suggestions are off: ANTHROPIC_API_KEY is not set");
            return new DisabledSeatingAdvisor();
        }
        // Every attempt must end before the run reads as TIMED_OUT, or a paid answer is dropped.
        if (properties.timeout().multipliedBy(MAX_RETRIES + 1L).compareTo(properties.staleAfter()) >= 0) {
            throw new IllegalStateException("weddingflow.seating.ai.timeout × " + (MAX_RETRIES + 1)
                    + " attempts must be shorter than stale-after");
        }
        AnthropicClient client = AnthropicOkHttpClient.builder()
                .apiKey(properties.apiKey())
                .timeout(properties.timeout())
                .maxRetries(MAX_RETRIES)
                .build();
        log.info("AI seating suggestions are on: model={} effort={}", properties.model(), properties.effort());
        return new ClaudeSeatingAdvisor(client, properties, json);
    }
}
