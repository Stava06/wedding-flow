package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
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

    private static Household household(String name, int seats) {
        List<UUID> guests = new ArrayList<>();
        for (int i = 0; i < seats; i++) {
            guests.add(UUID.randomUUID());
        }
        return new Household(UUID.randomUUID(), name, guests, seats);
    }
}
