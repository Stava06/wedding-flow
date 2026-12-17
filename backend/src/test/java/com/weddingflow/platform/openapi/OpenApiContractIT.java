package com.weddingflow.platform.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.weddingflow.support.AbstractPostgresIT;

/**
 * Code-first contract (D-12, ADR-005 §2, API.md §C2). springdoc generates the document from the
 * controllers; this test writes it to {@code target/openapi/openapi.yaml} and fails when it
 * differs from the committed {@code contracts/openapi.yaml}. CI also diffs the two files, so the
 * log shows the change. To accept a change: {@code ./mvnw verify -Dit.test=OpenApiContractIT
 * -Dopenapi.update=true}, review the diff, commit (contracts/ changes are owner-merged).
 *
 * <p>It also checks that every operationId is a row of the THREAT_MODEL §5 authorization matrix
 * (AT-08), so a new endpoint can't ship without its matrix row.
 */
class OpenApiContractIT extends AbstractPostgresIT {

    private static final Path COMMITTED = Path.of("..", "contracts", "openapi.yaml");
    private static final Path GENERATED = Path.of("target", "openapi", "openapi.yaml");
    private static final Path THREAT_MODEL = Path.of("..", "docs", "security", "THREAT_MODEL.md");

    @Autowired
    MockMvc mvc;

    @Test
    void generatedContractMatchesTheCommittedOne() throws Exception {
        String generated = generate();
        Files.createDirectories(GENERATED.getParent());
        Files.writeString(GENERATED, generated);
        if (Boolean.getBoolean("openapi.update")) {
            Files.writeString(COMMITTED, generated);
        }

        assertThat(COMMITTED).as("contracts/openapi.yaml (regenerate with -Dopenapi.update=true)").exists();
        assertThat(Files.readString(COMMITTED))
                .as("contracts/openapi.yaml is stale: regenerate with -Dopenapi.update=true and commit")
                .isEqualTo(generated);
    }

    @Test
    void contractIsOpenApi31WithTheSessionSchemeAndProblemResponses() throws Exception {
        String spec = generate();
        assertThat(spec).startsWith("openapi: 3.1.0");
        assertThat(spec).contains("__Host-SESSION", "application/problem+json", "x-problem-types");
        // Only the versioned API is documented; framework endpoints are not part of the contract.
        assertThat(paths(spec)).allMatch(path -> path.startsWith("/api/v1/"));
    }

    @Test
    void everyOperationIdHasAnAuthorizationMatrixRow() throws Exception {
        Set<String> operationIds = new TreeSet<>();
        Matcher matcher = Pattern.compile("operationId: (\\w+)").matcher(generate());
        while (matcher.find()) {
            operationIds.add(matcher.group(1));
        }
        String threatModel = Files.readString(THREAT_MODEL);
        String matrix = threatModel.substring(threatModel.indexOf("## 5."), threatModel.indexOf("## 6."));

        assertThat(operationIds).isNotEmpty();
        assertThat(operationIds).allSatisfy(id -> assertThat(matrix).contains("`" + id + "`"));
    }

    private String generate() throws Exception {
        byte[] body = mvc.perform(get("/v3/api-docs.yaml"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        String yaml = new String(body, StandardCharsets.UTF_8).replace("\r\n", "\n");
        return yaml.endsWith("\n") ? yaml : yaml + "\n";
    }

    private static Set<String> paths(String spec) throws IOException {
        Set<String> paths = new TreeSet<>();
        Matcher matcher = Pattern.compile("^  (/\\S*):$", Pattern.MULTILINE).matcher(spec);
        while (matcher.find()) {
            paths.add(matcher.group(1));
        }
        assertThat(paths).isNotEmpty();
        return paths;
    }
}
