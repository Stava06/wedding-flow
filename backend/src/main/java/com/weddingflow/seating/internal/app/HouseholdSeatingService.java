package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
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
 * {@code seatHousehold} (D-123, PRD SEAT-35; CONCURRENCY §4f): a household moves to one table as a
 * whole, in one transaction, all or nothing. Dragging a guest on the seating page moves their
 * household; "move only some" names the members.
 *
 * <p>Without {@code guests}, the movers are the household's members whose answer is attending (plus-ones
 * included; waiting and declined members stay where they are, D-100), infants included; an attending
 * infant whose family doesn't end up at the table is left out and counted (D-111). With
 * {@code guests}, exactly those members move, each from the table the client saw it at ({@code null}:
 * unseated), else 409 {@code seat-changed}; a listed member who isn't attending → 409
 * {@code guest-not-attending}; a listed infant without family at the table → 409
 * {@code infant-without-family}. Members already at the table stay. When the last non-infant member
 * leaves a table, the household's infants there move along (as {@code moveSeat} does, D-111).
 *
 * <p>Lock order (D-29, L2 → L4 → L5a → L6 → L7): the members from an unlocked read; L2
 * {@code FOR SHARE} on the household's invitation and the answers; L4 {@code FOR SHARE} on every
 * member, ascending, whose household must still be this one (else {@link ConcurrentMoveDetected}
 * re-runs the transaction); L5a on the plan, so two household moves serialize before they read
 * where the members sit; L6 {@code FOR NO KEY UPDATE} on the target and every source table, in
 * ascending id; the seats are re-read under L6 (a member seated at a table not locked meanwhile
 * re-runs the transaction); then the count. Not enough free seats → 409 {@code not-enough-seats}
 * and nothing moves. Then the L7 writes: an insert for an unseated member, the conditional
 * {@code UPDATE … WHERE table_id = :from} for a seated one. Single seat operations publish no
 * events and write no audit entries, so neither does this one.
 */
@Service
public class HouseholdSeatingService {

    private final WeddingAccess access;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final FamilyRule family;
    private final Clock clock;

    HouseholdSeatingService(WeddingAccess access, GuestSeating guests, SeatingAttendance attendance, SeatingSql sql,
                            FamilyRule family, Clock clock) {
        this.access = access;
        this.guests = guests;
        this.attendance = attendance;
        this.sql = sql;
        this.family = family;
        this.clock = clock;
    }

    /** A member the client wants moved, and the table it saw the member at ({@code null}: unseated). */
    public record Expected(GuestId guest, UUID fromTable) {
    }

    /** One member who moved: from {@code fromTable} ({@code null}: was unseated) to the target. */
    public record Moved(UUID guestId, UUID fromTable) {
    }

    /**
     * @param moved                        everyone who moved, the D-111 infants who followed included
     * @param skippedNotAttending          members left where they are because they aren't attending
     * @param skippedInfantsWithoutFamily  attending infants left out: no family of theirs at the table (D-111)
     */
    public record HouseholdSeatingResult(UUID tableId, List<Moved> moved, int skippedNotAttending,
                                         int skippedInfantsWithoutFamily) {
    }

    @RetryOnTransientDbError
    @Transactional
    public HouseholdSeatingResult seat(WeddingId wedding, HouseholdId household, UUID tableId,
                                       Optional<List<Expected>> requested) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        List<GuestId> members = guests.householdMembers(wedding, Set.of(household)).getOrDefault(household, List.of());
        if (members.isEmpty()) {
            throw SeatingProblems.notFound();
        }
        Set<GuestId> memberSet = new HashSet<>(members);
        requested.ifPresent(list -> list.forEach(e -> {
            if (!memberSet.contains(e.guest())) {
                throw SeatingProblems.notFound();          // another household's (or wedding's) guest
            }
        }));
        Map<GuestId, RsvpStatus> answers = attendance.lockForSeating(wedding, Set.of(household), members);   // L2
        Map<GuestId, SeatRequirement> locked = guests.lockSeatRequirements(wedding, members);                // L4 asc
        for (SeatRequirement r : locked.values()) {
            if (!r.household().equals(household)) {
                throw new ConcurrentMoveDetected();      // moved after the unlocked read: its L2 isn't held
            }
        }
        if (requested.isPresent() && requested.get().stream().anyMatch(e -> !locked.containsKey(e.guest()))) {
            throw SeatingProblems.notFound();            // deleted meanwhile
        }
        Instant now = clock.instant();
        sql.lockPlan(wedding.value(), Ids.newId(), now);                                                     // L5a
        Set<UUID> toLock = new TreeSet<>();
        toLock.add(tableId);
        seatsOf(wedding, locked.keySet()).values().forEach(toLock::add);
        Map<UUID, LockedTable> tables = sql.lockTables(wedding.value(), toLock);                            // L6 asc
        LockedTable target = tables.get(tableId);
        if (target == null) {
            throw SeatingProblems.notFound();
        }
        Map<GuestId, UUID> seats = seatsOf(wedding, locked.keySet());           // re-read under L6
        for (UUID seat : seats.values()) {
            if (!tables.containsKey(seat)) {
                throw new ConcurrentMoveDetected();      // seated at a table not locked: re-run
            }
        }

        // Who moves.
        List<SeatRequirement> movers = new ArrayList<>();
        int notAttending = 0;
        if (requested.isPresent()) {
            for (Expected e : requested.get()) {
                UUID current = seats.get(e.guest());
                if (!Objects.equals(current, e.fromTable())) {
                    throw SeatingProblems.seatChanged(e.guest().value());
                }
                if (answers.getOrDefault(e.guest(), RsvpStatus.NO_ANSWER) != RsvpStatus.ATTENDING) {
                    throw SeatingProblems.notAttending(e.guest().value());
                }
                if (!tableId.equals(current)) {
                    movers.add(locked.get(e.guest()));
                }
            }
        } else {
            for (SeatRequirement r : locked.values()) {
                if (answers.getOrDefault(r.guest(), RsvpStatus.NO_ANSWER) != RsvpStatus.ATTENDING) {
                    notAttending++;
                } else if (!tableId.equals(seats.get(r.guest()))) {
                    movers.add(r);
                }
            }
        }
        Set<GuestId> moving = new HashSet<>();
        movers.forEach(m -> moving.add(m.guest()));

        // D-111: the infants left alone at a table the movers leave follow them.
        for (SeatRequirement r : locked.values()) {
            UUID at = seats.get(r.guest());
            if (r.infant() && at != null && !at.equals(tableId) && !moving.contains(r.guest())
                    && leavesTable(locked.values(), seats, moving, at)) {
                movers.add(r);
                moving.add(r.guest());
            }
        }
        // D-111: an infant moves only where family of theirs will sit.
        boolean hasFamily = locked.values().stream().anyMatch(r -> !r.infant());
        boolean familyAtTarget = locked.values().stream().anyMatch(r -> !r.infant()
                && (moving.contains(r.guest()) || tableId.equals(seats.get(r.guest()))));
        int infantsLeftOut = 0;
        if (hasFamily && !familyAtTarget) {
            List<SeatRequirement> infants = movers.stream().filter(SeatRequirement::infant).toList();
            if (requested.isPresent() && !infants.isEmpty()) {
                throw SeatingProblems.infantWithoutFamily(infants.getFirst().guest().value(), household.value(),
                        tableId);
            }
            movers.removeAll(infants);
            infantsLeftOut = infants.size();
        }
        if (movers.isEmpty()) {
            if (requested.isEmpty() && notAttending + infantsLeftOut == locked.size()) {
                throw SeatingProblems.noGuestsToSeat(notAttending, 0);
            }
            return new HouseholdSeatingResult(tableId, List.of(), notAttending, infantsLeftOut);
        }

        // SEAT-5: all or nothing.
        int needed = (int) movers.stream().filter(SeatRequirement::needsSeat).count();
        int free = target.capacity() - sql.seatsTaken(wedding.value(), target.id());
        if (needed > free) {
            throw SeatingProblems.notEnoughSeats(target.id(), household.value(), target.capacity(), Math.max(free, 0),
                    needed);
        }

        // L7: non-infants first, so the order of the writes reads like the rule.
        movers.sort(Comparator.comparing(SeatRequirement::infant)
                .thenComparing(r -> r.guest().value()));
        List<Moved> moved = new ArrayList<>();
        for (SeatRequirement m : movers) {
            UUID from = seats.get(m.guest());
            if (from == null) {
                try {
                    sql.insertAssignment(Ids.newId(), wedding.value(), target.planId(), target.id(),
                            m.guest().value(), m.needsSeat(), ctx.userId().value(), now);
                } catch (DuplicateKeyException e) {
                    throw SeatingProblems.alreadySeated(m.guest().value());
                }
            } else if (sql.moveAssignment(wedding.value(), m.guest().value(), from, target.id(), target.planId(),
                    m.needsSeat(), now) == 0) {
                throw SeatingProblems.seatChanged(m.guest().value());   // unseated meanwhile (unassign takes no L6)
            }
            moved.add(new Moved(m.guest().value(), from));
        }
        family.flagInfantsAt(wedding, tables.keySet());                                                   // D-111 flag
        return new HouseholdSeatingResult(tableId, moved, notAttending, infantsLeftOut);
    }

    /** Whether no non-infant member stays at {@code table} once {@code moving} leave, while one of them sat there. */
    private static boolean leavesTable(Iterable<SeatRequirement> members, Map<GuestId, UUID> seats,
                                       Set<GuestId> moving, UUID table) {
        boolean oneLeaves = false;
        for (SeatRequirement r : members) {
            if (r.infant() || !table.equals(seats.get(r.guest()))) {
                continue;
            }
            if (!moving.contains(r.guest())) {
                return false;
            }
            oneLeaves = true;
        }
        return oneLeaves;
    }

    private Map<GuestId, UUID> seatsOf(WeddingId wedding, Set<GuestId> members) {
        Map<GuestId, UUID> seats = new HashMap<>();
        for (AssignmentRow a : sql.assignmentsOf(wedding.value(), members.stream().map(GuestId::value).toList())) {
            seats.put(GuestId.of(a.guestId()), a.tableId());
        }
        return seats;
    }
}
