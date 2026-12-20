package com.weddingflow.seating.internal.app;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * The seating canvas reads (API.md §B9 {@code getSeatingPlan}, {@code listSeatingAttention}; SEAT-1,
 * SEAT-7, SEAT-9). One read-only transaction each; the plan is polled every 10–15 s (A-11).
 */
@Service
public class SeatingPlanService {

    private final WeddingAccess access;
    private final SeatingSql sql;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;

    SeatingPlanService(WeddingAccess access, SeatingSql sql, GuestSeating guests, SeatingAttendance attendance) {
        this.access = access;
        this.sql = sql;
        this.guests = guests;
        this.attendance = attendance;
    }

    public record PlanView(Optional<UUID> planId, List<TableView> tables, List<GuestView> guests) {
    }

    public record TableView(TableRow table, List<AssignmentRow> assignments) {
    }

    public record GuestView(SeatingGuest guest, RsvpStatus rsvpStatus, Optional<UUID> tableId) {
    }

    public record AttentionView(AssignmentRow assignment, SeatingGuest guest) {
    }

    /** The tables with their assignments, and every guest that is attending or seated (the others aren't placeable). */
    @Transactional(readOnly = true)
    public PlanView plan(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        List<TableRow> tables = sql.tables(wedding.value());
        List<AssignmentRow> seats = sql.assignments(wedding.value());
        Map<UUID, List<AssignmentRow>> byTable = seats.stream()
                .collect(Collectors.groupingBy(AssignmentRow::tableId));
        Map<UUID, UUID> tableOf = seats.stream()
                .collect(Collectors.toMap(AssignmentRow::guestId, AssignmentRow::tableId));
        Set<GuestId> shown = new LinkedHashSet<>(attendance.attendingGuestIds(wedding));
        seats.forEach(a -> shown.add(GuestId.of(a.guestId())));
        Map<GuestId, SeatingGuest> details = guests.seatingGuests(wedding, shown);
        Map<GuestId, RsvpStatus> statuses = attendance.statuses(wedding, details.keySet());
        List<GuestView> guestViews = new ArrayList<>();
        details.forEach((id, guest) -> guestViews.add(new GuestView(guest,
                statuses.getOrDefault(id, RsvpStatus.NO_ANSWER), Optional.ofNullable(tableOf.get(id.value())))));
        return new PlanView(sql.planId(wedding.value()),
                tables.stream().map(t -> new TableView(t, byTable.getOrDefault(t.id(), List.of()))).toList(),
                guestViews);
    }

    /** D-15 flags, oldest first, with the guest's name and the table's (G-8). */
    @Transactional(readOnly = true)
    public List<AttentionView> attention(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        List<AssignmentRow> flagged = sql.attention(wedding.value());
        Map<GuestId, SeatingGuest> details = guests.seatingGuests(wedding,
                flagged.stream().map(a -> GuestId.of(a.guestId())).toList());
        return flagged.stream()
                .filter(a -> details.containsKey(GuestId.of(a.guestId())))
                .map(a -> new AttentionView(a, details.get(GuestId.of(a.guestId()))))
                .sorted(Comparator.comparing((AttentionView v) -> v.assignment().attentionSince())
                        .thenComparing(v -> v.assignment().guestId()))
                .toList();
    }
}
