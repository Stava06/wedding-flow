package com.weddingflow.seating.internal.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.MessageCreateParams;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Claude request settings (D-101) and the reply parsing, without a network call. */
class ClaudeSeatingAdvisorTest {

    private static final SeatingAiProperties PROPERTIES = new SeatingAiProperties(null, "sk-test-not-real",
            "claude-opus-5-5", "high", 32000, Duration.ofMinutes(4), 2, Duration.ofMinutes(10), null);

    private final JsonMapper json = JsonMapper.builder().build();

    private JsonNode body() throws Exception {
        AdvisorRequest request = new AdvisorRequest("SYSTEM", "USER", SuggestionPrompt.replySchema());
        MessageCreateParams params = ClaudeSeatingAdvisor.params(request, PROPERTIES);
        assertThat(params.betas()).hasValueSatisfying(b -> assertThat(b)
                .contains(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01));
        return json.readTree(ObjectMappers.jsonMapper().writeValueAsString(params._body()));
    }

    @Test
    void the_request_uses_the_configured_model_effort_and_structured_output() throws Exception {
        JsonNode body = body();

        assertThat(body.get("model").asString()).isEqualTo("claude-opus-5-5");
        assertThat(body.get("max_tokens").asLong()).isEqualTo(32000);
        assertThat(body.get("output_config").get("effort").asString()).isEqualTo("high");
        JsonNode format = body.get("output_config").get("format");
        assertThat(format.get("type").asString()).isEqualTo("json_schema");
        assertThat(format.get("schema").get("additionalProperties").asBoolean()).isFalse();
        assertThat(format.get("schema").get("required")).hasSize(8);   // D-115 added three, SEAT-23 moveNotes
        assertThat(body.has("thinking")).as("adaptive thinking is the model's default").isFalse();
        assertThat(body.has("temperature")).isFalse();
    }

    @Test
    void the_system_prompt_is_cached_and_the_server_side_fallback_is_on() throws Exception {
        JsonNode body = body();

        JsonNode system = body.get("system").get(0);
        assertThat(system.get("text").asString()).isEqualTo("SYSTEM");
        assertThat(system.get("cache_control").get("type").asString()).isEqualTo("ephemeral");
        assertThat(body.get("fallbacks").asString()).isEqualTo("default");
        assertThat(body.get("messages").get(0).get("content").asString()).isEqualTo("USER");
    }

    @Test
    void the_properties_never_print_the_key() {
        assertThat(PROPERTIES.toString()).doesNotContain("sk-test-not-real").contains("apiKey=set");
        assertThat(new AdvisorRequest("s", "secret plan", Map.of()).toString()).doesNotContain("secret plan");
    }

    @Test
    void a_reply_parses_into_aliases_and_text() {
        AdvisorReply reply = ReplyJson.parse("""
                {"assignments":[{"guest":"G1","table":"T1"}],"unplaced":[{"guest":"G2","reason":"no room"}],
                 "tableNotes":[{"table":"T1","why":"family"}],"summary":"ok"}""", AdvisorReply.Usage.NONE, json);

        assertThat(reply.assignments()).containsExactly(new AdvisorReply.Assignment("G1", "T1"));
        assertThat(reply.unplaced()).containsExactly(new AdvisorReply.Unplaced("G2", "no room"));
        assertThat(reply.tableNotes()).containsExactly(new AdvisorReply.TableNote("T1", "family"));
        assertThat(reply.summary()).isEqualTo("ok");
    }

    @Test
    void output_that_does_not_fit_the_schema_is_invalid() {
        for (String text : new String[]{"not json", "[]", "{\"assignments\":{}}", "{}",
                "{\"assignments\":[],\"unplaced\":[]}"}) {
            assertThatThrownBy(() -> ReplyJson.parse(text, AdvisorReply.Usage.NONE, json))
                    .isInstanceOfSatisfying(AdvisorException.class,
                            e -> assertThat(e.failure()).isEqualTo(AdvisorFailure.AI_INVALID_OUTPUT));
        }
    }

    @Test
    void without_a_key_the_feature_is_off() {
        SeatingAiProperties none = new SeatingAiProperties(null, "", "claude-opus-5-5", "high", 32000,
                Duration.ofMinutes(4), 2, Duration.ofMinutes(10), null);
        assertThat(none.hasKey()).isFalse();
        assertThat(new DisabledSeatingAdvisor().available()).isFalse();
    }

    /**
     * #84 review: the SDK's timeout bounds each read, not a stream that keeps sending data. A server
     * that streams a ping every 100 ms forever must still end the call at the advisor's deadline.
     */
    @Test
    void a_stream_that_keeps_trickling_ends_at_the_wall_clock_deadline() throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/messages", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write(("event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"m\","
                        + "\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-opus-5-5\",\"content\":[],"
                        + "\"stop_reason\":null,\"stop_sequence\":null,\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}}\n\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                for (int i = 0; i < 600; i++) {
                    out.write("event: ping\ndata: {\"type\":\"ping\"}\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.flush();
                    Thread.sleep(100);
                }
            } catch (InterruptedException | java.io.IOException e) {
                // the client went away: expected
            }
        });
        server.start();
        try {
            var client = com.anthropic.client.okhttp.AnthropicOkHttpClient.builder()
                    .apiKey("sk-test-not-real")
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                    .timeout(Duration.ofSeconds(30))
                    .maxRetries(0)
                    .build();
            ClaudeSeatingAdvisor advisor = new ClaudeSeatingAdvisor(client, PROPERTIES, json, Duration.ofSeconds(1));
            long start = System.nanoTime();

            assertThatThrownBy(() -> advisor.propose(new AdvisorRequest("SYSTEM", "USER", SuggestionPrompt.replySchema())))
                    .isInstanceOfSatisfying(AdvisorException.class,
                            e -> assertThat(e.failure()).isEqualTo(AdvisorFailure.AI_UNAVAILABLE));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
            assertThat(advisor.maxCallTime()).isEqualTo(Duration.ofSeconds(1));
        } finally {
            server.stop(0);
        }
    }
}
