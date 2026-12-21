package com.weddingflow.seating.internal.domain.suggest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.seating.internal.domain.SeatingTable;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.CapacityChange;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Outcome;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Proposal;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.RaiseReason;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Unplaced;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/**
 * D-115: the checker's rules for the tables an AI seating suggestion adds, removes and makes larger.
 * Adds stay within the slots (the venue's table limit), removals only take empty tables the couple
 * doesn't keep, and a capacity only grows, to at most 30 and only by the seats used, at a friends
 * table or to keep a whole household with another one.
 */
class SeatingCheckerTablesTest {

    private static final class Plan {
        final Map<UUID, Guest> guests = new LinkedHashMap<>();
        final List<Table> tables = new ArrayList<>();
        final List<Table> slots = new ArrayList<>();
        final Map<UUID, UUID> fixed = new LinkedHashMap<>();
        final Set<UUID> movable = new LinkedHashSet<>();
        final List<Rule> rules = new ArrayList<>();
        final List<Pin> pins = new ArrayList<>();
        private long next = 1;

        UUID id() {
            return new UUID(0, next++);
        }

        UUID table(int capacity) {
            return add(capacity, null, false, false);
        }

        UUID add(int capacity, UUID groupTag, boolean named, boolean couple) {
            UUID id = id();
            tables.add(new Table(id, tables.size() + 1, capacity, TableShape.ROUND, tables.size() * 200, 0, couple,
                    groupTag, named));
            return id;
        }

        /** {@code count} slots of the default size, numbered after the tables. */
        List<UUID> slots(int count, int capacity) {
            List<UUID> ids = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                UUID id = id();
                slots.add(new Table(id, 100 + slots.size(), capacity, TableShape.ROUND, slots.size() * 200, 1000,
                        false));
                ids.add(id);
            }
            return ids;
        }

        List<UUID> household(int size, UUID... tags) {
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

        void seat(UUID guest, UUID table) {
            movable.remove(guest);
            fixed.put(guest, table);
        }

        SeatingModel model() {
            return new SeatingModel(guests, tables, List.of(), fixed, movable, rules, pins, slots);
        }
    }

    private static Map<UUID, UUID> at(UUID table, List<UUID> guests) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        guests.forEach(g -> out.put(g, table));
        return out;
    }

    @SafeVarargs
    private static Map<UUID, UUID> merge(Map<UUID, UUID>... maps) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        for (Map<UUID, UUID> m : maps) {
            out.putAll(m);
        }
        return out;
    }

    private static Proposal raise(Map<UUID, UUID> seats, UUID table, int capacity) {
        return new Proposal(seats, List.of(), Map.of(table, capacity), Set.of());
    }

    // ---- add ------------------------------------------------------------------------------------------

    @Test
    void the_greedy_pass_adds_default_size_tables_up_to_the_venue_limit() {
        Plan p = new Plan();
        UUID t1 = p.table(4);
        List<UUID> a = p.household(4);
        List<UUID> b = p.household(4);
        List<UUID> c = p.household(4);
        List<UUID> slots = p.slots(1, 6);                      // the limit leaves room for one more table

        Outcome out = SeatingChecker.repair(p.model(), Map.of());

        assertThat(out.added()).extracting(Table::id).containsExactly(slots.getFirst());
        assertThat(out.added().getFirst().capacity()).isEqualTo(6);
        assertThat(out.placed().values()).containsOnly(t1, slots.getFirst());
        assertThat(out.unplaced()).hasSize(4).extracting(Unplaced::reason).containsOnly(UnplacedReason.NO_ROOM);
        assertThat(out.raised()).isEmpty();
        assertThat(SeatingChecker.violations(p.model(), out)).isEmpty();
        assertThat(List.of(a, b, c)).filteredOn(h -> out.placed().containsKey(h.getFirst())).hasSize(2);
    }

    @Test
    void existing_tables_are_filled_before_a_table_is_added_and_an_unused_slot_is_not_added() {
        Plan p = new Plan();
        UUID t1 = p.table(10);
        List<UUID> a = p.household(3);
        List<UUID> slots = p.slots(2, 10);

        // The AI opens N1 and N2 but seats everyone at T1.
        Outcome proposed = SeatingChecker.repair(p.model(), new Proposal(at(t1, a), slots, Map.of(), Set.of()));
        Outcome greedy = SeatingChecker.repair(p.model(), Map.of());

        assertThat(proposed.added()).isEmpty();
        assertThat(greedy.added()).isEmpty();
        assertThat(greedy.placed().values()).containsOnly(t1);
    }

    @Test
    void with_no_tables_at_all_the_suggestion_creates_them() {
        Plan p = new Plan();
        List<UUID> a = p.household(5);
        List<UUID> b = p.household(4);
        List<UUID> slots = p.slots(3, 8);

        Outcome out = SeatingChecker.repair(p.model(), Map.of());

        assertThat(out.unplaced()).isEmpty();
        assertThat(out.added()).extracting(Table::id).containsExactly(slots.get(0), slots.get(1));
        assertThat(a).allMatch(g -> out.placed().get(g).equals(slots.get(0)));
        assertThat(b).allMatch(g -> out.placed().get(g).equals(slots.get(1)));
        assertThat(SeatingChecker.violations(p.model(), out)).isEmpty();
    }

    @Test
    void a_proposed_seat_at_a_new_table_opens_it_and_validate_adds_only_proposed_slots() {
        Plan p = new Plan();
        UUID t1 = p.table(4);
        List<UUID> a = p.household(4);
        List<UUID> b = p.household(4);
        List<UUID> c = p.household(4);
        List<UUID> slots = p.slots(3, 4);

        Outcome out = SeatingChecker.validate(p.model(),
                new Proposal(merge(at(t1, a), at(slots.get(1), b)), List.of(slots.get(1)), Map.of(), Set.of()));

        assertThat(out.added()).extracting(Table::id).containsExactly(slots.get(1));
        assertThat(out.placed()).hasSize(8);
        assertThat(out.unplaced()).isEmpty();                 // validate reports only what it removed
        assertThat(c).noneMatch(out.placed()::containsKey);
    }

    @Test
    void a_pinned_household_never_goes_to_a_new_table_far_from_its_pin() {
        Plan p = new Plan();
        UUID t1 = p.table(2);
        List<UUID> a = p.household(2);
        List<UUID> pinned = p.household(2);
        p.pins.add(new Pin(new Subject(SubjectType.HOUSEHOLD, p.guests.get(pinned.getFirst()).household()), t1,
                null));
        p.slots(2, 4);

        Outcome out = SeatingChecker.repair(p.model(), at(t1, a));

        assertThat(out.placed()).doesNotContainKeys(pinned.toArray(UUID[]::new));
        assertThat(out.unplaced()).extracting(Unplaced::reason).containsOnly(UnplacedReason.RULE_CONFLICT);
        assertThat(SeatingChecker.violations(p.model(), out)).isEmpty();
    }

    // ---- remove ---------------------------------------------------------------------------------------

    @Test
    void only_requested_empty_tables_the_couple_does_not_keep_are_removed() {
        Plan p = new Plan();
        UUID used = p.table(10);
        UUID plain = p.table(10);
        UUID named = p.add(10, null, true, false);
        UUID couple = p.add(10, null, false, true);
        UUID pinned = p.table(10);
        UUID occupied = p.table(10);
        UUID notAsked = p.table(10);
        List<UUID> a = p.household(2);
        List<UUID> seated = p.household(1);
        p.seat(seated.getFirst(), occupied);
        List<UUID> other = p.household(1);
        p.pins.add(new Pin(new Subject(SubjectType.GUEST, other.getFirst()), pinned, null));

        Outcome out = SeatingChecker.validate(p.model(), new Proposal(at(used, a), List.of(), Map.of(),
                Set.of(used, plain, named, couple, pinned, occupied)));

        assertThat(out.removed()).containsExactly(plain);
        assertThat(out.removed()).doesNotContain(notAsked);
        assertThat(SeatingChecker.violations(p.model(), out)).isEmpty();
    }

    @Test
    void start_over_may_remove_a_table_it_emptied_while_fill_empty_keeps_one_that_had_guests() {
        // START_OVER: the seated guests are movable, so their old table can end up empty.
        Plan startOver = new Plan();
        UUID old = startOver.table(10);
        UUID other = startOver.table(10);
        List<UUID> h = startOver.household(3);
        Outcome moved = SeatingChecker.repair(startOver.model(),
                new Proposal(at(other, h), List.of(), Map.of(), Set.of(old)));
        assertThat(moved.removed()).containsExactly(old);

        // FILL_EMPTY: the seated guests are fixed, so their table is never empty.
        Plan fill = new Plan();
        UUID kept = fill.table(10);
        UUID free = fill.table(10);
        List<UUID> seated = fill.household(3);
        seated.forEach(g -> fill.seat(g, kept));
        List<UUID> newcomers = fill.household(2);
        Outcome filled = SeatingChecker.repair(fill.model(),
                new Proposal(at(free, newcomers), List.of(), Map.of(), Set.of(kept)));
        assertThat(filled.removed()).isEmpty();
    }

    // ---- raise ----------------------------------------------------------------------------------------

    @Test
    void a_table_from_a_tag_is_a_friends_table_and_may_grow_only_by_the_seats_it_needs() {
        Plan p = new Plan();
        UUID tag = p.id();
        UUID friends = p.add(10, tag, false, false);
        List<UUID> a = p.household(6, tag);
        List<UUID> b = p.household(6, tag);

        Outcome out = SeatingChecker.repair(p.model(), raise(merge(at(friends, a), at(friends, b)), friends, 14));

        assertThat(out.raised()).containsExactly(new CapacityChange(friends, 10, 12, RaiseReason.FRIENDS_TABLE));
        assertThat(out.placed()).hasSize(12);
        assertThat(out.capacityOf(p.model(), friends)).isEqualTo(12);
        assertThat(SeatingChecker.violations(p.model(), out)).isEmpty();
    }

    @Test
    void households_that_share_a_tag_make_a_friends_table() {
        Plan p = new Plan();
        UUID school = p.id();
        UUID t = p.table(8);
        List<UUID> a = p.household(5, school);
        List<UUID> b = p.household(4, school);

        Outcome out = SeatingChecker.repair(p.model(), raise(merge(at(t, a), at(t, b)), t, 9));

        assertThat(out.raised()).containsExactly(new CapacityChange(t, 8, 9, RaiseReason.FRIENDS_TABLE));
        assertThat(SeatingChecker.friendsTable(p.model(), p.tables.getFirst(), out.placed().keySet())).isTrue();
    }

    @Test
    void a_raise_keeps_a_whole_household_together_with_another_household() {
        Plan p = new Plan();
        UUID t = p.table(10);
        UUID spare = p.table(2);
        List<UUID> cohens = p.household(6);
        List<UUID> levis = p.household(5);

        Outcome out = SeatingChecker.repair(p.model(), raise(merge(at(t, cohens), at(t, levis)), t, 11));

        assertThat(out.raised()).containsExactly(new CapacityChange(t, 10, 11, RaiseReason.HOUSEHOLD_TOGETHER));
        assertThat(out.placed().values()).containsOnly(t);
        assertThat(out.placed()).doesNotContainValue(spare);
        assertThat(SeatingChecker.violations(p.model(), out)).isEmpty();
    }

    @Test
    void a_household_larger_than_every_table_may_be_kept_whole_with_another_family_by_a_raise() {
        Plan p = new Plan();
        UUID t1 = p.table(10);
        UUID t2 = p.table(10);
        List<UUID> big = p.household(12);                     // larger than every table: could split
        List<UUID> couple = p.household(2);

        Outcome out = SeatingChecker.repair(p.model(), raise(merge(at(t1, big), at(t1, couple)), t1, 14));

        assertThat(out.raised()).containsExactly(new CapacityChange(t1, 10, 14, RaiseReason.HOUSEHOLD_TOGETHER));
        assertThat(big).allMatch(g -> out.placed().get(g).equals(t1));
        assertThat(out.placed()).doesNotContainValue(t2);
    }

    @Test
    void any_other_raise_is_refused_and_the_overflow_is_seated_elsewhere() {
        Plan p = new Plan();
        UUID t1 = p.table(4);
        UUID t2 = p.table(4);
        List<UUID> a = p.household(3);
        List<UUID> b = p.household(3);
        // A single household at a table that isn't from a tag: not a friends table, no other family.
        List<UUID> alone = p.household(6);
        Plan q = new Plan();
        UUID only = q.table(4);
        List<UUID> family = q.household(6);

        Outcome strangers = SeatingChecker.repair(p.model(), raise(merge(at(t1, a), at(t1, b)), t1, 6));
        Outcome single = SeatingChecker.repair(q.model(), raise(at(only, family), only, 6));

        // Two households without a shared tag can't grow a table beyond what one household needs:
        // the raise of 2 keeps household b (3 seats) whole with a, so it is allowed …
        assertThat(strangers.raised()).extracting(CapacityChange::reason)
                .containsExactly(RaiseReason.HOUSEHOLD_TOGETHER);
        assertThat(alone).noneMatch(g -> t1.equals(strangers.placed().get(g)));
        // … but a lone family is neither a friends table nor "with another family": the table keeps
        // its 4 seats and the family, larger than every table, is split (2 left without a seat).
        assertThat(single.raised()).isEmpty();
        assertThat(single.placed()).hasSize(4);
        assertThat(single.unplaced()).hasSize(2).extracting(Unplaced::reason).containsOnly(UnplacedReason.NO_ROOM);
        assertThat(SeatingChecker.violations(q.model(), single)).isEmpty();
    }

    @Test
    void a_raise_bigger_than_one_household_needs_is_refused_unless_it_is_a_friends_table() {
        Plan p = new Plan();
        UUID t = p.table(4);
        List<UUID> a = p.household(2);
        List<UUID> b = p.household(2);
        List<UUID> c = p.household(2);
        List<UUID> d = p.household(2);
        // 8 at a table of 4: the 4 extra seats are more than any one household (2) needs.
        Outcome out = SeatingChecker.validate(p.model(), raise(merge(at(t, a), at(t, b), at(t, c), at(t, d)), t, 8));

        assertThat(out.raised()).isEmpty();
        assertThat(out.placed()).hasSize(4);
        assertThat(out.unplaced()).extracting(Unplaced::reason).containsOnly(UnplacedReason.NO_ROOM);
    }

    @Test
    void a_capacity_is_never_lowered_and_never_above_thirty() {
        Plan p = new Plan();
        UUID tag = p.id();
        UUID friends = p.add(28, tag, false, false);
        UUID low = p.table(10);
        List<UUID> crowd = p.household(31, tag);
        List<UUID> small = p.household(2);

        Outcome out = SeatingChecker.validate(p.model(), new Proposal(merge(at(friends, crowd), at(low, small)),
                List.of(), Map.of(friends, 40, low, 2), Set.of()));

        assertThat(out.raised()).containsExactly(new CapacityChange(friends, 28, 30, RaiseReason.FRIENDS_TABLE));
        assertThat(out.capacityOf(p.model(), low)).isEqualTo(10);
        assertThat(SeatingModel.CAPACITY_MAX).isEqualTo(SeatingTable.CAPACITY_MAX);
        assertThat(SeatingChecker.violations(p.model(), out)).isEmpty();
    }

    @Test
    void the_greedy_pass_never_raises_a_capacity() {
        Plan p = new Plan();
        UUID tag = p.id();
        p.add(4, tag, false, false);
        p.household(6, tag);

        Outcome out = SeatingChecker.repair(p.model(), Map.of());

        assertThat(out.raised()).isEmpty();
        assertThat(out.placed()).hasSize(4);                  // the household is split, the table stays at 4
    }

    @Test
    void an_added_table_may_be_raised_under_the_same_rules() {
        Plan p = new Plan();
        UUID school = p.id();
        List<UUID> a = p.household(6, school);
        List<UUID> b = p.household(5, school);
        List<UUID> slots = p.slots(2, 10);

        Outcome out = SeatingChecker.repair(p.model(), new Proposal(merge(at(slots.getFirst(), a),
                at(slots.getFirst(), b)), List.of(slots.getFirst()), Map.of(slots.getFirst(), 11), Set.of()));

        assertThat(out.added()).extracting(Table::id).containsExactly(slots.getFirst());
        assertThat(out.raised()).containsExactly(new CapacityChange(slots.getFirst(), 10, 11,
                RaiseReason.FRIENDS_TABLE));
        assertThat(SeatingChecker.violations(p.model(), out)).isEmpty();
    }

    @Test
    void without_guests_the_outcome_settles_its_raises_and_added_tables_again() {
        Plan p = new Plan();
        UUID school = p.id();
        UUID t = p.add(4, school, false, false);
        List<UUID> a = p.household(3, school);
        List<UUID> b = p.household(2, school);
        List<UUID> c = p.household(2);
        List<UUID> slots = p.slots(1, 4);
        Outcome out = SeatingChecker.validate(p.model(), new Proposal(merge(at(t, a), at(t, b),
                at(slots.getFirst(), c)), slots, Map.of(t, 5), Set.of()));
        assertThat(out.raised()).hasSize(1);

        Map<UUID, UnplacedReason> dropped = new LinkedHashMap<>();
        dropped.put(b.getFirst(), UnplacedReason.RULE_CONFLICT);
        c.forEach(g -> dropped.put(g, UnplacedReason.RULE_CONFLICT));
        Outcome settled = out.without(p.model(), dropped);

        assertThat(settled.raised()).isEmpty();                // 4 seats used again: the table's own size
        assertThat(settled.added()).isEmpty();                 // nobody left at the new table
        assertThat(settled.unplaced()).hasSize(3);
    }

    // ---- random ---------------------------------------------------------------------------------------

    @RepeatedTest(300)
    void random_table_changes_always_settle_to_a_valid_plan(RepetitionInfo info) {
        Random random = new Random(info.getCurrentRepetition() * 7919L);
        Plan p = new Plan();
        List<UUID> tags = List.of(p.id(), p.id());
        int tableCount = random.nextInt(5);
        for (int i = 0; i < tableCount; i++) {
            p.add(2 + random.nextInt(9), random.nextInt(4) == 0 ? tags.get(random.nextInt(2)) : null,
                    random.nextInt(5) == 0, i == 0 && random.nextBoolean());
        }
        List<UUID> slots = p.slots(random.nextInt(4), 2 + random.nextInt(9));
        List<UUID> all = new ArrayList<>();
        int households = 1 + random.nextInt(8);
        for (int i = 0; i < households; i++) {
            UUID[] tag = random.nextInt(2) == 0 ? new UUID[] {tags.get(random.nextInt(2))} : new UUID[0];
            all.addAll(p.household(1 + random.nextInt(6), tag));
        }
        if (!p.tables.isEmpty()) {
            for (UUID g : List.copyOf(all)) {
                if (random.nextInt(5) == 0) {
                    p.seat(g, p.tables.get(random.nextInt(p.tables.size())).id());
                }
            }
        }
        if (random.nextBoolean() && all.size() > 1) {
            p.rules.add(new Rule(random.nextBoolean() ? RuleKind.TOGETHER : RuleKind.APART,
                    new Subject(SubjectType.GUEST, all.get(random.nextInt(all.size()))),
                    new Subject(SubjectType.GUEST, all.get(random.nextInt(all.size())))));
        }
        List<UUID> targets = new ArrayList<>(p.tables.stream().map(Table::id).toList());
        targets.addAll(slots);
        Map<UUID, UUID> seats = new LinkedHashMap<>();
        if (!targets.isEmpty()) {
            for (UUID g : all) {
                if (random.nextInt(4) != 0) {
                    seats.put(g, targets.get(random.nextInt(targets.size())));
                }
            }
        }
        Map<UUID, Integer> capacities = new HashMap<>();
        Set<UUID> removals = new LinkedHashSet<>();
        for (UUID t : targets) {
            if (random.nextInt(3) == 0) {
                capacities.put(t, random.nextInt(40));
            }
            if (random.nextInt(4) == 0) {
                removals.add(t);
            }
        }
        Proposal proposal = new Proposal(seats, slots.stream().filter(s -> random.nextBoolean()).toList(),
                capacities, removals);

        SeatingModel model = p.model();
        Outcome repaired = SeatingChecker.repair(model, proposal);
        Outcome validated = SeatingChecker.validate(model, proposal);

        assertThat(SeatingChecker.violations(model, repaired)).as("repair").isEmpty();
        assertThat(SeatingChecker.violations(model, validated)).as("validate").isEmpty();
        assertThat(repaired.added().size()).isLessThanOrEqualTo(slots.size());
        for (CapacityChange c : repaired.raised()) {
            assertThat(c.to()).isGreaterThan(c.from()).isLessThanOrEqualTo(SeatingModel.CAPACITY_MAX);
        }
        Set<UUID> placedOrUnplaced = new LinkedHashSet<>(repaired.placed().keySet());
        repaired.unplaced().forEach(u -> placedOrUnplaced.add(u.guest()));
        assertThat(placedOrUnplaced).isEqualTo(model.movable());
    }
}
