package com.weddingflow.seating.internal.ai;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link SeatingAdvisor} on a local Ollama runtime (D-113): an optional developer runtime that
 * saves API tokens, not a dependency. One non-streamed {@code POST /api/chat} per suggestion with
 * Spring's {@link RestClient}:
 * <ul>
 *   <li>the same system prompt and aliased plan as the Claude advisor ({@link SuggestionPrompt}),
 *       so the D-102 privacy rules are identical: no name, contact, note, meal or real id;</li>
 *   <li>structured output: {@code format} is the JSON schema of {@link SuggestionPrompt#replySchema()},
 *       which Ollama enforces as a grammar;</li>
 *   <li>{@code think} (qwen3's thinking mode) and a low {@code temperature} from the settings, and
 *       an explicit {@code num_ctx}, because Ollama silently cuts a prompt longer than the window.</li>
 * </ul>
 * Failures: no connection, a refused connection or a timeout, a non-2xx status or an error body →
 * AI_UNAVAILABLE; {@code done_reason: length} (the reply ran past {@code num_predict} or the window)
 * → AI_INCOMPLETE; a body or a reply that isn't the schema's JSON → AI_INVALID_OUTPUT. Ollama has
 * no refusal signal. The checker repairs whatever the model proposes, as for Claude. Logs carry the
 * status or the exception class only: never the request, the reply, the thinking, or the error body.
 */
final class OllamaSeatingAdvisor implements SeatingAdvisor {

    private static final Logger log = LoggerFactory.getLogger(OllamaSeatingAdvisor.class);

    private final RestClient client;
    private final SeatingAiProperties.Ollama settings;
    private final JsonMapper json;

    /** @param client a client whose base URL is the Ollama server and whose read timeout is the call's */
    OllamaSeatingAdvisor(RestClient client, SeatingAiProperties.Ollama settings, JsonMapper json) {
        this.client = client;
        this.settings = settings;
        this.json = json;
    }

    /** Configured; whether the server is up is only known per call (startup never needs it). */
    @Override
    public boolean available() {
        return true;
    }

    /** One attempt, no retry, bounded by the client's timeout. */
    @Override
    public java.time.Duration maxCallTime() {
        return settings.timeout();
    }

    @Override
    public AdvisorReply propose(AdvisorRequest request) {
        String body;
        try {
            body = client.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(body(request, settings)))
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            log.warn("seating suggestion: Ollama error status={}", e.getStatusCode().value());
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        } catch (ResourceAccessException e) {
            log.warn("seating suggestion: Ollama unreachable: {}",
                    e.getCause() == null ? e.getClass().getSimpleName() : e.getCause().getClass().getSimpleName());
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        } catch (RestClientException e) {
            log.warn("seating suggestion: Ollama call failed: {}", e.getClass().getSimpleName());
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        }
        return reply(body, settings.model(), json);
    }

    /** The {@code /api/chat} body; package-visible so a unit test can check every field without a call. */
    static Map<String, Object> body(AdvisorRequest request, SeatingAiProperties.Ollama settings) {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("temperature", settings.temperature());
        options.put("num_ctx", settings.numCtx());
        options.put("num_predict", settings.maxTokens());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", settings.model());
        body.put("stream", false);
        body.put("think", settings.think());
        body.put("format", request.replySchema());
        body.put("options", options);
        body.put("messages", List.of(
                Map.of("role", "system", "content", request.systemPrompt()),
                Map.of("role", "user", "content", request.userContent())));
        return body;
    }

    /** The response of {@code /api/chat}: its usage, its stop reason, then the reply's JSON. */
    static AdvisorReply reply(String body, String configuredModel, JsonMapper json) {
        JsonNode root;
        try {
            root = body == null || body.isBlank() ? null : json.readTree(body);
        } catch (JacksonException e) {
            root = null;
        }
        if (root == null || !root.isObject()) {
            throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, AdvisorReply.Usage.NONE);
        }
        if (root.hasNonNull("error")) {
            log.warn("seating suggestion: Ollama returned an error body");
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        }
        AdvisorReply.Usage usage = new AdvisorReply.Usage(
                text(root, "model", configuredModel), count(root, "prompt_eval_count"), count(root, "eval_count"), 0, 0);
        if ("length".equals(text(root, "done_reason", ""))) {
            throw new AdvisorException(AdvisorFailure.AI_INCOMPLETE, usage);
        }
        JsonNode message = root.get("message");
        String content = message == null ? null : text(message, "content", null);
        if (content == null || content.isBlank()) {
            throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, usage);
        }
        return ReplyJson.parse(content, usage, json);
    }

    private static String text(JsonNode node, String name, String fallback) {
        JsonNode value = node.get(name);
        return value == null || !value.isString() ? fallback : value.asString();
    }

    private static long count(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value == null || !value.isNumber() ? 0 : value.asLong();
    }
}
