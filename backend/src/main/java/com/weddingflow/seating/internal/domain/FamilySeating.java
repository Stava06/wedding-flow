package com.weddingflow.seating.internal.domain;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.guest.GuestSeating.Membership;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;

/**
 * D-111, an infant sits with its family (PRD SEAT-24): an infant may only be seated at a table
 * where at least one non-infant member of its household is seated. A household made only of
 * infants has no family to keep them with and is exempt. When the last non-infant member of the
 * household leaves a table (moved or unseated), the household's infants at that table leave with
 * them. Pure functions over the household's members and their current tables; the callers hold the
 * locks that make the answer stable (CONCURRENCY §2a).
 *
 * <p>D-111 amendment (owner, 2026-12-21): the other ways an infant ends up alone are flagged, not
 * blocked ({@link #infantsWithoutFamily}): a seated infant with no attending non-infant member of
 * its household at its table needs attention ({@code INFANT_WITHOUT_FAMILY}).
 */
public final class FamilySeating {

    private FamilySeating() {
    }

    /** A household with at least one non-infant member keeps its infants with them. */
    public static boolean hasFamily(Collection<FamilyMember> household) {
        return household.stream().anyMatch(m -> !m.infant());
    }

    /**
     * @param household the infant's household, the infant included
     * @param seatOf    the table of each seated member ({@code null} or absent: not seated)
     * @return whether an infant of this household may sit at {@code table}
     */
    public static boolean infantMaySitAt(Collection<FamilyMember> household, Map<GuestId, UUID> seatOf, UUID table) {
        return !hasFamily(household) || household.stream()
                .anyMatch(m -> !m.infant() && table.equals(seatOf.get(m.guest())));
    }

    /**
     * The infants who leave {@code table} with {@code leaving}: none when {@code leaving} is an
     * infant or another non-infant member stays at the table; otherwise every infant of the
     * household seated there.
     */
    public static List<GuestId> followers(Collection<FamilyMember> household, Map<GuestId, UUID> seatOf,
                                          GuestId leaving, UUID table) {
        boolean leaverIsFamily = household.stream().anyMatch(m -> m.guest().equals(leaving) && !m.infant());
        if (!leaverIsFamily) {
            return List.of();
        }
        boolean othersStay = household.stream().anyMatch(m -> !m.infant() && !m.guest().equals(leaving)
                && table.equals(seatOf.get(m.guest())));
        if (othersStay) {
            return List.of();
        }
        return household.stream()
                .filter(m -> m.infant() && table.equals(seatOf.get(m.guest())))
                .map(FamilyMember::guest)
                .sorted((a, b) -> a.value().compareTo(b.value()))
                .toList();
    }

    /**
     * The infants a bulk unseat leaves alone (D-110 reset by tag): every infant of the household,
     * not itself leaving, seated at a table where a leaving non-infant member sat and no
     * non-infant member stays. An infant that already sat without family is not touched.
     */
    public static List<GuestId> leftAlone(Collection<FamilyMember> household, Map<GuestId, UUID> seatOf,
                                          Set<GuestId> leaving) {
        if (!hasFamily(household)) {
            return List.of();
        }
        Set<UUID> emptied = new HashSet<>();
        household.stream().filter(m -> !m.infant() && leaving.contains(m.guest()) && seatOf.get(m.guest()) != null)
                .forEach(m -> emptied.add(seatOf.get(m.guest())));
        household.stream().filter(m -> !m.infant() && !leaving.contains(m.guest()))
                .forEach(m -> emptied.remove(seatOf.get(m.guest())));
        return household.stream()
                .filter(m -> m.infant() && !leaving.contains(m.guest()) && emptied.contains(seatOf.get(m.guest())))
                .map(FamilyMember::guest)
                .sorted((a, b) -> a.value().compareTo(b.value()))
                .toList();
    }

    /** A seat for {@link #infantsWithoutFamily}: the guest and its table. */
    public record Seat(GuestId guest, UUID table) {
    }

    /**
     * The D-111 attention flag: the seated infants that have no family at their table, where
     * family is a live non-infant member of the infant's household seated at the same table who
     * hasn't declined. Unlike the blocking rule, an infants-only household isn't exempt: its
     * infants have no family at any table. Only {@code seats}' tables are looked at, so the caller
     * passes every seat at each table it asks about.
     *
     * @param members  the seated guests that are live, with household and infant flag (others absent)
     * @param declined the seated guests whose answer is "not attending" (D-15)
     */
    public static Set<GuestId> infantsWithoutFamily(Collection<Seat> seats, Map<GuestId, Membership> members,
                                                    Set<GuestId> declined) {
        record Family(UUID table, HouseholdId household) {
        }
        Set<Family> present = new HashSet<>();
        for (Seat seat : seats) {
            Membership m = members.get(seat.guest());
            if (m != null && !m.infant() && !declined.contains(seat.guest())) {
                present.add(new Family(seat.table(), m.household()));
            }
        }
        Set<GuestId> alone = new HashSet<>();
        for (Seat seat : seats) {
            Membership m = members.get(seat.guest());
            if (m != null && m.infant() && !present.contains(new Family(seat.table(), m.household()))) {
                alone.add(seat.guest());
            }
        }
        return alone;
    }
}
