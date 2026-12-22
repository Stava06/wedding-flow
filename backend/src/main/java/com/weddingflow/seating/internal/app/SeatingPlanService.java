package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.VenueItemRow;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * The seating canvas reads (API.md §B9 {@code getSeatingPlan}, {@code listSeatingAttention}; SEAT-1,
 * SEAT-7, SEAT-9) and the plan's settings ({@code updateSeatingPlan}, D-95). One read-only
 * transaction per read; the plan is polled every 10–15 s (A-11). Table names are computed here
 * (D-97, {@link TableNaming}).
 */
@Service
public class SeatingPlanService {

    /** The default table size before the plan exists (V13's column default). */
    public static final int DEFAULT_TABLE_CAPACITY = 10;

    private final WeddingAccess access;
    private final SeatingSql sql;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final TableNaming naming;
    private final Clock clock;

    SeatingPlanService(WeddingAccess access, SeatingSql sql, GuestSeating guests, SeatingAttendance attendance,
                       TableNaming naming, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.guests = guests;
        this.attendance = attendance;
        this.naming = naming;
        this.clock = clock;
    }

    /** {@code maxTables}: the hall's table limit (D-118), empty when none is set. */
    public record PlanSettings(Optional<UUID> planId, int defaultTableCapacity, Optional<Integer> maxTables,
                               long version) {

        static PlanSettings of(Optional<PlanRow> plan) {
            return new PlanSettings(plan.map(PlanRow::id), plan.map(PlanRow::defaultTableCapacity)
                    .orElse(DEFAULT_TABLE_CAPACITY), plan.map(PlanRow::maxTables),
                    plan.map(PlanRow::version).orElse(0L));
        }
    }

    /**
     * A change to the hall's table limit (D-118) in {@code updateSeatingPlan}: absent from the
     * patch = unchanged; present with {@code null} = no limit.
     */
    public record MaxTablesChange(Integer maxTables) {
    }

    public record PlanView(PlanSettings settings, List<TableView> tables, List<GuestView> guests,
                           List<VenueItemRow> venueItems) {
    }

    public record TableView(TableRow table, TableNames.Name name, List<AssignmentRow> assignments) {
    }

    /** {@code relationTypeName}: D-121, the current name of the guest's own relation type (D-116), if any. */
    public record GuestView(SeatingGuest guest, RsvpStatus rsvpStatus, Optional<UUID> tableId,
                            Optional<Integer> tableNumber, Optional<String> relationTypeName) {
    }

    public record AttentionView(AssignmentRow assignment, SeatingGuest guest, int tableNumber, TableNames.Name tableName) {
    }

    /**
     * The tables (by number) with their assignments and names, every guest that is attending or
     * seated, plus the members without an answer of a household with an attending guest (D-100,
     * shown but not placeable, SEAT-7), the venue items and the plan's settings.
     */
    @Transactional(readOnly = true)
    public PlanView plan(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        List<TableRow> tables = sql.tables(wedding.value());
        List<AssignmentRow> seats = sql.assignments(wedding.value());
        Map<UUID, List<AssignmentRow>> byTable = seats.stream()
                .collect(Collectors.groupingBy(AssignmentRow::tableId));
        Map<UUID, AssignmentRow> seatOf = seats.stream()
                .collect(Collectors.toMap(AssignmentRow::guestId, a -> a));
        Set<GuestId> attending = attendance.attendingGuestIds(wedding);
        Set<GuestId> shown = new LinkedHashSet<>(attending);
        seats.forEach(a -> shown.add(GuestId.of(a.guestId())));
        Map<GuestId, SeatingGuest> details = new LinkedHashMap<>(guests.seatingGuests(wedding, shown));
        // D-100: the members of a household with an attending guest who haven't answered yet, so the
        // canvas shows the whole household (greyed, not placeable: SEAT-7). Declined ones stay out.
        Set<HouseholdId> households = attending.stream().map(details::get).filter(Objects::nonNull)
                .map(SeatingGuest::householdId).collect(Collectors.toSet());
        List<GuestId> others = guests.householdMembers(wedding, households).values().stream()
                .flatMap(List::stream).filter(id -> !details.containsKey(id)).toList();
        // One read for the shown guests and the other members (PR #79 review); a declined member's
        // status is read too, but only the shown guests' are used.
        Set<GuestId> statusOf = new LinkedHashSet<>(details.keySet());
        statusOf.addAll(others);
        Map<GuestId, RsvpStatus> statuses = attendance.statuses(wedding, statusOf);
        details.putAll(guests.seatingGuests(wedding, others.stream()
                .filter(id -> statuses.getOrDefault(id, RsvpStatus.NO_ANSWER) == RsvpStatus.NO_ANSWER)
                .toList()));
        Map<UUID, TableNames.Name> names = naming.names(wedding, tables, seats, details);
        // D-121: the relation types' names for the colour legend, through the guest module's port
        // (scoped to the wedding there, so another wedding's type never resolves).
        Map<UUID, String> typeNames = guests.relationTypeNames(wedding, details.values().stream()
                .map(g -> g.relations().relationTypeId()).filter(Objects::nonNull).collect(Collectors.toSet()));
        List<GuestView> guestViews = new ArrayList<>();
        details.forEach((id, guest) -> {
            Optional<AssignmentRow> seat = Optional.ofNullable(seatOf.get(id.value()));
            UUID type = guest.relations().relationTypeId();
            guestViews.add(new GuestView(guest, statuses.getOrDefault(id, RsvpStatus.NO_ANSWER),
                    seat.map(AssignmentRow::tableId), seat.map(AssignmentRow::tableNumber),
                    Optional.ofNullable(type == null ? null : typeNames.get(type))));
        });
        return new PlanView(PlanSettings.of(sql.plan(wedding.value())),
                tables.stream().map(t -> new TableView(t, names.get(t.id()), byTable.getOrDefault(t.id(), List.of())))
                        .toList(),
                guestViews, sql.venueItems(wedding.value()));
    }

    /** D-15 flags, oldest first, with the guest's name and the table's number and name (G-8). */
    @Transactional(readOnly = true)
    public List<AttentionView> attention(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        List<AssignmentRow> flagged = sql.attention(wedding.value());
        Map<GuestId, SeatingGuest> details = guests.seatingGuests(wedding,
                flagged.stream().map(a -> GuestId.of(a.guestId())).toList());
        Map<UUID, TableRow> tables = sql.tables(wedding.value(),
                        flagged.stream().map(AssignmentRow::tableId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(TableRow::id, t -> t));
        Map<UUID, TableNames.Name> names = naming.names(wedding, tables.values());
        return flagged.stream()
                .filter(a -> details.containsKey(GuestId.of(a.guestId())) && tables.containsKey(a.tableId()))
                .map(a -> new AttentionView(a, details.get(GuestId.of(a.guestId())),
                        a.tableNumber(), names.get(a.tableId())))
                .sorted(Comparator.comparing((AttentionView v) -> v.assignment().attentionSince())
                        .thenComparing(v -> v.assignment().guestId()))
                .toList();
    }

    /**
     * {@code updateSeatingPlan} (D-95, D-118): the default table size and the hall's table limit,
     * versioned (CONCURRENCY §10). The plan is created first if needed (version 0), so the couple
     * can set them before any table. Takes the plan's L5a lock (CONCURRENCY §4b), so a new limit is
     * checked against an exact table count: no table can be created between the count and the
     * update. A limit below the plan's table count is refused (409
     * {@code hall-table-limit-below-tables}); nothing changes.
     */
    @RetryOnTransientDbError
    @Transactional
    public PlanSettings updateSettings(WeddingId wedding, Integer defaultTableCapacity, MaxTablesChange maxTables,
                                       long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), clock.instant());                  // L5a
        SeatingProblems.requireVersion(version, plan.version());
        int capacity = defaultTableCapacity == null ? plan.defaultTableCapacity() : defaultTableCapacity;
        Integer limit = maxTables == null ? plan.maxTables() : maxTables.maxTables();
        if (limit != null && !limit.equals(plan.maxTables())) {
            int tables = sql.tableNumbers(wedding.value()).size();                                   // exact under L5a
            if (tables > limit) {
                throw SeatingProblems.hallTableLimitBelowTables(limit, tables);
            }
        }
        if ((capacity != plan.defaultTableCapacity() || !Objects.equals(limit, plan.maxTables()))
                && sql.updatePlanSettings(wedding.value(), capacity, limit, version, clock.instant()) == 0) {
            throw new IllegalStateException("the plan changed under its lock");
        }
        return PlanSettings.of(sql.plan(wedding.value()));
    }
}
