package com.weddingflow.seating.internal.ai;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code weddingflow.seating.ai.*} (application.yml): which AI proposes the seating suggestion
 * (D-101, D-113) and its settings. The Claude API key is not in the file: it comes from the
 * {@code ANTHROPIC_API_KEY} environment variable only, and is never logged.
 *
 * @param provider      {@code off}, {@code claude} or {@code ollama}; unset (the default) means
 *                      {@code claude} when an API key is set, otherwise {@code off} (D-113)
 * @param apiKey        Claude: {@code ${ANTHROPIC_API_KEY:}}
 * @param model         Claude: the model id ({@code claude-opus-5-5})
 * @param effort        Claude: {@code output_config.effort}: low, medium, high, xhigh or max
 * @param maxTokens     Claude: the reply's cap, thinking included
 * @param timeout       Claude: the HTTP timeout of one call (streamed)
 * @param maxConcurrent suggestions generated at once by this instance; more wait in line
 * @param staleAfter    a PENDING or RUNNING suggestion older than this is failed as TIMED_OUT
 * @param ollama        the local Ollama runtime's settings (D-113)
 */
@ConfigurationProperties("weddingflow.seating.ai")
public record SeatingAiProperties(Provider provider, String apiKey, String model, String effort, long maxTokens,
                                  Duration timeout, int maxConcurrent, Duration staleAfter, Ollama ollama) {

    /** Who proposes the seating. */
    public enum Provider {
        /** The feature is off: nothing is ever sent ({@code aiSuggestionsAvailable: false}). */
        OFF,
        /** The Claude API (D-101); needs {@code ANTHROPIC_API_KEY}. */
        CLAUDE,
        /** A local Ollama runtime (D-113): an optional developer runtime, never a dependency. */
        OLLAMA
    }

    /**
     * {@code weddingflow.seating.ai.ollama.*}: one {@code POST {baseUrl}/api/chat} per suggestion.
     *
     * @param baseUrl     the Ollama server ({@code http://localhost:11434}; in Compose, the host)
     * @param model       a model already pulled on that server ({@code qwen3:8b})
     * @param timeout     the whole non-streamed call; one attempt, no retry, shorter than stale-after
     * @param think       qwen3's thinking mode (off by default: see the README's measurements)
     * @param temperature sampling temperature; low, so the plan follows the rules rather than varies
     * @param numCtx      the context window in tokens; the plan and the reply must both fit
     * @param maxTokens   {@code num_predict}: the reply's cap, thinking included
     */
    public record Ollama(URI baseUrl, String model, Duration timeout, boolean think, double temperature, int numCtx,
                         int maxTokens) {
    }

    @Override
    public String toString() {
        return "SeatingAiProperties[provider=" + resolvedProvider() + ", model=" + model + ", effort=" + effort
                + ", apiKey=" + (hasKey() ? "set" : "unset") + "]";
    }

    public boolean hasKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    /** The provider in effect: the configured one, or (unset) Claude with a key and off without. */
    public Provider resolvedProvider() {
        if (provider != null) {
            return provider;
        }
        return hasKey() ? Provider.CLAUDE : Provider.OFF;
    }
}
