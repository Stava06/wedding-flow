package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.seating.internal.domain.GroupPacking.Bin;
import com.weddingflow.seating.internal.domain.GroupPacking.Household;
import com.weddingflow.seating.internal.domain.GroupPacking.HouseholdTooLarge;

/** D-96: split into tables, never splitting a household. */
class GroupPackingTest {

    @Test
    void aGroupThatFitsGetsOneTable() {
        List<Bin> bins = GroupPacking.pack(List.of(household("A", 4), household("B", 5)), 10);
        assertThat(bins).hasSize(1);
        assertThat(bins.getFirst().capacity()).isEqualTo(10);
        assertThat(bins.getFirst().seats()).isEqualTo(9);
    }

    @Test
    void twelveSingleGuestsAtTablesOfTenMakeTwoTables() {
        List<Household> singles = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            singles.add(household("H" + i, 1));
        }
        List<Bin> bins = GroupPacking.pack(singles, 10);
        assertThat(bins).extracting(Bin::seats).containsExactly(10, 2);
    }

    @Test
    void householdsAreNeverSplitAndTablesNeverOverfill() {
        List<Bin> bins = GroupPacking.pack(List.of(household("A", 6), household("B", 6), household("C", 5),
                household("D", 3)), 10);
        assertThat(bins).allSatisfy(b -> assertThat(b.seats()).isLessThanOrEqualTo(b.capacity()));
        assertThat(bins.stream().mapToInt(b -> b.households().size()).sum()).isEqualTo(4);
        assertThat(bins).hasSize(3);
    }

    @Test
    void aHouseholdBiggerThanTheTableSizeGetsATableOfItsOwnSize() {
        List<Bin> bins = GroupPacking.pack(List.of(household("Big", 14), household("Small", 2)), 10);
        assertThat(bins).extracting(Bin::capacity).containsExactly(14, 10);
        assertThat(bins.getFirst().households()).extracting(Household::name).containsExactly("Big");
    }

    @Test
    void aHouseholdBiggerThanTheLargestTableIsRefused() {
        Household huge = household("Huge", 31);
        assertThatThrownBy(() -> GroupPacking.pack(List.of(huge), 10)).isInstanceOf(HouseholdTooLarge.class)
                .satisfies(e -> assertThat(((HouseholdTooLarge) e).household()).isEqualTo(huge));
    }

    @Test
    void seatlessInfantsTravelWithTheirHouseholdAndNeedNoSeat() {
        Household infantsOnly = new Household(UUID.randomUUID(), "Baby", List.of(UUID.randomUUID()), 0);
        List<Bin> bins = GroupPacking.pack(List.of(household("A", 10), infantsOnly), 10);
        assertThat(bins).hasSize(1);
        assertThat(bins.getFirst().households()).hasSize(2);
    }

    @Test
    void households_of_one_side_and_relation_share_a_table_before_mixing_D116() {
        Household brideFamily1 = household("BF1", 3, "BRIDE/FAMILY", true);
        Household groomFriends = household("GF", 3, "GROOM/FRIENDS", false);
        Household brideFamily2 = household("BF2", 3, "BRIDE/FAMILY", true);
        Household groomFriends2 = household("GF2", 3, "GROOM/FRIENDS", false);

        List<Bin> bins = GroupPacking.pack(List.of(groomFriends, brideFamily1, groomFriends2, brideFamily2), 6);

        assertThat(bins).hasSize(2);
        assertThat(bins.getFirst().households()).extracting(Household::name).containsExactly("BF1", "BF2");
        assertThat(bins.get(1).households()).extracting(Household::name).containsExactly("GF", "GF2");
        assertThat(bins.getFirst().family()).isTrue();
    }

    @Test
    void a_linked_household_joins_its_partner_over_its_group_D116() {
        UUID partner = UUID.randomUUID();
        Household a = new Household(partner, "A", guests(3), 3, "BRIDE/FRIENDS", false, Integer.MAX_VALUE,
                "BRIDE", Set.of());
        Household colleague = household("C", 3, "GROOM/WORK", false);
        Household linked = new Household(UUID.randomUUID(), "L", guests(3), 3, "GROOM/WORK", false,
                Integer.MAX_VALUE, "GROOM", Set.of(partner));

        List<Bin> bins = GroupPacking.pack(List.of(a, colleague, linked), 6);

        assertThat(bins).hasSize(2);
        assertThat(bins.getFirst().households()).containsExactly(a, linked);
        assertThat(bins.get(1).households()).containsExactly(colleague);
    }

    @Test
    void immediate_family_packs_first_D116() {
        Household friends = household("F", 4, "BRIDE/FRIENDS", false);
        Household extended = new Household(UUID.randomUUID(), "E", guests(4), 4, "BRIDE/FAMILY", true, 1, "BRIDE",
                Set.of());
        Household immediate = new Household(UUID.randomUUID(), "I", guests(4), 4, "GROOM/FAMILY", true, 0,
                "GROOM", Set.of());

        List<Bin> bins = GroupPacking.pack(List.of(friends, extended, immediate), 4);

        assertThat(bins).extracting(b -> b.households().getFirst().name()).containsExactly("I", "E", "F");
    }

    @Test
    void partial_tables_of_one_side_are_merged_D116() {
        Household a = household("A", 4, "BRIDE/FAMILY", true);
        Household b = household("B", 3, "BRIDE/FRIENDS", false);
        Household c = household("C", 2, "BRIDE/WORK", false);

        List<Bin> bins = GroupPacking.pack(List.of(a, b, c), 10);

        assertThat(bins).as("strangers mix only when needed, so the groups end up at one table of ten")
                .hasSize(1);
        assertThat(bins.getFirst().seats()).isEqualTo(9);
    }

    private static Household household(String name, int seats, String group, boolean family) {
        return new Household(UUID.randomUUID(), name, guests(seats), seats, group, family,
                family ? 2 : Integer.MAX_VALUE, group.substring(0, group.indexOf('/')), Set.of());
    }

    private static List<UUID> guests(int n) {
        List<UUID> guests = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            guests.add(UUID.randomUUID());
        }
        return guests;
    }

    private static Household household(String name, int seats) {
        List<UUID> guests = new ArrayList<>();
        for (int i = 0; i < seats; i++) {
            guests.add(UUID.randomUUID());
        }
        return new Household(UUID.randomUUID(), name, guests, seats);
    }
}
