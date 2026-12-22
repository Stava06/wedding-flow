package com.weddingflow.seating.internal.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Parses the reply text every advisor gets back as structured output (the JSON of
 * {@link SuggestionPrompt#replySchema()}) into an {@link AdvisorReply}; shared by the Claude and
 * the Ollama advisors so both treat a malformed reply the same way.
 */
final class ReplyJson {

    private ReplyJson() {
    }

    /** The structured output as a reply; anything that doesn't fit the schema → AI_INVALID_OUTPUT. */
    static AdvisorReply parse(String text, AdvisorReply.Usage usage, JsonMapper json) {
        try {
            JsonNode root = json.readTree(text);
            if (root == null || !root.isObject()) {
                throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, usage);
            }
            List<AdvisorReply.Assignment> assignments = new ArrayList<>();
            for (JsonNode a : array(root, "assignments", usage)) {
                assignments.add(new AdvisorReply.Assignment(field(a, "guest"), field(a, "table")));
            }
            List<AdvisorReply.Unplaced> unplaced = new ArrayList<>();
            for (JsonNode u : array(root, "unplaced", usage)) {
                unplaced.add(new AdvisorReply.Unplaced(field(u, "guest"), field(u, "reason")));
            }
            List<AdvisorReply.TableNote> notes = new ArrayList<>();
            for (JsonNode n : array(root, "tableNotes", usage)) {
                notes.add(new AdvisorReply.TableNote(field(n, "table"), field(n, "why")));
            }
            List<String> newTables = new ArrayList<>();
            Map<String, String> shapes = new LinkedHashMap<>();
            for (JsonNode n : optionalArray(root, "newTables", usage)) {
                if (n.isObject()) {                          // D-120 (c): {table, shape}
                    String table = field(n, "table");
                    String shape = field(n, "shape");
                    newTables.add(table);
                    if (table != null && shape != null) {
                        shapes.putIfAbsent(table.trim(), shape.trim());
                    }
                } else {
                    newTables.add(n.isString() ? n.asString() : null);   // the D-115 form: an alias
                }
            }
            List<String> removeTables = new ArrayList<>();
            for (JsonNode n : optionalArray(root, "removeTables", usage)) {
                removeTables.add(n.isString() ? n.asString() : null);
            }
            List<AdvisorReply.CapacityChange> capacities = new ArrayList<>();
            for (JsonNode c : optionalArray(root, "capacityChanges", usage)) {
                JsonNode value = c == null ? null : c.get("capacity");
                capacities.add(new AdvisorReply.CapacityChange(field(c, "table"),
                        value != null && value.canConvertToInt() && value.isIntegralNumber() ? value.asInt() : null));
            }
            return new AdvisorReply(assignments, unplaced, notes, field(root, "summary"), newTables, removeTables,
                    capacities, shapes, usage);
        } catch (JacksonException e) {
            throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, usage);
        }
    }

    private static JsonNode array(JsonNode root, String name, AdvisorReply.Usage usage) {
        JsonNode node = root.get(name);
        if (node == null || !node.isArray()) {
            throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, usage);
        }
        return node;
    }

    /**
     * D-115's arrays: a reply that leaves one out (a model that ignored the newer schema fields)
     * proposes no such change; one that isn't an array is invalid.
     */
    private static JsonNode optionalArray(JsonNode root, String name, AdvisorReply.Usage usage) {
        JsonNode node = root.get(name);
        if (node == null || node.isNull()) {
            return tools.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
        }
        if (!node.isArray()) {
            throw new AdvisorException(AdvisorFailure.AI_INVALID_OUTPUT, usage);
        }
        return node;
    }

    private static String field(JsonNode node, String name) {
        JsonNode value = node == null ? null : node.get(name);
        return value == null || !value.isString() ? null : value.asString();
    }
}
