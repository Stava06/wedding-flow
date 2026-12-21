package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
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
 * Seat assignments (SEAT-3…7; API.md §B9; LLD §6.5). Assign and move follow CONCURRENCY §2 and §4
 * in the D-29 lock order: L2 {@code FOR SHARE} on the household's invitation and the answer read
 * after it (D-15), L4 {@code FOR SHARE} on the guest ({@code needs_seat}, D-19), L6
 * {@code FOR NO KEY UPDATE} on the (destination) table, the count, then the L7 write. Unassign only
 * lowers a count, so it takes no L6. The domain 409s are never retried; a guest that moved
 * household between the unlocked read and L4 re-runs the whole transaction
 * ({@link ConcurrentMoveDetected}), so no attempt ever takes L2 after L4.
 */
@Service
public class AssignmentService {

    private final WeddingAccess access;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final Clock clock;

    AssignmentService(WeddingAccess access, GuestSeating guests, SeatingAttendance attendance, SeatingSql sql,
                      Clock clock) {
        this.access = access;
        this.guests = guests;
        this.attendance = attendance;
        this.sql = sql;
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
        requireRoom(wedding, table, seat.needsSeat());
        try {
            sql.insertAssignment(Ids.newId(), wedding.value(), table.planId(), table.id(), guest.value(),   // L7
                    seat.needsSeat(), ctx.userId().value(), clock.instant());
        } catch (DuplicateKeyException e) {
            throw SeatingProblems.alreadySeated(guest.value());       // SEAT-4: a concurrent assign committed
        }
        return sql.assignmentOf(wedding.value(), guest.value()).orElseThrow();
    }

    /**
     * {@code moveSeat} (CONCURRENCY §4): L6 on the destination only, then the conditional update
     * {@code WHERE table_id = :from}; 0 rows → 409 {@code seat-changed}.
     */
    @RetryOnTransientDbError
    @Transactional
    public AssignmentRow move(WeddingId wedding, GuestId guest, UUID toTable, UUID fromTable) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        SeatRequirement seat = lockAttendingGuest(wedding, guest);                               // L2, L4
        LockedTable table = sql.lockTable(wedding.value(), toTable)                                // L6
                .orElseThrow(SeatingProblems::notFound);
        AssignmentRow current = sql.assignmentOf(wedding.value(), guest.value()).orElse(null);
        if (current == null || !current.tableId().equals(fromTable)) {
            throw SeatingProblems.seatChanged(guest.value());
        }
        requireRoom(wedding, table, seat.needsSeat());
        Instant now = clock.instant();
        if (sql.moveAssignment(wedding.value(), guest.value(), fromTable, table.id(), table.planId(),          // L7
                seat.needsSeat(), now) == 0) {
            throw SeatingProblems.seatChanged(guest.value());
        }
        return sql.assignmentOf(wedding.value(), guest.value()).orElseThrow();
    }

    /**
     * {@code unassignSeat}: L7 delete; also resolves a D-15 flag (LLD §3.5). Idempotent. With
     * {@code fromTable} (the SPA's undo, D-110) the seat is deleted only at that table: a guest
     * seated at another table meanwhile → 409 {@code seat-changed}; not seated → nothing to do.
     */
    @RetryOnTransientDbError
    @Transactional
    public void unassign(WeddingId wedding, GuestId guest, UUID fromTable) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (fromTable == null) {
            sql.deleteAssignment(wedding.value(), guest.value());
        } else if (sql.deleteAssignmentAt(wedding.value(), guest.value(), fromTable) == 0
                && sql.assignmentOf(wedding.value(), guest.value()).isPresent()) {
            throw SeatingProblems.seatChanged(guest.value());
        }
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

    /** SEAT-5: a seat-taking guest needs a free seat; a seatless infant always fits (D-19). Under L6. */
    private void requireRoom(WeddingId wedding, LockedTable table, boolean takesSeat) {
        if (!takesSeat) {
            return;
        }
        int taken = sql.seatsTaken(wedding.value(), table.id());
        if (taken + 1 > table.capacity()) {
            throw SeatingProblems.capacityExceeded(table.id(), table.capacity(), taken);
        }
    }
}
