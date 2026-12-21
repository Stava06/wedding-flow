package com.weddingflow.seating.internal.ai;

import java.util.Map;

/**
 * Exactly what is sent to the AI (D-102): the stable system prompt (cached), the plan as aliased
 * JSON, and the JSON schema the reply must follow. Holds no name, email, note, meal or real id.
 */
public record AdvisorRequest(String systemPrompt, String userContent, Map<String, Object> replySchema) {

    @Override
    public String toString() {
        return "AdvisorRequest[" + userContent.length() + " chars]";   // never log the couple's text
    }
}
