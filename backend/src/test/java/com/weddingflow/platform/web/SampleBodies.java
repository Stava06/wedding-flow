package com.weddingflow.platform.web;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * A minimal, well-formed request body for an operation, built from the generated OpenAPI document:
 * every required property with a plausible value of its type (and {@code version}, and for a merge
 * patch with nothing required its first plain property). It only has to get past the shape checks
 * that run before the use case, so that authorization is what answers; ids are random, so the use
 * case itself could never succeed.
 */
final class SampleBodies {

    /**
     * Rules the schema can't express (one-of-two fields, "at least one item"): extra properties,
     * filled in like the required ones.
     */
    private static final Map<String, List<String>> ALSO = Map.of(
            "createSeatingPin", List.of("tableId"),
            "restoreSeating", List.of("assignments"));

    private final JsonNode spec;

    SampleBodies(JsonNode spec) {
        this.spec = spec;
    }

    /** The body for {@code operationId}, or {@code null} when the operation takes no JSON body. */
    Object of(String operationId) {
        JsonNode operation = operation(operationId);
        JsonNode content = operation == null ? null : operation.path("requestBody").path("content");
        if (content == null || content.isMissingNode()) {
            return null;
        }
        Iterator<Map.Entry<String, JsonNode>> media = content.properties().iterator();
        while (media.hasNext()) {
            Map.Entry<String, JsonNode> entry = media.next();
            if (entry.getKey().contains("json")) {
                Object body = value(entry.getValue().path("schema"), "", entry.getKey().contains("merge-patch"));
                for (String also : ALSO.getOrDefault(operationId, List.of())) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> object = (Map<String, Object>) body;
                    object.put(also, value(properties(entry.getValue().path("schema")).path(also), also, false));
                }
                return body;
            }
        }
        return null;
    }

    private JsonNode operation(String operationId) {
        for (JsonNode path : spec.path("paths")) {
            for (JsonNode operation : path) {
                if (operationId.equals(operation.path("operationId").asString(""))) {
                    return operation;
                }
            }
        }
        return null;
    }

    private JsonNode properties(JsonNode schema) {
        if (schema.has("$ref")) {
            String ref = schema.get("$ref").asString();
            return properties(spec.path("components").path("schemas").path(ref.substring(ref.lastIndexOf('/') + 1)));
        }
        return schema.path("properties");
    }

    private Object value(JsonNode schema, String name, boolean patch) {
        if (schema.has("$ref")) {
            String ref = schema.get("$ref").asString();
            return value(spec.path("components").path("schemas").path(ref.substring(ref.lastIndexOf('/') + 1)),
                    name, patch);
        }
        for (String choice : List.of("oneOf", "anyOf", "allOf")) {
            if (schema.has(choice)) {
                return value(schema.get(choice).get(0), name, patch);
            }
        }
        if (schema.has("enum")) {
            return schema.get("enum").get(0).asString();
        }
        String type = type(schema);
        switch (type) {
            case "object" -> {
                Map<String, Object> object = new LinkedHashMap<>();
                JsonNode properties = schema.path("properties");
                schema.path("required").forEach(required -> object.put(required.asString(),
                        value(properties.path(required.asString()), required.asString(), false)));
                if (properties.has("version")) {
                    object.put("version", 0);
                }
                if (patch && object.keySet().stream().allMatch("version"::equals)) {
                    Iterator<Map.Entry<String, JsonNode>> all = properties.properties().iterator();
                    while (all.hasNext()) {
                        Map.Entry<String, JsonNode> property = all.next();
                        if (!property.getKey().equals("version") && !"object".equals(type(property.getValue()))) {
                            object.put(property.getKey(), value(property.getValue(), property.getKey(), false));
                            break;
                        }
                    }
                }
                return object;
            }
            case "array" -> {
                List<Object> items = new ArrayList<>();
                items.add(value(schema.path("items"), name, false));
                return items;
            }
            case "integer", "number" -> {
                return schema.has("minimum") ? Math.max(schema.get("minimum").asInt(), 1) : 1;
            }
            case "boolean" -> {
                return true;
            }
            default -> {
                return string(schema, name);
            }
        }
    }

    private static String type(JsonNode schema) {
        JsonNode type = schema.path("type");
        if (type.isArray()) {
            for (JsonNode t : type) {
                if (!"null".equals(t.asString())) {
                    return t.asString();
                }
            }
        }
        if (type.isString()) {
            return type.asString();
        }
        return schema.has("properties") ? "object" : "string";
    }

    private static String string(JsonNode schema, String name) {
        String format = schema.path("format").asString("");
        return switch (format) {
            case "uuid" -> UUID.randomUUID().toString();
            case "email" -> "someone@example.test";
            case "date" -> LocalDate.now().plusMonths(6).toString();
            case "date-time" -> "2030-01-01T10:00:00Z";
            case "time-local" -> "19:30";
            default -> name.equals("timeZone") ? "Asia/Jerusalem"
                    : name.equals("currency") ? "ILS"
                    : "x".repeat(Math.max(1, schema.path("minLength").asInt(1)));
        };
    }
}
