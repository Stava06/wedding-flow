package com.weddingflow.seating.internal.domain.suggest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.CapacityChange;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Outcome;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Proposal;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.RaiseReason;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;
import com.weddingflow.seating.internal.domain.suggest.WarningFix.Move;
import com.weddingflow.seating.internal.domain.suggest.WarningFix.MoveReason;

/**
 * SEAT-23, "Fix warnings": the fewest moves that make a table over capacity fit (D-107), infants
 * joining their family (D-111), raises of an over-full table, and the run never leaving a seated
 * guest without a seat or making a table fuller than it was.
 */
class WarningFixTest {

    /** A model builder; movable guests are seated somewhere ({@code current}). Ids are deterministic. */
    private static final class Plan {
        private final Map<UUID, Guest> guests = new LinkedHashMap<>();
        private final List<Table> tables = new ArrayList<>();
        private final List<Table> slots = new ArrayList<>();
        private final Map<UUID, UUID> fixed = new LinkedHashMap<>();
        private final Map<UUID, UUID> current = new LinkedHashMap<>();
        private final List<Pin> pins = new ArrayList<>();
        private long next = 1;

        UUID id() {
            return new UUID(0, next++);
        }

        UUID table(int capacity) {
            UUID id = id();
            tables.add(new Table(id, tables.size() + 1, capacity, TableShape.ROUND, tables.size() * 400, 0, false));
            return id;
        }

        UUID slot(int capacity) {
            UUID id = id();
            slots.add(new Table(id, 100 + slots.size(), capacity, TableShape.ROUND, 0, 2000 + slots.size() * 400,
                    false));
            return id;
        }

        /** A household of {@code size} adults at the table; movable (the fix may move it) or fixed. */
        List<UUID> household(int size, UUID table, boolean movable) {
            UUID household = id();
            List<UUID> members = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                UUID g = id();
                guests.put(g, new Guest(g, household, Set.of(), AgeGroup.ADULT, true));
                (movable ? current : fixed).put(g, table);
                members.add(g);
            }
            return members;
        }

        UUID infant(UUID household, UUID table) {
            UUID g = id();
            guests.put(g, new Guest(g, household, Set.of(), AgeGroup.INFANT, false));
            current.put(g, table);
            return g;
        }

        UUID householdOf(UUID guest) {
            return guests.get(guest).household();
        }

        SeatingModel model() {
            return new SeatingModel(guests, tables, List.of(), fixed, current.keySet(), List.of(), pins, slots,
                    List.of(), current);
        }
    }

    private static Outcome fix(SeatingModel model, Proposal ai) {
        return SeatingChecker.repair(model, WarningFix.proposal(model, ai));
    }

    private static Map<UUID, Integer> load(SeatingModel model, Outcome outcome) {
        Map<UUID, Integer> load = new HashMap<>();
        model.fixed().forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        outcome.placed().forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        return load;
    }

    @Test
    void without_the_ai_the_fewest_guests_leave_a_table_over_capacity_as_whole_households() {
        Plan p = new Plan();
        UUID full = p.table(8);
        UUID roomy = p.table(10);
        p.household(4, full, true);
        List<UUID> pair = p.household(2, full, true);
        p.household(3, full, true);
        p.household(1, full, true);                                     // 10 at a table of 8: over by 2
        p.household(2, roomy, false);
        SeatingModel model = p.model();

        Outcome out = fix(model, Proposal.of(Map.of()));

        List<Move> moves = WarningFix.moves(model, out);
        assertThat(moves).extracting(Move::guest).containsExactlyInAnyOrderElementsOf(pair);
        assertThat(moves).allMatch(m -> m.to().equals(roomy) && m.reason() == MoveReason.OVER_CAPACITY);
        assertThat(load(model, out).get(full)).isEqualTo(8);
        assertThat(out.raised()).isEmpty();
        assertThat(out.unplaced()).isEmpty();
        assertThat(SeatingChecker.violations(model, out)).isEmpty();
    }

    @Test
    void the_ai_moves_win_and_a_move_into_a_table_over_capacity_is_dropped() {
        Plan p = new Plan();
        UUID a = p.table(4);
        UUID b = p.table(4);
        UUID free = p.table(6);
        List<UUID> leaving = p.household(2, a, true);
        p.household(3, a, true);                                        // a: 5 of 4
        List<UUID> intoB = p.household(1, b, true);
        p.household(4, b, true);                                        // b: 5 of 4
        SeatingModel model = p.model();
        Map<UUID, UUID> ai = new LinkedHashMap<>();
        leaving.forEach(g -> ai.put(g, b));                             // into another full table: dropped
        intoB.forEach(g -> ai.put(g, free));

        Outcome out = fix(model, Proposal.of(ai));

        Map<UUID, Integer> load = load(model, out);
        assertThat(load.get(a)).isLessThanOrEqualTo(4);
        assertThat(load.get(b)).isEqualTo(4);
        assertThat(out.placed().get(intoB.getFirst())).isEqualTo(free);
        assertThat(out.placed().get(leaving.getFirst())).isNotEqualTo(b);
        assertThat(SeatingChecker.violations(model, out)).isEmpty();
    }

    @Test
    void with_nowhere_to_go_the_guests_stay_and_the_table_is_raised_to_its_seats() {
        Plan p = new Plan();
        UUID full = p.table(10);
        UUID other = p.table(4);
        p.household(6, full, true);
        p.household(6, full, true);                                     // 12 of 10
        p.household(4, other, false);                                   // no room elsewhere, no new table
        SeatingModel model = p.model();

        Outcome out = fix(model, Proposal.of(Map.of()));

        assertThat(WarningFix.moves(model, out)).isEmpty();
        assertThat(out.placed()).hasSize(12).allSatisfy((g, t) -> assertThat(t).isEqualTo(full));
        assertThat(out.raised()).containsExactly(new CapacityChange(full, 10, 12, RaiseReason.OVER_CAPACITY));
        assertThat(SeatingChecker.violations(model, out)).isEmpty();
    }

    @Test
    void a_table_over_thirty_seats_with_nowhere_to_go_keeps_its_guests_without_a_raise() {
        Plan p = new Plan();
        UUID full = p.table(28);
        for (int i = 0; i < 16; i++) {
            p.household(2, full, true);                                 // 32 of 28
        }
        SeatingModel model = p.model();

        Outcome out = fix(model, Proposal.of(Map.of()));

        assertThat(out.placed()).hasSize(32);
        assertThat(out.unplaced()).isEmpty();
        assertThat(out.raised()).isEmpty();
        assertThat(load(model, out).get(full)).isEqualTo(32);            // never worse, never unseated
        assertThat(SeatingChecker.violations(model, out)).isEmpty();
    }

    @Test
    void a_new_table_takes_the_guests_when_no_table_has_room() {
        Plan p = new Plan();
        UUID full = p.table(8);
        UUID slot = p.slot(10);
        p.household(5, full, true);
        List<UUID> three = p.household(3, full, true);
        p.household(2, full, true);                                     // 10 of 8: the pair leaves
        SeatingModel model = p.model();

        Outcome out = fix(model, Proposal.of(Map.of()));

        assertThat(out.added()).extracting(Table::id).containsExactly(slot);
        assertThat(load(model, out).get(full)).isEqualTo(8);
        assertThat(WarningFix.moves(model, out)).hasSize(2).allMatch(m -> m.to().equals(slot));
        assertThat(out.placed().get(three.getFirst())).isEqualTo(full);
        assertThat(SeatingChecker.violations(model, out)).isEmpty();
    }

    @Test
    void an_ai_raise_fixes_the_table_without_moves() {
        Plan p = new Plan();
        UUID full = p.table(10);
        UUID roomy = p.table(10);
        p.household(6, full, true);
        p.household(5, full, true);                                     // 11 of 10
        SeatingModel model = p.model();

        Outcome out = fix(model, new Proposal(Map.of(), List.of(), Map.of(full, 11), Set.of()));

        assertThat(WarningFix.moves(model, out)).isEmpty();
        assertThat(out.raised()).containsExactly(new CapacityChange(full, 10, 11, RaiseReason.OVER_CAPACITY));
        assertThat(out.placed().values()).doesNotContain(roomy);
        assertThat(SeatingChecker.violations(model, out)).isEmpty();
    }

    @Test
    void a_raise_never_goes_past_the_seats_the_table_held() {
        Plan p = new Plan();
        UUID full = p.table(10);
        p.household(6, full, true);
        p.household(5, full, true);                                     // 11 of 10
        SeatingModel model = p.model();

        Outcome out = fix(model, new Proposal(Map.of(), List.of(), Map.of(full, 20), Set.of()));

        assertThat(out.raised()).containsExactly(new CapacityChange(full, 10, 11, RaiseReason.OVER_CAPACITY));
    }

    @Test
    void a_household_pinned_to_the_table_is_never_the_one_that_leaves() {
        Plan p = new Plan();
        UUID full = p.table(6);
        UUID roomy = p.table(10);
        List<UUID> pinned = p.household(1, full, true);
        List<UUID> pair = p.household(2, full, true);
        p.household(4, full, true);                                     // 7 of 6
        p.pins.add(new Pin(new SeatingModel.Subject(SubjectType.GUEST, pinned.getFirst()), full, null));
        SeatingModel model = p.model();

        Outcome out = fix(model, Proposal.of(Map.of()));

        assertThat(out.placed().get(pinned.getFirst())).isEqualTo(full);
        assertThat(WarningFix.moves(model, out)).extracting(Move::guest).containsExactlyInAnyOrderElementsOf(pair);
        assertThat(out.placed().get(pair.getFirst())).isEqualTo(roomy);
        assertThat(SeatingChecker.violations(model, out)).isEmpty();
    }

    @Test
    void an_infant_seated_without_family_moves_to_its_family() {
        Plan p = new Plan();
        UUID family = p.table(10);
        UUID elsewhere = p.table(10);
        List<UUID> parents = p.household(2, family, false);
        UUID baby = p.infant(p.householdOf(parents.getFirst()), elsewhere);
        p.household(3, elsewhere, false);
        SeatingModel model = p.model();

        Outcome out = fix(model, Proposal.of(Map.of()));

        assertThat(WarningFix.moves(model, out)).containsExactly(new Move(baby, elsewhere, family,
                MoveReason.WITH_FAMILY));
        assertThat(SeatingChecker.violations(model, out)).isEmpty();
    }

    @Test
    void at_apply_a_move_that_no_longer_fits_is_reported_and_the_guest_is_not_placed_elsewhere() {
        Plan p = new Plan();
        UUID full = p.table(4);
        UUID small = p.table(2);
        List<UUID> pair = p.household(2, full, true);
        p.household(3, full, false);                                    // 5 of 4; the pair moves
        p.household(1, small, false);                                   // but only 1 seat is left there now
        SeatingModel model = p.model();
        Map<UUID, UUID> moves = new LinkedHashMap<>();
        pair.forEach(g -> moves.put(g, small));

        Outcome out = SeatingChecker.validate(model, Proposal.of(moves));

        assertThat(out.placed()).isEmpty();
        assertThat(out.unplaced()).extracting(SeatingChecker.Unplaced::guest).containsExactlyInAnyOrderElementsOf(pair);
    }

    @RepeatedTest(200)
    void random_fixes_never_unseat_never_overfill_and_keep_every_rule(RepetitionInfo info) {
        Random random = new Random(info.getCurrentRepetition());
        Plan p = new Plan();
        int tableCount = 1 + random.nextInt(5);
        List<UUID> tables = new ArrayList<>();
        for (int i = 0; i < tableCount; i++) {
            tables.add(p.table(2 + random.nextInt(10)));
        }
        if (random.nextBoolean()) {
            p.slot(10);
        }
        for (UUID t : tables) {
            int households = random.nextInt(5);
            for (int h = 0; h < households; h++) {
                p.household(1 + random.nextInt(4), t, random.nextInt(3) != 0);
            }
        }
        SeatingModel model = p.model();
        List<UUID> targets = new ArrayList<>(tables);
        p.slots.forEach(s -> targets.add(s.id()));
        Map<UUID, UUID> ai = new LinkedHashMap<>();
        for (UUID g : model.current().keySet()) {
            if (random.nextInt(3) == 0) {
                ai.put(g, targets.get(random.nextInt(targets.size())));
            }
        }
        Map<UUID, Integer> capacities = new HashMap<>();
        if (random.nextBoolean()) {
            capacities.put(tables.get(random.nextInt(tables.size())), random.nextInt(40));
        }

        Outcome out = fix(model, new Proposal(ai, List.of(), capacities, Set.of()));

        assertThat(SeatingChecker.violations(model, out)).isEmpty();
        assertThat(out.unplaced()).isEmpty();
        assertThat(out.placed().keySet()).isEqualTo(model.movable());
        Map<UUID, UUID> moved = new LinkedHashMap<>();                  // apply re-validates the draft's moves
        WarningFix.moves(model, out).forEach(m -> moved.put(m.guest(), m.to()));
        Map<UUID, Integer> raises = new HashMap<>();
        out.raised().forEach(c -> raises.put(c.table(), c.to()));
        Outcome again = SeatingChecker.validate(model, new Proposal(moved, out.added().stream().map(Table::id).toList(),
                raises, Set.of()));
        assertThat(again.placed()).isEqualTo(moved);
        assertThat(again.unplaced()).isEmpty();
        Map<UUID, Integer> start = model.startLoad();
        Map<UUID, Integer> after = load(model, out);
        for (Table t : model.tables()) {
            int capacity = out.capacityOf(model, t.id());
            int seated = after.getOrDefault(t.id(), 0);
            assertThat(seated).as("never fuller than before or than its capacity")
                    .isLessThanOrEqualTo(Math.max(capacity, start.getOrDefault(t.id(), 0)));
            if (model.fixing() && model.overfull().contains(t.id()) && seated > capacity) {
                assertThat(seated).as("still over only above 30 seats").isGreaterThan(SeatingModel.CAPACITY_MAX);
            }
        }
        for (CapacityChange c : out.raised()) {
            assertThat(c.to()).isLessThanOrEqualTo(SeatingModel.CAPACITY_MAX);
        }
    }
}
