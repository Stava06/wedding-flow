package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.guest.GuestSeating.GuestLink;
import com.weddingflow.guest.GuestSeating.SeatRequirement;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.guest.GuestSeating.TaggedGuests;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.app.SeatingPlanService.TableView;
import com.weddingflow.seating.internal.domain.FamilySeating;
import com.weddingflow.seating.internal.domain.FloorSpots;
import com.weddingflow.seating.internal.domain.GroupPacking;
import com.weddingflow.seating.internal.domain.GroupPacking.Bin;
import com.weddingflow.seating.internal.domain.GroupPacking.Household;
import com.weddingflow.seating.internal.domain.GroupPacking.HouseholdTooLarge;
import com.weddingflow.seating.internal.domain.SeatingTable;
import com.weddingflow.seating.internal.domain.TableFields;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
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
 * "Create tables from a group" (D-96, SEAT-12; CONCURRENCY §4a): the attending, unseated guests
 * of the selected households, or of everyone with a tag, are seated at new tables of the plan's
 * default size (or the requested one), split into several tables when they don't fit one, never
 * splitting a household ({@link GroupPacking}). One transaction, all or nothing.
 *
 * <p>Lock order (D-29): the candidates from an unlocked read; L2 {@code FOR SHARE} on their
 * households' invitations (ascending id) and their answers; L4 {@code FOR SHARE} on the guests
 * (ascending id), whose households must still be the ones read (else {@link ConcurrentMoveDetected}
 * re-runs the transaction); L5a on the plan; then "already seated" is read, the tables are inserted
 * (new L6 rows nobody else can see yet) and the assignments written (L7). Two group seatings of the
 * same guests serialize on L5a, and the second sees the first's seats. A single {@code assignSeat}
 * of one of the guests racing it can win the unique index first: the group seating then fails as a
 * whole with 409 {@code guest-already-seated}, and a retry leaves that guest out.
 *
 * <p>D-111: an infant is seated only with a non-infant member of its household; infants whose
 * family isn't seated with them are left out and counted ({@code skippedInfantsWithoutFamily}).
 */
@Service
public class GroupSeatingService {

    private final WeddingAccess access;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingSql sql;
    private final SeatingTableRepository tables;
    private final TableService tableService;
    private final FamilyRule familyRule;
    private final Clock clock;

    GroupSeatingService(WeddingAccess access, GuestSeating guests, SeatingAttendance attendance, SeatingSql sql,
                        SeatingTableRepository tables, TableService tableService, FamilyRule familyRule,
                        Clock clock) {
        this.access = access;
        this.guests = guests;
        this.attendance = attendance;
        this.sql = sql;
        this.tables = tables;
        this.tableService = tableService;
        this.familyRule = familyRule;
        this.clock = clock;
    }

    /**
     * @param skippedNotAttending candidates without an attending answer
     * @param skippedAlreadySeated those seated already
     * @param skippedInfantsWithoutFamily infants left out because no non-infant member of their
     *                                    household is among the guests seated (D-111)
     */
    public record GroupResult(List<TableView> tables, List<UUID> seatedGuestIds, int skippedNotAttending,
                              int skippedAlreadySeated, int skippedInfantsWithoutFamily) {
    }

    /** {@code createTablesFromHouseholds}: named after the households (automatic names, D-97). */
    @RetryOnTransientDbError
    @Transactional
    public GroupResult fromHouseholds(WeddingId wedding, Set<HouseholdId> households, Integer capacity,
                                      TableShape shape) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Map<HouseholdId, List<GuestId>> members = guests.householdMembers(wedding, households);
        if (members.size() != households.size()) {
            throw SeatingProblems.notFound();
        }
        Map<GuestId, HouseholdId> candidates = new LinkedHashMap<>();
        members.forEach((h, gs) -> gs.forEach(g -> candidates.put(g, h)));
        return seat(ctx, wedding, candidates, capacity, shape, null);
    }

    /** {@code createTablesFromTag}: named after the tag, "School friends 1", "School friends 2"… when split. */
    @RetryOnTransientDbError
    @Transactional
    public GroupResult fromTag(WeddingId wedding, UUID tag, Integer capacity, TableShape shape) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        TaggedGuests tagged = guests.taggedGuests(wedding, tag).orElseThrow(SeatingProblems::notFound);
        return seat(ctx, wedding, new LinkedHashMap<>(tagged.guests()), capacity, shape, tag);
    }

    private GroupResult seat(WeddingContext ctx, WeddingId wedding, Map<GuestId, HouseholdId> candidates,
                             Integer requestedCapacity, TableShape shape, UUID tag) {
        if (candidates.isEmpty()) {
            throw SeatingProblems.noGuestsToSeat(0, 0);
        }
        Map<GuestId, RsvpStatus> answers = attendance.lockForSeating(wedding,                       // L2 asc
                new HashSet<>(candidates.values()), candidates.keySet());
        Map<GuestId, SeatRequirement> locked = guests.lockSeatRequirements(wedding, candidates.keySet()); // L4 asc
        for (SeatRequirement r : locked.values()) {
            if (!r.household().equals(candidates.get(r.guest()))) {
                throw new ConcurrentMoveDetected();       // moved after the unlocked read: its L2 isn't held
            }
        }
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                              // L5a
        Set<UUID> seated = new HashSet<>(sql.assignmentsOf(wedding.value(),
                locked.keySet().stream().map(GuestId::value).toList()).stream()
                .map(SeatingSql.AssignmentRow::guestId).toList());
        int notAttending = 0;
        int alreadySeated = 0;
        List<SeatRequirement> eligible = new ArrayList<>();
        for (SeatRequirement r : locked.values()) {
            if (answers.getOrDefault(r.guest(), RsvpStatus.NO_ANSWER) != RsvpStatus.ATTENDING) {
                notAttending++;
            } else if (seated.contains(r.guest().value())) {
                alreadySeated++;
            } else {
                eligible.add(r);
            }
        }
        int infantsWithoutFamily = withoutLoneInfants(wedding, eligible);                           // D-111
        if (eligible.isEmpty()) {
            throw SeatingProblems.noGuestsToSeat(notAttending, alreadySeated);
        }
        int capacity = requestedCapacity != null ? requestedCapacity : plan.defaultTableCapacity();
        List<Bin> bins;
        try {
            bins = GroupPacking.pack(households(wedding, eligible), capacity);
        } catch (HouseholdTooLarge e) {
            throw SeatingProblems.householdTooLarge(e.household().id(), e.household().seats());
        }
        List<Integer> used = sql.tableNumbers(wedding.value());
        if (used.size() + bins.size() > TableService.MAX_TABLES) {
            throw SeatingProblems.limitReached("tables", TableService.MAX_TABLES);
        }
        List<Integer> numbers = TableNumbers.free(used, bins.size());
        Map<GuestId, Boolean> takesSeat = new LinkedHashMap<>();
        eligible.forEach(r -> takesSeat.put(r.guest(), r.needsSeat()));
        List<SeatingTable> created = new ArrayList<>();
        // Clamped rows can stack only when a table was dragged near POSITION_LIMIT (the 150-table cap
        // fills 19 grid rows of the 500 that fit); the couple then moves them apart on the map.
        int baseY = sql.nextGridRowY(wedding.value(), TableService.GRID_STEP);
        int[][] positions = positions(wedding, bins, baseY);                                         // D-116 (b)
        for (int i = 0; i < bins.size(); i++) {
            Integer index = tag != null && bins.size() > 1 ? i + 1 : null;
            TableFields fields = new TableFields(null, bins.get(i).capacity(), shape, positions[i][0],
                    positions[i][1], false, 0);
            created.add(SeatingTable.create(Ids.newId(), wedding.value(), plan.id(), numbers.get(i), fields, tag,
                    index, now));
        }
        tables.saveAllAndFlush(created);                                                             // new L6 rows
        List<UUID> seatedNow = new ArrayList<>();
        for (int i = 0; i < bins.size(); i++) {
            SeatingTable table = created.get(i);
            for (Household household : bins.get(i).households()) {
                for (UUID guest : household.guests()) {
                    try {
                        sql.insertAssignment(Ids.newId(), wedding.value(), plan.id(), table.id(), guest,     // L7
                                takesSeat.get(GuestId.of(guest)), ctx.userId().value(), now);
                    } catch (DuplicateKeyException e) {
                        throw SeatingProblems.alreadySeated(guest);   // SEAT-4: a concurrent assignSeat won
                    }
                    seatedNow.add(guest);
                }
            }
        }
        familyRule.flagInfantsAt(wedding, created.stream().map(SeatingTable::id).toList());           // D-111 flag
        return new GroupResult(tableService.views(wedding, created.stream().map(SeatingTable::id).toList()),
                seatedNow, notAttending, alreadySeated, infantsWithoutFamily);
    }

    /**
     * The new tables' floor-map positions: the next grid row(s) below the plan, as before; and
     * D-116 (b): with a couple's table, family tables instead take the free cells nearest it,
     * closest family first ({@link FloorSpots#nearest}; existing tables, venue items and the new
     * grid rows count as occupied). Tables the couple placed never move.
     */
    private int[][] positions(WeddingId wedding, List<Bin> bins, int baseY) {
        int[][] out = new int[bins.size()][];
        List<FloorSpots.Box> occupied = new ArrayList<>();
        for (int i = 0; i < bins.size(); i++) {
            out[i] = new int[] {(i % TableService.GRID_COLUMNS) * TableService.GRID_STEP,
                    Math.min(baseY + (i / TableService.GRID_COLUMNS) * TableService.GRID_STEP,
                            SeatingTable.POSITION_LIMIT)};
        }
        List<Integer> family = new ArrayList<>();
        for (int i = 0; i < bins.size(); i++) {
            if (bins.get(i).family()) {
                family.add(i);
            }
        }
        if (family.isEmpty()) {
            return out;
        }
        List<SeatingSql.TableRow> existing = sql.tables(wedding.value());
        SeatingSql.TableRow couple = existing.stream().filter(SeatingSql.TableRow::coupleTable).findFirst()
                .orElse(null);
        if (couple == null) {
            return out;
        }
        existing.forEach(t -> occupied.add(FloorSpots.Box.table(t.posX(), t.posY())));
        sql.venueItems(wedding.value()).forEach(v -> occupied.add(new FloorSpots.Box(v.posX(), v.posY(), v.width(),
                v.height(), v.rotation())));
        for (int i = 0; i < bins.size(); i++) {
            if (!bins.get(i).family()) {
                occupied.add(FloorSpots.Box.table(out[i][0], out[i][1]));
            }
        }
        family.sort(java.util.Comparator.comparingInt((Integer i) -> bins.get(i).familyRank())
                .thenComparingInt(i -> i));
        List<FloorSpots.Spot> spots = FloorSpots.nearest(occupied, couple.posX(), couple.posY(), family.size());
        for (int k = 0; k < family.size() && k < spots.size(); k++) {
            out[family.get(k)] = new int[] {spots.get(k).x(), spots.get(k).y()};
        }
        return out;
    }

    /**
     * D-111: an infant goes to a new table only with a non-infant member of its household who is
     * seated there too. {@link GroupPacking} never splits a household, so that holds when such a
     * member is among the eligible guests; any other infant (its family not in the group, not
     * attending or seated elsewhere already) is left out, unless its household has no non-infant
     * member at all. Removes them from {@code eligible}; returns how many.
     */
    private int withoutLoneInfants(WeddingId wedding, List<SeatRequirement> eligible) {
        Set<HouseholdId> withFamilyHere = new HashSet<>();
        Set<HouseholdId> withInfants = new HashSet<>();
        for (SeatRequirement r : eligible) {
            (r.infant() ? withInfants : withFamilyHere).add(r.household());
        }
        withInfants.removeAll(withFamilyHere);
        if (withInfants.isEmpty()) {
            return 0;
        }
        Map<HouseholdId, List<FamilyMember>> families = familyRule.families(wedding, withInfants);
        int before = eligible.size();
        eligible.removeIf(r -> r.infant() && withInfants.contains(r.household())
                && FamilySeating.hasFamily(families.getOrDefault(r.household(), List.of())));
        return before - eligible.size();
    }

    /**
     * The eligible guests by household, with the household's name (from guest, for the packing's
     * tie-break) and, D-116, its seating group (side + relation of most of its guests), whether it
     * is family and how close, and the households its guests are linked to.
     */
    private List<Household> households(WeddingId wedding, Collection<SeatRequirement> eligible) {
        List<GuestId> ids = eligible.stream().map(SeatRequirement::guest).toList();
        Map<GuestId, SeatingGuest> details = guests.seatingGuests(wedding, ids);
        Map<HouseholdId, List<SeatRequirement>> byHousehold = new LinkedHashMap<>();
        eligible.forEach(r -> byHousehold.computeIfAbsent(r.household(), h -> new ArrayList<>()).add(r));
        Map<GuestId, HouseholdId> householdOf = new LinkedHashMap<>();
        eligible.forEach(r -> householdOf.put(r.guest(), r.household()));
        Map<HouseholdId, Set<UUID>> linked = new LinkedHashMap<>();
        for (GuestLink link : guests.linksAmong(wedding, ids)) {
            HouseholdId a = householdOf.get(link.a());
            HouseholdId b = householdOf.get(link.b());
            if (a != null && b != null && !a.equals(b)) {
                linked.computeIfAbsent(a, k -> new HashSet<>()).add(b.value());
                linked.computeIfAbsent(b, k -> new HashSet<>()).add(a.value());
            }
        }
        List<Household> out = new ArrayList<>();
        byHousehold.forEach((h, members) -> {
            List<SeatingGuest> known = members.stream().map(m -> details.get(m.guest()))
                    .filter(java.util.Objects::nonNull).toList();
            String name = known.stream().map(SeatingGuest::householdName).findFirst().orElse("");
            HouseholdGroup group = HouseholdGroup.of(known.stream().map(SeatingGuest::relations).toList());
            out.add(new Household(h.value(), name, members.stream().map(m -> m.guest().value()).toList(),
                    (int) members.stream().filter(SeatRequirement::needsSeat).count(), group.key(),
                    group.family(), group.familyRank(), group.side(), linked.getOrDefault(h, Set.of())));
        });
        return out;
    }
}
