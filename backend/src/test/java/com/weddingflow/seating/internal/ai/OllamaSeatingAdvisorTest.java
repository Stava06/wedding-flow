package com.weddingflow.seating.internal.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.RestClient;

import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.RuleKind;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;
import com.weddingflow.seating.internal.domain.suggest.SubjectType;
import com.weddingflow.seating.internal.domain.suggest.SuggestionMode;

/** The Ollama request (D-113), its reply parsing and its failure mapping, without a real model. */
class OllamaSeatingAdvisorTest {

    private static final String BASE = "http://ollama.test:11434";
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final SeatingAiProperties.Ollama SETTINGS = new SeatingAiProperties.Ollama(URI.create(BASE),
            "qwen3:8b", Duration.ofMinutes(8), false, 0.2, 16384, 8192);
    private static final String REPLY = """
            {"assignments":[{"guest":"G1","table":"T1"}],"unplaced":[{"guest":"G2","reason":"no room"}],\
            "tableNotes":[{"table":"T1","why":"family"}],"summary":"ok"}""";

    private final JsonMapper json = JsonMapper.builder().build();
    private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final OllamaSeatingAdvisor advisor = new OllamaSeatingAdvisor(builder.build(), SETTINGS, json);

    private static AdvisorRequest request() {
        return new AdvisorRequest("SYSTEM", "USER", SuggestionPrompt.replySchema());
    }

    private ResponseActions expectChat(AtomicReference<String> body) {
        return server.expect(requestTo(BASE + "/api/chat"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(r -> body.set(((MockClientHttpRequest) r).getBodyAsString()));
    }

    private String ollamaResponse(String content, String doneReason) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("model", "qwen3:8b");
        response.put("message", Map.of("role", "assistant", "content", content, "thinking", "secret thoughts"));
        response.put("done", true);
        response.put("done_reason", doneReason);
        response.put("prompt_eval_count", 4321);
        response.put("eval_count", 765);
        return json.writeValueAsString(response);
    }

    private void assertFails(AdvisorFailure expected) {
        assertThatThrownBy(() -> advisor.propose(request()))
                .isInstanceOfSatisfying(AdvisorException.class, e -> assertThat(e.failure()).isEqualTo(expected));
        server.verify();
    }

    // ---- the request ---------------------------------------------------------------------------------

    @Test
    void the_request_is_one_non_streamed_chat_with_the_schema_as_format() {
        AtomicReference<String> sent = new AtomicReference<>();
        expectChat(sent).andRespond(withSuccess(ollamaResponse(REPLY, "stop"), MediaType.APPLICATION_JSON));

        advisor.propose(request());

        server.verify();
        JsonNode body = json.readTree(sent.get());
        assertThat(body.get("model").asString()).isEqualTo("qwen3:8b");
        assertThat(body.get("stream").asBoolean()).isFalse();
        assertThat(body.get("think").isBoolean()).isTrue();
        assertThat(body.get("think").asBoolean()).isFalse();
        assertThat(body.get("format")).isEqualTo(json.valueToTree(SuggestionPrompt.replySchema()));
        assertThat(body.get("format").get("additionalProperties").asBoolean()).isFalse();
        assertThat(body.get("format").get("required")).hasSize(8);   // D-115 added three, SEAT-23 moveNotes
        JsonNode options = body.get("options");
        assertThat(options.get("temperature").asDouble()).isEqualTo(0.2);
        assertThat(options.get("num_ctx").asInt()).isEqualTo(16384);
        assertThat(options.get("num_predict").asInt()).isEqualTo(8192);
        JsonNode messages = body.get("messages");
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).get("role").asString()).isEqualTo("system");
        assertThat(messages.get(0).get("content").asString()).isEqualTo("SYSTEM");
        assertThat(messages.get(1).get("role").asString()).isEqualTo("user");
        assertThat(messages.get(1).get("content").asString()).isEqualTo("USER");
    }

    @Test
    void thinking_is_sent_as_configured() {
        SeatingAiProperties.Ollama thinking = new SeatingAiProperties.Ollama(URI.create(BASE), "qwen3:8b",
                Duration.ofMinutes(8), true, 0.2, 16384, 8192);
        assertThat(OllamaSeatingAdvisor.body(request(), thinking).get("think")).isEqualTo(true);
    }

    /**
     * D-102 on the Ollama path: the wire body is the prompt's own system text, its aliased plan and
     * the schema, and nothing else; no real id or a name the guest service holds reaches the model.
     */
    @Test
    void the_request_body_carries_the_aliased_prompt_and_no_personal_data() {
        UUID household = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID g1 = UUID.randomUUID();
        UUID g2 = UUID.randomUUID();
        UUID g3 = UUID.randomUUID();
        UUID table = UUID.randomUUID();
        UUID tag = UUID.randomUUID();
        Map<UUID, Guest> guests = new LinkedHashMap<>();
        guests.put(g1, new Guest(g1, household, Set.of(tag), AgeGroup.ADULT, true));
        guests.put(g2, new Guest(g2, household, Set.of(tag), AgeGroup.CHILD, true));
        guests.put(g3, new Guest(g3, other, Set.of(), AgeGroup.ADULT, true));
        SeatingModel model = new SeatingModel(guests, List.of(new Table(table, 1, 10, TableShape.ROUND, 0, 0, false)),
                List.of(), Map.of(), Set.of(g1, g2, g3),
                List.of(new Rule(RuleKind.APART, new Subject(SubjectType.GUEST, g1), new Subject(SubjectType.GUEST, g3))),
                List.of());
        AdvisorRequest prompt = SuggestionPrompt.build(model, SuggestionMode.FILL_EMPTY, Map.of(tag, "Cousins"),
                "Kids near the exit.", json).request();
        AtomicReference<String> sent = new AtomicReference<>();
        expectChat(sent).andRespond(withSuccess(ollamaResponse(REPLY, "stop"), MediaType.APPLICATION_JSON));

        advisor.propose(prompt);

        String wire = sent.get();
        JsonNode body = json.readTree(wire);
        assertThat(UUID_TEXT.matcher(wire).find()).as("no real id").isFalse();
        for (UUID id : List.of(household, other, g1, g2, g3, table, tag)) {
            assertThat(wire).doesNotContain(id.toString());
        }
        assertThat(body.propertyNames()).containsExactlyInAnyOrder(
                "model", "stream", "think", "format", "options", "messages");
        assertThat(body.get("messages").get(0).get("content").asString()).isEqualTo(prompt.systemPrompt());
        assertThat(body.get("messages").get(1).get("content").asString()).isEqualTo(prompt.userContent());
        assertThat(body.get("messages").get(1).propertyNames()).containsExactlyInAnyOrder("role", "content");
        assertThat(wire).contains("Cousins").contains("Kids near the exit.");
    }

    // ---- the reply -----------------------------------------------------------------------------------

    @Test
    void a_reply_parses_into_aliases_text_and_usage() {
        expectChat(new AtomicReference<>()).andRespond(withSuccess(ollamaResponse(REPLY, "stop"),
                MediaType.APPLICATION_JSON));

        AdvisorReply reply = advisor.propose(request());

        server.verify();
        assertThat(reply.assignments()).containsExactly(new AdvisorReply.Assignment("G1", "T1"));
        assertThat(reply.unplaced()).containsExactly(new AdvisorReply.Unplaced("G2", "no room"));
        assertThat(reply.tableNotes()).containsExactly(new AdvisorReply.TableNote("T1", "family"));
        assertThat(reply.summary()).isEqualTo("ok");
        assertThat(reply.usage()).isEqualTo(new AdvisorReply.Usage("qwen3:8b", 4321, 765, 0, 0));
    }

    // ---- failures ------------------------------------------------------------------------------------

    @Test
    void a_refused_connection_is_unavailable() {
        expectChat(new AtomicReference<>()).andRespond(withException(new ConnectException("Connection refused")));
        assertFails(AdvisorFailure.AI_UNAVAILABLE);
    }

    @Test
    void a_timeout_is_unavailable() {
        expectChat(new AtomicReference<>()).andRespond(withException(new SocketTimeoutException("timed out")));
        assertFails(AdvisorFailure.AI_UNAVAILABLE);
    }

    @Test
    void a_missing_model_is_unavailable() {
        expectChat(new AtomicReference<>()).andRespond(withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"model 'qwen3:8b' not found\"}"));
        assertFails(AdvisorFailure.AI_UNAVAILABLE);
    }

    @Test
    void a_server_error_is_unavailable() {
        expectChat(new AtomicReference<>()).andRespond(withServerError());
        assertFails(AdvisorFailure.AI_UNAVAILABLE);
    }

    @Test
    void an_error_body_with_200_is_unavailable() {
        expectChat(new AtomicReference<>()).andRespond(withSuccess("{\"error\":\"out of memory\"}",
                MediaType.APPLICATION_JSON));
        assertFails(AdvisorFailure.AI_UNAVAILABLE);
    }

    @Test
    void a_reply_cut_at_the_token_limit_is_incomplete_and_keeps_its_usage() {
        expectChat(new AtomicReference<>()).andRespond(withSuccess(ollamaResponse("{\"assignments\":[", "length"),
                MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> advisor.propose(request()))
                .isInstanceOfSatisfying(AdvisorException.class, e -> {
                    assertThat(e.failure()).isEqualTo(AdvisorFailure.AI_INCOMPLETE);
                    assertThat(e.usage().outputTokens()).isEqualTo(765);
                });
    }

    @Test
    void a_body_that_is_not_json_is_invalid_output() {
        expectChat(new AtomicReference<>()).andRespond(withSuccess("<html>proxy</html>", MediaType.TEXT_HTML));
        assertFails(AdvisorFailure.AI_INVALID_OUTPUT);
    }

    @Test
    void an_empty_body_is_invalid_output() {
        expectChat(new AtomicReference<>()).andRespond(withSuccess("", MediaType.APPLICATION_JSON));
        assertFails(AdvisorFailure.AI_INVALID_OUTPUT);
    }

    @Test
    void content_that_does_not_fit_the_schema_is_invalid_output() {
        for (String content : new String[]{"not json", "", "{\"assignments\":{}}", "{}"}) {
            String body = ollamaResponse(content, "stop");
            assertThatThrownBy(() -> OllamaSeatingAdvisor.reply(body, "qwen3:8b", json))
                    .isInstanceOfSatisfying(AdvisorException.class,
                            e -> assertThat(e.failure()).isEqualTo(AdvisorFailure.AI_INVALID_OUTPUT));
        }
        assertThatThrownBy(() -> OllamaSeatingAdvisor.reply("{\"model\":\"qwen3:8b\",\"done\":true}", "qwen3:8b", json))
                .isInstanceOfSatisfying(AdvisorException.class,
                        e -> assertThat(e.failure()).isEqualTo(AdvisorFailure.AI_INVALID_OUTPUT));
    }

    // ---- the real client (loopback only, no model) ----------------------------------------------------

    @Test
    void the_real_client_maps_a_closed_port_to_unavailable() throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        SeatingAiProperties.Ollama closed = new SeatingAiProperties.Ollama(URI.create("http://127.0.0.1:" + port),
                "qwen3:8b", Duration.ofSeconds(5), false, 0.2, 16384, 8192);
        OllamaSeatingAdvisor real = new OllamaSeatingAdvisor(SeatingAdvisorConfiguration.ollamaClient(closed), closed,
                json);

        assertThatThrownBy(() -> real.propose(request()))
                .isInstanceOfSatisfying(AdvisorException.class,
                        e -> assertThat(e.failure()).isEqualTo(AdvisorFailure.AI_UNAVAILABLE));
    }

    @Test
    void the_real_client_times_out_a_slow_reply() throws IOException {
        HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slow.createContext("/api/chat", exchange -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        slow.start();
        try {
            SeatingAiProperties.Ollama settings = new SeatingAiProperties.Ollama(
                    URI.create("http://127.0.0.1:" + slow.getAddress().getPort()), "qwen3:8b",
                    Duration.ofMillis(300), false, 0.2, 16384, 8192);
            OllamaSeatingAdvisor real = new OllamaSeatingAdvisor(SeatingAdvisorConfiguration.ollamaClient(settings),
                    settings, json);
            long start = System.nanoTime();

            assertThatThrownBy(() -> real.propose(request()))
                    .isInstanceOfSatisfying(AdvisorException.class,
                            e -> assertThat(e.failure()).isEqualTo(AdvisorFailure.AI_UNAVAILABLE));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        } finally {
            slow.stop(0);
        }
    }
}
