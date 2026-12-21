package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.util.Collection;
import java.util.Comparator;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * The D-15 flag (SEAT-7, US-07; CONCURRENCY §6): a seated guest who declines keeps the seat,
 * flagged, and the flag clears when the guest confirms again. Reconciled from current state, per
 * guest, under the household's L2 {@code FOR SHARE} (the read and the write under one lock that
 * every RSVP waits for), so duplicate and out-of-order deliveries converge. Only a decline flags:
 * a seated guest without an answer isn't flagged. A household move keeps both the seat and the
 * answer (LLD §6.6, D-100), so it changes no flag.
 * Called by the durable {@code RsvpSubmitted} consumer ({@code SeatingRsvpListener}).
 */
@Component
public class AttentionReconciler {

    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final Clock clock;

    AttentionReconciler(SeatingAttendance attendance, SeatingSql sql, Clock clock) {
        this.attendance = attendance;
        this.sql = sql;
        this.clock = clock;
    }

    /** Returns how many assignments changed. The caller has bound {@code wedding} (LLD §4.1). */
    @Transactional(propagation = Propagation.MANDATORY)
    public int reconcile(WeddingId wedding, HouseholdId household, Collection<GuestId> guests) {
        int changed = 0;
        for (GuestId guest : guests.stream().distinct().sorted(Comparator.comparing(GuestId::value)).toList()) {
            RsvpStatus status = attendance.lockForSeating(wedding, household, guest);                // L2
            changed += sql.reconcileAttention(wedding.value(), guest.value(), status == RsvpStatus.DECLINED,
                    clock.instant());                                                                    // L7
        }
        return changed;
    }
}
