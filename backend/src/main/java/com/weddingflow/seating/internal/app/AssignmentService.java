package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.guest.GuestSeating.SeatRequirement;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.LockedTable;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Seat assignments (SEAT-3…7, SEAT-18; API.md §B9; LLD §6.5). Assign and move follow CONCURRENCY
 * §2 and §4 in the D-29 lock order: L2 {@code FOR SHARE} on the household's invitation and the
 * answer read after it (D-15), L4 {@code FOR SHARE} on the guest ({@code needs_seat}, D-19; a move
 * also locks the household's infants, who may have to move along), L6 {@code FOR NO KEY UPDATE} on
 * the destination table (a move: on its source too, ascending), the count, then the L7 writes.
 *
 * <p>D-111 ({@link FamilyRule}): an infant is seated or moved only to a table where a non-infant
 * member of its household sits; when the last such member leaves a table (move or unassign), the
 * household's infants there leave with them, in the same transaction. Every check runs under L6
 * on the table it is about, so an infant being seated and its parent leaving serialize (CONCURRENCY
 * §2a). The same L6 covers the D-111 attention flag ({@link InfantAttention}): after each write
 * the infants at the tables it touched are re-checked. The domain 409s are never retried; a guest that moved household between the unlocked read
 * and L4 re-runs the whole transaction ({@link ConcurrentMoveDetected}), so no attempt ever takes
 * L2 after L4.
 */
@Service
public class AssignmentService {

    private final WeddingAccess access;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final FamilyRule family;
    private final Clock clock;

    AssignmentService(WeddingAccess access, GuestSeating guests, SeatingAttendance attendance, SeatingSql sql,
                      FamilyRule family, Clock clock) {
        this.access = access;
        this.guests = guests;
        this.attendance = attendance;
        this.sql = sql;
        this.family = family;
        this.clock = clock;
    }

    /** {@code assignSeat} (CONCURRENCY §2). */
    @RetryOnTransientDbError
    @Transactional
    public AssignmentRow assign(WeddingId wedding, GuestId guest, UUID tableId) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        SeatRequirement seat = lockAttendingGuest(wedding, guest);                               // L2, L4
        LockedTable table = sql.lockTable(wedding.value(), tableId)                                // L6
                .orElseThrow(SeatingProblems::notFound);
        if (sql.assignmentOf(wedding.value(), guest.value()).isPresent()) {
            throw SeatingProblems.alreadySeated(guest.value());       // friendlier than the 23505 below
        }
        if (seat.infant()) {
            family.requireFamilyAt(wedding, guest, seat.household(), table.id());                // D-111
        }
        requireRoom(wedding, table, seat.needsSeat() ? 1 : 0);
        try {
            sql.insertAssignment(Ids.newId(), wedding.value(), table.planId(), table.id(), guest.value(),   // L7
                    seat.needsSeat(), ctx.userId().value(), clock.instant());
        } catch (DuplicateKeyException e) {
            throw SeatingProblems.alreadySeated(guest.value());       // SEAT-4: a concurrent assign committed
        }
        family.flagInfantsAt(wedding, List.of(table.id()));                                         // D-111 flag
        return sql.assignmentOf(wedding.value(), guest.value()).orElseThrow();
    }

    /**
     * {@code moveSeat} (CONCURRENCY §4): L6 on the source and the destination (ascending), then the
     * conditional update {@code WHERE table_id = :from}; 0 rows → 409 {@code seat-changed}. The
     * household's infants who must follow (D-111) move too, and the destination needs room for
     * them all, else the whole move is refused with {@code capacity-exceeded}.
     */
    @RetryOnTransientDbError
    @Transactional
    public AssignmentRow move(WeddingId wedding, GuestId guest, UUID toTable, UUID fromTable) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        HouseholdId household = guests.householdOf(wedding, guest).orElseThrow(SeatingProblems::notFound);
        List<FamilyMember> members = family.family(wedding, household);
        RsvpStatus status = attendance.lockForSeating(wedding, household, guest);                    // L2
        Set<GuestId> toLock = new HashSet<>();
        toLock.add(guest);
        members.stream().filter(FamilyMember::infant).map(FamilyMember::guest).forEach(toLock::add);
        Map<GuestId, SeatRequirement> locked = guests.lockSeatRequirements(wedding, toLock);       // L4 asc
        SeatRequirement seat = locked.get(guest);
        if (seat == null) {
            throw SeatingProblems.notFound();
        }
        if (!seat.household().equals(household)) {
            throw new ConcurrentMoveDetected();
        }
        if (status != RsvpStatus.ATTENDING) {
            throw SeatingProblems.notAttending(guest.value());
        }
        Map<UUID, LockedTable> tables = sql.lockTables(wedding.value(), List.of(fromTable, toTable));  // L6 asc
        LockedTable table = tables.get(toTable);
        if (table == null) {
            throw SeatingProblems.notFound();
        }
        AssignmentRow current = sql.assignmentOf(wedding.value(), guest.value()).orElse(null);
        if (current == null || !current.tableId().equals(fromTable)) {
            throw SeatingProblems.seatChanged(guest.value());
        }
        List<SeatRequirement> followers = new ArrayList<>();
        if (seat.infant()) {
            family.requireFamilyAt(wedding, guest, household, table.id());                       // D-111
        } else {
            for (GuestId infant : family.followers(wedding, members, guest, fromTable)) {
                SeatRequirement follower = locked.get(infant);
                if (follower == null || !follower.household().equals(household)) {
                    throw new ConcurrentMoveDetected();                // its L4 isn't held: re-run
                }
                followers.add(follower);
            }
        }
        int seats = (seat.needsSeat() ? 1 : 0) + (int) followers.stream().filter(SeatRequirement::needsSeat).count();
        requireRoom(wedding, table, seats);
        Instant now = clock.instant();
        if (sql.moveAssignment(wedding.value(), guest.value(), fromTable, table.id(), table.planId(),          // L7
                seat.needsSeat(), now) == 0) {
            throw SeatingProblems.seatChanged(guest.value());
        }
        for (SeatRequirement follower : followers) {                                                // L7
            sql.moveAssignment(wedding.value(), follower.guest().value(), fromTable, table.id(), table.planId(),
                    follower.needsSeat(), now);
        }
        family.flagInfantsAt(wedding, tables.keySet());                                             // D-111 flag
        return sql.assignmentOf(wedding.value(), guest.value()).orElseThrow();
    }

    /**
     * {@code unassignSeat}: L7 delete; also resolves a D-15 flag (LLD §3.5). Idempotent. With
     * {@code fromTable} (the SPA's undo, D-110) the seat is deleted only at that table: a guest
     * seated at another table meanwhile → 409 {@code seat-changed}; not seated → nothing to do.
     * When the guest is the last non-infant member of the household at the table, the household's
     * infants there are unseated too (D-111), under L6 on that table so an infant seated there
     * meanwhile is either seen or refused.
     */
    @RetryOnTransientDbError
    @Transactional
    public void unassign(WeddingId wedding, GuestId guest, UUID fromTable) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        AssignmentRow seat = sql.assignmentOf(wedding.value(), guest.value()).orElse(null);
        if (seat != null && fromTable != null && !seat.tableId().equals(fromTable)) {
            throw SeatingProblems.seatChanged(guest.value());
        }
        HouseholdId household = guests.householdOf(wedding, guest).orElse(null);
        List<FamilyMember> members = household == null ? List.of() : family.family(wedding, household);
        boolean mayHaveFollowers = seat != null && members.stream().anyMatch(FamilyMember::infant)
                && members.stream().anyMatch(m -> m.guest().equals(guest) && !m.infant());
        if (!mayHaveFollowers) {
            if (fromTable == null) {
                sql.deleteAssignment(wedding.value(), guest.value());
            } else if (sql.deleteAssignmentAt(wedding.value(), guest.value(), fromTable) == 0
                    && sql.assignmentOf(wedding.value(), guest.value()).isPresent()) {
                throw SeatingProblems.seatChanged(guest.value());
            }
            return;
        }
        LockedTable table = sql.lockTable(wedding.value(), seat.tableId()).orElse(null);         // L6
        AssignmentRow current = sql.assignmentOf(wedding.value(), guest.value()).orElse(null);
        if (current == null) {
            return;                                                     // unseated meanwhile (or the table deleted)
        }
        if (table == null || !current.tableId().equals(table.id())) {
            throw new ConcurrentMoveDetected();     // moved meanwhile: re-run (with fromTable, that gives seat-changed)
        }
        List<GuestId> followers = family.followers(wedding, members, guest, table.id());
        sql.deleteAssignment(wedding.value(), guest.value());                                       // L7
        sql.deleteAssignmentsAt(wedding.value(), table.id(), followers.stream().map(GuestId::value).toList());
        family.flagInfantsAt(wedding, List.of(table.id()));             // D-111 flag: only a declined parent may stay
    }

    /**
     * CONCURRENCY §2 steps 2–3: the household from an unlocked read, L2 and the answer, then L4,
     * which must still show that household; otherwise the guest moved in between and the attempt
     * re-runs (the L2 it holds would be the wrong household's).
     */
    private SeatRequirement lockAttendingGuest(WeddingId wedding, GuestId guest) {
        HouseholdId household = guests.householdOf(wedding, guest).orElseThrow(SeatingProblems::notFound);
        RsvpStatus status = attendance.lockForSeating(wedding, household, guest);                    // L2
        SeatRequirement seat = guests.lockSeatRequirement(wedding, guest)                             // L4
                .orElseThrow(SeatingProblems::notFound);
        if (!seat.household().equals(household)) {
            throw new ConcurrentMoveDetected();
        }
        if (status != RsvpStatus.ATTENDING) {
            throw SeatingProblems.notAttending(guest.value());
        }
        return seat;
    }

    /** SEAT-5: {@code seats} more seat-taking guests need free seats; seatless infants always fit (D-19). Under L6. */
    private void requireRoom(WeddingId wedding, LockedTable table, int seats) {
        if (seats == 0) {
            return;
        }
        int taken = sql.seatsTaken(wedding.value(), table.id());
        if (taken + seats > table.capacity()) {
            throw SeatingProblems.capacityExceeded(table.id(), table.capacity(), taken);
        }
    }
}
