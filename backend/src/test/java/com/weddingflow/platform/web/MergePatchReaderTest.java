package com.weddingflow.platform.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.Map;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Size;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingRole;

/** API.md §A5 merge patches and the field codes of PROBLEM_TYPES §5. */
class MergePatchReaderTest {

    record Patch(@Size(max = 5) String name, @Max(10) Integer count, WeddingRole role, long version) {
    }

    private static final jakarta.validation.ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
    private final MergePatchReader reader = new MergePatchReader(json, VALIDATOR);

    @AfterAll
    static void close() {
        FACTORY.close();
    }

    @Test
    void presentAbsentAndNullAreDistinguished() {
        MergePatch<Patch> patch = reader.read(json.readTree("{\"name\":null,\"version\":3}"), Patch.class);
        assertThat(patch.has("name")).isTrue();
        assertThat(patch.has("count")).isFalse();
        assertThat(patch.body().name()).isNull();
        assertThat(patch.body().version()).isEqualTo(3);
    }

    @Test
    void aMissingOrNullVersionIsVersionRequired() {
        for (String body : List.of("{\"name\":\"a\"}", "{\"version\":null}")) {
            DomainProblem problem = fail(body);
            assertThat(problem.extensions()).containsEntry("code", "VERSION_REQUIRED");
            assertThat(errors(problem)).containsExactly(Map.entry("/version", "VERSION_REQUIRED"));
        }
    }

    @Test
    void readErrorsMapToClosedCodes() {
        assertThat(errors(fail("[1]"))).containsExactly(Map.entry("", "MALFORMED_BODY"));
        assertThat(errors(fail("{\"version\":1,\"extra\":1}"))).containsExactly(Map.entry("/extra", "UNKNOWN_PROPERTY"));
        assertThat(errors(fail("{\"version\":1,\"role\":\"KING\"}"))).containsExactly(Map.entry("/role", "UNKNOWN_VALUE"));
        assertThat(errors(fail("{\"version\":1,\"count\":\"many\"}"))).containsExactly(Map.entry("/count", "INVALID_FORMAT"));
    }

    @Test
    void beanValidationMapsToClosedCodesSortedByPath() {
        assertThat(errors(fail("{\"version\":1,\"name\":\"toolong\",\"count\":11}")))
                .containsExactly(Map.entry("/count", "OUT_OF_RANGE"), Map.entry("/name", "TOO_LONG"));
    }

    private DomainProblem fail(String body) {
        DomainProblem problem = catchThrowableOfType(DomainProblem.class, () -> reader.read(json.readTree(body), Patch.class));
        assertThat(problem).as(body).isNotNull();
        assertThat(problem.type()).isEqualTo(ProblemType.VALIDATION_FAILED);
        return problem;
    }

    @SuppressWarnings("unchecked")
    static List<Map.Entry<String, String>> errors(DomainProblem problem) {
        return ((List<Map<String, Object>>) problem.extensions().get("errors")).stream()
                .map(e -> Map.entry((String) e.get("pointer"), (String) e.get("code"))).toList();
    }
}
