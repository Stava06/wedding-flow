package com.weddingflow.seating.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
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

/**
 * Every hand-written statement of the {@code seating} schema (LLD §1.2): the lazy plan, the lock
 * protocol (L6 {@code seating_table}, L7 {@code seat_assignment}; CONCURRENCY §0.2, §2, §4, §6, §7,
 * §13), the canvas reads and wedding deletion. Constant SQL with bind parameters only; only
 * {@code seating.*} is referenced (LLD §11.2 R6); every statement is scoped by {@code wedding_id}
 * (US-02).
 */
@Repository
public class SeatingSql {

    /** D-46's unique index (→ 409 {@code name-taken}). */
    public static final String TABLE_NAME_INDEX = "uq_seating_table_name";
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

    /** {@code deleteTable}: its assignments cascade, so its guests become unseated. */
    public int deleteTable(UUID wedding, UUID table) {
        return jdbc.sql("DELETE FROM seating.seating_table WHERE wedding_id = :wedding AND id = :table")
                .param("wedding", wedding)
                .param("table", table)
                .update();
    }

    public record TableRow(UUID id, String name, int capacity, TableShape shape, int posX, int posY,
                           int seatsTaken, long version) {
    }

    private static final String TABLE_SELECT = """
            SELECT t.id, t.name, t.capacity, t.shape, t.pos_x, t.pos_y,
                   (SELECT count(*) FILTER (WHERE a.takes_seat) FROM seating.seat_assignment a
                     WHERE a.wedding_id = t.wedding_id AND a.table_id = t.id) AS seats_taken,
                   t.version
              FROM seating.seating_table t
             WHERE t.wedding_id = :wedding
            """;

    /** The wedding's tables by name (case-insensitive), then id. */
    public List<TableRow> tables(UUID wedding) {
        return jdbc.sql(TABLE_SELECT + " ORDER BY lower(t.name), t.id")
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

    private static TableRow tableRow(ResultSet rs) throws SQLException {
        return new TableRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3),
                TableShape.valueOf(rs.getString(4)), rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getLong(8));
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

    public record AssignmentRow(UUID guestId, UUID tableId, String tableName, boolean takesSeat,
                                boolean needsAttention, String attentionReason, Instant attentionSince) {
    }

    private static final String ASSIGNMENT_SELECT = """
            SELECT a.guest_id, a.table_id, t.name, a.takes_seat, a.needs_attention, a.attention_reason,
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
        return new AssignmentRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getBoolean(4), rs.getBoolean(5), rs.getString(6), since == null ? null : since.toInstant());
    }

    public Set<UUID> seatedGuestIds(UUID wedding) {
        return jdbc.sql("SELECT guest_id FROM seating.seat_assignment WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(UUID.class)
                .list().stream().collect(Collectors.toSet());
    }

    /** GST-7: seated guest → the table's name, for the export. */
    public Map<UUID, String> tableNamesBySeatedGuest(UUID wedding) {
        Map<UUID, String> result = new HashMap<>();
        jdbc.sql("""
                SELECT a.guest_id, t.name
                  FROM seating.seat_assignment a
                  JOIN seating.seating_table t ON t.wedding_id = a.wedding_id AND t.id = a.table_id
                 WHERE a.wedding_id = :wedding
                """)
                .param("wedding", wedding)
                .query(rs -> {
                    result.put(rs.getObject(1, UUID.class), rs.getString(2));
                });
        return result;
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

    /**
     * CONCURRENCY §6 (D-15): {@code needs_attention := flag}, keeping the first {@code attention_since}.
     * Guarded, so a duplicate or reordered delivery that finds the current state changes nothing.
     */
    public int reconcileAttention(UUID wedding, UUID guest, boolean flag, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seat_assignment
                   SET needs_attention = :flag,
                       attention_reason = CASE WHEN :flag THEN 'DECLINED' END,
                       attention_since  = CASE WHEN :flag THEN coalesce(attention_since, :now) END,
                       updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = :guest AND needs_attention IS DISTINCT FROM :flag
                """)
                .param("wedding", wedding)
                .param("guest", guest)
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
