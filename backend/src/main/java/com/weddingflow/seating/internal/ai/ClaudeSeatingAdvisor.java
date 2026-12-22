package com.weddingflow.seating.internal.ai;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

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
 * <b>Wall-clock bound.</b> The SDK's {@code timeout} bounds each attempt's reads, not a stream that
 * keeps trickling data. The whole call (every retry included) therefore runs on its own virtual
 * thread under a deadline, {@code timeout × (max-retries + 1)}: past it the stream is closed and the
 * suggestion fails as AI_UNAVAILABLE, before {@code stale-after} would drop the answer (#84 review).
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
    private final Duration deadline;
    private final ExecutorService calls = Executors.newVirtualThreadPerTaskExecutor();

    /** @param deadline the wall-clock bound of one {@link #propose} call, retries included */
    ClaudeSeatingAdvisor(AnthropicClient client, SeatingAiProperties properties, JsonMapper json, Duration deadline) {
        this.client = client;
        this.properties = properties;
        this.json = json;
        this.deadline = deadline;
    }

    @Override
    public Duration maxCallTime() {
        return deadline;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public AdvisorReply propose(AdvisorRequest request) {
        MessageCreateParams params = params(request, properties);
        BetaMessage message = streamWithin(params);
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
        return ReplyJson.parse(text.toString(), usage, json);
    }

    /** The streamed call on its own thread, abandoned (and its stream closed) at the deadline. */
    private BetaMessage streamWithin(MessageCreateParams params) {
        AtomicReference<StreamResponse<BetaRawMessageStreamEvent>> open = new AtomicReference<>();
        CompletableFuture<BetaMessage> call = CompletableFuture.supplyAsync(() -> {
            try (StreamResponse<BetaRawMessageStreamEvent> stream = client.beta().messages().createStreaming(params)) {
                open.set(stream);
                BetaMessageAccumulator accumulator = BetaMessageAccumulator.create();
                stream.stream().forEach(accumulator::accumulate);
                return accumulator.message();
            }
        }, calls);
        try {
            return call.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            StreamResponse<BetaRawMessageStreamEvent> stream = open.get();
            if (stream != null) {
                calls.execute(stream::close);           // never block the run on a stuck connection
            }
            log.warn("seating suggestion: Claude API call ran past its {} s deadline", deadline.toSeconds());
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof AnthropicServiceException service) {
                log.warn("seating suggestion: Claude API error status={} type={}", service.statusCode(),
                        service.type().map(Object::toString).orElse("unknown"));
            } else if (e.getCause() instanceof AnthropicException) {
                log.warn("seating suggestion: Claude API call failed: {}", e.getCause().getClass().getSimpleName());
            } else if (e.getCause() instanceof RuntimeException unexpected) {
                throw unexpected;                       // the runner records INTERNAL_ERROR
            } else {
                throw new IllegalStateException(e.getCause());
            }
            throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
        }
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
}
