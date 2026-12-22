package com.weddingflow.seating.internal.app;

import java.util.List;
import java.util.UUID;

import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.RaiseReason;
import com.weddingflow.seating.internal.domain.suggest.UnplacedReason;

/**
 * A checked suggestion as stored in {@code seating_suggestion.result} (V14) and returned by the
 * API (SEAT-20): real ids only, never aliases or names (D-102). Notes are the AI's text for the
 * couple, with aliases replaced and capped ({@code SuggestionPrompt}).
 *
 * <p>D-115 adds the table changes; a draft stored before them reads them as empty.
 *
 * @param droppedAliases  AI assignments and table changes dropped because an alias was unknown or repeated
 * @param repaired        guests the checker removed from the AI's proposal or seated itself
 * @param addedTables     tables the draft adds; their {@code id} becomes the real table's id at apply,
 *                        and {@code assignments} may point at it
 * @param removedTableIds empty plan tables the draft removes
 * @param capacityChanges raised capacities, of plan tables and of added ones
 */
public record SuggestionDraft(List<Seat> assignments, List<Unseated> unplaced, List<TableNote> tableNotes,
                              int droppedAliases, int repaired, List<AddedTable> addedTables,
                              List<UUID> removedTableIds, List<CapacityChange> capacityChanges) {

    public SuggestionDraft {
        assignments = List.copyOf(assignments);
        unplaced = List.copyOf(unplaced);
        tableNotes = List.copyOf(tableNotes);
        addedTables = addedTables == null ? List.of() : List.copyOf(addedTables);
        removedTableIds = removedTableIds == null ? List.of() : List.copyOf(removedTableIds);
        capacityChanges = capacityChanges == null ? List.of() : List.copyOf(capacityChanges);
    }

    public SuggestionDraft(List<Seat> assignments, List<Unseated> unplaced, List<TableNote> tableNotes,
                           int droppedAliases, int repaired) {
        this(assignments, unplaced, tableNotes, droppedAliases, repaired, List.of(), List.of(), List.of());
    }

    /**
     * A table the draft adds (D-115), automatically named, with the number and floor-map position
     * it was given when the draft was made. Apply keeps the number when it is still free.
     * {@code capacity} is its final size (D-120: the smallest step of 5 that holds its guests; a
     * raised one is also in {@code capacityChanges}, from the default size) and {@code shape} the one
     * the AI set (D-120 c). A draft stored before D-120 has the default size here and its raise in
     * {@code capacityChanges}; apply reads both forms.
     */
    public record AddedTable(UUID id, int number, int capacity, TableShape shape, int posX, int posY) {
    }

    /** A raised capacity (D-115): {@code from} the table's size when the draft was made. */
    public record CapacityChange(UUID tableId, int from, int to, RaiseReason reason) {
    }

    public record Seat(UUID guestId, UUID tableId) {
    }

    /** @param note the AI's reason, when it left the guest out itself; may be null */
    public record Unseated(UUID guestId, UnplacedReason reason, String note) {
    }

    public record TableNote(UUID tableId, String note) {
    }
}
