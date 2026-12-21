package com.weddingflow.seating.internal.app;

import java.util.List;
import java.util.UUID;

import com.weddingflow.seating.internal.domain.suggest.UnplacedReason;

/**
 * A checked suggestion as stored in {@code seating_suggestion.result} (V14) and returned by the
 * API (SEAT-20): real ids only, never aliases or names (D-102). Notes are the AI's text for the
 * couple, with aliases replaced and capped ({@code SuggestionPrompt}).
 *
 * @param droppedAliases AI assignments dropped because an alias was unknown or repeated
 * @param repaired       guests the checker removed from the AI's proposal or seated itself
 */
public record SuggestionDraft(List<Seat> assignments, List<Unseated> unplaced, List<TableNote> tableNotes,
                              int droppedAliases, int repaired) {

    public SuggestionDraft {
        assignments = List.copyOf(assignments);
        unplaced = List.copyOf(unplaced);
        tableNotes = List.copyOf(tableNotes);
    }

    public record Seat(UUID guestId, UUID tableId) {
    }

    /** @param note the AI's reason, when it left the guest out itself; may be null */
    public record Unseated(UUID guestId, UnplacedReason reason, String note) {
    }

    public record TableNote(UUID tableId, String note) {
    }
}
