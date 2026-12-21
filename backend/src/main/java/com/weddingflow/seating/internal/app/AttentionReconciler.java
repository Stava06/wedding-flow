package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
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
 * Called by the durable {@code RsvpSubmitted} consumer ({@code SeatingRsvpListener}).
 */
@Component
public class AttentionReconciler {

    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final InfantAttention infants;
    private final Clock clock;

    AttentionReconciler(SeatingAttendance attendance, SeatingSql sql, InfantAttention infants, Clock clock) {
        this.attendance = attendance;
        this.sql = sql;
        this.infants = infants;
        this.clock = clock;
    }

    /** Returns how many assignments changed. The caller has bound {@code wedding} (LLD §4.1). */
    @Transactional(propagation = Propagation.MANDATORY)
    public int reconcile(WeddingId wedding, HouseholdId household, Collection<GuestId> guests) {
        List<GuestId> sorted = guests.stream().distinct().sorted(Comparator.comparing(GuestId::value)).toList();
        Map<GuestId, RsvpStatus> statuses = new LinkedHashMap<>();
        for (GuestId guest : sorted) {
            statuses.put(guest, attendance.lockForSeating(wedding, household, guest));               // L2
        }
        Set<UUID> tables = sql.assignmentsOf(wedding.value(), sorted.stream().map(GuestId::value).toList()).stream()
                .map(AssignmentRow::tableId).collect(Collectors.toSet());
        Set<UUID> locked = sql.lockTables(wedding.value(), tables).keySet();                        // L6 asc
        int changed = 0;
        for (Map.Entry<GuestId, RsvpStatus> e : statuses.entrySet()) {
            changed += sql.reconcileAttention(wedding.value(), e.getKey().value(),
                    e.getValue() == RsvpStatus.DECLINED, clock.instant());                              // L7
        }
        return changed + infants.reconcileAt(wedding, locked);                                       // L7
    }
}
