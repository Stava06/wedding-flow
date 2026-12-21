package com.weddingflow.seating.internal.app;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * "Suggest tables for my guest count" (D-95, SEAT-11; {@code getTableSuggestion}): how many tables
 * of a size the guests need, next to the seats the plan already has. Counts seat-taking guests
 * only (D-19). The head count is the guests who are attending plus those who haven't answered yet
 * (everyone not declined): while few have answered it is close to the invited count, and once
 * everyone has answered it is exactly the attending count, so one rule covers "attending, or
 * invited if few answers yet" without a threshold. Both figures are returned. Read only.
 */
@Service
public class TableSuggestionService {

    private final WeddingAccess access;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingSql sql;

    TableSuggestionService(WeddingAccess access, GuestSeating guests, SeatingAttendance attendance, SeatingSql sql) {
        this.access = access;
        this.guests = guests;
        this.attendance = attendance;
        this.sql = sql;
    }

    /**
     * @param attendingGuests  seat-taking guests whose answer is attending
     * @param awaitingGuests   seat-taking guests without an answer yet
     * @param expectedGuests   attending + awaiting: the basis of {@code suggestedTables}
     * @param suggestedTables  ⌈expected / tableCapacity⌉
     * @param suggestedTablesForAttending ⌈attending / tableCapacity⌉
     * @param existingTables   tables in the plan
     * @param existingSeats    the sum of their capacities
     * @param seatsTaken       seat-taking guests seated (flagged ones included)
     * @param additionalTablesNeeded ⌈max(0, expected − existingSeats) / tableCapacity⌉
     */
    public record Suggestion(int tableCapacity, int attendingGuests, int awaitingGuests, int expectedGuests,
                             int suggestedTables, int suggestedTablesForAttending, int existingTables,
                             int existingSeats, int seatsTaken, int additionalTablesNeeded) {
    }

    @Transactional(readOnly = true)
    public Suggestion suggest(WeddingId wedding, Integer requestedCapacity) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        int capacity = requestedCapacity != null ? requestedCapacity
                : sql.plan(wedding.value()).map(PlanRow::defaultTableCapacity)
                        .orElse(SeatingPlanService.DEFAULT_TABLE_CAPACITY);
        Set<GuestId> seatTakers = guests.seatTakingGuestIds(wedding);
        Map<GuestId, RsvpStatus> statuses = attendance.statuses(wedding, seatTakers);
        int attending = 0;
        int awaiting = 0;
        for (GuestId g : seatTakers) {
            switch (statuses.getOrDefault(g, RsvpStatus.NO_ANSWER)) {
                case ATTENDING -> attending++;
                case NO_ANSWER -> awaiting++;
                case DECLINED -> { }
            }
        }
        int expected = attending + awaiting;
        List<TableRow> tables = sql.tables(wedding.value());
        int seats = tables.stream().mapToInt(TableRow::capacity).sum();
        int taken = tables.stream().mapToInt(TableRow::seatsTaken).sum();
        return new Suggestion(capacity, attending, awaiting, expected, ceil(expected, capacity),
                ceil(attending, capacity), tables.size(), seats, taken, ceil(Math.max(0, expected - seats), capacity));
    }

    private static int ceil(int guests, int capacity) {
        return (guests + capacity - 1) / capacity;
    }
}
