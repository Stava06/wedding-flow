package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.function.UnaryOperator;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.app.SeatingPlanService.TableView;
import com.weddingflow.seating.internal.domain.SeatingTable;
import com.weddingflow.seating.internal.domain.TableFields;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingTableRepository;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Tables of the seating plan (SEAT-1, SEAT-2, SEAT-8; API.md §B9). Names are unique per plan,
 * case-insensitively (D-46, → 409 {@code name-taken}). A capacity change takes the table's L6
 * lock before it counts (CONCURRENCY §4), so it can't race an assignment past the new capacity;
 * name, shape and position edits rely on {@code @Version} only.
 */
@Service
public class TableService {

    private final WeddingAccess access;
    private final SeatingSql sql;
    private final SeatingTableRepository tables;
    private final Clock clock;

    TableService(WeddingAccess access, SeatingSql sql, SeatingTableRepository tables, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.tables = tables;
        this.clock = clock;
    }

    /** {@code createTable}: the plan is created with the first table (SEAT-1). */
    @RetryOnTransientDbError
    @Transactional
    public TableView create(WeddingId wedding, TableFields fields) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Instant now = clock.instant();
        UUID plan = sql.ensurePlan(wedding.value(), Ids.newId(), now);
        UUID id = Ids.newId();
        tables.saveAndFlush(SeatingTable.create(id, wedding.value(), plan, fields, now));
        return view(wedding, id);
    }

    /**
     * {@code updateTable} (JSON Merge Patch). With a capacity in the patch: L6, then the version
     * check, then the count (SEAT-8), all before the versioned {@code UPDATE}.
     */
    @RetryOnTransientDbError
    @Transactional
    public TableView update(WeddingId wedding, UUID id, boolean capacityChange, UnaryOperator<TableFields> patch,
                           long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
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
        if (table.update(updated, clock.instant())) {
            tables.saveAndFlush(table);
        }
        return view(wedding, id);
    }

    private TableView view(WeddingId wedding, UUID id) {
        TableRow row = sql.table(wedding.value(), id).orElseThrow(SeatingProblems::notFound);
        return new TableView(row, sql.assignmentsAt(wedding.value(), id));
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
}
