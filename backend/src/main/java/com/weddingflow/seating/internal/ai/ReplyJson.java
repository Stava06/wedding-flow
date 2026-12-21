package com.weddingflow.seating.internal.ai;

import java.util.ArrayList;
import java.util.List;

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
            return new AdvisorReply(assignments, unplaced, notes, field(root, "summary"), usage);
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

    private static String field(JsonNode node, String name) {
        JsonNode value = node == null ? null : node.get(name);
        return value == null || !value.isString() ? null : value.asString();
    }
}
