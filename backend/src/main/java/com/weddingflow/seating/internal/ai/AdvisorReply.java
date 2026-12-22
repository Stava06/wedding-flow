package com.weddingflow.seating.internal.ai;

import java.util.List;
import java.util.Map;

/**
 * The AI's proposal in aliases, as its structured output returned it (D-101): who sits where, who
 * it left out and why, one note per table, a short summary, and (D-115) the tables it adds, removes
 * or makes larger. Untrusted until checked.
 *
 * @param newTables       new-table aliases (N1…) the proposal opens
 * @param removeTables    table aliases (T1…) the proposal removes
 * @param capacityChanges new capacities, by table or new-table alias
 * @param newTableShapes  D-120 (c): the shape the AI set for a new table, by new-table alias (the
 *                        raw value: ROUND or RECT; anything else is ignored)
 * @param moveNotes       SEAT-23: the AI's one-line reason per guest it moves ({@code FIX_WARNINGS})
 */
public record AdvisorReply(List<Assignment> assignments, List<Unplaced> unplaced, List<TableNote> tableNotes,
                           String summary, List<String> newTables, List<String> removeTables,
                           List<CapacityChange> capacityChanges, Map<String, String> newTableShapes,
                           List<MoveNote> moveNotes, Usage usage) {

    public AdvisorReply {
        assignments = List.copyOf(assignments);
        unplaced = List.copyOf(unplaced);
        tableNotes = List.copyOf(tableNotes);
        summary = summary == null ? "" : summary;
        newTables = newTables == null ? List.of() : newTables.stream().filter(java.util.Objects::nonNull).toList();
        removeTables = removeTables == null ? List.of()
                : removeTables.stream().filter(java.util.Objects::nonNull).toList();
        capacityChanges = capacityChanges == null ? List.of() : List.copyOf(capacityChanges);
        newTableShapes = newTableShapes == null ? Map.of() : Map.copyOf(newTableShapes);
        moveNotes = moveNotes == null ? List.of() : List.copyOf(moveNotes);
    }

    /** A proposal without move notes. */
    public AdvisorReply(List<Assignment> assignments, List<Unplaced> unplaced, List<TableNote> tableNotes,
                        String summary, List<String> newTables, List<String> removeTables,
                        List<CapacityChange> capacityChanges, Map<String, String> newTableShapes, Usage usage) {
        this(assignments, unplaced, tableNotes, summary, newTables, removeTables, capacityChanges, newTableShapes,
                List.of(), usage);
    }

    /** A proposal whose new tables keep the default shape. */
    public AdvisorReply(List<Assignment> assignments, List<Unplaced> unplaced, List<TableNote> tableNotes,
                        String summary, List<String> newTables, List<String> removeTables,
                        List<CapacityChange> capacityChanges, Usage usage) {
        this(assignments, unplaced, tableNotes, summary, newTables, removeTables, capacityChanges, Map.of(), List.of(),
                usage);
    }

    /** A proposal without table changes. */
    public AdvisorReply(List<Assignment> assignments, List<Unplaced> unplaced, List<TableNote> tableNotes,
                        String summary, Usage usage) {
        this(assignments, unplaced, tableNotes, summary, List.of(), List.of(), List.of(), Map.of(), List.of(), usage);
    }

    /** D-115: a table's proposed capacity; {@code capacity} null when the reply's value wasn't a number. */
    public record CapacityChange(String table, Integer capacity) {
    }

    public record Assignment(String guest, String table) {
    }

    public record Unplaced(String guest, String reason) {
    }

    public record TableNote(String table, String why) {
    }

    /** SEAT-23: why the AI moves a guest. */
    public record MoveNote(String guest, String why) {
    }

    /** Token usage, for the cost log and the stored counts. */
    public record Usage(String model, long inputTokens, long outputTokens, long cacheReadTokens,
                        long cacheWriteTokens) {

        public static final Usage NONE = new Usage("none", 0, 0, 0, 0);
    }
}
