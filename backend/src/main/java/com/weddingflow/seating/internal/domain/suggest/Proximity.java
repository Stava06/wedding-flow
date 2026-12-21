package com.weddingflow.seating.internal.domain.suggest;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Area;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/**
 * "Near a venue item" for a pin (D-104 b), deterministic so the checker and the couple agree: a
 * table is near an item when its position is at most {@link #NEAR_DISTANCE} canvas units from the
 * item's rectangle (two grid steps of the floor map); when no table is that close, the closest
 * table(s) count as near, so a pin is never impossible because of the map's scale.
 */
public final class Proximity {

    /** Two grid steps of the floor map (the SPA's grid is 200 units). */
    public static final long NEAR_DISTANCE = 400;

    private Proximity() {
    }

    public static Set<UUID> near(Area area, Collection<Table> tables) {
        Set<UUID> within = tables.stream().filter(t -> distanceSquared(area, t) <= NEAR_DISTANCE * NEAR_DISTANCE)
                .map(Table::id).collect(Collectors.toSet());
        if (!within.isEmpty() || tables.isEmpty()) {
            return within;
        }
        long best = tables.stream().mapToLong(t -> distanceSquared(area, t)).min().orElseThrow();
        return tables.stream().filter(t -> distanceSquared(area, t) == best).map(Table::id).collect(Collectors.toSet());
    }

    /** Whether the table is within {@link #NEAR_DISTANCE} of the area. */
    static boolean within(Area area, Table table) {
        return distanceSquared(area, table) <= NEAR_DISTANCE * NEAR_DISTANCE;
    }

    /** Squared distance from the table's position to the nearest point of the area's rectangle. */
    static long distanceSquared(Area area, Table table) {
        long dx = Math.max(0, Math.max((long) area.x() - table.x(), (long) table.x() - (area.x() + (long) area.width())));
        long dy = Math.max(0, Math.max((long) area.y() - table.y(), (long) table.y() - (area.y() + (long) area.height())));
        return dx * dx + dy * dy;
    }
}
