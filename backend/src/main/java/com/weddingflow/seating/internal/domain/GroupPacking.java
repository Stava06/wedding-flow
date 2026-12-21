package com.weddingflow.seating.internal.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Packs a group's households into tables for "create a table from a group" (D-96, SEAT-12):
 * first-fit decreasing by seats needed, never splitting a household. A household that needs more
 * seats than the table size gets a table of its own, sized to fit it; one that needs more than
 * {@link SeatingTable#CAPACITY_MAX} can't be seated at one table ({@link HouseholdTooLarge}).
 * Seatless infants (D-19) need no seat and travel with their household. Deterministic: the same
 * input always gives the same tables, in the same order.
 */
public final class GroupPacking {

    /** A household's eligible guests; {@code seats} = those who take a seat. */
    public record Household(UUID id, String name, List<UUID> guests, int seats) {

        public Household {
            guests = List.copyOf(guests);
        }
    }

    public record Bin(int capacity, List<Household> households) {

        public int seats() {
            return households.stream().mapToInt(Household::seats).sum();
        }
    }

    public static final class HouseholdTooLarge extends RuntimeException {

        private final transient Household household;

        HouseholdTooLarge(Household household) {
            super(null, null, false, false);
            this.household = household;
        }

        public Household household() {
            return household;
        }
    }

    private GroupPacking() {
    }

    public static List<Bin> pack(List<Household> households, int capacity) {
        if (capacity < SeatingTable.CAPACITY_MIN || capacity > SeatingTable.CAPACITY_MAX) {
            throw new IllegalArgumentException("capacity " + capacity);
        }
        List<Household> ordered = households.stream()
                .sorted(Comparator.comparingInt((Household h) -> -h.seats())
                        .thenComparing(h -> h.name().toLowerCase(Locale.ROOT))
                        .thenComparing(Household::id))
                .toList();
        List<MutableBin> bins = new ArrayList<>();
        for (Household household : ordered) {
            if (household.seats() > SeatingTable.CAPACITY_MAX) {
                throw new HouseholdTooLarge(household);
            }
            MutableBin target = null;
            if (household.seats() <= capacity) {
                target = bins.stream().filter(b -> b.free() >= household.seats()).findFirst().orElse(null);
            }
            if (target == null) {
                target = new MutableBin(Math.max(capacity, household.seats()));
                bins.add(target);
            }
            target.households.add(household);
        }
        return bins.stream().map(b -> new Bin(b.capacity, List.copyOf(b.households))).toList();
    }

    private static final class MutableBin {
        final int capacity;
        final List<Household> households = new ArrayList<>();

        MutableBin(int capacity) {
            this.capacity = capacity;
        }

        int free() {
            return capacity - households.stream().mapToInt(Household::seats).sum();
        }
    }
}
