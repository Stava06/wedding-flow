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
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemKind;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Outcome;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Unplaced;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Area;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/** The rule checker of the AI seating suggestion (SEAT-20, D-101, D-104): scenarios and random plans. */
class SeatingCheckerTest {

    /** A tiny model builder; ids are deterministic so failures reproduce. */
    private static final class Plan {
        private final Map<UUID, Guest> guests = new LinkedHashMap<>();
        private final List<Table> tables = new ArrayList<>();
        private final List<Area> areas = new ArrayList<>();
        private final Map<UUID, UUID> fixed = new LinkedHashMap<>();
        private final Set<UUID> movable = new LinkedHashSet<>();
        private final List<Rule> rules = new ArrayList<>();
        private final List<Pin> pins = new ArrayList<>();
        private long next = 1;

        UUID id() {
            return new UUID(0, next++);
        }

        UUID table(int capacity) {
            return table(capacity, 0, 0);
        }

        UUID table(int capacity, int x, int y) {
            UUID id = id();
            tables.add(new Table(id, tables.size() + 1, capacity, TableShape.ROUND, x, y, false));
            return id;
        }

        UUID area(int x, int y, int w, int h) {
            UUID id = id();
            areas.add(new Area(id, VenueItemKind.DANCE_FLOOR, null, x, y, w, h));
            return id;
        }

        /** A movable household of {@code size} seat-taking guests; returns the member ids. */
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

        UUID householdOf(UUID guest) {
            return guests.get(guest).household();
        }

        UUID infantIn(UUID household) {
            UUID g = id();
            guests.put(g, new Guest(g, household, Set.of(), AgeGroup.INFANT, false));
            movable.add(g);
            return g;
        }

        void seat(UUID guest, UUID table) {
            movable.remove(guest);
            fixed.put(guest, table);
        }

        SeatingModel model() {
            return new SeatingModel(guests, tables, areas, fixed, movable, rules, pins);
        }
    }

    private static Subject guest(UUID id) {
        return new Subject(SubjectType.GUEST, id);
    }

    private static Map<UUID, UUID> at(UUID table, List<UUID> guests) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        guests.forEach(g -> out.put(g, table));
        return out;
    }

    private static Map<UUID, UUID> merge(Map<UUID, UUID> a, Map<UUID, UUID> b) {
        Map<UUID, UUID> out = new LinkedHashMap<>(a);
        out.putAll(b);
        return out;
    }

    @Test
    void a_valid_proposal_is_kept_as_is() {
        Plan p = new Plan();
        UUID t1 = p.table(4);
        UUID t2 = p.table(4);
        List<UUID> h1 = p.household(3);
        List<UUID> h2 = p.household(4);
        Map<UUID, UUID> proposal = merge(at(t1, h1), at(t2, h2));

        Outcome out = SeatingChecker.repair(p.model(), proposal);

        assertThat(out.placed()).isEqualTo(proposal);
        assertThat(out.unplaced()).isEmpty();
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void over_capacity_is_cut_and_the_greedy_pass_reseats_elsewhere() {
        Plan p = new Plan();
        UUID t1 = p.table(4);
        UUID t2 = p.table(4);
        List<UUID> h1 = p.household(3);
        List<UUID> h2 = p.household(3);
        Map<UUID, UUID> proposal = merge(at(t1, h1), at(t1, h2));   // 6 at a table of 4

        Outcome out = SeatingChecker.repair(p.model(), proposal);

        assertThat(out.unplaced()).isEmpty();
        assertThat(h1).allMatch(g -> out.placed().get(g).equals(t1));
        assertThat(h2).allMatch(g -> out.placed().get(g).equals(t2));
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void validate_reports_instead_of_reseating() {
        Plan p = new Plan();
        UUID t1 = p.table(4);
        p.table(4);
        List<UUID> h1 = p.household(3);
        List<UUID> h2 = p.household(3);

        Outcome out = SeatingChecker.validate(p.model(), merge(at(t1, h1), at(t1, h2)));

        assertThat(out.placed()).containsOnlyKeys(h1);
        assertThat(out.unplaced()).extracting(Unplaced::reason).containsOnly(UnplacedReason.NO_ROOM);
        assertThat(out.unplaced()).extracting(Unplaced::guest).containsExactlyInAnyOrderElementsOf(h2);
    }

    @Test
    void unknown_guests_and_tables_are_dropped() {
        Plan p = new Plan();
        UUID t1 = p.table(4);
        List<UUID> h1 = p.household(2);
        Map<UUID, UUID> proposal = new LinkedHashMap<>(at(t1, h1));
        UUID stranger = new UUID(9, 9);
        proposal.put(stranger, t1);

        Outcome validated = SeatingChecker.validate(p.model(), proposal);
        assertThat(validated.placed()).containsOnlyKeys(h1);
        assertThat(validated.unplaced()).containsExactly(new Unplaced(stranger, UnplacedReason.NOT_PLACEABLE));

        Map<UUID, UUID> goneTable = at(new UUID(8, 8), h1);
        Outcome gone = SeatingChecker.validate(p.model(), goneTable);
        assertThat(gone.placed()).isEmpty();
        assertThat(gone.unplaced()).extracting(Unplaced::reason).containsOnly(UnplacedReason.TABLE_GONE);
    }

    @Test
    void households_stay_together_and_follow_a_seated_member() {
        Plan p = new Plan();
        UUID t1 = p.table(6);
        UUID t2 = p.table(6);
        List<UUID> h = p.household(3);
        p.seat(h.get(0), t1);                                         // already at table 1
        Map<UUID, UUID> proposal = Map.of(h.get(1), t2, h.get(2), t2); // the AI split it

        Outcome out = SeatingChecker.repair(p.model(), proposal);

        assertThat(out.placed()).containsEntry(h.get(1), t1).containsEntry(h.get(2), t1);
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void a_household_larger_than_any_table_may_be_split() {
        Plan p = new Plan();
        UUID t1 = p.table(3);
        UUID t2 = p.table(3);
        List<UUID> big = p.household(5);

        Outcome out = SeatingChecker.repair(p.model(), merge(at(t1, big.subList(0, 3)), at(t2, big.subList(3, 5))));

        assertThat(out.placed()).hasSize(5);
        assertThat(out.unplaced()).isEmpty();
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void seatless_infants_take_no_seat() {
        Plan p = new Plan();
        UUID t1 = p.table(2);
        List<UUID> h = p.household(2);
        UUID infant = p.infantIn(p.householdOf(h.get(0)));
        Map<UUID, UUID> proposal = new LinkedHashMap<>(at(t1, h));
        proposal.put(infant, t1);

        Outcome out = SeatingChecker.repair(p.model(), proposal);

        assertThat(out.placed()).hasSize(3);
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void apart_rules_are_enforced() {
        Plan p = new Plan();
        UUID t1 = p.table(6);
        UUID t2 = p.table(6);
        UUID a = p.household(1).getFirst();
        UUID b = p.household(1).getFirst();
        p.rules.add(new Rule(RuleKind.APART, guest(a), guest(b)));

        Outcome out = SeatingChecker.repair(p.model(), Map.of(a, t1, b, t1));

        assertThat(out.placed()).containsOnlyKeys(a, b);
        assertThat(out.placed().get(a)).isNotEqualTo(out.placed().get(b));
        assertThat(Set.of(t1, t2)).containsAll(out.placed().values());
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void apart_with_one_table_leaves_one_guest_unplaced_as_a_rule_conflict() {
        Plan p = new Plan();
        UUID t1 = p.table(6);
        UUID a = p.household(1).getFirst();
        UUID b = p.household(1).getFirst();
        p.rules.add(new Rule(RuleKind.APART, guest(a), guest(b)));

        Outcome out = SeatingChecker.repair(p.model(), Map.of(a, t1, b, t1));

        assertThat(out.placed()).hasSize(1);
        assertThat(out.unplaced()).extracting(Unplaced::reason).containsExactly(UnplacedReason.RULE_CONFLICT);
    }

    @Test
    void together_rules_with_tags_are_enforced() {
        Plan p = new Plan();
        UUID t1 = p.table(8);
        UUID t2 = p.table(8);
        UUID tag = p.id();
        List<UUID> h1 = p.household(2, tag);
        List<UUID> h2 = p.household(2, tag);
        UUID other = p.household(1).getFirst();
        p.rules.add(new Rule(RuleKind.TOGETHER, new Subject(SubjectType.TAG, tag), guest(other)));

        Outcome out = SeatingChecker.repair(p.model(), merge(merge(at(t1, h1), at(t2, h2)), Map.of(other, t2)));

        Set<UUID> used = new java.util.HashSet<>(out.placed().values());
        assertThat(out.placed()).hasSize(5);
        assertThat(used).hasSize(1);
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void pins_to_a_table_and_near_a_venue_item_are_enforced() {
        Plan p = new Plan();
        UUID far = p.table(6, 3000, 3000);
        UUID near = p.table(6, 100, 100);
        UUID pinned = p.table(6, 1500, 1500);
        UUID floor = p.area(0, 0, 400, 400);
        List<UUID> h1 = p.household(2);
        List<UUID> h2 = p.household(2);
        p.pins.add(new Pin(new Subject(SubjectType.HOUSEHOLD, p.householdOf(h1.get(0))), null, floor));
        p.pins.add(new Pin(guest(h2.get(0)), pinned, null));

        Outcome out = SeatingChecker.repair(p.model(), merge(at(far, h1), at(far, h2)));

        assertThat(h1).allMatch(g -> out.placed().get(g).equals(near));
        assertThat(h2).allMatch(g -> out.placed().get(g).equals(pinned));
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void fixed_seats_are_never_moved_and_count_towards_capacity() {
        Plan p = new Plan();
        UUID t1 = p.table(4);
        UUID t2 = p.table(4);
        List<UUID> seated = p.household(3);
        seated.forEach(g -> p.seat(g, t1));
        List<UUID> h = p.household(2);

        Outcome out = SeatingChecker.repair(p.model(), at(t1, h));

        assertThat(out.placed()).doesNotContainKeys(seated.toArray(UUID[]::new));
        assertThat(h).allMatch(g -> out.placed().get(g).equals(t2));
    }

    @Test
    void an_over_capacity_start_never_gets_worse() {
        Plan p = new Plan();
        UUID full = p.table(4);
        UUID free = p.table(4);
        List<UUID> seated = p.household(6);            // D-107: late attendees overflowed table 1
        seated.forEach(g -> p.seat(g, full));
        List<UUID> h = p.household(2);
        List<UUID> h2 = p.household(3);

        Outcome out = SeatingChecker.repair(p.model(), merge(at(full, h), at(full, h2)));

        assertThat(out.placed().values()).doesNotContain(full).containsOnly(free);
        assertThat(h2).allMatch(g -> free.equals(out.placed().get(g)));   // the larger household first
        assertThat(out.unplaced()).extracting(Unplaced::guest).containsExactlyInAnyOrderElementsOf(h);
        assertThat(out.unplaced()).extracting(Unplaced::reason).containsOnly(UnplacedReason.NO_ROOM);
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void an_empty_proposal_is_filled_by_the_greedy_pass() {
        Plan p = new Plan();
        p.table(5);
        p.table(5);
        p.household(3);
        p.household(2);
        p.household(4);

        Outcome out = SeatingChecker.repair(p.model(), Map.of());

        assertThat(out.placed()).hasSize(9);
        assertThat(out.unplaced()).isEmpty();
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void no_tables_means_everyone_is_unplaced_with_no_room() {
        Plan p = new Plan();
        p.household(2);

        Outcome out = SeatingChecker.repair(p.model(), Map.of());

        assertThat(out.placed()).isEmpty();
        assertThat(out.unplaced()).extracting(Unplaced::reason).containsOnly(UnplacedReason.NO_ROOM);
    }

    // ---- property-style: random plans, random (often bad) proposals ------------------------------------

    @RepeatedTest(300)
    void random_proposals_always_repair_to_a_valid_plan(RepetitionInfo info) {
        Random random = new Random(info.getCurrentRepetition() * 7919L);
        Plan p = randomPlan(random);
        SeatingModel model = p.model();
        Map<UUID, UUID> proposal = randomProposal(random, p);

        Outcome out = SeatingChecker.repair(model, proposal);
        Outcome again = SeatingChecker.repair(model, proposal);

        assertThat(SeatingChecker.violations(model, out.placed())).as("violations").isEmpty();
        assertThat(again).as("deterministic").isEqualTo(out);
        Set<UUID> accounted = new LinkedHashSet<>(out.placed().keySet());
        out.unplaced().forEach(u -> accounted.add(u.guest()));
        assertThat(accounted).as("every movable guest is seated or reported once").isEqualTo(model.movable());
        assertThat(out.placed().size() + out.unplaced().size()).isEqualTo(model.movable().size());
        assertNoTableGotWorse(model, out.placed());

        Outcome validated = SeatingChecker.validate(model, proposal);
        assertThat(SeatingChecker.violations(model, validated.placed())).as("validate violations").isEmpty();
        assertThat(proposal).containsAllEntriesOf(validated.placed());
    }

    private static void assertNoTableGotWorse(SeatingModel model, Map<UUID, UUID> placed) {
        Map<UUID, Integer> load = new HashMap<>();
        model.fixed().forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        Map<UUID, Integer> before = new HashMap<>(load);
        placed.forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        for (Table t : model.tables()) {
            int b = before.getOrDefault(t.id(), 0);
            int a = load.getOrDefault(t.id(), 0);
            assertThat(a <= t.capacity() || a == b).as("table %d: %d → %d of %d", t.number(), b, a, t.capacity())
                    .isTrue();
        }
    }

    private static Plan randomPlan(Random random) {
        Plan p = new Plan();
        int tableCount = random.nextInt(6);
        for (int i = 0; i < tableCount; i++) {
            p.table(2 + random.nextInt(9), random.nextInt(2000), random.nextInt(2000));
        }
        if (random.nextBoolean()) {
            p.area(random.nextInt(2000), random.nextInt(2000), 400, 400);
        }
        List<UUID> tags = List.of(p.id(), p.id());
        List<UUID> all = new ArrayList<>();
        int households = 1 + random.nextInt(10);
        for (int i = 0; i < households; i++) {
            UUID[] tag = random.nextInt(3) == 0 ? new UUID[]{tags.get(random.nextInt(2))} : new UUID[0];
            List<UUID> members = p.household(1 + random.nextInt(5), tag);
            if (random.nextInt(4) == 0) {
                members = new ArrayList<>(members);
                members.add(p.infantIn(p.householdOf(members.getFirst())));
            }
            all.addAll(members);
        }
        // some already seated, sometimes over capacity (D-107)
        if (!p.tables.isEmpty()) {
            for (UUID g : List.copyOf(all)) {
                if (random.nextInt(4) == 0) {
                    p.seat(g, p.tables.get(random.nextInt(p.tables.size())).id());
                }
            }
        }
        int ruleCount = random.nextInt(4);
        for (int i = 0; i < ruleCount; i++) {
            Subject a = randomSubject(random, p, all, tags);
            Subject b = randomSubject(random, p, all, tags);
            p.rules.add(new Rule(random.nextBoolean() ? RuleKind.TOGETHER : RuleKind.APART, a, b));
        }
        if (!p.tables.isEmpty() && random.nextBoolean()) {
            UUID target = random.nextBoolean() || p.areas.isEmpty()
                    ? p.tables.get(random.nextInt(p.tables.size())).id() : null;
            p.pins.add(new Pin(randomSubject(random, p, all, tags), target,
                    target == null ? p.areas.getFirst().id() : null));
        }
        return p;
    }

    private static Subject randomSubject(Random random, Plan p, List<UUID> guests, List<UUID> tags) {
        UUID g = guests.get(random.nextInt(guests.size()));
        return switch (random.nextInt(3)) {
            case 0 -> guest(g);
            case 1 -> new Subject(SubjectType.HOUSEHOLD, p.householdOf(g));
            default -> new Subject(SubjectType.TAG, tags.get(random.nextInt(tags.size())));
        };
    }

    private static Map<UUID, UUID> randomProposal(Random random, Plan p) {
        Map<UUID, UUID> proposal = new LinkedHashMap<>();
        List<UUID> candidates = new ArrayList<>(p.guests.keySet());
        for (UUID g : candidates) {
            if (random.nextInt(5) == 0 || p.tables.isEmpty()) {
                continue;                                               // the AI forgot someone
            }
            UUID table = random.nextInt(20) == 0 ? new UUID(7, random.nextInt(3))    // a made-up table
                    : p.tables.get(random.nextInt(p.tables.size())).id();
            proposal.put(g, table);                                      // fixed guests too: must be ignored
        }
        return proposal;
    }
}
