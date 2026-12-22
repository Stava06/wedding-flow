package com.weddingflow.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;

/**
 * OPERATIONS §7.2, HLD §9.1, TM-I2/TM-I10: no committed configuration turns on the logging that
 * would put tokens, cookies or personal data into the logs. Request details and headers
 * ({@code Authorization: Invitation <token>}, {@code Cookie}), SQL bind parameters (names, emails,
 * notes), mail session traces (recipients and bodies) and the Anthropic SDK's request and response
 * logging (the AI prompt and reply) all sit behind DEBUG/TRACE levels or explicit switches, so
 * this test fails on any of them. A developer can still turn one on for a local run from the
 * command line; it just never ships.
 */
class LoggingConfigurationTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Path REPO = Path.of("..");

    @Test
    void noConfigFileRaisesALoggerToDebugOrTrace() throws IOException {
        for (Path file : configFiles()) {
            Properties properties = load(file);
            for (String key : properties.stringPropertyNames()) {
                if (key.startsWith("logging.level.")) {
                    assertThat(properties.getProperty(key).trim().toUpperCase())
                            .as("%s in %s", key, file)
                            .isNotIn("DEBUG", "TRACE", "ALL");
                }
            }
        }
    }

    @Test
    void noConfigFileLogsRequestDetailsSqlOrMailSessions() throws IOException {
        for (Path file : configFiles()) {
            Properties properties = load(file);
            for (String key : List.of("spring.mvc.log-request-details", "spring.codec.log-request-details",
                    "spring.jpa.show-sql", "spring.jpa.properties.hibernate.show_sql",
                    "spring.mail.properties.mail.debug", "spring.mail.properties[mail.debug]",
                    "server.tomcat.accesslog.enabled")) {
                assertThat(properties.getProperty(key, "false").trim()).as("%s in %s", key, file).isEqualTo("false");
            }
        }
    }

    /** API.md §A9: the trace id (and the bound wedding id) is on every plain-text log line too. */
    @Test
    void theConsolePatternCarriesTheTraceAndWeddingIds() throws IOException {
        Properties properties = load(RESOURCES.resolve("application.yml"));
        assertThat(properties.getProperty("logging.pattern.correlation"))
                .contains("%X{traceId").contains("%X{weddingId");
    }

    /**
     * The Compose file and the env template never set a logger level, the Anthropic SDK's
     * {@code ANTHROPIC_LOG} (it logs whole requests and responses) or plain-text logs for the image.
     */
    @Test
    void theStackNeverEnablesPayloadLogging() throws IOException {
        for (Path file : List.of(REPO.resolve("compose.yaml"), REPO.resolve(".env.example"), Path.of("Dockerfile"))) {
            if (!Files.exists(file)) {
                continue;   // only in a full checkout
            }
            String text = Files.readString(file);
            assertThat(text).as(file.toString())
                    .doesNotContain("ANTHROPIC_LOG")
                    .doesNotContainPattern("(?i)LOGGING_LEVEL_[A-Z_]+\\s*[:=]\\s*\"?(debug|trace|all)");
        }
        assertThat(Files.readString(Path.of("Dockerfile"))).contains("ENV LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs");
    }

    private static List<Path> configFiles() throws IOException {
        try (Stream<Path> files = Files.list(RESOURCES)) {
            List<Path> found = files.filter(f -> f.getFileName().toString().matches("application.*\\.ya?ml")).toList();
            assertThat(found).isNotEmpty();
            return found;
        }
    }

    private static Properties load(Path file) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource(file));
        Properties properties = yaml.getObject();
        return properties == null ? new Properties() : properties;
    }
}
