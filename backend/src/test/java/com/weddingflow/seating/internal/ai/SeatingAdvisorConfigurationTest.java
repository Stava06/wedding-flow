package com.weddingflow.seating.internal.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.ai.SeatingAiProperties.Provider;

/** Which advisor the settings pick (D-113); nothing here contacts a model or the network. */
class SeatingAdvisorConfigurationTest {

    private static final String KEY = "sk-test-not-real";
    private static final SeatingAiProperties.Ollama OLLAMA = new SeatingAiProperties.Ollama(
            URI.create("http://localhost:11434"), "qwen3:8b", Duration.ofMinutes(8), false, 0.2, 16384, 8192);

    private final JsonMapper json = JsonMapper.builder().build();

    private static SeatingAiProperties props(Provider provider, String key, SeatingAiProperties.Ollama ollama) {
        return new SeatingAiProperties(provider, key, "claude-opus-5-5", "high", 32000, Duration.ofMinutes(4), 2,
                Duration.ofMinutes(10), ollama);
    }

    private SeatingAdvisor select(Provider provider, String key) {
        return SeatingAdvisorConfiguration.select(props(provider, key, OLLAMA), json);
    }

    @Test
    void unset_provider_is_claude_with_a_key_and_off_without_one() {
        assertThat(select(null, KEY)).isInstanceOf(ClaudeSeatingAdvisor.class);
        assertThat(select(null, "")).isInstanceOf(DisabledSeatingAdvisor.class);
        assertThat(select(null, null)).isInstanceOf(DisabledSeatingAdvisor.class);
    }

    @Test
    void off_is_off_even_with_a_key() {
        SeatingAdvisor advisor = select(Provider.OFF, KEY);
        assertThat(advisor).isInstanceOf(DisabledSeatingAdvisor.class);
        assertThat(advisor.available()).isFalse();
    }

    @Test
    void claude_needs_a_key() {
        assertThat(select(Provider.CLAUDE, KEY)).isInstanceOf(ClaudeSeatingAdvisor.class);
        assertThat(select(Provider.CLAUDE, KEY).available()).isTrue();
        assertThat(select(Provider.CLAUDE, " ").available()).isFalse();
    }

    @Test
    void ollama_needs_no_key_and_is_available_without_contacting_the_server() {
        assertThat(select(Provider.OLLAMA, null)).isInstanceOf(OllamaSeatingAdvisor.class);
        assertThat(select(Provider.OLLAMA, null).available()).isTrue();
        assertThat(select(Provider.OLLAMA, KEY)).as("the explicit provider wins over the key")
                .isInstanceOf(OllamaSeatingAdvisor.class);
    }

    @Test
    void ollama_settings_are_checked_at_startup() {
        SeatingAiProperties.Ollama tooSlow = new SeatingAiProperties.Ollama(URI.create("http://localhost:11434"),
                "qwen3:8b", Duration.ofMinutes(10), false, 0.2, 16384, 8192);
        SeatingAiProperties.Ollama noModel = new SeatingAiProperties.Ollama(URI.create("http://localhost:11434"),
                " ", Duration.ofMinutes(8), false, 0.2, 16384, 8192);
        SeatingAiProperties.Ollama notHttp = new SeatingAiProperties.Ollama(URI.create("file:///tmp/x"),
                "qwen3:8b", Duration.ofMinutes(8), false, 0.2, 16384, 8192);
        for (SeatingAiProperties.Ollama bad : new SeatingAiProperties.Ollama[]{tooSlow, noModel, notHttp, null}) {
            assertThatThrownBy(() -> SeatingAdvisorConfiguration.select(props(Provider.OLLAMA, null, bad), json))
                    .isInstanceOf(IllegalStateException.class);
        }
        // An Ollama block that doesn't fit is ignored when Ollama isn't the provider.
        assertThat(SeatingAdvisorConfiguration.select(props(null, KEY, tooSlow), json))
                .isInstanceOf(ClaudeSeatingAdvisor.class);
    }

    @Test
    void the_claude_retry_budget_is_still_checked() {
        SeatingAiProperties slow = new SeatingAiProperties(Provider.CLAUDE, KEY, "claude-opus-5-5", "high", 32000,
                Duration.ofMinutes(5), 2, Duration.ofMinutes(10), OLLAMA);
        assertThatThrownBy(() -> SeatingAdvisorConfiguration.select(slow, json))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void the_properties_never_print_the_key() {
        assertThat(props(Provider.CLAUDE, KEY, OLLAMA).toString()).doesNotContain(KEY).contains("provider=CLAUDE");
        assertThat(props(null, "", OLLAMA).toString()).contains("provider=OFF");
    }

    // ---- binding, as application.yml and the environment set it ----------------------------------------

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SeatingAiProperties.class)
    static class Binding {

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        SeatingAdvisor seatingAdvisor(SeatingAiProperties properties, JsonMapper json) {
            return SeatingAdvisorConfiguration.select(properties, json);
        }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Binding.class)
            .withPropertyValues(
                    "weddingflow.seating.ai.model=claude-opus-5-5",
                    "weddingflow.seating.ai.effort=high",
                    "weddingflow.seating.ai.max-tokens=32000",
                    "weddingflow.seating.ai.timeout=4m",
                    "weddingflow.seating.ai.max-concurrent=2",
                    "weddingflow.seating.ai.stale-after=10m",
                    "weddingflow.seating.ai.ollama.base-url=http://host.docker.internal:11434",
                    "weddingflow.seating.ai.ollama.model=qwen3:8b",
                    "weddingflow.seating.ai.ollama.timeout=8m",
                    "weddingflow.seating.ai.ollama.think=false",
                    "weddingflow.seating.ai.ollama.temperature=0.2",
                    "weddingflow.seating.ai.ollama.num-ctx=16384",
                    "weddingflow.seating.ai.ollama.max-tokens=8192");

    @Test
    void the_provider_binds_from_lower_case_and_an_empty_value_means_unset() {
        runner.withPropertyValues("weddingflow.seating.ai.provider=ollama", "weddingflow.seating.ai.api-key=")
                .run(context -> {
                    assertThat(context).hasSingleBean(OllamaSeatingAdvisor.class);
                    SeatingAiProperties bound = context.getBean(SeatingAiProperties.class);
                    assertThat(bound.ollama().baseUrl()).isEqualTo(URI.create("http://host.docker.internal:11434"));
                    assertThat(bound.ollama().timeout()).isEqualTo(Duration.ofMinutes(8));
                });
        runner.withPropertyValues("weddingflow.seating.ai.provider=", "weddingflow.seating.ai.api-key=" + KEY)
                .run(context -> assertThat(context).hasSingleBean(ClaudeSeatingAdvisor.class));
        runner.withPropertyValues("weddingflow.seating.ai.provider=", "weddingflow.seating.ai.api-key=")
                .run(context -> assertThat(context).hasSingleBean(DisabledSeatingAdvisor.class));
        runner.withPropertyValues("weddingflow.seating.ai.provider=OFF", "weddingflow.seating.ai.api-key=" + KEY)
                .run(context -> assertThat(context).hasSingleBean(DisabledSeatingAdvisor.class));
    }
}
