package com.weddingflow.seating.internal.ai;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code weddingflow.seating.ai.*} (application.yml): the Claude API settings of the AI seating
 * suggestion (D-101). The API key is not here: it comes from the {@code ANTHROPIC_API_KEY}
 * environment variable only, and is never logged.
 *
 * @param apiKey        {@code ${ANTHROPIC_API_KEY:}}; blank = the feature is off
 * @param model         the model id ({@code claude-opus-5-5})
 * @param effort        {@code output_config.effort}: low, medium, high, xhigh or max
 * @param maxTokens     the reply's cap, thinking included
 * @param timeout       the HTTP timeout of one call (streamed)
 * @param maxConcurrent suggestions generated at once by this instance; more wait in line
 * @param staleAfter    a PENDING or RUNNING suggestion older than this is failed as TIMED_OUT
 */
@ConfigurationProperties("weddingflow.seating.ai")
public record SeatingAiProperties(String apiKey, String model, String effort, long maxTokens, Duration timeout,
                                  int maxConcurrent, Duration staleAfter) {

    @Override
    public String toString() {
        return "SeatingAiProperties[model=" + model + ", effort=" + effort + ", apiKey=" + (hasKey() ? "set" : "unset")
                + "]";
    }

    public boolean hasKey() {
        return apiKey != null && !apiKey.isBlank();
    }
}
