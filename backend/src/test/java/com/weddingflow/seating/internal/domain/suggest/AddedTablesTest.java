package com.weddingflow.seating.internal.domain.suggest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.CapacityChange;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Outcome;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Proposal;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.RaiseReason;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/**
 * D-120: the tables an AI suggestion adds are sized to fit (the smallest step of 5 that holds their
 * guests, at least 5, never above the default size unless D-115 raised them) and shaped as the AI
 * set them; the plan's own tables keep their size.
 */
class AddedTablesTest {

    private long next = 1;
    private final Map<UUID, Guest> guests = new LinkedHashMap<>();
    private final Set<UUID> movable = new LinkedHashSet<>();
    private final List<Table> tables = new ArrayList<>();
    private final List<Table> slots = new ArrayList<>();

    private UUID id() {
        return new UUID(0, next++);
    }

    private List<UUID> household(int size, UUID... tags) {
        UUID household = id();
        List<UUID> members = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            UUID g = id();
            guests.put(g, new Guest(g, household, Set.of(tags), AgeGroup.ADULT, true));
            movable.add(g);
            members.add(g);
        }
        return members;
    }

    private UUID slot(int capacity) {
        UUID id = id();
        slots.add(new Table(id, 10 + slots.size(), capacity, TableShape.ROUND, slots.size() * 200, 1000, false));
        return id;
    }

    private SeatingModel model() {
        return new SeatingModel(guests, tables, List.of(), Map.of(), movable, List.of(), List.of(), slots);
    }

    private static Map<UUID, UUID> at(UUID table, List<UUID> guests) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        guests.forEach(g -> out.put(g, table));
        return out;
    }

    @ParameterizedTest(name = "{0} seats, default {1}, raised {2} → {3}")
    @CsvSource({
            "5, 10, false, 5",       // the owner's example: 5 guests → a table of 5
            "7, 10, false, 10",      // 7 → 10
            "12, 15, false, 15",     // 12 → 15
            "0, 10, false, 5",       // never below 5
            "1, 10, false, 5",
            "10, 10, false, 10",
            "8, 8, false, 8",        // never above the default size, even off the steps
            "3, 4, false, 4",        // a default below 5 stays the most
            "12, 10, true, 15",      // a raised (friends) table: 12 → 15, above the default
            "26, 10, true, 30",
            "30, 10, true, 30"       // never above 30
    })
    void the_size_is_the_smallest_step_of_five_that_fits(int seats, int defaultSize, boolean raised, int size) {
        assertThat(AddedTables.size(seats, defaultSize, raised)).isEqualTo(size);
    }

    @Test
    void five_guests_at_a_new_table_get_a_table_of_five_and_the_plan_tables_keep_their_size() {
        UUID own = id();
        tables.add(new Table(own, 1, 10, TableShape.ROUND, 0, 0, false));
        List<UUID> a = household(9);
        List<UUID> b = household(5);
        List<UUID> c = household(7);
        UUID n1 = slot(10);
        UUID n2 = slot(10);
        slot(10);

        Outcome repaired = SeatingChecker.repair(model(), Map.of());
        Outcome out = AddedTables.finish(model(), repaired, Map.of());

        assertThat(repaired.added()).extracting(Table::capacity).containsOnly(10);
        assertThat(out.placed()).isEqualTo(repaired.placed());
        assertThat(out.added()).extracting(Table::id).containsExactly(n1, n2);
        Map<UUID, Integer> sizes = new LinkedHashMap<>();
        out.added().forEach(t -> sizes.put(t.id(), t.capacity()));
        assertThat(sizes.get(out.placed().get(b.getFirst()))).isEqualTo(5);
        assertThat(sizes.get(out.placed().get(c.getFirst()))).isEqualTo(10);
        assertThat(out.placed().get(a.getFirst())).isEqualTo(own);
        assertThat(out.capacityOf(model(), own)).isEqualTo(10);
        assertThat(out.added()).extracting(Table::x).containsExactly(0, 200);    // the same cells
    }

    @Test
    void a_raised_friends_table_rounds_up_to_the_next_step_and_keeps_its_raise() {
        UUID tag = id();
        List<UUID> a = household(6, tag);
        List<UUID> b = household(6, tag);
        UUID n1 = slot(10);
        Map<UUID, UUID> seats = new LinkedHashMap<>(at(n1, a));
        seats.putAll(at(n1, b));

        Outcome repaired = SeatingChecker.repair(model(), new Proposal(seats, List.of(n1), Map.of(n1, 12), Set.of()));
        Outcome out = AddedTables.finish(model(), repaired, Map.of());

        assertThat(repaired.raised()).containsExactly(new CapacityChange(n1, 10, 12, RaiseReason.FRIENDS_TABLE));
        assertThat(out.added().getFirst().capacity()).isEqualTo(15);
        assertThat(out.raised()).containsExactly(new CapacityChange(n1, 10, 15, RaiseReason.FRIENDS_TABLE));
        assertThat(out.capacityOf(model(), n1)).isEqualTo(15);
    }

    @Test
    void a_small_friends_table_is_not_raised_and_shrinks_like_any_other() {
        UUID tag = id();
        List<UUID> a = household(2, tag);
        List<UUID> b = household(2, tag);
        UUID n1 = slot(10);
        Map<UUID, UUID> seats = new LinkedHashMap<>(at(n1, a));
        seats.putAll(at(n1, b));

        Outcome out = AddedTables.finish(model(),
                SeatingChecker.repair(model(), new Proposal(seats, List.of(n1), Map.of(), Set.of())), Map.of());

        assertThat(out.added().getFirst().capacity()).isEqualTo(5);
        assertThat(out.raised()).isEmpty();
    }

    @Test
    void the_shape_the_ai_set_is_carried_through_and_other_tables_stay_round() {
        List<UUID> a = household(4);
        List<UUID> b = household(4);
        UUID n1 = slot(10);
        UUID n2 = slot(10);
        UUID unused = slot(10);
        Map<UUID, UUID> seats = new LinkedHashMap<>(at(n1, a));
        seats.putAll(at(n2, b));

        Outcome out = AddedTables.finish(model(),
                SeatingChecker.repair(model(), new Proposal(seats, List.of(n1, n2), Map.of(), Set.of())),
                Map.of(n1, TableShape.RECT, unused, TableShape.RECT));

        assertThat(out.added()).extracting(Table::id).containsExactly(n1, n2);
        assertThat(out.added()).extracting(Table::shape).containsExactly(TableShape.RECT, TableShape.ROUND);
    }

    @Test
    void an_outcome_without_added_tables_is_unchanged() {
        UUID own = id();
        tables.add(new Table(own, 1, 10, TableShape.ROUND, 0, 0, false));
        household(3);

        Outcome repaired = SeatingChecker.repair(model(), Map.of());

        assertThat(AddedTables.finish(model(), repaired, Map.of())).isSameAs(repaired);
    }
}
