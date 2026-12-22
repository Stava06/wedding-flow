package com.weddingflow.seating.internal.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * D-115: where the tables an AI seating suggestion adds go on the floor map (D-99). The map is cut
 * into cells of one grid step (the SPA's grid, {@link #STEP}; a table is drawn no larger than one
 * cell, D-109), and a new table takes the first cells, top to bottom and then left to right, that
 * overlap no table and no venue item (a turned item by its bounding box, D-108). The search covers
 * at least {@link #COLUMNS} columns from the left edge of what is already on the map (or 0), and as
 * many rows as it needs below. Deterministic, so a draft and its apply agree.
 */
public final class FloorSpots {

    /** One grid step of the floor map, in canvas units. */
    public static final int STEP = 200;
    /** The narrowest row the search uses (the table inventory's row width, API.md §B9). */
    public static final int COLUMNS = 8;

    /** An occupied rectangle of the map: top-left corner, size and rotation (0–359, clockwise about the centre). */
    public record Box(int x, int y, int width, int height, int rotation) {

        /** A table: one grid cell at its position. */
        public static Box table(int x, int y) {
            return new Box(x, y, STEP, STEP, 0);
        }
    }

    /** A free position (top-left corner of a cell). */
    public record Spot(int x, int y) {
    }

    private FloorSpots() {
    }

    /** {@code count} free cells, in reading order; each spot found is taken before the next is searched. */
    public static List<Spot> free(Collection<Box> occupied, int count) {
        List<long[]> taken = new ArrayList<>();
        for (Box box : occupied) {
            taken.add(bounds(box));
        }
        long minX = Math.min(0, taken.stream().mapToLong(b -> b[0]).min().orElse(0));
        long maxX = taken.stream().mapToLong(b -> b[2]).max().orElse(0);
        long minY = Math.min(0, taken.stream().mapToLong(b -> b[1]).min().orElse(0));
        long left = Math.floorDiv(minX, STEP) * STEP;
        int columns = (int) Math.max(COLUMNS, Math.min(1_000, Math.floorDiv(maxX - left, STEP) + 1));
        long top = Math.floorDiv(minY, STEP) * STEP;
        List<Spot> out = new ArrayList<>(count);
        for (long y = top; out.size() < count && y + STEP <= SeatingTable.POSITION_LIMIT; y += STEP) {
            for (int c = 0; c < columns && out.size() < count; c++) {
                long x = left + (long) c * STEP;
                if (x + STEP > SeatingTable.POSITION_LIMIT) {
                    break;
                }
                long[] cell = {x, y, x + STEP, y + STEP};
                if (taken.stream().noneMatch(b -> overlaps(b, cell))) {
                    taken.add(cell);
                    out.add(new Spot((int) x, (int) y));
                }
            }
        }
        return out;
    }

    /** How many grid steps around the anchor {@link #nearest} searches. */
    static final int NEAREST_RADIUS = 12;

    /**
     * D-116 (b): {@code count} free cells nearest the anchor (the couple's table's top-left
     * corner), closest first by distance between the cells' corners, ties top to bottom then left
     * to right. Cells are aligned to the anchor's grid, never left of or above 0 (the canvas's
     * origin), and miss every occupied box. When the search window around the anchor runs out,
     * the rest come from {@link #free}. Deterministic.
     */
    public static List<Spot> nearest(Collection<Box> occupied, int anchorX, int anchorY, int count) {
        List<long[]> taken = new ArrayList<>();
        for (Box box : occupied) {
            taken.add(bounds(box));
        }
        List<long[]> candidates = new ArrayList<>();
        for (int dy = -NEAREST_RADIUS; dy <= NEAREST_RADIUS; dy++) {
            for (int dx = -NEAREST_RADIUS; dx <= NEAREST_RADIUS; dx++) {
                long x = anchorX + (long) dx * STEP;
                long y = anchorY + (long) dy * STEP;
                if (x < 0 || y < 0 || x + STEP > SeatingTable.POSITION_LIMIT || y + STEP > SeatingTable.POSITION_LIMIT) {
                    continue;
                }
                candidates.add(new long[] {x, y, (long) dx * dx + (long) dy * dy, dy, dx});
            }
        }
        candidates.sort(java.util.Comparator.<long[]>comparingLong(c -> c[2]).thenComparingLong(c -> c[3])
                .thenComparingLong(c -> c[4]));
        List<Spot> out = new ArrayList<>(count);
        List<Box> boxes = new ArrayList<>(occupied);
        for (long[] c : candidates) {
            if (out.size() == count) {
                break;
            }
            long[] cell = {c[0], c[1], c[0] + STEP, c[1] + STEP};
            if (taken.stream().noneMatch(b -> overlaps(b, cell))) {
                taken.add(cell);
                out.add(new Spot((int) c[0], (int) c[1]));
                boxes.add(Box.table((int) c[0], (int) c[1]));
            }
        }
        if (out.size() < count) {
            out.addAll(free(boxes, count - out.size()));
        }
        return out;
    }

    /** Whether {@code box} misses every occupied rectangle. */
    public static boolean isFree(Collection<Box> occupied, Box box) {
        long[] cell = bounds(box);
        return occupied.stream().noneMatch(b -> overlaps(bounds(b), cell));
    }

    /** {minX, minY, maxX, maxY} of the box, turned about its centre. */
    static long[] bounds(Box box) {
        if (box.rotation() % 180 == 0) {
            return new long[] {box.x(), box.y(), (long) box.x() + box.width(), (long) box.y() + box.height()};
        }
        double radians = Math.toRadians(box.rotation());
        double cos = Math.abs(Math.cos(radians));
        double sin = Math.abs(Math.sin(radians));
        double w = box.width() * cos + box.height() * sin;
        double h = box.width() * sin + box.height() * cos;
        double cx = box.x() + box.width() / 2.0;
        double cy = box.y() + box.height() / 2.0;
        return new long[] {(long) Math.floor(cx - w / 2), (long) Math.floor(cy - h / 2),
                (long) Math.ceil(cx + w / 2), (long) Math.ceil(cy + h / 2)};
    }

    private static boolean overlaps(long[] a, long[] b) {
        return a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3];
    }
}
