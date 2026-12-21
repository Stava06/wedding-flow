package com.weddingflow.seating.internal.listeners;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import com.weddingflow.guest.GuestDeleted;
import com.weddingflow.guest.GuestErased;
import com.weddingflow.guest.GuestHouseholdChanged;
import com.weddingflow.guest.GuestSeatRequirementChanged;
import com.weddingflow.platform.tx.EndOfTransaction;
import com.weddingflow.seating.internal.app.InfantAttention;
import com.weddingflow.seating.internal.app.SeatingProblems;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.LockedTable;
import com.weddingflow.seating.internal.persistence.SuggestionSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.WeddingDeleted;

/**
 * Seating's reactions to the guest and wedding modules (LLD §4.2), so a seat never points to a
 * removed guest and {@code takes_seat} always equals the guest's {@code needs_seat}. In-transaction
 * listeners: they run in the producer's transaction and below its locks (CONCURRENCY §0.2).
 *
 * <p>D-111 amendment (owner, 2026-12-21): an adult changed to an infant, a parent deleted, erased
 * or moved to another household can leave an infant at its table without family. Each of these
 * listeners notes the table of the guest concerned, and {@link InfantAttention} re-checks those
 * tables' {@code INFANT_WITHOUT_FAMILY} flags once, in the end-of-transaction phase, under L6
 * taken in ascending id after the producer's L2…L4 (D-35, CONCURRENCY §2a).
 *
 * <p>Otherwise not handled (LLD §4.2, §6.6): {@code HouseholdAnonymized} (seating holds no guest
 * PII), and the seat itself stays on {@code GuestErased} (the guest row stays) and on
 * {@code GuestHouseholdChanged} (a moved guest keeps the seat and, D-100, the answer, so its D-15
 * flag stays as it was). {@code WeddingRetentionDue} isn't handled either (CONCURRENCY §11).
 */
@Component
class SeatingGuestListeners {

    /** After {@code invitation} (1), which deletes the guest's answer (L5) first (LLD §4.2). */
    static final int GUEST_DELETED_ORDER = 2;

    /** After {@code invitation} (1) and {@code guest} (2) took their locks (LLD §4.2). */
    static final int WEDDING_DELETED_ORDER = 3;

    /** End-phase order: after {@code invitation}'s deletes (1), before {@code wedding}'s own (3). */
    static final int WEDDING_DELETED_END_PHASE_ORDER = 2;

    private final SeatingSql sql;
    private final SuggestionSql suggestions;
    private final EndOfTransaction endOfTransaction;
    private final InfantAttention infants;
    private final Clock clock;

    SeatingGuestListeners(SeatingSql sql, SuggestionSql suggestions, EndOfTransaction endOfTransaction,
                          InfantAttention infants, Clock clock) {
        this.sql = sql;
        this.suggestions = suggestions;
        this.endOfTransaction = endOfTransaction;
        this.infants = infants;
        this.clock = clock;
    }

    /**
     * GST-9, CONCURRENCY §7: the seat goes with the guest, in the same transaction (L7, no L6: a
     * delete only lowers the table's count). The deferred SEAT-6 FK would fail the commit otherwise.
     * The guest's AI-suggestion rules and pins go too (V14: their subject ids have no FK).
     */
    @EventListener
    @Order(GUEST_DELETED_ORDER)
    void on(GuestDeleted event) {
        if (event.reason() != GuestDeleted.Reason.HOUSEHOLD_DELETED) {           // else the whole family goes
            flagInfantsAtSeatsOf(event.weddingId(), List.of(event.guestId()));                     // D-111
        }
        sql.deleteAssignment(event.weddingId().value(), event.guestId().value());                // L7
        suggestions.deleteRulesAndPinsOf(event.weddingId().value(), event.guestId().value());
    }

    /** D-111 amendment: an erased parent no longer counts as family; its seat stays (PRV-3). */
    @EventListener
    void on(GuestErased event) {
        flagInfantsAtSeatsOf(event.weddingId(), List.of(event.guestId()));
    }

    /**
     * D-111 amendment (GST-8, D-27/D-100): a moved guest keeps its seat, but its old household may
     * have lost its last parent at that table, and a moved infant may now sit away from its new
     * family. Published before {@code guest} locks anything, so only the tables are noted here.
     */
    @EventListener
    void on(GuestHouseholdChanged event) {
        flagInfantsAtSeatsOf(event.weddingId(), event.moves().stream().map(GuestHouseholdChanged.Move::guestId)
                .toList());
    }

    /**
     * D-19, CONCURRENCY §13: the guest holds L4 {@code FOR NO KEY UPDATE}. Read the committed seat;
     * none → nothing to do. Its table's infant flags are re-checked in the end phase (D-111). Otherwise L6 on its table, and a false → true change at a full table
     * fails the whole edit with 409 {@code capacity-exceeded}; else {@code takes_seat} follows (L7).
     */
    @EventListener
    void on(GuestSeatRequirementChanged event) {
        UUID wedding = event.weddingId().value();
        UUID guest = event.guestId().value();
        AssignmentRow seat = sql.assignmentOf(wedding, guest).orElse(null);
        if (seat == null) {
            return;
        }
        infants.reconcileAtEnd(event.weddingId(), List.of(seat.tableId()));        // D-111: an infant now, or not
        if (seat.takesSeat() == event.needsSeat()) {
            return;
        }
        LockedTable table = sql.lockTable(wedding, seat.tableId()).orElse(null);                  // L6
        if (table == null) {
            return;                                                    // the table was deleted meanwhile
        }
        if (event.needsSeat()) {
            int taken = sql.seatsTaken(wedding, table.id());
            if (taken + 1 > table.capacity()) {
                throw SeatingProblems.capacityExceeded(table.id(), table.capacity(), taken);
            }
        }
        sql.setTakesSeat(wedding, guest, table.id(), event.needsSeat(), clock.instant());          // L7
    }

    /** WED-6 (LLD §4.2, §6.7): the plan, cascading to tables (L6) and assignments (L7), in the end phase. */
    @EventListener
    @Order(WEDDING_DELETED_ORDER)
    void on(WeddingDeleted event) {
        UUID wedding = event.weddingId().value();
        endOfTransaction.run(WEDDING_DELETED_END_PHASE_ORDER, () -> sql.deletePlan(wedding));
    }

    /** The listed guests' current tables, re-checked for D-111's attention flag in the end phase. */
    private void flagInfantsAtSeatsOf(WeddingId wedding, List<GuestId> guests) {
        infants.reconcileAtEnd(wedding, sql.assignmentsOf(wedding.value(), guests.stream().map(GuestId::value).toList())
                .stream().map(AssignmentRow::tableId).distinct().toList());
    }
}
