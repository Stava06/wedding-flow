package com.weddingflow.seating.internal.domain.suggest;

/**
 * D-103: what an AI seating suggestion may change. {@code FILL_EMPTY} keeps every seated guest
 * where they are and seats the attending guests who have no seat; {@code START_OVER} re-plans
 * every attending guest, keeping only seats the couple still has to resolve (D-15 flags) and the
 * seats of guests who aren't attending. {@code FIX_WARNINGS} (SEAT-23) keeps the plan and fixes its
 * warnings with the fewest changes: it unseats guests flagged as declined (D-15), moves whole
 * households off tables over capacity (D-107) or raises such a table's capacity, and moves an
 * infant flagged without family (D-111) to its family's table; everyone else stays.
 */
public enum SuggestionMode {
    FILL_EMPTY, START_OVER, FIX_WARNINGS
}
