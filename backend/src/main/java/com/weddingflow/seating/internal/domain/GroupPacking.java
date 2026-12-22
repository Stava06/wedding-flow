package com.weddingflow.seating.internal.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Packs a group's households into tables for "create a table from a group" (D-96, SEAT-12):
 * first-fit decreasing by seats needed, never splitting a household. A household that needs more
 * seats than the table size gets a table of its own, sized to fit it; one that needs more than
 * {@link SeatingTable#CAPACITY_MAX} can't be seated at one table ({@link HouseholdTooLarge}).
 * Seatless infants (D-19) need no seat and travel with their household. Deterministic: the same
 * input always gives the same tables, in the same order.
 *
 * <p>D-116: households carry a seating group (side + relation, {@link Household#group}), a family
 * rank (closeness, {@link Household#familyRank}) and the households their guests are linked to.
 * Families come first, closest first, then group by group, so the first tables are the closest
 * family's ({@code GroupSeatingService} puts those nearest the couple's table). A household goes
 * to the table with room where it is liked best: linked households there (d), else its own group
 * (a; family of the same side, c); it never joins a table whose households all belong to other
 * groups while it has a group of its own (a new table instead). Finally partial tables of
 * different groups are merged when they fit together, the same side first, so mixing happens only
 * where it saves a table (a: "mix only when needed"). Without groups and links this is exactly
 * the plain first-fit decreasing of D-96.
 */
public final class GroupPacking {

    /** Same as {@code SeatingChecker}'s soft weights (D-116). */
    /** A link outweighs any group affinity at one table (at most 30 seats × {@code FAMILY_WEIGHT}). */
    static final int LINK_WEIGHT = 100;
    static final int FAMILY_WEIGHT = 3;
    static final int GROUP_WEIGHT = 2;

    /**
     * A household's eligible guests; {@code seats} = those who take a seat.
     *
     * @param group      D-116: "SIDE/RELATION" of most of its guests, or null (no relation set)
     * @param family     D-116: most of its guests are FAMILY
     * @param familyRank D-116: the closeness rank of a family household ({@code Closeness.rank}),
     *                   {@link Integer#MAX_VALUE} for any other
     * @param side       D-116: the side of {@code group}, or null
     * @param linkedTo   D-116: households one of its guests is linked to
     */
    public record Household(UUID id, String name, List<UUID> guests, int seats, String group, boolean family,
                            int familyRank, String side, Set<UUID> linkedTo) {

        public Household {
            guests = List.copyOf(guests);
            linkedTo = Set.copyOf(linkedTo);
        }

        public Household(UUID id, String name, List<UUID> guests, int seats) {
            this(id, name, guests, seats, null, false, Integer.MAX_VALUE, null, Set.of());
        }
    }

    public record Bin(int capacity, List<Household> households) {

        public int seats() {
            return households.stream().mapToInt(Household::seats).sum();
        }

        /** D-116 (b): the closest family rank among its family households; MAX_VALUE without family. */
        public int familyRank() {
            return households.stream().filter(Household::family).mapToInt(Household::familyRank).min()
                    .orElse(Integer.MAX_VALUE);
        }

        /** D-116 (b): most of its seats belong to family households. */
        public boolean family() {
            int family = households.stream().filter(Household::family).mapToInt(Household::seats).sum();
            return family * 2 > seats() || (seats() == 0 && households.stream().anyMatch(Household::family));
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
                .sorted(Comparator.comparingInt(Household::familyRank)
                        .thenComparing(h -> h.group() == null ? "" : h.group())
                        .thenComparingInt(h -> -h.seats())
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
                int best = Integer.MIN_VALUE;
                for (MutableBin bin : bins) {
                    if (bin.free() < household.seats()) {
                        continue;
                    }
                    int score = score(household, bin);
                    if (score >= 0 && score > best) {             // bins iterate in order: ties keep the first
                        best = score;
                        target = bin;
                    }
                }
            }
            if (target == null) {
                target = new MutableBin(Math.max(capacity, household.seats()));
                bins.add(target);
            }
            target.households.add(household);
        }
        merge(bins);
        return bins.stream().map(b -> new Bin(b.capacity, List.copyOf(b.households))).toList();
    }

    /** How well the household fits the bin; -1 = only households of other groups there (don't mix). */
    private static int score(Household household, MutableBin bin) {
        int score = 0;
        boolean foreign = !bin.households.isEmpty();
        for (Household other : bin.households) {
            int s;
            if (household.linkedTo().contains(other.id()) || other.linkedTo().contains(household.id())) {
                s = LINK_WEIGHT;
            } else if (household.group() != null && household.group().equals(other.group())) {
                s = household.family() && other.family() ? FAMILY_WEIGHT : GROUP_WEIGHT;
            } else {
                s = 0;
            }
            score += s;
            foreign &= s == 0 && other.group() != null;
        }
        return household.group() != null && foreign && score == 0 ? -1 : score;
    }

    /**
     * D-116 (a): merges partial tables whose households all fit one table, the fullest first, each
     * taking the largest that fits, the same side first. Only tables of the requested size (an
     * oversized one is full by construction).
     */
    private static void merge(List<MutableBin> bins) {
        boolean merged = true;
        while (merged) {
            merged = false;
            List<MutableBin> bySeats = bins.stream()
                    .sorted(Comparator.comparingInt((MutableBin b) -> -b.seats()).thenComparingInt(bins::indexOf))
                    .toList();
            for (MutableBin into : bySeats) {
                if (into.free() <= 0) {
                    continue;
                }
                MutableBin from = bins.stream()
                        .filter(b -> b != into && b.capacity == into.capacity && b.seats() <= into.free())
                        .min(Comparator.comparingInt((MutableBin b) -> sameSide(into, b) ? 0 : 1)
                                .thenComparingInt(b -> -b.seats())
                                .thenComparingInt(bins::indexOf))
                        .orElse(null);
                if (from != null) {
                    into.households.addAll(from.households);
                    bins.remove(from);
                    merged = true;
                    break;
                }
            }
        }
    }

    private static boolean sameSide(MutableBin a, MutableBin b) {
        String sa = a.side();
        return sa != null && Objects.equals(sa, b.side());
    }

    private static final class MutableBin {
        final int capacity;
        final List<Household> households = new ArrayList<>();

        MutableBin(int capacity) {
            this.capacity = capacity;
        }

        int seats() {
            return households.stream().mapToInt(Household::seats).sum();
        }

        int free() {
            return capacity - seats();
        }

        /** The side of its first household with one, or null. */
        String side() {
            return households.stream().map(Household::side).filter(Objects::nonNull).findFirst().orElse(null);
        }
    }
}
