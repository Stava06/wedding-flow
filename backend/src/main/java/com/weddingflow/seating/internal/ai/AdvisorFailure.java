package com.weddingflow.seating.internal.ai;

/**
 * Why a proposal failed (stored as the suggestion's {@code error_code}, PROBLEM_TYPES §6a).
 * <ul>
 *   <li>{@code AI_REFUSED}: {@code stop_reason: refusal}, after the server-side fallback.</li>
 *   <li>{@code AI_INCOMPLETE}: {@code max_tokens} or the context window ran out.</li>
 *   <li>{@code AI_INVALID_OUTPUT}: no text, or text that isn't the schema's JSON.</li>
 *   <li>{@code AI_UNAVAILABLE}: the API failed (network, 429, 5xx, authentication) after the SDK's retries.</li>
 * </ul>
 */
public enum AdvisorFailure {
    AI_REFUSED, AI_INCOMPLETE, AI_INVALID_OUTPUT, AI_UNAVAILABLE
}
