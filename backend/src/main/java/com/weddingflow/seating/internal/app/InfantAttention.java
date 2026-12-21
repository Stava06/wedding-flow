package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.Membership;
import com.weddingflow.platform.tx.EndOfTransaction;
import com.weddingflow.seating.internal.domain.FamilySeating;
import com.weddingflow.seating.internal.domain.FamilySeating.Seat;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * The D-111 attention flag (owner, 2026-12-21; PRD SEAT-24, CONCURRENCY §2a): a seated infant with
 * no attending non-infant member of its household at its table keeps its seat and is flagged
 * {@code INFANT_WITHOUT_FAMILY}; the flag clears once family sits there again, the infant moves to
 * its family or stops being an infant. A {@code DECLINED} flag (the infant's own decline, D-15) is
 * never replaced.
 *
 * <p>The flag of an infant depends only on the seats at its own table, so it is reconciled per
 * table, from current state, under L6 on that table: every seat change at a table holds its L6, so
 * whichever transaction takes the lock second sees the other's committed result. The household and
 * age group come from {@code guest}'s public {@link GuestSeating}, the answers from
 * {@link SeatingAttendance}, both unlocked: a change to either is followed by its own reconcile
 * (the guest events in the end phase, the durable {@code RsvpSubmitted} consumer), which waits for
 * this table's L6.
 */
@Component
public class InfantAttention {

    /** End-phase order: after {@code invitation}'s actions (1: answers moved, invitations deleted). */
    public static final int END_PHASE_ORDER = 2;

    private static final Object PENDING = new Object();

    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final EndOfTransaction endOfTransaction;
    private final Clock clock;

    InfantAttention(GuestSeating guests, SeatingAttendance attendance, SeatingSql sql,
                    EndOfTransaction endOfTransaction, Clock clock) {
        this.guests = guests;
        this.attendance = attendance;
        this.sql = sql;
        this.endOfTransaction = endOfTransaction;
        this.clock = clock;
    }

    /**
     * Re-checks the flag of every infant at the listed tables. The caller holds L6 on each of
     * them (CONCURRENCY §2a). Returns how many seats changed.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int reconcileAt(WeddingId wedding, Collection<UUID> tables) {
        if (tables.isEmpty()) {
            return 0;
        }
        List<AssignmentRow> seats = sql.assignmentsAt(wedding.value(), tables);
        if (seats.isEmpty()) {
            return 0;
        }
        Map<GuestId, Membership> members = guests.memberships(wedding,
                seats.stream().map(a -> GuestId.of(a.guestId())).toList());
        List<GuestId> family = members.values().stream().filter(m -> !m.infant()).map(Membership::guest).toList();
        Set<GuestId> declined = family.isEmpty() ? Set.of() : attendance.statuses(wedding, family).entrySet().stream()
                .filter(e -> e.getValue() == RsvpStatus.DECLINED).map(Map.Entry::getKey).collect(Collectors.toSet());
        Set<GuestId> alone = FamilySeating.infantsWithoutFamily(
                seats.stream().map(a -> new Seat(GuestId.of(a.guestId()), a.tableId())).toList(), members, declined);
        Instant now = clock.instant();
        int changed = 0;
        for (AssignmentRow seat : seats) {
            if (SeatingSql.DECLINED.equals(seat.attentionReason())) {
                continue;                                               // the infant's own decline wins (D-15)
            }
            boolean flag = alone.contains(GuestId.of(seat.guestId()));
            if (flag != SeatingSql.INFANT_WITHOUT_FAMILY.equals(seat.attentionReason())) {
                changed += sql.setInfantAttention(wedding.value(), seat.guestId(), seat.tableId(), flag, now); // L7
            }
        }
        return changed;
    }

    /**
     * For a caller that holds no L6 yet (the RSVP consumer): L6 on the listed tables in ascending
     * id order (D-29), then {@link #reconcileAt}. Tables deleted meanwhile are skipped.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int lockAndReconcile(WeddingId wedding, Collection<UUID> tables) {
        if (tables.isEmpty()) {
            return 0;
        }
        return reconcileAt(wedding, sql.lockTables(wedding.value(), tables).keySet());              // L6 asc
    }

    /**
     * For the in-transaction guest listeners (D-35): the listed tables are re-checked once, in the
     * end-of-transaction phase, after the producer took its own locks (L2…L4) and {@code invitation}
     * ran its end-phase writes. Every table of the transaction is collected first and locked in one
     * ascending pass, so a bulk change never takes two L6 rows out of order.
     */
    public void reconcileAtEnd(WeddingId wedding, Collection<UUID> tables) {
        if (tables.isEmpty()) {
            return;
        }
        @SuppressWarnings("unchecked")
        Map<WeddingId, Set<UUID>> pending = (Map<WeddingId, Set<UUID>>) TransactionSynchronizationManager
                .getResource(PENDING);
        if (pending == null) {
            pending = new LinkedHashMap<>();
            TransactionSynchronizationManager.bindResource(PENDING, pending);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(PENDING);
                }
            });
        }
        Set<UUID> collected = pending.get(wedding);
        if (collected == null) {
            Set<UUID> forWedding = new TreeSet<>();
            pending.put(wedding, forWedding);
            endOfTransaction.run(END_PHASE_ORDER, () -> lockAndReconcile(wedding, forWedding));
            collected = forWedding;
        }
        collected.addAll(tables);
    }
}
