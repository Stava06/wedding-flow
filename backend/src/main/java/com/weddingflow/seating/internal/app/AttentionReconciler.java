package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.LockedTable;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * The D-15 flag (SEAT-7, US-07; CONCURRENCY §6): a seated guest who declines keeps the seat,
 * flagged, and the flag clears when the guest confirms again. Reconciled from current state, per
 * guest, under the household's L2 {@code FOR SHARE} (the read and the write under one lock that
 * every RSVP waits for), so duplicate and out-of-order deliveries converge. Only a decline flags:
 * a seated guest without an answer isn't flagged. A household move keeps both the seat and the
 * answer (LLD §6.6, D-100), so it changes no D-15 flag.
 *
 * <p>D-111 amendment (2026-12-21): a decline can leave an infant at its table without attending
 * family, and a re-confirmation can end that, so the infant flags at the listed guests' tables are
 * re-checked too ({@link InfantAttention}), under L6 on those tables, taken after L2 and before any
 * write (D-29: L2 → L6 → L7).
 *
 * <p>D-124 (owner, 2026-12-28, "Seat if room, else list"): a guest whose answer became attending
 * after their family was seated is seated at the family's table (a plus-one: the bringer's) when it
 * has a free seat, in the same transaction and lock pass; otherwise they wait unseated and the
 * seating page lists them under "Waiting for a seat". The order becomes L2 → L4 → L6 → L7.
 * Called by the durable {@code RsvpSubmitted} consumer ({@code SeatingRsvpListener}).
 */
@Component
public class AttentionReconciler {

    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final InfantAttention infants;
    private final LateAttendees lateAttendees;
    private final Clock clock;

    AttentionReconciler(SeatingAttendance attendance, SeatingSql sql, InfantAttention infants,
                        LateAttendees lateAttendees, Clock clock) {
        this.attendance = attendance;
        this.sql = sql;
        this.infants = infants;
        this.lateAttendees = lateAttendees;
        this.clock = clock;
    }

    /** Returns how many assignments changed. The caller has bound {@code wedding} (LLD §4.1). */
    @Transactional(propagation = Propagation.MANDATORY)
    public int reconcile(WeddingId wedding, HouseholdId household, Collection<GuestId> guests) {
        return reconcile(wedding, household, guests, Set.of());
    }

    /**
     * As above; D-124: {@code newlyAttending} (the guests whose answer became attending with this
     * submission) who are still attending and unseated are seated at their family's table when it
     * has room ({@link LateAttendees}). L2 → L4 (the late guests) → L6 (the listed guests' tables
     * and the family's, in one ascending pass) → L7.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int reconcile(WeddingId wedding, HouseholdId household, Collection<GuestId> guests,
                         Collection<GuestId> newlyAttending) {
        List<GuestId> sorted = guests.stream().distinct().sorted(Comparator.comparing(GuestId::value)).toList();
        Map<GuestId, RsvpStatus> statuses = new LinkedHashMap<>();
        for (GuestId guest : sorted) {
            statuses.put(guest, attendance.lockForSeating(wedding, household, guest));               // L2
        }
        List<GuestId> late = newlyAttending.stream()
                .filter(g -> statuses.get(g) == RsvpStatus.ATTENDING)
                .sorted(Comparator.comparing(GuestId::value)).toList();
        LateAttendees.Plan plan = lateAttendees.prepare(wedding, household, late);                  // L4
        Set<UUID> tables = new HashSet<>(plan.candidateTables());
        sql.assignmentsOf(wedding.value(), sorted.stream().map(GuestId::value).toList()).stream()
                .map(AssignmentRow::tableId).forEach(tables::add);
        Map<UUID, LockedTable> lockedTables = sql.lockTables(wedding.value(), tables);               // L6 asc
        Set<UUID> locked = lockedTables.keySet();
        int changed = 0;
        for (Map.Entry<GuestId, RsvpStatus> e : statuses.entrySet()) {
            changed += sql.reconcileAttention(wedding.value(), e.getKey().value(),
                    e.getValue() == RsvpStatus.DECLINED, clock.instant());                              // L7
        }
        changed += lateAttendees.seat(wedding, plan, lockedTables);                                      // L7
        return changed + infants.reconcileAt(wedding, locked);                                       // L7
    }
}
