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
        assertThat(format.get("schema").get("required")).hasSize(7);   // D-115 added three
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
}
