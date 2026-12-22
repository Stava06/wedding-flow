package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.app.SeatingPlanService.TableView;
import com.weddingflow.seating.internal.domain.SeatingTable;
import com.weddingflow.seating.internal.domain.TableFields;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.domain.TableOrdering;
import com.weddingflow.seating.internal.domain.TableOrdering.Positioned;
import com.weddingflow.seating.internal.domain.TableOrdering.ReadingDirection;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.PositionedTable;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingTableRepository;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Tables of the seating plan (SEAT-1, SEAT-2, SEAT-8, SEAT-11, SEAT-13, SEAT-14; API.md §B9).
 * Numbers are unique per plan (D-98): every operation that picks or changes a number, or adds
 * tables against the plan's cap, first takes the plan's L5a lock (CONCURRENCY §4b), so two of
 * them never pick the same free number. A capacity change takes the table's L6 lock before it
 * counts (CONCURRENCY §4); name, shape, position and the couple's flag rely on {@code @Version}
 * only. Lock order: L5a → L6.
 */
@Service
public class TableService {

    /** SEAT-11: the plan read is sized for about 100 tables (API.md §B9); a large hall still fits. */
    public static final int MAX_TABLES = 150;

    /** D-118: the most tables the plan may have, the hall's limit when one is set, else {@link #MAX_TABLES}. */
    public static int tableLimit(PlanRow plan) {
        return plan.maxTables() != null ? Math.min(plan.maxTables(), MAX_TABLES) : MAX_TABLES;
    }

    /**
     * Refuses {@code adding} new tables on top of {@code existing} when they would pass the hall's
     * limit (D-118: 409 {@code hall-table-limit-reached}) or, with no hall limit set, the plan cap
     * (SEAT-11: 400 {@code LIMIT_REACHED}). A hall limit of exactly 150 is a hall limit like any
     * other (409), the same rule as {@code HALL_FULL} (#110 review). Exact only under the plan's
     * L5a lock (CONCURRENCY §4b).
     */
    static void requireTableRoom(PlanRow plan, int existing, int adding) {
        if (existing + adding <= tableLimit(plan)) {
            return;
        }
        if (plan.maxTables() != null) {
            throw SeatingProblems.hallTableLimitReached(plan.maxTables(), existing, adding);
        }
        throw SeatingProblems.limitReached("tables", MAX_TABLES);
    }

    private final WeddingAccess access;
    private final SeatingSql sql;
    private final SeatingTableRepository tables;
    private final TableNaming naming;
    private final GuestSeating guests;
    private final Clock clock;

    TableService(WeddingAccess access, SeatingSql sql, SeatingTableRepository tables, TableNaming naming,
                 GuestSeating guests, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.tables = tables;
        this.naming = naming;
        this.guests = guests;
        this.clock = clock;
    }

    /** {@code createTable}: the plan is created with the first table (SEAT-1); no number → the smallest free one. */
    @RetryOnTransientDbError
    @Transactional
    public TableView create(WeddingId wedding, TableFields fields, Integer number) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                              // L5a
        List<Integer> used = sql.tableNumbers(wedding.value());
        requireTableRoom(plan, used.size(), 1);
        if (number != null && used.contains(number)) {
            throw SeatingProblems.numberTaken(number);
        }
        int assigned = number != null ? number : TableNumbers.free(used, 1).getFirst();
        UUID id = Ids.newId();
        tables.saveAndFlush(SeatingTable.create(id, wedding.value(), plan.id(), assigned, fields, now));
        return view(wedding, id);
    }

    public record InventoryRow(int count, int capacity, TableShape shape) {
    }

    /**
     * {@code createTables} (D-95, SEAT-11): the table inventory wizard. Appends {@code count} tables
     * per row, automatically named and numbered with the smallest free numbers, laid out on a grid
     * below the existing tables. All or nothing.
     */
    @RetryOnTransientDbError
    @Transactional
    public List<TableView> createBatch(WeddingId wedding, List<InventoryRow> rows) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                              // L5a
        List<Integer> used = sql.tableNumbers(wedding.value());
        int total = rows.stream().mapToInt(InventoryRow::count).sum();
        requireTableRoom(plan, used.size(), total);
        List<Integer> numbers = TableNumbers.free(used, total);
        // As in GroupSeatingService: the clamp stacks rows only below a table dragged near the limit.
        int firstRow = sql.nextGridRowY(wedding.value(), GRID_STEP);
        List<SeatingTable> created = new ArrayList<>();
        int i = 0;
        for (InventoryRow row : rows) {
            for (int k = 0; k < row.count(); k++, i++) {
                int column = i % GRID_COLUMNS;
                int line = i / GRID_COLUMNS;
                TableFields fields = new TableFields(null, row.capacity(), row.shape(), column * GRID_STEP,
                        Math.min(firstRow + line * GRID_STEP, SeatingTable.POSITION_LIMIT), false, 0);
                created.add(SeatingTable.create(Ids.newId(), wedding.value(), plan.id(), numbers.get(i), fields, now));
            }
        }
        tables.saveAllAndFlush(created);
        return views(wedding, created.stream().map(SeatingTable::id).toList());
    }

    /** Tables per grid row when the inventory lays new tables out, a grid step apart (the SPA's grid). */
    static final int GRID_COLUMNS = 8;
    static final int GRID_STEP = 200;

    /**
     * {@code updateTable} (JSON Merge Patch). With a number in the patch: L5a first (the number must
     * be free). With a capacity: L6, then the version check, then the count (SEAT-8), all before
     * the versioned {@code UPDATE}.
     */
    @RetryOnTransientDbError
    @Transactional
    public TableView update(WeddingId wedding, UUID id, boolean capacityChange, UnaryOperator<TableFields> patch,
                           Integer number, long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (number != null) {
            sql.lockPlan(wedding.value(), Ids.newId(), clock.instant());                              // L5a
        }
        if (capacityChange && sql.lockTable(wedding.value(), id).isEmpty()) {                       // L6
            throw SeatingProblems.notFound();
        }
        SeatingTable table = tables.findInWedding(wedding.value(), id).orElseThrow(SeatingProblems::notFound);
        SeatingProblems.requireVersion(version, table.version());
        TableFields current = table.fields();
        TableFields updated = patch.apply(current);
        if (capacityChange && updated.capacity() < current.capacity()) {
            int taken = sql.seatsTaken(wedding.value(), id);
            if (taken > updated.capacity()) {
                throw SeatingProblems.capacityBelowAssigned(id, taken);
            }
        }
        if (number != null && number != table.number() && sql.numberTaken(wedding.value(), number, id)) {
            throw SeatingProblems.numberTaken(number);
        }
        if (table.update(updated, number, clock.instant())) {
            tables.saveAndFlush(table);
        }
        return view(wedding, id);
    }

    /** {@code deleteTable}: its assignments cascade (the guests become unseated); only lowers counts, so no L6. */
    @RetryOnTransientDbError
    @Transactional
    public void delete(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (sql.deleteTable(wedding.value(), id) == 0) {
            throw SeatingProblems.notFound();
        }
    }

    /**
     * {@code deleteEmptyTables} (D-95: removing tables from the inventory respects seated guests;
     * CONCURRENCY §4c): L6 {@code FOR UPDATE} on every listed table in ascending id, then all of
     * them must be empty, else 409 {@code table-not-empty} and nothing is deleted. The lock waits
     * for any assignment in flight at those tables, so none can land between the check and the delete.
     */
    @RetryOnTransientDbError
    @Transactional
    public void deleteEmpty(WeddingId wedding, Set<UUID> ids) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Map<UUID, Integer> guests = sql.lockTablesForDelete(wedding.value(), ids);                  // L6 asc
        if (guests.size() != ids.size()) {
            throw SeatingProblems.notFound();
        }
        List<UUID> occupied = guests.entrySet().stream().filter(e -> e.getValue() > 0).map(Map.Entry::getKey)
                .sorted().toList();
        if (!occupied.isEmpty()) {
            throw SeatingProblems.tablesNotEmpty(occupied);
        }
        sql.deleteTables(wedding.value(), ids);
    }

    public record NumberView(UUID id, int number, long version) {
    }

    /**
     * {@code renumberTables} (D-98, SEAT-14): numbers 1…n by position, top to bottom, then in the
     * reading direction. L5a, then L6 on every table in ascending id, then one {@code UPDATE}
     * (the deferrable unique constraint allows the permutation). Bumps the version of every table
     * whose number changes, so a stale edit of one gets 409 {@code stale-version}.
     */
    @RetryOnTransientDbError
    @Transactional
    public List<NumberView> renumber(WeddingId wedding, ReadingDirection direction, int rowTolerance) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Instant now = clock.instant();
        if (sql.plan(wedding.value()).isEmpty()) {
            return List.of();
        }
        sql.lockPlan(wedding.value(), Ids.newId(), now);                                             // L5a
        List<PositionedTable> all = sql.lockAllTables(wedding.value());                              // L6 asc
        List<UUID> order = TableOrdering.byPosition(
                all.stream().map(t -> new Positioned(t.id(), t.posX(), t.posY())).toList(), direction, rowTolerance);
        List<Integer> numbers = new ArrayList<>();
        for (int n = 1; n <= order.size(); n++) {
            numbers.add(n);
        }
        sql.applyNumbers(wedding.value(), order, numbers, now);
        return sql.tables(wedding.value()).stream()
                .map(t -> new NumberView(t.id(), t.number(), t.version())).toList();
    }

    TableView view(WeddingId wedding, UUID id) {
        return views(wedding, List.of(id)).stream().findFirst().orElseThrow(SeatingProblems::notFound);
    }

    /** The listed tables with assignments and names, by number. */
    List<TableView> views(WeddingId wedding, List<UUID> ids) {
        List<TableRow> rows = sql.tables(wedding.value(), new LinkedHashSet<>(ids));
        List<AssignmentRow> seats = sql.assignmentsAt(wedding.value(), ids);
        Map<UUID, TableNames.Name> names = naming.names(wedding, rows, seats,
                guests.seatingGuests(wedding, seats.stream().map(a -> GuestId.of(a.guestId())).toList()));
        return rows.stream().sorted(Comparator.comparingInt(TableRow::number))
                .map(t -> new TableView(t, names.get(t.id()),
                        seats.stream().filter(a -> a.tableId().equals(t.id())).toList()))
                .toList();
    }
}
