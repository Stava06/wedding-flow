package com.weddingflow.seating.internal.domain.suggest;

/**
 * D-103: what an AI seating suggestion may change. {@code FILL_EMPTY} keeps every seated guest
 * where they are and seats the attending guests who have no seat; {@code START_OVER} re-plans
 * every attending guest, keeping only seats the couple still has to resolve (D-15 flags) and the
 * seats of guests who aren't attending. ("Fix warnings" is designed for a follow-up, D-103.)
 */
public enum SuggestionMode {
    FILL_EMPTY, START_OVER
}
