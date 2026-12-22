package com.weddingflow.seating.internal.ai;

import java.net.http.HttpClient;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;

import tools.jackson.databind.json.JsonMapper;

/**
 * Picks the {@link SeatingAdvisor} from {@code weddingflow.seating.ai.provider} (D-101, D-113):
 * <ul>
 *   <li>unset: Claude when {@code ANTHROPIC_API_KEY} is set, otherwise off, so a deployment that
 *       only sets the key behaves exactly as before;</li>
 *   <li>{@code off}: the disabled advisor; nothing is ever sent;</li>
 *   <li>{@code claude}: the Claude API; without a key it is off, with a warning;</li>
 *   <li>{@code ollama}: a local Ollama runtime. Nothing is contacted at startup, so the app starts
 *       when Ollama isn't running; a suggestion then fails cleanly as AI_UNAVAILABLE.</li>
 * </ul>
 * The key is read from the environment through {@code weddingflow.seating.ai.api-key} only and never
 * logged. Each provider's worst case must end before {@code stale-after}, or a finished answer is
 * dropped: the app refuses to start otherwise.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SeatingAiProperties.class)
class SeatingAdvisorConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SeatingAdvisorConfiguration.class);
    /** The SDK retries 429/5xx/timeouts; one retry keeps the worst case (2 × timeout) under stale-after. */
    static final int MAX_RETRIES = 1;
    /** Connecting to a local Ollama is immediate or refused; only the reply takes long. */
    static final Duration OLLAMA_CONNECT_TIMEOUT = Duration.ofSeconds(5);

    @Bean
    SeatingAdvisor seatingAdvisor(SeatingAiProperties properties, JsonMapper json) {
        return select(properties, json);
    }

    /** The advisor for the settings; package-visible for the selection tests (it never calls out). */
    static SeatingAdvisor select(SeatingAiProperties properties, JsonMapper json) {
        return switch (properties.resolvedProvider()) {
            case OFF -> {
                log.info("AI seating suggestions are off ({})", properties.provider() == null
                        ? "ANTHROPIC_API_KEY is not set" : "provider: off");
                yield new DisabledSeatingAdvisor();
            }
            case CLAUDE -> claude(properties, json);
            case OLLAMA -> ollama(properties, json);
        };
    }

    private static SeatingAdvisor claude(SeatingAiProperties properties, JsonMapper json) {
        if (!properties.hasKey()) {
            log.warn("AI seating suggestions are off: provider is claude but ANTHROPIC_API_KEY is not set");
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
        log.info("AI seating suggestions are on: provider=claude model={} effort={}", properties.model(),
                properties.effort());
        return new ClaudeSeatingAdvisor(client, properties, json, properties.timeout().multipliedBy(MAX_RETRIES + 1L));
    }

    private static SeatingAdvisor ollama(SeatingAiProperties properties, JsonMapper json) {
        SeatingAiProperties.Ollama settings = properties.ollama();
        if (settings == null || settings.baseUrl() == null || settings.model() == null || settings.model().isBlank()
                || settings.timeout() == null) {
            throw new IllegalStateException("weddingflow.seating.ai.ollama.base-url, model and timeout are required"
                    + " when the provider is ollama");
        }
        String scheme = settings.baseUrl().getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalStateException("weddingflow.seating.ai.ollama.base-url must be an http(s) URL");
        }
        // One attempt, no retry: the call must end before the run reads as TIMED_OUT.
        if (settings.timeout().compareTo(properties.staleAfter()) >= 0) {
            throw new IllegalStateException("weddingflow.seating.ai.ollama.timeout must be shorter than stale-after");
        }
        log.info("AI seating suggestions are on: provider=ollama model={} think={} (local runtime, D-113)",
                settings.model(), settings.think());
        return new OllamaSeatingAdvisor(ollamaClient(settings), settings, json);
    }

    /** A client on the JDK's HTTP client: a short connect timeout, the whole reply within the timeout. */
    static RestClient ollamaClient(SeatingAiProperties.Ollama settings) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(OLLAMA_CONNECT_TIMEOUT)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(settings.timeout());
        return RestClient.builder()
                .baseUrl(settings.baseUrl().toString())
                .requestFactory(factory)
                .build();
    }
}
