package com.weddingflow.seating.internal.domain.suggest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Outcome;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Proposal;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/**
 * SEAT-23, "Fix warnings" ({@link SuggestionMode#FIX_WARNINGS}, D-103): the fewest changes that fix
 * a plan's warnings, on a model whose movable guests are the ones a fix may move, each at its
 * current seat ({@link SeatingModel#current()}): the attending guests at tables over capacity
 * (D-107) and the infants flagged as seated without their family (D-111). The guests flagged as
 * declined (D-15) are not in the model: the caller unseats them.
 *
 * <p>{@link #proposal} turns the AI's reply into the checker's input: the AI lists only the guests it
 * moves; every other movable guest keeps the current seat. A move is kept only when it takes a whole
 * household off its table to one table, and never into a table where movable guests sit (such a
 * table only loses guests). At each table over capacity the guests who
 * stay are ordered so that, if the AI's moves and raise don't make it fit, the checker's capacity
 * step takes off the fewest guests that do: whole households, the smallest number of seats that
 * covers the overflow ({@link #release}), never a household pinned to that table. The checker then
 * seats them elsewhere (a table with room or a new one) or, if nothing has room, puts them back and
 * raises the table's capacity ({@link SeatingChecker.RaiseReason#OVER_CAPACITY}). Deterministic.
 */
public final class WarningFix {

    /** Why the draft moves a guest (the API's {@code moves[].reason}). */
    public enum MoveReason {
        /** Off a table that was over capacity (D-107). */
        OVER_CAPACITY,
        /** To the table where the guest's household sits (an infant flagged without family, D-111). */
        WITH_FAMILY,
        /** Unseated: the guest declined (D-15). */
        DECLINED
    }

    /** A seat the draft changes; {@code to} is null when the guest is unseated. */
    public record Move(UUID guest, UUID from, UUID to, MoveReason reason) {
    }

    private WarningFix() {
    }

    /** The checker's input for the AI's reply (no table removals: a fix never removes a table). */
    public static Proposal proposal(SeatingModel model, Proposal ai) {
        Set<UUID> overfull = model.overfull();
        Set<UUID> closed = new java.util.HashSet<>(model.current().values());
        // A move is kept only for a whole household at one table (its movable members there), all to
        // the same table, and never into a table whose guests may move (it only loses guests).
        Map<List<UUID>, List<UUID>> groups = new LinkedHashMap<>();
        model.current().forEach((g, t) -> groups.computeIfAbsent(List.of(model.guests().get(g).household(), t),
                k -> new ArrayList<>()).add(g));
        Map<UUID, UUID> moves = new LinkedHashMap<>();
        ai.seats().forEach((guest, table) -> {
            UUID now = model.current().get(guest);
            if (now == null || now.equals(table) || closed.contains(table) || moves.containsKey(guest)) {
                return;
            }
            List<UUID> group = groups.get(List.of(model.guests().get(guest).household(), now));
            if (group.stream().allMatch(g -> table.equals(ai.seats().get(g)))) {
                group.forEach(g -> moves.put(g, table));
            }
        });
        Map<UUID, Integer> load = new HashMap<>();
        model.fixed().forEach((g, t) -> load.merge(t, seat(model, g), Integer::sum));
        Map<UUID, List<UUID>> stays = new LinkedHashMap<>();
        model.current().forEach((g, t) -> {
            if (!moves.containsKey(g)) {
                stays.computeIfAbsent(t, k -> new ArrayList<>()).add(g);
                load.merge(t, seat(model, g), Integer::sum);
            }
        });
        Map<UUID, UUID> seats = new LinkedHashMap<>(moves);
        model.tables().stream().sorted(Comparator.comparingInt(Table::number)).forEach(table -> {
            List<UUID> here = stays.getOrDefault(table.id(), List.of());
            if (overfull.contains(table.id())) {
                Integer raise = ai.capacities().get(table.id());
                int start = model.startLoad().getOrDefault(table.id(), 0);
                int room = raise == null ? table.capacity()
                        : Math.max(table.capacity(), Math.min(Math.min(raise, SeatingModel.CAPACITY_MAX), start));
                here = release(model, table.id(), here, load.getOrDefault(table.id(), 0) - room);
            }
            here.forEach(g -> seats.put(g, table.id()));
        });
        return new Proposal(seats, ai.newTables(), ai.capacities(), Set.of());
    }

    /**
     * The guests staying at an over-full table, households that stay first and the ones to take off
     * last: the set of whole households with the fewest seats that is at least {@code over} (then
     * the fewest households), never one pinned to this table. Unchanged when {@code over} ≤ 0.
     */
    static List<UUID> release(SeatingModel model, UUID table, List<UUID> stays, int over) {
        if (over <= 0) {
            return stays;
        }
        Map<UUID, List<UUID>> units = new LinkedHashMap<>();
        stays.stream().sorted().forEach(g -> units.computeIfAbsent(model.guests().get(g).household(),
                h -> new ArrayList<>()).add(g));
        List<List<UUID>> keep = new ArrayList<>();
        List<List<UUID>> candidates = new ArrayList<>();
        units.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            if (pinnedHere(model, table, e.getValue()) || model.seats(e.getValue()) == 0) {
                keep.add(e.getValue());
            } else {
                candidates.add(e.getValue());
            }
        });
        int total = candidates.stream().mapToInt(model::seats).sum();
        // 0/1 knapsack by exact seats: pick[s] = the fewest households whose seats sum to s.
        List<List<Integer>> pick = new ArrayList<>();
        for (int s = 0; s <= total; s++) {
            pick.add(s == 0 ? List.of() : null);
        }
        for (int i = 0; i < candidates.size(); i++) {
            int w = model.seats(candidates.get(i));
            for (int s = total; s >= w; s--) {
                List<Integer> base = pick.get(s - w);
                if (base != null && (pick.get(s) == null || base.size() + 1 < pick.get(s).size())) {
                    List<Integer> next = new ArrayList<>(base);
                    next.add(i);
                    pick.set(s, next);
                }
            }
        }
        Set<Integer> out = new java.util.HashSet<>();
        for (int s = Math.max(over, 0); s <= total; s++) {
            if (pick.get(s) != null) {
                out.addAll(pick.get(s));
                break;
            }
        }
        if (out.isEmpty()) {                               // not enough: take off every candidate
            for (int i = 0; i < candidates.size(); i++) {
                out.add(i);
            }
        }
        List<UUID> ordered = new ArrayList<>();
        keep.forEach(ordered::addAll);
        for (int i = 0; i < candidates.size(); i++) {
            if (!out.contains(i)) {
                ordered.addAll(candidates.get(i));
            }
        }
        for (int i = 0; i < candidates.size(); i++) {
            if (out.contains(i)) {
                ordered.addAll(candidates.get(i));
            }
        }
        return ordered;
    }

    private static boolean pinnedHere(SeatingModel model, UUID table, List<UUID> unit) {
        for (Pin pin : model.pins()) {
            if (table.equals(pin.table()) && unit.stream().anyMatch(g -> pin.subject().contains(model.guests().get(g)))) {
                return true;
            }
        }
        return false;
    }

    private static int seat(SeatingModel model, UUID guest) {
        return model.guests().get(guest).takesSeat() ? 1 : 0;
    }

    /**
     * The seats the outcome changes, in the outcome's order: each movable guest it seats at another
     * table than the current one. {@code WITH_FAMILY} when a household member who doesn't move sits
     * at the new table, else {@code OVER_CAPACITY} when the guest leaves a table that was over
     * capacity, else {@code WITH_FAMILY}.
     */
    public static List<Move> moves(SeatingModel model, Outcome outcome) {
        Set<UUID> overfull = model.overfull();
        Map<UUID, UUID> after = new HashMap<>(model.fixed());
        after.putAll(outcome.placed());
        List<Move> out = new ArrayList<>();
        outcome.placed().forEach((guest, to) -> {
            UUID from = model.current().get(guest);
            if (from == null || from.equals(to)) {
                return;
            }
            UUID household = model.guests().get(guest).household();
            boolean family = after.entrySet().stream().anyMatch(e -> e.getValue().equals(to)
                    && !e.getKey().equals(guest) && model.guests().get(e.getKey()).household().equals(household)
                    && (model.fixed().containsKey(e.getKey()) || e.getValue().equals(model.current().get(e.getKey()))));
            MoveReason reason = family ? MoveReason.WITH_FAMILY
                    : overfull.contains(from) ? MoveReason.OVER_CAPACITY : MoveReason.WITH_FAMILY;
            out.add(new Move(guest, from, to, reason));
        });
        return out;
    }
}
