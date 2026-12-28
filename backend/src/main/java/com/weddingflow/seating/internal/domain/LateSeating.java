package com.weddingflow.seating.internal.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.shared.GuestId;

/**
 * D-124, late attendees ("Seat if room, else list"): a guest whose RSVP answer became attending
 * after their family was seated joins the family's table when it has a free seat, else waits
 * unseated ("Waiting for a seat"). Tables never go over capacity (SEAT-5).
 *
 * <p>Each late guest's table:
 * <ol>
 *   <li>a plus-one (D-106) whose bringer is seated: the bringer's table; whose bringer is late too:
 *       the bringer's table as decided here;</li>
 *   <li>otherwise the table where most of the household's seated non-infant members sit, ties by the
 *       lower table number. Infants don't count, so the table always has family for an infant
 *       (D-111).</li>
 * </ol>
 * A household with nobody seated isn't "late": its guests get no table. The late guests heading for
 * one table are seated together or not at all: when their seat-taking members (D-19: a seatless
 * infant needs none) don't fit in the table's free seats, they all wait, so a family arriving
 * together isn't split. Pure; the caller holds L6 on every table it passes (CONCURRENCY §6a).
 */
public final class LateSeating {

    private LateSeating() {
    }

    /** A late attendee: {@code bringer} is the plus-one's bringer (D-106). */
    public record LateGuest(GuestId guest, boolean needsSeat, boolean infant, Optional<GuestId> bringer) {
    }

    /** A table the caller locked: its number (the tie-break), capacity and seat-taking guests now. */
    public record TableRoom(UUID id, int number, int capacity, int seatsTaken) {

        int free() {
            return Math.max(capacity - seatsTaken, 0);
        }
    }

    /** A late guest to seat at {@code table}. */
    public record Seat(GuestId guest, UUID table, boolean takesSeat) {
    }

    /**
     * @param seated  the guests seated here, out of {@code waiting}'s targets
     * @param waiting the late guests left unseated: no family table, a table that wasn't locked, or no room
     */
    public record Outcome(List<Seat> seated, List<GuestId> waiting) {
    }

    /**
     * @param late      the late attendees, unseated, of one household
     * @param household the household's live members, the late ones included
     * @param seatOf    the table of each seated household member (absent: not seated)
     * @param tables    the tables the caller locked, by id; a target not among them isn't used
     */
    public static Outcome place(Collection<LateGuest> late, Collection<FamilyMember> household,
                                Map<GuestId, UUID> seatOf, Map<UUID, TableRoom> tables) {
        Map<GuestId, LateGuest> byId = new LinkedHashMap<>();
        late.stream().sorted(Comparator.comparing(l -> l.guest().value())).forEach(l -> byId.put(l.guest(), l));
        Optional<UUID> familyTable = familyTable(household, seatOf, tables);

        Map<GuestId, Optional<UUID>> target = new HashMap<>();
        for (LateGuest l : byId.values()) {
            target.put(l.guest(), targetOf(l, byId, seatOf, familyTable, new ArrayList<>()));
        }

        Map<UUID, List<LateGuest>> groups = new LinkedHashMap<>();
        List<GuestId> waiting = new ArrayList<>();
        for (LateGuest l : byId.values()) {
            Optional<UUID> t = target.get(l.guest());
            if (t.isPresent() && tables.containsKey(t.get())) {
                groups.computeIfAbsent(t.get(), k -> new ArrayList<>()).add(l);
            } else {
                waiting.add(l.guest());
            }
        }
        List<Seat> seated = new ArrayList<>();
        groups.entrySet().stream()
                .sorted(Comparator.comparingInt(e -> tables.get(e.getKey()).number()))
                .forEach(e -> {
                    TableRoom room = tables.get(e.getKey());
                    long needed = e.getValue().stream().filter(LateGuest::needsSeat).count();
                    if (needed <= room.free()) {
                        e.getValue().forEach(l -> seated.add(new Seat(l.guest(), room.id(), l.needsSeat())));
                    } else {
                        e.getValue().forEach(l -> waiting.add(l.guest()));
                    }
                });
        return new Outcome(List.copyOf(seated), List.copyOf(waiting));
    }

    /**
     * The table where most of the household's seated non-infant members sit, ties by the lower table
     * number, then id; only tables the caller knows (it locked them). Empty when none is seated.
     */
    public static Optional<UUID> familyTable(Collection<FamilyMember> household, Map<GuestId, UUID> seatOf,
                                             Map<UUID, TableRoom> tables) {
        Map<UUID, Integer> counts = new HashMap<>();
        for (FamilyMember m : household) {
            UUID t = seatOf.get(m.guest());
            if (!m.infant() && t != null) {
                counts.merge(t, 1, Integer::sum);
            }
        }
        return counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<UUID, Integer>>comparingInt(e -> -e.getValue())
                        .thenComparingInt(e -> tables.containsKey(e.getKey())
                                ? tables.get(e.getKey()).number() : Integer.MAX_VALUE)
                        .thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    /** The unlocked candidates: every table where a household member sits (the caller locks them). */
    public static List<UUID> candidateTables(Map<GuestId, UUID> seatOf) {
        return seatOf.values().stream().distinct().sorted().toList();
    }

    private static Optional<UUID> targetOf(LateGuest l, Map<GuestId, LateGuest> late, Map<GuestId, UUID> seatOf,
                                           Optional<UUID> familyTable, List<GuestId> path) {
        if (l.bringer().isPresent() && !path.contains(l.guest())) {
            GuestId bringer = l.bringer().get();
            UUID bringerSeat = seatOf.get(bringer);
            if (bringerSeat != null) {
                return Optional.of(bringerSeat);
            }
            LateGuest lateBringer = late.get(bringer);
            if (lateBringer != null) {
                path.add(l.guest());
                return targetOf(lateBringer, late, seatOf, familyTable, path);
            }
        }
        return familyTable;
    }
}
