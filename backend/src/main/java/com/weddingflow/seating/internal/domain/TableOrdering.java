package com.weddingflow.seating.internal.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * "Renumber by position" (D-98, SEAT-14): tables are read top to bottom in rows, and each row in
 * the reading direction (left to right, or right to left for Hebrew; the map itself is never
 * mirrored). A table starts a new row when its {@code posY} is more than {@code rowTolerance}
 * below the first table of the current row.
 */
public final class TableOrdering {

    public enum ReadingDirection { LTR, RTL }

    public record Positioned(UUID id, int posX, int posY) {
    }

    public static final int DEFAULT_ROW_TOLERANCE = 100;
    public static final int MAX_ROW_TOLERANCE = 10_000;

    private TableOrdering() {
    }

    public static List<UUID> byPosition(List<Positioned> tables, ReadingDirection direction, int rowTolerance) {
        List<Positioned> byY = tables.stream()
                .sorted(Comparator.comparingInt(Positioned::posY).thenComparingInt(Positioned::posX)
                        .thenComparing(Positioned::id))
                .toList();
        Comparator<Positioned> inRow = Comparator.comparingInt(Positioned::posX);
        if (direction == ReadingDirection.RTL) {
            inRow = inRow.reversed();
        }
        inRow = inRow.thenComparing(Positioned::id);
        List<UUID> ordered = new ArrayList<>();
        List<Positioned> row = new ArrayList<>();
        int rowStart = 0;
        for (Positioned table : byY) {
            if (!row.isEmpty() && (long) table.posY() - rowStart > rowTolerance) {
                row.sort(inRow);
                row.forEach(t -> ordered.add(t.id()));
                row.clear();
            }
            if (row.isEmpty()) {
                rowStart = table.posY();
            }
            row.add(table);
        }
        row.sort(inRow);
        row.forEach(t -> ordered.add(t.id()));
        return ordered;
    }
}
