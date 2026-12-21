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

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Outcome;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Link;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/**
 * D-116 in the checker's greedy pass and table rules: (a) groups by side and relation, (b) family
 * before everyone else and on the new tables nearest the couple's table, (c) the friends table by
 * relation (tags only as a fallback), (d) links as a soft preference weaker than every rule.
 */
class SeatingCheckerRelationsTest {

    private static final GuestSide BRIDE = GuestSide.BRIDE;
    private static final GuestSide GROOM = GuestSide.GROOM;
    private static final RelationCategory FAMILY = RelationCategory.FAMILY;
    private static final RelationCategory FRIENDS = RelationCategory.FRIENDS;

    private static final class Plan {
        final Map<UUID, Guest> guests = new LinkedHashMap<>();
        final List<Table> tables = new ArrayList<>();
        final List<Table> slots = new ArrayList<>();
        final Map<UUID, UUID> fixed = new LinkedHashMap<>();
        final Set<UUID> movable = new LinkedHashSet<>();
        final List<Rule> rules = new ArrayList<>();
        final List<Link> links = new ArrayList<>();
        long next = 1;

        UUID id() {
            return new UUID(0, next++);
        }

        UUID table(int capacity) {
            return table(capacity, 0, 0, false);
        }

        UUID table(int capacity, int x, int y, boolean couple) {
            UUID id = id();
            tables.add(new Table(id, tables.size() + 1, capacity, TableShape.ROUND, x, y, couple, null, false));
            return id;
        }

        UUID slot(int capacity, int x, int y) {
            UUID id = id();
            slots.add(new Table(id, 100 + slots.size(), capacity, TableShape.ROUND, x, y, false, null, false));
            return id;
        }

        List<UUID> household(int size, GuestSide side, RelationCategory relation, Closeness closeness,
                             UUID... tags) {
            UUID household = id();
            List<UUID> members = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                UUID g = id();
                guests.put(g, new Guest(g, household, Set.of(tags), AgeGroup.ADULT, true, side, relation, null,
                        closeness));
                movable.add(g);
                members.add(g);
            }
            return members;
        }

        List<UUID> household(int size, GuestSide side, RelationCategory relation) {
            return household(size, side, relation, null);
        }

        void seat(List<UUID> members, UUID table) {
            members.forEach(g -> {
                movable.remove(g);
                fixed.put(g, table);
            });
        }

        void link(UUID a, UUID b) {
            links.add(new Link(a, b));
        }

        SeatingModel model() {
            return new SeatingModel(guests, tables, List.of(), fixed, movable, rules, List.of(), slots, links);
        }
    }

    private static Outcome greedy(Plan p) {
        return SeatingChecker.repair(p.model(), Map.of());
    }

    // ---- (a) side + relation -------------------------------------------------------------------

    @Test
    void a_guest_joins_the_table_of_its_own_side_and_relation() {
        Plan p = new Plan();
        UUID t1 = p.table(8);
        UUID t2 = p.table(8);
        p.seat(p.household(2, GROOM, FRIENDS), t1);
        p.seat(p.household(2, BRIDE, FRIENDS), t2);
        List<UUID> brideFriends = p.household(2, BRIDE, FRIENDS);
        List<UUID> groomFriends = p.household(2, GROOM, FRIENDS);

        Outcome out = greedy(p);

        assertThat(brideFriends).allMatch(g -> out.placed().get(g).equals(t2));
        assertThat(groomFriends).allMatch(g -> out.placed().get(g).equals(t1));
    }

    @Test
    void a_group_prefers_an_empty_table_to_one_of_strangers_and_mixes_in_only_when_needed() {
        Plan p = new Plan();
        UUID t1 = p.table(8);
        UUID t2 = p.table(8);
        p.seat(p.household(2, GROOM, FRIENDS), t1);
        List<UUID> brideFamily = p.household(2, BRIDE, FAMILY);

        assertThat(brideFamily).allMatch(g -> greedy(p).placed().get(g).equals(t2));

        p.seat(p.household(8, GROOM, RelationCategory.WORK), t2);           // the empty table is gone
        Outcome full = greedy(p);
        assertThat(brideFamily).allMatch(g -> full.placed().get(g).equals(t1));
    }

    @Test
    void unknown_relations_keep_the_old_behaviour() {
        Plan p = new Plan();
        UUID t1 = p.table(8);
        p.table(8);
        p.seat(p.household(2, null, null), t1);
        List<UUID> plain = p.household(2, null, null);

        assertThat(plain).as("an occupied table first, as before D-116")
                .allMatch(g -> greedy(p).placed().get(g).equals(t1));
    }

    // ---- (b) family first, nearest the couple ---------------------------------------------------

    @Test
    void family_units_open_the_first_new_tables_immediate_family_first() {
        Plan p = new Plan();
        p.table(2, 0, 0, true);                                    // the couple's table, full
        p.seat(p.household(2, GuestSide.BOTH, null), p.tables.getFirst().id());
        UUID near = p.slot(4, 0, 6);
        UUID middle = p.slot(4, 0, 12);
        UUID far = p.slot(4, 0, 18);
        List<UUID> friends = p.household(4, GROOM, FRIENDS);
        List<UUID> extended = p.household(4, BRIDE, FAMILY, Closeness.EXTENDED);
        List<UUID> immediate = p.household(4, GROOM, FAMILY, Closeness.IMMEDIATE);

        Outcome out = greedy(p);

        assertThat(immediate).allMatch(g -> out.placed().get(g).equals(near));
        assertThat(extended).allMatch(g -> out.placed().get(g).equals(middle));
        assertThat(friends).allMatch(g -> out.placed().get(g).equals(far));
    }

    @Test
    void the_family_tables_a_proposal_adds_take_the_spots_nearest_the_couple() {
        Plan p = new Plan();
        p.table(10, 0, 0, true);
        UUID near = p.slot(4, 0, 6);
        UUID far = p.slot(4, 0, 30);
        List<UUID> friends = p.household(4, GROOM, FRIENDS);
        List<UUID> family = p.household(4, BRIDE, FAMILY, Closeness.IMMEDIATE);
        Map<UUID, UUID> seats = new LinkedHashMap<>();
        friends.forEach(g -> seats.put(g, near));                  // the AI put friends nearest
        family.forEach(g -> seats.put(g, far));

        Outcome checked = SeatingChecker.repair(p.model(),
                new SeatingChecker.Proposal(seats, List.of(near, far), Map.of(), Set.of()));
        Outcome arranged = FamilyTables.arrange(p.model(), checked);

        Table familyTable = arranged.added().stream().filter(t -> t.id().equals(far)).findFirst().orElseThrow();
        Table friendsTable = arranged.added().stream().filter(t -> t.id().equals(near)).findFirst().orElseThrow();
        assertThat(familyTable.y()).isEqualTo(6);
        assertThat(friendsTable.y()).isEqualTo(30);
        assertThat(arranged.placed()).isEqualTo(checked.placed());
        assertThat(p.tables.getFirst().y()).as("the couple's table never moves").isZero();
    }

    @Test
    void without_a_couples_table_nothing_moves() {
        Plan p = new Plan();
        p.table(10);
        UUID near = p.slot(4, 0, 6);
        UUID far = p.slot(4, 0, 30);
        p.household(4, GROOM, FRIENDS);
        p.household(4, BRIDE, FAMILY);
        Outcome checked = SeatingChecker.repair(p.model(), new SeatingChecker.Proposal(Map.of(), List.of(near, far),
                Map.of(), Set.of()));

        assertThat(FamilyTables.arrange(p.model(), checked)).isSameAs(checked);
    }

    @Test
    void a_family_table_is_one_where_most_guests_with_a_relation_are_family() {
        Plan p = new Plan();
        List<UUID> family = p.household(2, BRIDE, FAMILY, Closeness.EXTENDED);
        List<UUID> friend = p.household(1, BRIDE, FRIENDS);
        List<UUID> unknown = p.household(3, null, null);
        SeatingModel model = p.model();
        List<UUID> mixed = new ArrayList<>(family);
        mixed.addAll(friend);
        mixed.addAll(unknown);

        assertThat(FamilyTables.rank(model, mixed)).isEqualTo(Closeness.rank(Closeness.EXTENDED));
        assertThat(FamilyTables.rank(model, List.of(family.getFirst(), friend.getFirst())))
                .isEqualTo(Integer.MAX_VALUE);
        assertThat(FamilyTables.rank(model, unknown)).isEqualTo(Integer.MAX_VALUE);
    }

    // ---- (c) the friends table ------------------------------------------------------------------

    @Test
    void a_friends_table_is_households_whose_guests_are_friends() {
        Plan p = new Plan();
        UUID tag = p.id();
        List<UUID> a = p.household(2, BRIDE, FRIENDS);
        List<UUID> b = p.household(2, GROOM, FRIENDS);
        List<UUID> c = p.household(2, BRIDE, FAMILY, null, tag);
        List<UUID> d = p.household(2, BRIDE, FAMILY, null, tag);
        List<UUID> e = p.household(2, null, null, null, tag);
        List<UUID> f = p.household(2, null, null, null, tag);
        SeatingModel model = p.model();
        Table table = new Table(p.id(), 1, 10, TableShape.ROUND, 0, 0, false, null, false);

        assertThat(SeatingChecker.friendsTable(model, table, concat(a, b))).as("friends of both sides").isTrue();
        assertThat(SeatingChecker.friendsTable(model, table, concat(a, c)))
                .as("a family household is not friends").isFalse();
        assertThat(SeatingChecker.friendsTable(model, table, concat(c, d)))
                .as("relations set: a shared tag no longer decides").isFalse();
        assertThat(SeatingChecker.friendsTable(model, table, concat(e, f)))
                .as("no relation set: the tag rule").isTrue();
        assertThat(SeatingChecker.friendsTable(model, table, a)).as("one household").isFalse();
    }

    // ---- (d) links ------------------------------------------------------------------------------

    @Test
    void a_link_draws_a_guest_to_its_partners_table_over_group_affinity() {
        Plan p = new Plan();
        UUID t1 = p.table(8);
        UUID t2 = p.table(8);
        p.seat(p.household(2, BRIDE, FRIENDS), t1);
        List<UUID> colleague = p.household(1, GROOM, RelationCategory.WORK);
        p.seat(colleague, t2);
        List<UUID> friend = p.household(1, BRIDE, FRIENDS);
        p.link(friend.getFirst(), colleague.getFirst());

        assertThat(greedy(p).placed()).containsEntry(friend.getFirst(), t2);
    }

    @Test
    void a_link_never_breaks_a_keep_apart_rule() {
        Plan p = new Plan();
        UUID t1 = p.table(8);
        UUID t2 = p.table(8);
        List<UUID> dana = p.household(1, BRIDE, FRIENDS);
        p.seat(dana, t1);
        List<UUID> avi = p.household(1, BRIDE, FRIENDS);
        p.link(dana.getFirst(), avi.getFirst());
        p.rules.add(new Rule(RuleKind.APART, guest(dana.getFirst()), guest(avi.getFirst())));

        Outcome out = greedy(p);

        assertThat(out.placed()).containsEntry(avi.getFirst(), t2);
        assertThat(SeatingChecker.violations(p.model(), out.placed())).isEmpty();
    }

    @Test
    void links_to_guests_outside_the_model_are_dropped() {
        Plan p = new Plan();
        List<UUID> dana = p.household(1, BRIDE, FRIENDS);
        p.link(dana.getFirst(), new UUID(9, 9));

        assertThat(p.model().links()).isEmpty();
    }

    private static Subject guest(UUID id) {
        return new Subject(SubjectType.GUEST, id);
    }

    private static List<UUID> concat(List<UUID> a, List<UUID> b) {
        List<UUID> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }
}
