package com.weddingflow.seating.internal.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.helpers.BetaMessageAccumulator;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaRawMessageStreamEvent;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTextBlockParam;
import com.anthropic.models.beta.messages.MessageCreateParams;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link SeatingAdvisor} on the Claude API (D-101) through the official Java SDK, pinned in the
 * POM. One streamed Messages call per suggestion:
 * <ul>
 *   <li>model {@code claude-opus-5-5} (configurable); adaptive thinking, which is always on for
 *       this model, with {@code output_config.effort} set explicitly (default {@code high});</li>
 *   <li>structured output: {@code output_config.format} with the strict JSON schema of
 *       {@link SuggestionPrompt#replySchema()};</li>
 *   <li>the system prompt is one cached block ({@code cache_control: ephemeral}); it never
 *       changes between requests, so repeated suggestions read it from the cache;</li>
 *   <li>streamed and accumulated ({@link BetaMessageAccumulator}), because a large plan with
 *       thinking can take a minute and run past non-streaming limits;</li>
 *   <li>the server-side refusal fallback: the beta {@code server-side-fallback-2026-07-01} with
 *       {@code fallbacks: "default"}, so a refusal by a safety classifier is re-run on the
 *       recommended model instead of failing the suggestion.</li>
 * </ul>
 * {@code stop_reason} is checked before any content is read: {@code refusal} → AI_REFUSED,
 * {@code max_tokens} or a full context window → AI_INCOMPLETE. Every API error (after the SDK's
 * own retries) → AI_UNAVAILABLE. Logs carry the suggestion's counts and token usage only: never
 * the request, the reply, the key, or the API's error text (it can echo input).
 */
final class ClaudeSeatingAdvisor implements SeatingAdvisor {

    private static final Logger log = LoggerFactory.getLogger(ClaudeSeatingAdvisor.class);

    private final AnthropicClient client;
    private final SeatingAiProperties properties;
    private final JsonMapper json;

    ClaudeSeatingAdvisor(AnthropicClient client, SeatingAiProperties properties, JsonMapper json) {
        this.client = client;
        this.properties = properties;
        this.json = json;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public AdvisorReply propose(AdvisorRequest request) {
        MessageCreateParams params = params(request, properties);
        BetaMessage message;
        try (StreamResponse<BetaRawMessageStreamEvent> stream = client.beta().messages().createStreaming(params)) {
            BetaMessageAccumulator accumulator = BetaMessageAccumulator.create();
            stream.stream().forEach(accumulator::accumulate);
            message = accumulator.message();
        } catch (AnthropicServiceException e) {
            log.warn("seating suggestion: Claude API error status={} type={}", e.statusCode(),
                    e.type().map(Object::toString).orElse("unknown"));
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        } catch (AnthropicException e) {
            log.warn("seating suggestion: Claude API call failed: {}", e.getClass().getSimpleName());
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        }
        AdvisorReply.Usage usage = usage(message);
        BetaStopReason stop = message.stopReason().orElse(null);
        if (BetaStopReason.REFUSAL.equals(stop)) {
            throw new AdvisorException(AdvisorFailure.AI_REFUSED, usage);
        }
        if (BetaStopReason.MAX_TOKENS.equals(stop) || BetaStopReason.MODEL_CONTEXT_WINDOW_EXCEEDED.equals(stop)) {
            throw new AdvisorException(AdvisorFailure.AI_INCOMPLETE, usage);
        }
        StringBuilder text = new StringBuilder();
        message.content().forEach(block -> block.text().ifPresent(t -> text.append(t.text())));
        return parse(text.toString(), usage, json);
    }

    /** The Messages request; package-visible so a unit test can check every setting without a call. */
    static MessageCreateParams params(AdvisorRequest request, SeatingAiProperties properties) {
        return MessageCreateParams.builder()
                .model(properties.model())
                .maxTokens(properties.maxTokens())
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .systemOfBetaTextBlockParams(List.of(BetaTextBlockParam.builder()
                        .text(request.systemPrompt())
                        .cacheControl(BetaCacheControlEphemeral.builder().build())
                        .build()))
                .outputConfig(BetaOutputConfig.builder()
                        .effort(BetaOutputConfig.Effort.of(properties.effort()))
                        .format(BetaJsonOutputFormat.builder()
                                .schema(schema(request.replySchema()))
                                .build())
                        .build())
                .addUserMessage(request.userContent())
                .build();
    }

    private static BetaJsonOutputFormat.Schema schema(Map<String, Object> schema) {
        BetaJsonOutputFormat.Schema.Builder builder = BetaJsonOutputFormat.Schema.builder();
        schema.forEach((key, value) -> builder.putAdditionalProperty(key, JsonValue.from(value)));
        return builder.build();
    }

    private static AdvisorReply.Usage usage(BetaMessage message) {
        var u = message.usage();
        return new AdvisorReply.Usage(message.model().asString(), u.inputTokens(), u.outputTokens(),
                u.cacheReadInputTokens().orElse(0L), u.cacheCreationInputTokens().orElse(0L));
    }

    /** The structured output as a reply; anything that doesn't fit the schema → AI_INVALID_OUTPUT. */
    static AdvisorReply parse(String text, AdvisorReply.Usage usage, JsonMapper json) {
        try {
            JsonNode root = json.readTree(text);
            if (root == null || !root.isObject()) {
                throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, usage);
            }
            List<AdvisorReply.Assignment> assignments = new ArrayList<>();
            for (JsonNode a : array(root, "assignments", usage)) {
                assignments.add(new AdvisorReply.Assignment(field(a, "guest"), field(a, "table")));
            }
            List<AdvisorReply.Unplaced> unplaced = new ArrayList<>();
            for (JsonNode u : array(root, "unplaced", usage)) {
                unplaced.add(new AdvisorReply.Unplaced(field(u, "guest"), field(u, "reason")));
            }
            List<AdvisorReply.TableNote> notes = new ArrayList<>();
            for (JsonNode n : array(root, "tableNotes", usage)) {
                notes.add(new AdvisorReply.TableNote(field(n, "table"), field(n, "why")));
            }
            return new AdvisorReply(assignments, unplaced, notes, field(root, "summary"), usage);
        } catch (JacksonException e) {
            throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, usage);
        }
    }

    private static JsonNode array(JsonNode root, String name, AdvisorReply.Usage usage) {
        JsonNode node = root.get(name);
        if (node == null || !node.isArray()) {
            throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, usage);
        }
        return node;
    }

    private static String field(JsonNode node, String name) {
        JsonNode value = node == null ? null : node.get(name);
        return value == null || !value.isString() ? null : value.asString();
    }
}
