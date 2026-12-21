package com.weddingflow.seating.internal.ai;

/**
 * The port to the AI that proposes a first seating (D-101, SEAT-18). The production adapter is
 * {@link ClaudeSeatingAdvisor} (the Claude API); {@link OllamaSeatingAdvisor} runs a local model for
 * development (D-113); with neither configured it is {@link DisabledSeatingAdvisor} and the feature
 * is off ({@code aiSuggestionsAvailable: false}). {@link SeatingAdvisorConfiguration} picks one.
 * Tests use a fake: no test or CI run ever calls a real model.
 *
 * <p>The request holds aliases only (G1, H1, T1…), never a name, an email, a note, a meal or a
 * real id (D-102); {@link SuggestionPrompt} builds it and maps the reply back. The reply is only
 * a proposal: the checker enforces every hard rule after it.
 */
public interface SeatingAdvisor {

    /** Whether suggestions can run at all (a provider is configured). */
    boolean available();

    /**
     * One proposal. Blocking; may take a minute. Never called inside a database transaction.
     *
     * @throws AdvisorException with the closed failure code; the message never carries PII
     */
    AdvisorReply propose(AdvisorRequest request);
}
