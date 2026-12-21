package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.guest.GuestSeating.SeatRequirement;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.guest.GuestSeating.TaggedGuests;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.app.SeatingPlanService.TableView;
import com.weddingflow.seating.internal.domain.FamilySeating;
import com.weddingflow.seating.internal.domain.SeatingTable;
import com.weddingflow.seating.internal.domain.TableFields;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.LockedTable;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.RemovedSeat;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingTableRepository;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Seating resets and their undo (D-110, SEAT-25…SEAT-27; CONCURRENCY §4e). Each operation is one
 * transaction in the D-29 lock order, and each returns exactly what it changed, so the SPA's
 * per-page history can undo it:
 * <ul>
 *   <li>{@link #reset}: L5a on the plan → L6 on every table, ascending id ({@code FOR NO KEY UPDATE}
 *       to unseat; {@code FOR UPDATE} when the tables are deleted too, like CONCURRENCY §4c) → the
 *       L7 delete. Holding every table's L6 waits for an assignment in flight, so after the reset
 *       nobody is seated (or no table is left), not "almost nobody". Venue items are never touched.</li>
 *   <li>{@link #resetByTag}: the tag's guests from the guest module's public API (never its
 *       tables), L5a → L6 on every table, ascending id ({@code FOR NO KEY UPDATE}), then the L7
 *       delete of their seats and of the household infants they would leave alone (D-111,
 *       {@link FamilySeating#leftAlone}). The L6 locks make that answer stable: seating an infant
 *       or moving a family member holds the same locks (CONCURRENCY §2a). Tables stay, even if empty.</li>
 *   <li>{@link #restore}: L2 asc → L4 asc → L5a → L6 on the existing target tables, ascending id
 *       → new tables → L7 inserts, as group seating does (CONCURRENCY §4a). Guests who are gone,
 *       seated elsewhere, no longer attending, or whose table is gone or full, and infants whose
 *       family isn't at the table (D-111; the family is seated first), are skipped and reported,
 *       never failed.</li>
 * </ul>
 * Each calls {@link FamilyRule#flagInfantsAt} on the tables it rewrote (the D-111 attention flag),
 * under the L6 locks it already holds. None of them publishes an event, so the D-35
 * end-of-transaction rule has nothing to defer.
 */
@Service
public class SeatingResetService {

    /** A restore carries at most this many seats: the plan read is sized for about 1,000 guests (API.md §B9). */
    public static final int MAX_RESTORE_SEATS = 3000;

    private final WeddingAccess access;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final SeatingTableRepository tables;
    private final TableService tableService;
    private final FamilyRule family;
    private final Clock clock;

    SeatingResetService(WeddingAccess access, GuestSeating guests, SeatingAttendance attendance, SeatingSql sql,
                        SeatingTableRepository tables, TableService tableService, FamilyRule family, Clock clock) {
        this.access = access;
        this.guests = guests;
        this.attendance = attendance;
        this.sql = sql;
        this.tables = tables;
        this.tableService = tableService;
        this.family = family;
        this.clock = clock;
    }

    /** What a reset removed: the seats (guest and table) and, when tables were deleted, their full definitions. */
    public record ResetResult(List<RemovedSeat> unseated, List<TableRow> deletedTables) {

        public ResetResult {
            unseated = List.copyOf(unseated);
            deletedTables = List.copyOf(deletedTables);
        }

        static ResetResult nothing() {
            return new ResetResult(List.of(), List.of());
        }
    }

    /** {@code resetSeating}: unseat everyone; with {@code deleteTables}, delete every table as well. */
    @RetryOnTransientDbError
    @Transactional
    public ResetResult reset(WeddingId wedding, boolean deleteTables) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (sql.plan(wedding.value()).isEmpty()) {
            return ResetResult.nothing();                    // no plan: nothing seated, no table; none created
        }
        sql.lockPlan(wedding.value(), Ids.newId(), clock.instant());                                // L5a
        List<TableRow> deleted = List.of();
        if (deleteTables) {
            sql.lockAllTablesForDelete(wedding.value());                                            // L6 asc
            deleted = sql.tables(wedding.value());
        } else {
            sql.lockAllTables(wedding.value());                                                     // L6 asc
        }
        List<RemovedSeat> unseated = sql.deleteAllAssignments(wedding.value());                     // L7
        if (deleteTables) {
            sql.deleteAllTables(wedding.value());
        } else {
            family.flagInfantsAt(wedding, tablesOf(unseated));          // D-111 flag (nobody is left), L6 held
        }
        return new ResetResult(unseated, deleted);
    }

    /** {@code resetSeatingByTag}: unseat the tag's guests; 404 when the wedding has no such tag. */
    @RetryOnTransientDbError
    @Transactional
    public ResetResult resetByTag(WeddingId wedding, UUID tag) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        TaggedGuests tagged = guests.taggedGuests(wedding, tag).orElseThrow(SeatingProblems::notFound);
        if (sql.plan(wedding.value()).isEmpty() || tagged.guests().isEmpty()) {
            return ResetResult.nothing();
        }
        sql.lockPlan(wedding.value(), Ids.newId(), clock.instant());                                // L5a
        sql.lockAllTables(wedding.value());                                                         // L6 asc
        Set<GuestId> leaving = new LinkedHashSet<>(tagged.guests().keySet());
        Map<HouseholdId, List<FamilyMember>> families = family.families(wedding,
                new HashSet<>(tagged.guests().values()));
        for (List<FamilyMember> members : families.values()) {                                      // D-111
            leaving.addAll(FamilySeating.leftAlone(members, family.seatsOf(wedding, members),
                    tagged.guests().keySet()));
        }
        List<RemovedSeat> unseated = sql.deleteAssignmentsOf(wedding.value(),                       // L7
                leaving.stream().map(GuestId::value).toList());
        // D-111 flag: an infant whose remaining family at the table declined (L6 held on every table).
        family.flagInfantsAt(wedding, tablesOf(unseated));
        return new ResetResult(unseated, List.of());
    }

    private static Set<UUID> tablesOf(List<RemovedSeat> seats) {
        Set<UUID> tables = new TreeSet<>();
        seats.forEach(s -> tables.add(s.tableId()));
        return tables;
    }

    /**
     * A table to re-create: {@code ref} is the client's key for it (the deleted table's old id), which
     * seats in the same request may name as their table.
     */
    public record RestoreTable(UUID ref, int number, TableFields fields, UUID groupTagId, Integer groupIndex) {
    }

    /** A seat to restore: {@code tableId} is an existing table of the wedding, or a {@link RestoreTable#ref}. */
    public record RestoreSeat(UUID guestId, UUID tableId) {
    }

    public enum SkipReason {
        /** The guest was deleted meanwhile. */
        GUEST_GONE,
        /** The guest has a seat already, at another table. */
        SEATED_ELSEWHERE,
        /** The guest's answer isn't attending any more (SEAT-7). */
        NOT_ATTENDING,
        /** The table was deleted meanwhile. */
        TABLE_GONE,
        /** The table has no free seat left (SEAT-5). */
        TABLE_FULL,
        /** An infant whose household's non-infant members don't sit at the table (D-111). */
        INFANT_WITHOUT_FAMILY
    }

    public record Skipped(UUID guestId, SkipReason reason) {
    }

    /** A re-created table whose number was taken meanwhile got the smallest free one instead (D-98). */
    public record Renumbered(UUID ref, int requested, int number) {
    }

    public record CreatedTable(UUID ref, UUID id) {
    }

    /**
     * @param coupleTableDropped a re-created table was the couple's, but the plan has one again
     *                           (D-99: at most one), so it came back without the flag
     */
    public record RestoreResult(List<TableView> tables, List<CreatedTable> tableIds, List<UUID> seatedGuestIds,
                                List<Skipped> skipped, List<Renumbered> renumbered, boolean coupleTableDropped) {
    }

    /** {@code restoreSeating}: re-create tables and seats a reset (or another step) removed. */
    @RetryOnTransientDbError
    @Transactional
    public RestoreResult restore(WeddingId wedding, List<RestoreTable> newTables, List<RestoreSeat> seats) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Set<GuestId> requested = new LinkedHashSet<>();
        seats.forEach(s -> requested.add(GuestId.of(s.guestId())));
        // The guests that exist and their households, unlocked (CONCURRENCY §4a step 1); L4 re-checks.
        Map<GuestId, SeatingGuest> found = guests.seatingGuests(wedding, requested);
        Set<HouseholdId> households = new HashSet<>();
        found.values().forEach(g -> households.add(g.householdId()));
        Map<GuestId, RsvpStatus> answers = found.isEmpty() ? Map.of()
                : attendance.lockForSeating(wedding, households, found.keySet());                   // L2 asc
        Map<GuestId, SeatRequirement> locked = found.isEmpty() ? Map.of()
                : guests.lockSeatRequirements(wedding, found.keySet());                              // L4 asc
        for (SeatRequirement r : locked.values()) {
            if (!r.household().equals(found.get(r.guest()).householdId())) {
                throw new ConcurrentMoveDetected();     // moved after the unlocked read: its L2 isn't held
            }
        }
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                              // L5a

        Set<UUID> refs = new HashSet<>();
        newTables.forEach(t -> refs.add(t.ref()));
        Set<UUID> existingTargets = new HashSet<>();
        seats.stream().map(RestoreSeat::tableId).filter(id -> !refs.contains(id)).forEach(existingTargets::add);
        Map<UUID, LockedTable> existing = sql.lockTables(wedding.value(), existingTargets);         // L6 asc

        // New tables (L6 rows nobody else sees yet): requested numbers when free, else the smallest free.
        List<Integer> used = sql.tableNumbers(wedding.value());
        if (used.size() + newTables.size() > TableService.MAX_TABLES) {
            throw SeatingProblems.limitReached("tables", TableService.MAX_TABLES);
        }
        List<Integer> numbers = TableNumbers.keepOrFree(used, newTables.stream().map(RestoreTable::number).toList());
        boolean coupleTaken = !newTables.isEmpty() && sql.hasCoupleTable(wedding.value());
        boolean coupleDropped = false;
        Map<UUID, UUID> idOf = new HashMap<>();
        Map<UUID, Integer> capacityOf = new HashMap<>();
        Map<UUID, Integer> seatsTaken = new HashMap<>();
        List<SeatingTable> created = new ArrayList<>();
        List<CreatedTable> createdIds = new ArrayList<>();
        List<Renumbered> renumbered = new ArrayList<>();
        Set<UUID> knownTags = groupTags(wedding, newTables);
        for (int i = 0; i < newTables.size(); i++) {
            RestoreTable t = newTables.get(i);
            int number = numbers.get(i);
            if (number != t.number()) {
                renumbered.add(new Renumbered(t.ref(), t.number(), number));
            }
            TableFields fields = t.fields();
            if (fields.coupleTable()) {
                if (coupleTaken) {
                    fields = new TableFields(fields.name(), fields.capacity(), fields.shape(), fields.posX(),
                            fields.posY(), false, fields.rotation());
                    coupleDropped = true;
                }
                coupleTaken = true;
            }
            boolean tagKnown = t.groupTagId() != null && knownTags.contains(t.groupTagId());
            UUID id = Ids.newId();
            created.add(SeatingTable.create(id, wedding.value(), plan.id(), number, fields,
                    tagKnown ? t.groupTagId() : null, tagKnown ? t.groupIndex() : null, now));
            createdIds.add(new CreatedTable(t.ref(), id));
            idOf.put(t.ref(), id);
            capacityOf.put(id, fields.capacity());
            seatsTaken.put(id, 0);
        }
        if (!created.isEmpty()) {
            tables.saveAllAndFlush(created);
        }
        existing.values().forEach(t -> {
            idOf.put(t.id(), t.id());
            capacityOf.put(t.id(), t.capacity());
            seatsTaken.put(t.id(), sql.seatsTaken(wedding.value(), t.id()));                         // under L6
        });

        // D-111: the infants' households, whose seats at the (L6-locked) targets decide where an infant may sit.
        Set<HouseholdId> infantHouseholds = new HashSet<>();
        locked.values().stream().filter(SeatRequirement::infant).forEach(r -> infantHouseholds.add(r.household()));
        Map<HouseholdId, List<FamilyMember>> families = infantHouseholds.isEmpty() ? Map.of()
                : family.families(wedding, infantHouseholds);
        Set<UUID> seatOwners = new HashSet<>();
        locked.keySet().forEach(g -> seatOwners.add(g.value()));
        families.values().forEach(members -> members.forEach(m -> seatOwners.add(m.guest().value())));
        Map<UUID, UUID> seatedAt = new HashMap<>();
        if (!seatOwners.isEmpty()) {
            sql.assignmentsOf(wedding.value(), List.copyOf(seatOwners))
                    .forEach(a -> seatedAt.put(a.guestId(), a.tableId()));
        }
        List<UUID> seatedNow = new ArrayList<>();
        List<Skipped> skipped = new ArrayList<>();
        List<RestoreSeat> ordered = new ArrayList<>(seats);
        ordered.sort(Comparator.comparing(s -> isInfant(locked.get(GuestId.of(s.guestId())))));
        for (RestoreSeat seat : ordered) {
            SeatRequirement guest = locked.get(GuestId.of(seat.guestId()));
            UUID table = idOf.get(seat.tableId());
            SkipReason reason = null;
            if (guest == null) {
                reason = SkipReason.GUEST_GONE;
            } else if (answers.getOrDefault(guest.guest(), RsvpStatus.NO_ANSWER) != RsvpStatus.ATTENDING) {
                reason = SkipReason.NOT_ATTENDING;
            } else if (seatedAt.containsKey(seat.guestId())) {
                if (seatedAt.get(seat.guestId()).equals(table)) {
                    seatedNow.add(seat.guestId());          // back where they were already: nothing to do
                    continue;
                }
                reason = SkipReason.SEATED_ELSEWHERE;
            } else if (table == null) {
                reason = SkipReason.TABLE_GONE;
            } else if (guest.needsSeat() && seatsTaken.get(table) + 1 > capacityOf.get(table)) {
                reason = SkipReason.TABLE_FULL;
            } else if (guest.infant() && !infantMaySitAt(families.get(guest.household()), seatedAt, table)) {
                reason = SkipReason.INFANT_WITHOUT_FAMILY;
            }
            if (reason != null) {
                skipped.add(new Skipped(seat.guestId(), reason));
                continue;
            }
            if (sql.insertAssignmentIfAbsent(Ids.newId(), wedding.value(), plan.id(), table, seat.guestId(),   // L7
                    guest.needsSeat(), ctx.userId().value(), now) == 0) {
                skipped.add(new Skipped(seat.guestId(), SkipReason.SEATED_ELSEWHERE));   // a concurrent assign won
                continue;
            }
            seatedAt.put(seat.guestId(), table);
            if (guest.needsSeat()) {
                seatsTaken.merge(table, 1, Integer::sum);
            }
            seatedNow.add(seat.guestId());
        }
        Set<UUID> touched = new TreeSet<>(existing.keySet());
        created.forEach(t -> touched.add(t.id()));
        family.flagInfantsAt(wedding, touched);           // D-111 flag: e.g. an infant back with a declined parent
        return new RestoreResult(tableService.views(wedding, created.stream().map(SeatingTable::id).toList()),
                createdIds, seatedNow, skipped, renumbered, coupleDropped);
    }

    private static boolean isInfant(SeatRequirement guest) {
        return guest != null && guest.infant();
    }

    /** {@link FamilySeating#infantMaySitAt} over the seats as this restore has them so far. */
    private static boolean infantMaySitAt(List<FamilyMember> household, Map<UUID, UUID> seatedAt, UUID table) {
        if (household == null) {
            return true;                                    // the household is gone: nothing to keep it with
        }
        Map<GuestId, UUID> seatOf = new HashMap<>();
        seatedAt.forEach((guest, at) -> seatOf.put(GuestId.of(guest), at));
        return FamilySeating.infantMaySitAt(household, seatOf, table);
    }

    /** The re-created tables' group tags that still exist in this wedding; another wedding's id never matches. */
    private Set<UUID> groupTags(WeddingId wedding, List<RestoreTable> newTables) {
        Set<UUID> tags = new LinkedHashSet<>();
        newTables.stream().map(RestoreTable::groupTagId).filter(t -> t != null).forEach(tags::add);
        return tags.isEmpty() ? Set.of() : new HashSet<>(guests.tagNames(wedding, tags).keySet());
    }
}
