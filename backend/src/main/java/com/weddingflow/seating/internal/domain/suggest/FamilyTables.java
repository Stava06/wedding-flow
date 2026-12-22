package com.weddingflow.seating.internal.domain.suggest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Outcome;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/**
 * D-116 (b), family near the couple's table: whichever new tables (D-115 slots) the outcome adds,
 * the ones that seat family get the free positions nearest the couple's table, immediate family
 * first. Only the positions of tables the suggestion adds are swapped among themselves; a table
 * the couple placed never moves, and a new table holding a guest pinned near a venue item keeps
 * its position (the pin was checked against it). Deterministic.
 */
public final class FamilyTables {

    private FamilyTables() {
    }

    /**
     * A table is a <b>family table</b> when most of its guests with a relation set have the relation
     * {@link RelationCategory#FAMILY}; its rank is the closest {@link Closeness} among them
     * (unset last). Other tables rank after every family table.
     */
    public static int rank(SeatingModel model, List<UUID> seated) {
        int family = 0;
        int set = 0;
        int best = Integer.MAX_VALUE - 1;
        for (UUID g : seated) {
            Guest guest = model.guests().get(g);
            if (guest == null || guest.relation() == null) {
                continue;
            }
            set++;
            if (guest.relation() == RelationCategory.FAMILY) {
                family++;
                best = Math.min(best, Closeness.rank(guest.closeness()));
            }
        }
        return family * 2 > set ? best : Integer.MAX_VALUE;
    }

    /** The outcome with its added tables' positions rearranged; unchanged without a couple's table. */
    public static Outcome arrange(SeatingModel model, Outcome outcome) {
        Table couple = model.coupleTable();
        if (couple == null || outcome.added().size() < 2) {
            return outcome;
        }
        Map<UUID, List<UUID>> seatedAt = new HashMap<>();
        outcome.placed().forEach((g, t) -> seatedAt.computeIfAbsent(t, k -> new ArrayList<>()).add(g));
        Set<UUID> areaPinned = new HashSet<>();
        for (Pin pin : model.pins()) {
            if (pin.area() != null) {
                areaPinned.addAll(model.members(pin.subject()));
            }
        }
        List<Integer> free = new ArrayList<>();
        for (int i = 0; i < outcome.added().size(); i++) {
            List<UUID> here = seatedAt.getOrDefault(outcome.added().get(i).id(), List.of());
            if (here.stream().noneMatch(areaPinned::contains)) {
                free.add(i);
            }
        }
        List<int[]> positions = free.stream().map(i -> new int[] {outcome.added().get(i).x(), outcome.added().get(i).y()})
                .sorted(Comparator.<int[]>comparingLong(p -> distance(couple, p)).thenComparingInt(p -> p[1])
                        .thenComparingInt(p -> p[0]))
                .toList();
        List<Integer> order = free.stream()
                .sorted(Comparator.<Integer>comparingInt(i -> rank(model,
                        seatedAt.getOrDefault(outcome.added().get(i).id(), List.of()))).thenComparingInt(i -> i))
                .toList();
        List<Table> added = new ArrayList<>(outcome.added());
        for (int k = 0; k < order.size(); k++) {
            Table t = added.get(order.get(k));
            int[] p = positions.get(k);
            added.set(order.get(k), new Table(t.id(), t.number(), t.capacity(), t.shape(), p[0], p[1],
                    t.coupleTable(), t.groupTag(), t.named()));
        }
        return new Outcome(outcome.placed(), outcome.unplaced(), added, outcome.raised(), outcome.removed());
    }

    private static long distance(Table couple, int[] p) {
        long dx = (long) p[0] - couple.x();
        long dy = (long) p[1] - couple.y();
        return dx * dx + dy * dy;
    }
}
