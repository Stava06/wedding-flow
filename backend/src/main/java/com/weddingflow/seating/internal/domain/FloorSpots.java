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
