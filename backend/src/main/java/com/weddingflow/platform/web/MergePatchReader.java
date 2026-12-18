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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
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
            throw FieldErrors.single("", FieldErrorCode.MALFORMED_BODY, "The body must be a JSON object.");
        }
        Set<String> present = new LinkedHashSet<>();
        patch.propertyNames().forEach(present::add);
        if (!present.contains("version") || patch.get("version").isNull()) {
            throw FieldErrors.named("/version", FieldErrorCode.VERSION_REQUIRED,
                    "The patch must contain the version.");
        }
        T body;
        try {
            body = json.treeToValue(patch, type);
        } catch (JacksonException e) {
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, "The request is invalid.",
                    Map.of("errors", FieldErrorMapping.items(e)));
        }
        Set<ConstraintViolation<T>> violations = validator.validate(body);
        if (!violations.isEmpty()) {
            List<Map<String, Object>> errors = new ArrayList<>();
            violations.stream()
                    .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                    .forEach(v -> errors.add(FieldErrorMapping.item(v)));
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, "The request is invalid.", Map.of("errors", errors));
        }
        return new MergePatch<>(body, present);
    }
}
