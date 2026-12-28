package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.guest.GuestSeating.SeatRequirement;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.seating.internal.domain.LateSeating;
import com.weddingflow.seating.internal.domain.LateSeating.LateGuest;
import com.weddingflow.seating.internal.domain.LateSeating.TableRoom;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.LockedTable;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingId;

/**
 * D-124 (owner, 2026-12-28, "Seat if room, else list"; PRD SEAT-36; CONCURRENCY §6a): the
 * {@code RsvpSubmitted} consumer's second job. A guest whose answer became attending after their
 * family was seated is seated at the family's table when it has a free seat ({@link LateSeating});
 * otherwise they stay unseated, and the seating page and the dashboard list them as waiting for a
 * seat. Runs inside {@link AttentionReconciler}'s transaction, after its L2:
 *
 * <ol>
 *   <li>{@link #prepare}: the household's members and seats (unlocked); nothing more when nobody of
 *       the household is seated. Then L4 {@code FOR SHARE} on the late guests, ascending (their
 *       {@code needs_seat} and age group, D-19, D-111); a guest whose household changed meanwhile is
 *       left out (a later RSVP or the couple seats them). The candidate tables are where members sit.</li>
 *   <li>The caller takes L6 on the candidates together with its own tables, in one ascending pass.</li>
 *   <li>{@link #seat}: the seats are re-read under L6, the targets chosen only among the locked
 *       tables (a family member who moved to a table that isn't locked makes the guest wait), the
 *       free seats counted under L6, then the L7 inserts ({@code ON CONFLICT DO NOTHING}: a guest
 *       the couple seated meanwhile is skipped).</li>
 * </ol>
 * The server seats the guest, so {@code assigned_by_user_id} is {@link #SERVER}, the nil UUID
 * (DATABASE_DESIGN §4.5). Like the single seat operations, no audit entry and no event; the
 * seating page sees the seat at its next poll.
 */
@Component
class LateAttendees {

    /** {@code assigned_by_user_id} of a seat the server made (D-124): no user did. */
    static final UUID SERVER = new UUID(0, 0);

    private final GuestSeating guests;
    private final SeatingSql sql;
    private final Clock clock;

    LateAttendees(GuestSeating guests, SeatingSql sql, Clock clock) {
        this.guests = guests;
        this.sql = sql;
        this.clock = clock;
    }

    /** What {@link #prepare} found: the late guests to place, the household and the tables to lock. */
    record Plan(List<LateGuest> late, List<FamilyMember> household, List<UUID> candidateTables) {

        static final Plan NONE = new Plan(List.of(), List.of(), List.of());
    }

    /** Step 1, after the caller's L2: the household and L4 on {@code late} (still attending). */
    Plan prepare(WeddingId wedding, HouseholdId household, List<GuestId> late) {
        if (late.isEmpty()) {
            return Plan.NONE;
        }
        List<FamilyMember> family = guests.families(wedding, Set.of(household)).getOrDefault(household, List.of());
        Map<GuestId, UUID> seats = seatsOf(wedding, family);
        List<GuestId> unseated = late.stream().filter(g -> !seats.containsKey(g)).toList();
        if (seats.isEmpty() || unseated.isEmpty()) {
            return Plan.NONE;                          // nobody seated yet: not late (D-124)
        }
        Map<GuestId, SeatRequirement> locked = guests.lockSeatRequirements(wedding, unseated);          // L4 asc
        Map<GuestId, SeatingGuest> shown = guests.seatingGuests(wedding, unseated);
        List<LateGuest> lateGuests = new ArrayList<>();
        for (GuestId g : unseated) {
            SeatRequirement r = locked.get(g);
            if (r == null || !r.household().equals(household)) {
                continue;                              // deleted, or moved to another household meanwhile
            }
            Optional<GuestId> bringer = Optional.ofNullable(shown.get(g)).flatMap(SeatingGuest::broughtBy);
            lateGuests.add(new LateGuest(g, r.needsSeat(), r.infant(), bringer));
        }
        if (lateGuests.isEmpty()) {
            return Plan.NONE;
        }
        return new Plan(List.copyOf(lateGuests), family, LateSeating.candidateTables(seats));
    }

    /** Step 3, under L6 on {@code locked}: seats who fits; returns how many were seated. */
    int seat(WeddingId wedding, Plan plan, Map<UUID, LockedTable> locked) {
        if (plan.late().isEmpty()) {
            return 0;
        }
        Map<GuestId, UUID> seats = seatsOf(wedding, plan.household());                // re-read under L6
        List<LateGuest> stillUnseated = plan.late().stream().filter(l -> !seats.containsKey(l.guest())).toList();
        Map<UUID, TableRoom> rooms = new HashMap<>();
        for (TableRow t : sql.tables(wedding.value(), locked.keySet())) {
            rooms.put(t.id(), new TableRoom(t.id(), t.number(), t.capacity(), t.seatsTaken()));
        }
        LateSeating.Outcome outcome = LateSeating.place(stillUnseated, plan.household(), seats, rooms);
        Instant now = clock.instant();
        int seated = 0;
        for (LateSeating.Seat s : outcome.seated()) {
            seated += sql.insertAssignmentIfAbsent(Ids.newId(), wedding.value(), locked.get(s.table()).planId(),  // L7
                    s.table(), s.guest().value(), s.takesSeat(), SERVER, now);
        }
        return seated;
    }

    private Map<GuestId, UUID> seatsOf(WeddingId wedding, List<FamilyMember> family) {
        Map<GuestId, UUID> seats = new HashMap<>();
        for (AssignmentRow a : sql.assignmentsOf(wedding.value(), family.stream().map(m -> m.guest().value()).toList())) {
            seats.put(GuestId.of(a.guestId()), a.tableId());
        }
        return seats;
    }
}
