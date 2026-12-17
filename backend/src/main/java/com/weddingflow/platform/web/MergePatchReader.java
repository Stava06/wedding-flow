package com.weddingflow.platform.web;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/**
 * Reads a {@code PATCH} body (API.md §A5) into a {@link MergePatch}: unknown members and wrong
 * types → 400 {@code validation-failed}; Bean Validation on the typed body; a missing or
 * {@code null} {@code version} → 400 with {@code code = VERSION_REQUIRED}. Controllers take the
 * body as a {@link JsonNode} with {@code consumes = "application/merge-patch+json"} (anything
 * else is 415) and call {@link #read}.
 */
@Component
public class MergePatchReader {

    public static final String MEDIA_TYPE = "application/merge-patch+json";

    private final JsonMapper json;
    private final Validator validator;

    MergePatchReader(JsonMapper json, Validator validator) {
        this.json = json;
        this.validator = validator;
    }

    public <T> MergePatch<T> read(JsonNode patch, Class<T> type) {
        if (patch == null || !patch.isObject()) {
            throw invalid("/", "TYPE");
        }
        T body;
        try {
            body = json.treeToValue(patch, type);
        } catch (DatabindException e) {
            throw invalid(pointer(e), "INVALID");
        } catch (JacksonException e) {
            throw invalid("/", "INVALID");
        }
        Set<String> present = new LinkedHashSet<>();
        patch.propertyNames().forEach(present::add);
        if (!present.contains("version") || patch.get("version").isNull()) {
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, "The patch must contain the version.",
                    Map.of("code", "VERSION_REQUIRED", "errors", List.of(Map.of(
                            "pointer", "/version", "code", "VERSION_REQUIRED", "detail", "Required."))));
        }
        Set<ConstraintViolation<T>> violations = validator.validate(body);
        if (!violations.isEmpty()) {
            List<Map<String, Object>> errors = new ArrayList<>();
            violations.stream()
                    .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                    .forEach(v -> errors.add(Map.of(
                            "pointer", "/" + v.getPropertyPath().toString().replace('.', '/'),
                            "code", v.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName()
                                    .toUpperCase(java.util.Locale.ROOT),
                            "detail", "Invalid value.")));
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, "The request is invalid.", Map.of("errors", errors));
        }
        return new MergePatch<>(body, present);
    }

    private static String pointer(DatabindException e) {
        StringBuilder pointer = new StringBuilder();
        e.getPath().forEach(reference -> {
            pointer.append('/');
            pointer.append(reference.getPropertyName() != null ? reference.getPropertyName() : reference.getIndex());
        });
        return pointer.isEmpty() ? "/" : pointer.toString();
    }

    private static DomainProblem invalid(String pointer, String code) {
        return new DomainProblem(ProblemType.VALIDATION_FAILED, "The request is invalid.",
                Map.of("errors", List.of(Map.of("pointer", pointer, "code", code, "detail", "Invalid value."))));
    }
}
