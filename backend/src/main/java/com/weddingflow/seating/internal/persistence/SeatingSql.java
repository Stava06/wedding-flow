package com.weddingflow.seating.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.seating.SeatingQueries;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemKind;

/**
 * Every hand-written statement of the {@code seating} schema (LLD §1.2): the lazy plan, the lock
 * protocol (L5a {@code seating_plan}, L6 {@code seating_table}, L7 {@code seat_assignment};
 * CONCURRENCY §0.2, §2, §4, §4a–§4c, §6, §7, §13), the canvas reads, venue items and wedding
 * deletion. Constant SQL with bind parameters only; only
 * {@code seating.*} is referenced (LLD §11.2 R6); every statement is scoped by {@code wedding_id}
 * (US-02).
 */
@Repository
public class SeatingSql {

    /** D-98's unique constraint (→ 409 {@code table-number-taken}). */
    public static final String TABLE_NUMBER_UNIQUE = "uq_seating_table_number";
    /** D-99's one couple's table per plan (→ 409 {@code couple-table-exists}). */
    public static final String COUPLE_TABLE_INDEX = "uq_seating_table_couple";
    /** SEAT-4's unique constraint (→ 409 {@code guest-already-seated}). */
    public static final String ONE_SEAT_PER_GUEST = "uq_seat_assignment_plan_guest";

    private final JdbcClient jdbc;

    SeatingSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- plan -----------------------------------------------------------------------------------

    public Optional<UUID> planId(UUID wedding) {
        return jdbc.sql("SELECT id FROM seating.seating_plan WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(UUID.class)
                .optional();
    }

    /**
     * SEAT-1: the wedding's one plan, created on first use. A concurrent first creation waits on
     * the unique index and then does nothing; the following read (a new statement) sees its row.
     */
    public UUID ensurePlan(UUID wedding, UUID newId, Instant now) {
        jdbc.sql("""
                INSERT INTO seating.seating_plan (id, wedding_id, created_at, updated_at)
                VALUES (:id, :wedding, :now, :now)
                ON CONFLICT (wedding_id) DO NOTHING
                """)
                .param("id", newId)
                .param("wedding", wedding)
                .param("now", utc(now))
                .update();
        return planId(wedding).orElseThrow();
    }

    /** {@code maxTables}: the hall's table limit (D-118), {@code null} when none is set. */
    public record PlanRow(UUID id, int defaultTableCapacity, Integer maxTables, long version) {
    }

    private static PlanRow planRow(ResultSet rs) throws SQLException {
        return new PlanRow(rs.getObject(1, UUID.class), rs.getInt(2), rs.getObject(3, Integer.class), rs.getLong(4));
    }

    /** The plan's settings, unlocked; empty before the first table, item or settings change. */
    public Optional<PlanRow> plan(UUID wedding) {
        return jdbc.sql("""
                SELECT id, default_table_capacity, max_tables, version FROM seating.seating_plan
                 WHERE wedding_id = :wedding
                """)
                .param("wedding", wedding)
                .query((rs, row) -> planRow(rs))
                .optional();
    }

    /**
     * L5a {@code FOR NO KEY UPDATE} on the wedding's plan, created first if needed (CONCURRENCY
     * §0.2, §4b): every operation that picks or changes table numbers, or adds tables against the
     * per-plan cap, holds it until commit, so two of them never pick the same free number.
     */
    public PlanRow lockPlan(UUID wedding, UUID newId, Instant now) {
        ensurePlan(wedding, newId, now);
        return jdbc.sql("""
                SELECT id, default_table_capacity, max_tables, version FROM seating.seating_plan
                 WHERE wedding_id = :wedding FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .query((rs, row) -> planRow(rs))
                .single();
    }

    /**
     * {@code updateSeatingPlan}: the versioned settings update (CONCURRENCY §10); 0 rows = stale.
     * {@code maxTables} {@code null} clears the hall's table limit (D-118).
     */
    public int updatePlanSettings(UUID wedding, int defaultTableCapacity, Integer maxTables, long version,
                                  Instant now) {
        return jdbc.sql("""
                UPDATE seating.seating_plan
                   SET default_table_capacity = :capacity, max_tables = :maxTables, version = version + 1,
                       updated_at = :now
                 WHERE wedding_id = :wedding AND version = :version
                """)
                .param("wedding", wedding)
                .param("capacity", defaultTableCapacity)
                .param("maxTables", maxTables, java.sql.Types.SMALLINT)
                .param("version", version)
                .param("now", utc(now))
                .update();
    }

    /** The plan's settings, created first if needed (unlocked). */
    public PlanRow ensurePlanRow(UUID wedding, UUID newId, Instant now) {
        ensurePlan(wedding, newId, now);
        return plan(wedding).orElseThrow();
    }

    /** WED-6 (LLD §4.2): the plan, cascading to its tables and their assignments. */
    public void deletePlan(UUID wedding) {
        jdbc.sql("DELETE FROM seating.seating_plan WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .update();
    }

    // ---- tables ---------------------------------------------------------------------------------

    public record LockedTable(UUID id, UUID planId, int capacity) {
    }

    /**
     * L6 {@code FOR NO KEY UPDATE} (CONCURRENCY §2 step 4): every operation that can raise the
     * table's seat-taking count holds this from before its count until it commits.
     */
    public Optional<LockedTable> lockTable(UUID wedding, UUID table) {
        return jdbc.sql("""
                SELECT id, plan_id, capacity FROM seating.seating_table
                 WHERE wedding_id = :wedding AND id = :table FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("table", table)
                .query((rs, row) -> new LockedTable(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getInt(3)))
                .optional();
    }

    /**
     * L6 {@code FOR NO KEY UPDATE} on several tables in ascending id order (D-29): a move locks its
     * source as well as its destination, so it serializes with an infant being seated at the
     * source (D-111, CONCURRENCY §4). Tables that are gone are absent.
     */
    public Map<UUID, LockedTable> lockTables(UUID wedding, Collection<UUID> tables) {
        Map<UUID, LockedTable> locked = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT id, plan_id, capacity FROM seating.seating_table
                 WHERE wedding_id = :wedding AND id = ANY (:tables) ORDER BY id FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("tables", ids(tables))
                .query((rs, row) -> new LockedTable(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getInt(3)))
                .list()
                .forEach(t -> locked.put(t.id(), t));
        return locked;
    }

    /** The seat-taking guests at a table (SEAT-5, D-19): flagged ones too (D-15). Meaningful under L6. */
    public int seatsTaken(UUID wedding, UUID table) {
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE takes_seat) FROM seating.seat_assignment
                 WHERE wedding_id = :wedding AND table_id = :table
                """)
                .param("wedding", wedding)
                .param("table", table)
                .query(Integer.class)
                .single();
    }

    /** The plan's table numbers in use, ascending. Exact under L5a. */
    public List<Integer> tableNumbers(UUID wedding) {
        return jdbc.sql("SELECT number FROM seating.seating_table WHERE wedding_id = :wedding ORDER BY number")
                .param("wedding", wedding)
                .query(Integer.class)
                .list();
    }

    /** Whether another table of the plan has this number. Exact under L5a. */
    public boolean numberTaken(UUID wedding, int number, UUID except) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM seating.seating_table
                                WHERE wedding_id = :wedding AND number = :number AND id <> :except)
                """)
                .param("wedding", wedding)
                .param("number", number)
                .param("except", except)
                .query(Boolean.class)
                .single();
    }

    public record PositionedTable(UUID id, int number, int posX, int posY) {
    }

    /** L6 {@code FOR NO KEY UPDATE} on every table of the wedding, ascending id (renumbering, CONCURRENCY §4b). */
    public List<PositionedTable> lockAllTables(UUID wedding) {
        return jdbc.sql("""
                SELECT id, number, pos_x, pos_y FROM seating.seating_table
                 WHERE wedding_id = :wedding ORDER BY id FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .query((rs, row) -> new PositionedTable(rs.getObject(1, UUID.class), rs.getInt(2), rs.getInt(3),
                        rs.getInt(4)))
                .list();
    }

    /**
     * Renumbering (D-98): sets each listed table's number in one statement, bumping the version of
     * the tables whose number changes. One statement, so the deferrable unique constraint is
     * checked once, after every row: numbers can be permuted.
     */
    public int applyNumbers(UUID wedding, List<UUID> ids, List<Integer> numbers, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seating_table t
                   SET number = v.number, version = t.version + 1, updated_at = :now
                  FROM unnest(CAST(:ids AS uuid[]), CAST(:numbers AS integer[])) AS v(id, number)
                 WHERE t.wedding_id = :wedding AND t.id = v.id AND t.number <> v.number
                """)
                .param("wedding", wedding)
                .param("ids", ids.toArray(UUID[]::new))
                .param("numbers", numbers.toArray(Integer[]::new))
                .param("now", utc(now))
                .update();
    }

    /**
     * L6 {@code FOR UPDATE} on the listed tables, ascending id (the batch delete, CONCURRENCY §4c),
     * with the number of guests seated at each, flagged ones included. Missing tables are absent.
     */
    public Map<UUID, Integer> lockTablesForDelete(UUID wedding, Collection<UUID> tables) {
        List<UUID> locked = jdbc.sql("""
                SELECT id FROM seating.seating_table
                 WHERE wedding_id = :wedding AND id = ANY (:tables) ORDER BY id FOR UPDATE
                """)
                .param("wedding", wedding)
                .param("tables", ids(tables))
                .query(UUID.class)
                .list();
        Map<UUID, Integer> guests = new LinkedHashMap<>();
        locked.forEach(id -> guests.put(id, 0));
        jdbc.sql("""
                SELECT table_id, count(*) FROM seating.seat_assignment
                 WHERE wedding_id = :wedding AND table_id = ANY (:tables) GROUP BY table_id
                """)
                .param("wedding", wedding)
                .param("tables", ids(locked))
                .query(rs -> {
                    guests.put(rs.getObject(1, UUID.class), rs.getInt(2));
                });
        return guests;
    }

    public int deleteTables(UUID wedding, Collection<UUID> tables) {
        return jdbc.sql("DELETE FROM seating.seating_table WHERE wedding_id = :wedding AND id = ANY (:tables)")
                .param("wedding", wedding)
                .param("tables", ids(tables))
                .update();
    }

    /** L6 {@code FOR UPDATE} on every table of the wedding, ascending id (the reset that deletes tables, D-110). */
    public int lockAllTablesForDelete(UUID wedding) {
        return jdbc.sql("SELECT id FROM seating.seating_table WHERE wedding_id = :wedding ORDER BY id FOR UPDATE")
                .param("wedding", wedding)
                .query(UUID.class)
                .list()
                .size();
    }

    /** Every table of the wedding (the reset, D-110); their seats are gone already. Venue items stay. */
    public int deleteAllTables(UUID wedding) {
        return jdbc.sql("DELETE FROM seating.seating_table WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .update();
    }

    /**
     * Whether the plan has a couple's table (D-99). A flag set concurrently by {@code updateTable}
     * (no L5a) still meets the unique index (409 {@code couple-table-exists}).
     */
    public boolean hasCoupleTable(UUID wedding) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM seating.seating_table WHERE wedding_id = :wedding AND couple_table)")
                .param("wedding", wedding)
                .query(Boolean.class)
                .single();
    }

    /** {@code deleteTable}: its assignments cascade, so its guests become unseated. */
    public int deleteTable(UUID wedding, UUID table) {
        return jdbc.sql("DELETE FROM seating.seating_table WHERE wedding_id = :wedding AND id = :table")
                .param("wedding", wedding)
                .param("table", table)
                .update();
    }

    /**
     * @param customName the couple's name, or {@code null} for an automatic one (D-97)
     * @param groupTagId the tag the table was created from (D-96), if any; the tag may be gone
     */
    public record TableRow(UUID id, int number, String customName, int capacity, TableShape shape, int posX,
                           int posY, int rotation, boolean coupleTable, UUID groupTagId, Integer groupIndex,
                           int seatsTaken, long version) {
    }

    private static final String TABLE_SELECT = """
            SELECT t.id, t.number, t.name, t.capacity, t.shape, t.pos_x, t.pos_y, t.couple_table, t.group_tag_id,
                   t.group_index,
                   (SELECT count(*) FILTER (WHERE a.takes_seat) FROM seating.seat_assignment a
                     WHERE a.wedding_id = t.wedding_id AND a.table_id = t.id) AS seats_taken,
                   t.version, t.rotation
              FROM seating.seating_table t
             WHERE t.wedding_id = :wedding
            """;

    /** The wedding's tables by number (D-98). */
    public List<TableRow> tables(UUID wedding) {
        return jdbc.sql(TABLE_SELECT + " ORDER BY t.number")
                .param("wedding", wedding)
                .query((rs, row) -> tableRow(rs))
                .list();
    }

    public Optional<TableRow> table(UUID wedding, UUID table) {
        return jdbc.sql(TABLE_SELECT + " AND t.id = :table")
                .param("wedding", wedding)
                .param("table", table)
                .query((rs, row) -> tableRow(rs))
                .optional();
    }

    /** The listed tables of the wedding, by number. */
    public List<TableRow> tables(UUID wedding, Collection<UUID> tables) {
        if (tables.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(TABLE_SELECT + " AND t.id = ANY (:tables) ORDER BY t.number")
                .param("wedding", wedding)
                .param("tables", ids(tables))
                .query((rs, row) -> tableRow(rs))
                .list();
    }

    /** Reads {@link #TABLE_SELECT}'s columns by name, so a change to the select list can't shift them. */
    private static TableRow tableRow(ResultSet rs) throws SQLException {
        int groupIndex = rs.getInt("group_index");
        Integer index = rs.wasNull() ? null : groupIndex;
        return new TableRow(rs.getObject("id", UUID.class), rs.getInt("number"), rs.getString("name"),
                rs.getInt("capacity"), TableShape.valueOf(rs.getString("shape")), rs.getInt("pos_x"),
                rs.getInt("pos_y"), rs.getInt("rotation"), rs.getBoolean("couple_table"),
                rs.getObject("group_tag_id", UUID.class), index, rs.getInt("seats_taken"), rs.getLong("version"));
    }

    /**
     * Where the next grid row of new tables starts: one step below the lowest table, or 0 with no
     * tables. A plain {@code max(pos_y)}, without {@link #TABLE_SELECT}'s per-table seat count.
     */
    public int nextGridRowY(UUID wedding, int step) {
        return jdbc.sql("SELECT coalesce(max(pos_y) + :step, 0) FROM seating.seating_table WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .param("step", step)
                .query(Integer.class)
                .single();
    }

    public int tableCount(UUID wedding) {
        return jdbc.sql("SELECT count(*) FROM seating.seating_table WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(Integer.class)
                .single();
    }

    // ---- venue items ----------------------------------------------------------------------------

    public record VenueItemRow(UUID id, VenueItemKind kind, String label, int posX, int posY, int width, int height,
                               int rotation, long version) {
    }

    private static final String ITEM_SELECT = """
            SELECT id, kind, label, pos_x, pos_y, width, height, rotation, version FROM seating.venue_item
             WHERE wedding_id = :wedding
            """;

    /** The wedding's venue items (D-99), oldest first. */
    public List<VenueItemRow> venueItems(UUID wedding) {
        return jdbc.sql(ITEM_SELECT + " ORDER BY id")
                .param("wedding", wedding)
                .query((rs, row) -> itemRow(rs))
                .list();
    }

    public Optional<VenueItemRow> venueItem(UUID wedding, UUID item) {
        return jdbc.sql(ITEM_SELECT + " AND id = :item")
                .param("wedding", wedding)
                .param("item", item)
                .query((rs, row) -> itemRow(rs))
                .optional();
    }

    public int venueItemCount(UUID wedding) {
        return jdbc.sql("SELECT count(*) FROM seating.venue_item WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(Integer.class)
                .single();
    }

    public int deleteVenueItem(UUID wedding, UUID item) {
        return jdbc.sql("DELETE FROM seating.venue_item WHERE wedding_id = :wedding AND id = :item")
                .param("wedding", wedding)
                .param("item", item)
                .update();
    }

    private static VenueItemRow itemRow(ResultSet rs) throws SQLException {
        return new VenueItemRow(rs.getObject(1, UUID.class), VenueItemKind.valueOf(rs.getString(2)), rs.getString(3),
                rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getInt(8), rs.getLong(9));
    }

    /**
     * DSH-4 in one statement: the listed (attending) guests with a seat, the D-15 flags, the
     * seat-taking assignments (flagged ones included, SEAT-5, D-19) and the tables' total capacity.
     */
    public SeatingQueries.SeatingProgress progress(UUID wedding, Collection<UUID> attending) {
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE a.guest_id = ANY (:attending)),
                       count(*) FILTER (WHERE a.needs_attention),
                       count(*) FILTER (WHERE a.takes_seat),
                       (SELECT coalesce(sum(t.capacity), 0) FROM seating.seating_table t WHERE t.wedding_id = :wedding)
                  FROM seating.seat_assignment a WHERE a.wedding_id = :wedding
                """)
                .param("wedding", wedding)
                .param("attending", ids(attending))
                .query((rs, n) -> new SeatingQueries.SeatingProgress(rs.getInt(1), attending.size() - rs.getInt(1),
                        rs.getInt(2), rs.getInt(3), rs.getInt(4)))
                .single();
    }

    // ---- assignments ----------------------------------------------------------------------------

    /** {@code tableNumber}: the seat's table number (D-98), so every seat ref carries it. */
    public record AssignmentRow(UUID guestId, UUID tableId, int tableNumber, boolean takesSeat, boolean needsAttention,
                                String attentionReason, Instant attentionSince) {
    }

    private static final String ASSIGNMENT_SELECT = """
            SELECT a.guest_id, a.table_id, t.number, a.takes_seat, a.needs_attention, a.attention_reason,
                   a.attention_since
              FROM seating.seat_assignment a
              JOIN seating.seating_table t ON t.wedding_id = a.wedding_id AND t.id = a.table_id
             WHERE a.wedding_id = :wedding
            """;

    /** Every assignment of the wedding, by guest id. */
    public List<AssignmentRow> assignments(UUID wedding) {
        return jdbc.sql(ASSIGNMENT_SELECT + " ORDER BY a.guest_id")
                .param("wedding", wedding)
                .query((rs, row) -> assignmentRow(rs))
                .list();
    }

    /** The listed guests' assignments (guest-list badges, a single guest's seat). */
    public List<AssignmentRow> assignmentsOf(UUID wedding, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(ASSIGNMENT_SELECT + " AND a.guest_id = ANY (:guests) ORDER BY a.guest_id")
                .param("wedding", wedding)
                .param("guests", ids(guests))
                .query((rs, row) -> assignmentRow(rs))
                .list();
    }

    /** The assignments at the listed tables, by guest id. */
    public List<AssignmentRow> assignmentsAt(UUID wedding, Collection<UUID> tables) {
        if (tables.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(ASSIGNMENT_SELECT + " AND a.table_id = ANY (:tables) ORDER BY a.guest_id")
                .param("wedding", wedding)
                .param("tables", ids(tables))
                .query((rs, row) -> assignmentRow(rs))
                .list();
    }

    /** The assignments at one table, by guest id. */
    public List<AssignmentRow> assignmentsAt(UUID wedding, UUID table) {
        return jdbc.sql(ASSIGNMENT_SELECT + " AND a.table_id = :table ORDER BY a.guest_id")
                .param("wedding", wedding)
                .param("table", table)
                .query((rs, row) -> assignmentRow(rs))
                .list();
    }

    public Optional<AssignmentRow> assignmentOf(UUID wedding, UUID guest) {
        return assignmentsOf(wedding, List.of(guest)).stream().findFirst();
    }

    /** D-15 flags, oldest first (SEAT-7, {@code listSeatingAttention}). */
    public List<AssignmentRow> attention(UUID wedding) {
        return jdbc.sql(ASSIGNMENT_SELECT + " AND a.needs_attention ORDER BY a.attention_since, a.guest_id")
                .param("wedding", wedding)
                .query((rs, row) -> assignmentRow(rs))
                .list();
    }

    private static AssignmentRow assignmentRow(ResultSet rs) throws SQLException {
        OffsetDateTime since = rs.getObject(7, OffsetDateTime.class);
        return new AssignmentRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                rs.getBoolean(4), rs.getBoolean(5), rs.getString(6), since == null ? null : since.toInstant());
    }

    public Set<UUID> seatedGuestIds(UUID wedding) {
        return jdbc.sql("SELECT guest_id FROM seating.seat_assignment WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(UUID.class)
                .list().stream().collect(Collectors.toSet());
    }

    public Set<UUID> flaggedGuestIds(UUID wedding) {
        return jdbc.sql("SELECT guest_id FROM seating.seat_assignment WHERE wedding_id = :wedding AND needs_attention")
                .param("wedding", wedding)
                .query(UUID.class)
                .list().stream().collect(Collectors.toSet());
    }

    /** Seated guests without a D-15 flag (the guest-list facet {@code SEATED}). */
    public Set<UUID> unflaggedSeatedGuestIds(UUID wedding) {
        return jdbc.sql("""
                SELECT guest_id FROM seating.seat_assignment WHERE wedding_id = :wedding AND NOT needs_attention
                """)
                .param("wedding", wedding)
                .query(UUID.class)
                .list().stream().collect(Collectors.toSet());
    }

    /** L7 insert (CONCURRENCY §2 step 6). {@code 23505} on {@value #ONE_SEAT_PER_GUEST} = already seated (SEAT-4). */
    public void insertAssignment(UUID id, UUID wedding, UUID plan, UUID table, UUID guest, boolean takesSeat,
                                 UUID assignedBy, Instant now) {
        jdbc.sql("""
                INSERT INTO seating.seat_assignment
                       (id, wedding_id, plan_id, table_id, guest_id, takes_seat, assigned_by_user_id, assigned_at,
                        updated_at)
                VALUES (:id, :wedding, :plan, :table, :guest, :takesSeat, :assignedBy, :now, :now)
                """)
                .param("id", id)
                .param("wedding", wedding)
                .param("plan", plan)
                .param("table", table)
                .param("guest", guest)
                .param("takesSeat", takesSeat)
                .param("assignedBy", assignedBy)
                .param("now", utc(now))
                .update();
    }

    /**
     * CONCURRENCY §4: the move's conditional update. A concurrent move that committed first leaves
     * {@code table_id ≠ :from}, which PostgreSQL re-evaluates after the row lock wait → 0 rows.
     */
    public int moveAssignment(UUID wedding, UUID guest, UUID from, UUID to, UUID plan, boolean takesSeat,
                              Instant now) {
        return jdbc.sql("""
                UPDATE seating.seat_assignment
                   SET table_id = :to, takes_seat = :takesSeat, updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = :guest AND table_id = :from AND plan_id = :plan
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("from", from)
                .param("to", to)
                .param("plan", plan)
                .param("takesSeat", takesSeat)
                .param("now", utc(now))
                .update();
    }

    /** L7 delete without L6 (CONCURRENCY §2 rule, §7): unassign, {@code GuestDeleted}. */
    public int deleteAssignment(UUID wedding, UUID guest) {
        return jdbc.sql("DELETE FROM seating.seat_assignment WHERE wedding_id = :wedding AND guest_id = :guest")
                .param("wedding", wedding)
                .param("guest", guest)
                .update();
    }

    /**
     * {@code unassignSeat} with {@code fromTableId} (an undo, D-110): deletes the guest's seat only
     * at that table. 0 rows: not seated, or seated elsewhere (the caller tells them apart).
     */
    public int deleteAssignmentAt(UUID wedding, UUID guest, UUID table) {
        return jdbc.sql("""
                DELETE FROM seating.seat_assignment
                 WHERE wedding_id = :wedding AND guest_id = :guest AND table_id = :table
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("table", table)
                .update();
    }

    /** A seat as a reset removed it (D-110): the guest and the table they sat at. */
    public record RemovedSeat(UUID guestId, UUID tableId) {
    }

    /**
     * The reset's L7 delete (D-110, CONCURRENCY §4e): every seat of the wedding, returned as
     * deleted, so the undo restores exactly what was removed.
     */
    public List<RemovedSeat> deleteAllAssignments(UUID wedding) {
        return jdbc.sql("""
                DELETE FROM seating.seat_assignment WHERE wedding_id = :wedding RETURNING guest_id, table_id
                """)
                .param("wedding", wedding)
                .query((rs, row) -> new RemovedSeat(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .list();
    }

    /** The reset by tag's L7 delete (D-110): the listed guests' seats, returned as deleted. */
    public List<RemovedSeat> deleteAssignmentsOf(UUID wedding, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                DELETE FROM seating.seat_assignment
                 WHERE wedding_id = :wedding AND guest_id = ANY (:guests) RETURNING guest_id, table_id
                """)
                .param("wedding", wedding)
                .param("guests", ids(guests))
                .query((rs, row) -> new RemovedSeat(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .list();
    }

    /**
     * The restore's L7 insert (D-110): {@code ON CONFLICT DO NOTHING}, so a guest a concurrent
     * {@code assignSeat} seated first is skipped instead of failing the whole restore. 0 = skipped.
     */
    public int insertAssignmentIfAbsent(UUID id, UUID wedding, UUID plan, UUID table, UUID guest, boolean takesSeat,
                                        UUID assignedBy, Instant now) {
        return jdbc.sql("""
                INSERT INTO seating.seat_assignment
                       (id, wedding_id, plan_id, table_id, guest_id, takes_seat, assigned_by_user_id, assigned_at,
                        updated_at)
                VALUES (:id, :wedding, :plan, :table, :guest, :takesSeat, :assignedBy, :now, :now)
                ON CONFLICT DO NOTHING
                """)
                .param("id", id)
                .param("wedding", wedding)
                .param("plan", plan)
                .param("table", table)
                .param("guest", guest)
                .param("takesSeat", takesSeat)
                .param("assignedBy", assignedBy)
                .param("now", utc(now))
                .update();
    }

    /** D-111: the listed guests' seats at one table (an infant unseated with the last family member there). */
    public int deleteAssignmentsAt(UUID wedding, UUID table, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                DELETE FROM seating.seat_assignment
                 WHERE wedding_id = :wedding AND table_id = :table AND guest_id = ANY (:guests)
                """)
                .param("wedding", wedding)
                .param("table", table)
                .param("guests", ids(guests))
                .update();
    }

    /** CONCURRENCY §13: {@code takes_seat := needs_seat} at the table whose L6 the caller holds. */
    public int setTakesSeat(UUID wedding, UUID guest, UUID table, boolean takesSeat, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seat_assignment SET takes_seat = :takesSeat, updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = :guest AND table_id = :table
                   AND takes_seat IS DISTINCT FROM :takesSeat
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("table", table)
                .param("takesSeat", takesSeat)
                .param("now", utc(now))
                .update();
    }

    /** The two needs-attention reasons (V10, V18). One per seat; {@code DECLINED} wins. */
    public static final String DECLINED = "DECLINED";
    public static final String INFANT_WITHOUT_FAMILY = "INFANT_WITHOUT_FAMILY";

    /**
     * CONCURRENCY §6 (D-15): the {@code DECLINED} flag := {@code flag}. Guarded, so a duplicate or
     * reordered delivery that finds the current state changes nothing. Flagging replaces an
     * {@code INFANT_WITHOUT_FAMILY} flag (the infant's own decline wins); clearing touches only a
     * {@code DECLINED} flag, and the caller then re-checks the infant flag (D-111 amendment).
     */
    public int reconcileAttention(UUID wedding, UUID guest, boolean flag, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seat_assignment
                   SET needs_attention = :flag,
                       attention_reason = CASE WHEN :flag THEN 'DECLINED' END,
                       attention_since  = CASE WHEN :flag THEN :now END,
                       updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = :guest
                   AND CASE WHEN :flag THEN attention_reason IS DISTINCT FROM 'DECLINED'
                            ELSE attention_reason = 'DECLINED' END
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("flag", flag)
                .param("now", utc(now))
                .update();
    }

    /**
     * D-111 amendment (CONCURRENCY §2a): the {@code INFANT_WITHOUT_FAMILY} flag of one seat at
     * {@code table} := {@code flag}, under L6 on that table. Never touches a {@code DECLINED} seat
     * (D-15 wins) or a seat that has left the table meanwhile; guarded like the D-15 write.
     */
    public int setInfantAttention(UUID wedding, UUID guest, UUID table, boolean flag, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seat_assignment
                   SET needs_attention = :flag,
                       attention_reason = CASE WHEN :flag THEN 'INFANT_WITHOUT_FAMILY' END,
                       attention_since  = CASE WHEN :flag THEN :now END,
                       updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = :guest AND table_id = :table
                   AND attention_reason IS DISTINCT FROM 'DECLINED'
                   AND needs_attention IS DISTINCT FROM :flag
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("table", table)
                .param("flag", flag)
                .param("now", utc(now))
                .update();
    }

    private static UUID[] ids(Collection<UUID> ids) {
        return ids.stream().sorted().toArray(UUID[]::new);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
