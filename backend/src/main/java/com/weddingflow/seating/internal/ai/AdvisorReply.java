package com.weddingflow.seating.internal.ai;

import java.util.List;

/**
 * The AI's proposal in aliases, as its structured output returned it (D-101): who sits where, who
 * it left out and why, one note per table, and a short summary. Untrusted until checked.
 */
public record AdvisorReply(List<Assignment> assignments, List<Unplaced> unplaced, List<TableNote> tableNotes,
                           String summary, Usage usage) {

    public AdvisorReply {
        assignments = List.copyOf(assignments);
        unplaced = List.copyOf(unplaced);
        tableNotes = List.copyOf(tableNotes);
        summary = summary == null ? "" : summary;
    }

    public record Assignment(String guest, String table) {
    }

    public record Unplaced(String guest, String reason) {
    }

    public record TableNote(String table, String why) {
    }

    /** Token usage, for the cost log and the stored counts. */
    public record Usage(String model, long inputTokens, long outputTokens, long cacheReadTokens,
                        long cacheWriteTokens) {

        public static final Usage NONE = new Usage("none", 0, 0, 0, 0);
    }
}
