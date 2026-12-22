package com.weddingflow.seating.internal.domain.suggest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.CapacityChange;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Outcome;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/**
 * D-120: the tables a suggestion adds get their final size and shape once the draft is settled
 * (after {@link SeatingChecker#repair} and {@link FamilyTables#arrange}), so apply creates them as
 * the couple saw them in the review.
 *
 * <ul>
 *   <li><b>Size</b> (D-120 a, amends D-115): the smallest multiple of {@link #STEP} that holds the
 *       seats used there, at least {@link #STEP}, never above the plan's default size (a slot's
 *       capacity), unless D-115 allowed raising the table (a friends table, or a whole household
 *       kept with another): then at most {@link SeatingModel#CAPACITY_MAX}. The plan's own tables
 *       keep their size (D-120 b).</li>
 *   <li><b>Shape</b> (D-120 c): the shape the AI set for the table (the couple's instructions may
 *       ask for one), else the slot's ({@code ROUND}).</li>
 * </ul>
 *
 * <p>A raised added table keeps its {@link CapacityChange} (from the default size to the final
 * size) so the review can say why it is larger; its {@link Table#capacity()} is the final size,
 * which is what apply creates. Deterministic; the floor-map cell doesn't change (a table is drawn
 * no larger than one cell, D-109, whatever its size or shape).
 */
public final class AddedTables {

    /** The floor map's size steps (tables are drawn by capacity in steps of 5, PR #80/#81). */
    public static final int STEP = 5;

    private AddedTables() {
    }

    /**
     * The final capacity of a table the suggestion adds.
     *
     * @param seats       the seats used there
     * @param defaultSize the plan's default size (the slot's capacity)
     * @param raised      whether D-115 allowed raising it
     */
    public static int size(int seats, int defaultSize, boolean raised) {
        int stepped = Math.max(STEP, (Math.max(0, seats) + STEP - 1) / STEP * STEP);
        return raised ? Math.min(SeatingModel.CAPACITY_MAX, Math.max(stepped, seats))
                : Math.min(defaultSize, stepped);
    }

    /** The outcome with its added tables right-sized and shaped; the plan's tables untouched. */
    public static Outcome finish(SeatingModel model, Outcome outcome, Map<UUID, TableShape> shapes) {
        if (outcome.added().isEmpty()) {
            return outcome;
        }
        Map<UUID, Integer> load = new HashMap<>();
        outcome.placed().forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        model.fixed().forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        Map<UUID, CapacityChange> raises = new HashMap<>();
        outcome.raised().forEach(c -> raises.put(c.table(), c));
        List<Table> added = new ArrayList<>();
        List<CapacityChange> raised = new ArrayList<>();
        Map<UUID, Integer> sized = new HashMap<>();
        for (Table t : outcome.added()) {
            CapacityChange raise = raises.get(t.id());
            int capacity = size(load.getOrDefault(t.id(), 0), t.capacity(), raise != null);
            sized.put(t.id(), capacity);
            TableShape shape = shapes.getOrDefault(t.id(), t.shape());
            added.add(new Table(t.id(), t.number(), capacity, shape, t.x(), t.y(), t.coupleTable(), t.groupTag(),
                    t.named()));
        }
        for (CapacityChange c : outcome.raised()) {
            Integer capacity = sized.get(c.table());
            raised.add(capacity == null ? c : new CapacityChange(c.table(), c.from(), capacity, c.reason()));
        }
        return new Outcome(outcome.placed(), outcome.unplaced(), added, raised, outcome.removed());
    }
}
