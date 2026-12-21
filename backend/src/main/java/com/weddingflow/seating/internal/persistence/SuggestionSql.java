package com.weddingflow.seating.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.seating.internal.domain.suggest.RuleKind;
import com.weddingflow.seating.internal.domain.suggest.SubjectType;
import com.weddingflow.seating.internal.domain.suggest.SuggestionMode;

/**
 * The statements of the AI seating suggestion (V14; SEAT-18…23, D-101…D-104): the couple's rules,
 * pins and instructions, and the suggestion rows. Constant SQL with bind parameters, scoped by
 * {@code wedding_id}, {@code seating.*} only (LLD §11.2 R6, R7).
 */
@Repository
public class SuggestionSql {

    /** One rule per pair of subjects (→ 409 seating-rule-exists). */
    public static final String RULE_PAIR_UNIQUE = "uq_seating_rule_pair";
    /** One pin per subject (→ 409 seating-rule-exists). */
    public static final String PIN_SUBJECT_UNIQUE = "uq_seating_pin_subject";
    /** One PENDING or RUNNING suggestion per wedding (→ 409 suggestion-in-progress). */
    public static final String ONE_ACTIVE_SUGGESTION = "uq_seating_suggestion_active";

    private final JdbcClient jdbc;

    SuggestionSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- instructions (on the plan) -------------------------------------------------------------

    public Optional<String> instructions(UUID wedding) {
        return jdbc.sql("SELECT suggestion_instructions FROM seating.seating_plan WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query((rs, n) -> Optional.ofNullable(rs.getString(1)))
                .optional().flatMap(o -> o);
    }

    /** Versioned like {@code updateSeatingPlan} (CONCURRENCY §10); 0 rows = stale. */
    public int updateInstructions(UUID wedding, String instructions, long version, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seating_plan
                   SET suggestion_instructions = :instructions, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND version = :version
                """)
                .param("wedding", wedding)
                .param("instructions", instructions)
                .param("version", version)
                .param("now", utc(now))
                .update();
    }

    // ---- rules ----------------------------------------------------------------------------------

    public record RuleRow(UUID id, RuleKind kind, SubjectType aType, UUID aId, SubjectType bType, UUID bId,
                          Instant createdAt) {
    }

    public void insertRule(UUID id, UUID wedding, UUID plan, RuleKind kind, SubjectType aType, UUID aId,
                           SubjectType bType, UUID bId, UUID user, Instant now) {
        jdbc.sql("""
                INSERT INTO seating.seating_rule (id, wedding_id, plan_id, kind, subject_a_type, subject_a_id,
                                                  subject_b_type, subject_b_id, created_by_user_id, created_at)
                VALUES (:id, :wedding, :plan, :kind, :aType, :aId, :bType, :bId, :user, :now)
                """)
                .param("id", id).param("wedding", wedding).param("plan", plan).param("kind", kind.name())
                .param("aType", aType.name()).param("aId", aId).param("bType", bType.name()).param("bId", bId)
                .param("user", user).param("now", utc(now))
                .update();
    }

    public List<RuleRow> rules(UUID wedding) {
        return jdbc.sql("""
                SELECT id, kind, subject_a_type, subject_a_id, subject_b_type, subject_b_id, created_at
                  FROM seating.seating_rule WHERE wedding_id = :wedding ORDER BY id
                """)
                .param("wedding", wedding)
                .query(SuggestionSql::ruleRow)
                .list();
    }

    public Optional<RuleRow> rule(UUID wedding, UUID id) {
        return jdbc.sql("""
                SELECT id, kind, subject_a_type, subject_a_id, subject_b_type, subject_b_id, created_at
                  FROM seating.seating_rule WHERE wedding_id = :wedding AND id = :id
                """)
                .param("wedding", wedding).param("id", id)
                .query(SuggestionSql::ruleRow)
                .optional();
    }

    public int ruleCount(UUID wedding) {
        return jdbc.sql("SELECT count(*) FROM seating.seating_rule WHERE wedding_id = :wedding")
                .param("wedding", wedding).query(Integer.class).single();
    }

    public int deleteRule(UUID wedding, UUID id) {
        return jdbc.sql("DELETE FROM seating.seating_rule WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", wedding).param("id", id).update();
    }

    // ---- pins -----------------------------------------------------------------------------------

    public record PinRow(UUID id, SubjectType subjectType, UUID subjectId, UUID tableId, UUID venueItemId,
                         Instant createdAt) {
    }

    public void insertPin(UUID id, UUID wedding, UUID plan, SubjectType type, UUID subject, UUID table,
                          UUID venueItem, UUID user, Instant now) {
        jdbc.sql("""
                INSERT INTO seating.seating_pin (id, wedding_id, plan_id, subject_type, subject_id, table_id,
                                                 venue_item_id, created_by_user_id, created_at)
                VALUES (:id, :wedding, :plan, :type, :subject, :table, :item, :user, :now)
                """)
                .param("id", id).param("wedding", wedding).param("plan", plan).param("type", type.name())
                .param("subject", subject).param("table", table).param("item", venueItem)
                .param("user", user).param("now", utc(now))
                .update();
    }

    public List<PinRow> pins(UUID wedding) {
        return jdbc.sql("""
                SELECT id, subject_type, subject_id, table_id, venue_item_id, created_at
                  FROM seating.seating_pin WHERE wedding_id = :wedding ORDER BY id
                """)
                .param("wedding", wedding)
                .query(SuggestionSql::pinRow)
                .list();
    }

    public Optional<PinRow> pin(UUID wedding, UUID id) {
        return jdbc.sql("""
                SELECT id, subject_type, subject_id, table_id, venue_item_id, created_at
                  FROM seating.seating_pin WHERE wedding_id = :wedding AND id = :id
                """)
                .param("wedding", wedding).param("id", id)
                .query(SuggestionSql::pinRow)
                .optional();
    }

    public int pinCount(UUID wedding) {
        return jdbc.sql("SELECT count(*) FROM seating.seating_pin WHERE wedding_id = :wedding")
                .param("wedding", wedding).query(Integer.class).single();
    }

    public int deletePin(UUID wedding, UUID id) {
        return jdbc.sql("DELETE FROM seating.seating_pin WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", wedding).param("id", id).update();
    }

    /** GST-9: a deleted guest's rules and pins go with it (the subject ids have no FK, V14). */
    public void deleteRulesAndPinsOf(UUID wedding, UUID guest) {
        jdbc.sql("""
                DELETE FROM seating.seating_rule
                 WHERE wedding_id = :wedding
                   AND ((subject_a_type = 'GUEST' AND subject_a_id = :guest)
                     OR (subject_b_type = 'GUEST' AND subject_b_id = :guest))
                """)
                .param("wedding", wedding).param("guest", guest).update();
        jdbc.sql("""
                DELETE FROM seating.seating_pin
                 WHERE wedding_id = :wedding AND subject_type = 'GUEST' AND subject_id = :guest
                """)
                .param("wedding", wedding).param("guest", guest).update();
    }

    // ---- suggestions ----------------------------------------------------------------------------

    public enum Status { PENDING, RUNNING, READY, FAILED, APPLIED }

    /** {@code result} is the stored JSON text (READY and APPLIED only). */
    public record SuggestionRow(UUID id, UUID planId, Status status, SuggestionMode mode, String baseRevision,
                                String result, String summary, String errorCode, Integer inputTokens,
                                Integer outputTokens, UUID createdBy, Instant createdAt, Instant startedAt,
                                Instant finishedAt, Instant appliedAt) {
    }

    private static final String SUGGESTION_SELECT = """
            SELECT id, plan_id, status, mode, base_revision, result::text, summary, error_code, input_tokens,
                   output_tokens, created_by_user_id, created_at, started_at, finished_at, applied_at
              FROM seating.seating_suggestion WHERE wedding_id = :wedding
            """;

    public Optional<SuggestionRow> suggestion(UUID wedding, UUID id) {
        return jdbc.sql(SUGGESTION_SELECT + " AND id = :id")
                .param("wedding", wedding).param("id", id)
                .query((rs, n) -> suggestionRow(rs))
                .optional();
    }

    /** L5b (CONCURRENCY §4d): {@code FOR UPDATE} on the suggestion, after L5a, so two applies serialize. */
    public Optional<SuggestionRow> lockSuggestion(UUID wedding, UUID id) {
        return jdbc.sql(SUGGESTION_SELECT + " AND id = :id FOR UPDATE")
                .param("wedding", wedding).param("id", id)
                .query((rs, n) -> suggestionRow(rs))
                .optional();
    }

    /** The newest first. */
    public List<SuggestionRow> suggestions(UUID wedding, int limit) {
        return jdbc.sql(SUGGESTION_SELECT + " ORDER BY created_at DESC, id DESC LIMIT :limit")
                .param("wedding", wedding).param("limit", limit)
                .query((rs, n) -> suggestionRow(rs))
                .list();
    }

    /** The wedding's PENDING or RUNNING suggestion: at most one ({@link #ONE_ACTIVE_SUGGESTION}). */
    public Optional<SuggestionRow> activeSuggestion(UUID wedding) {
        return jdbc.sql(SUGGESTION_SELECT + " AND status IN ('PENDING', 'RUNNING') LIMIT 1")
                .param("wedding", wedding)
                .query((rs, n) -> suggestionRow(rs))
                .optional();
    }

    /** A PENDING or RUNNING suggestion created before {@code cutoff} is failed as TIMED_OUT (a crashed run). */
    public int failStale(UUID wedding, Instant cutoff, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seating_suggestion
                   SET status = 'FAILED', error_code = 'TIMED_OUT', finished_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND status IN ('PENDING', 'RUNNING') AND created_at < :cutoff
                """)
                .param("wedding", wedding).param("cutoff", utc(cutoff)).param("now", utc(now))
                .update();
    }

    /** The wedding's finished suggestions created before {@code cutoff} (retention, DATABASE_DESIGN §6). */
    public int purgeFinished(UUID wedding, Instant cutoff) {
        return jdbc.sql("""
                DELETE FROM seating.seating_suggestion
                 WHERE wedding_id = :wedding AND status NOT IN ('PENDING', 'RUNNING') AND created_at < :cutoff
                """)
                .param("wedding", wedding).param("cutoff", utc(cutoff))
                .update();
    }

    public void insertSuggestion(UUID id, UUID wedding, UUID plan, SuggestionMode mode, UUID user, Instant now) {
        jdbc.sql("""
                INSERT INTO seating.seating_suggestion (id, wedding_id, plan_id, status, mode, created_by_user_id,
                                                        created_at, updated_at)
                VALUES (:id, :wedding, :plan, 'PENDING', :mode, :user, :now, :now)
                """)
                .param("id", id).param("wedding", wedding).param("plan", plan).param("mode", mode.name())
                .param("user", user).param("now", utc(now))
                .update();
    }

    /** 0 rows when discarded, or when it waited past {@code staleCutoff} (no paid call for a run already TIMED_OUT). */
    public int markRunning(UUID wedding, UUID id, String baseRevision, Instant now, Instant staleCutoff) {
        return jdbc.sql("""
                UPDATE seating.seating_suggestion
                   SET status = 'RUNNING', base_revision = :revision, started_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id AND status = 'PENDING' AND created_at >= :cutoff
                """)
                .param("wedding", wedding).param("id", id).param("revision", baseRevision).param("now", utc(now))
                .param("cutoff", utc(staleCutoff))
                .update();
    }

    /** 0 rows when the run was discarded, or is older than {@code staleCutoff} (it already reads as TIMED_OUT). */
    public int markReady(UUID wedding, UUID id, String resultJson, String summary, int inputTokens,
                         int outputTokens, Instant now, Instant staleCutoff) {
        return jdbc.sql("""
                UPDATE seating.seating_suggestion
                   SET status = 'READY', result = CAST(:result AS jsonb), summary = :summary,
                       input_tokens = :input, output_tokens = :output, finished_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id AND status = 'RUNNING' AND created_at >= :cutoff
                """)
                .param("wedding", wedding).param("id", id).param("result", resultJson).param("summary", summary)
                .param("input", inputTokens).param("output", outputTokens).param("now", utc(now))
                .param("cutoff", utc(staleCutoff))
                .update();
    }

    public int markFailed(UUID wedding, UUID id, String errorCode, int inputTokens, int outputTokens, Instant now,
                          Instant staleCutoff) {
        return jdbc.sql("""
                UPDATE seating.seating_suggestion
                   SET status = 'FAILED', error_code = :code, input_tokens = :input, output_tokens = :output,
                       finished_at = :now, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id AND status IN ('PENDING', 'RUNNING')
                   AND created_at >= :cutoff
                """)
                .param("wedding", wedding).param("id", id).param("code", errorCode)
                .param("input", inputTokens).param("output", outputTokens).param("now", utc(now))
                .param("cutoff", utc(staleCutoff))
                .update();
    }

    public int markApplied(UUID wedding, UUID id, UUID user, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seating_suggestion
                   SET status = 'APPLIED', applied_at = :now, applied_by_user_id = :user, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :id AND status = 'READY'
                """)
                .param("wedding", wedding).param("id", id).param("user", user).param("now", utc(now))
                .update();
    }

    public int deleteSuggestion(UUID wedding, UUID id) {
        return jdbc.sql("DELETE FROM seating.seating_suggestion WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", wedding).param("id", id).update();
    }

    /** START_OVER apply (CONCURRENCY §4d): the listed guests' seats, before the draft is written (L7). */
    public int deleteAssignments(UUID wedding, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return 0;
        }
        return jdbc.sql("DELETE FROM seating.seat_assignment WHERE wedding_id = :wedding AND guest_id = ANY (:guests)")
                .param("wedding", wedding)
                .param("guests", guests.stream().sorted().toArray(UUID[]::new))
                .update();
    }

    /**
     * D-115 apply: deletes the listed tables that have no seat (the draft left them empty). Under the
     * apply's L6 locks on every table (CONCURRENCY §4d); the {@code NOT EXISTS} is a backstop.
     * Returns how many were deleted.
     */
    public int deleteEmptyTables(UUID wedding, Collection<UUID> tables) {
        if (tables.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                DELETE FROM seating.seating_table t
                 WHERE t.wedding_id = :wedding AND t.id = ANY (:tables)
                   AND NOT EXISTS (SELECT 1 FROM seating.seat_assignment a
                                    WHERE a.wedding_id = t.wedding_id AND a.table_id = t.id)
                """)
                .param("wedding", wedding)
                .param("tables", tables.stream().sorted().toArray(UUID[]::new))
                .update();
    }

    /**
     * D-115 apply: raises a table's capacity from {@code from} to {@code to}, bumping its version so
     * a stale edit of it fails (CONCURRENCY §10). Under the apply's L6 lock on the table. Returns the
     * new version (an undo of the apply sends it, D-110), or empty when the capacity isn't
     * {@code from} any more (can't happen under that lock).
     */
    public Optional<Long> raiseCapacity(UUID wedding, UUID table, int from, int to, Instant now) {
        return jdbc.sql("""
                UPDATE seating.seating_table
                   SET capacity = :to, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :table AND capacity = :from AND :to > :from
                RETURNING version
                """)
                .param("wedding", wedding).param("table", table).param("from", from).param("to", to)
                .param("now", utc(now))
                .query(Long.class)
                .optional();
    }

    private static RuleRow ruleRow(ResultSet rs, int row) throws SQLException {
        return new RuleRow(rs.getObject(1, UUID.class), RuleKind.valueOf(rs.getString(2)),
                SubjectType.valueOf(rs.getString(3)), rs.getObject(4, UUID.class),
                SubjectType.valueOf(rs.getString(5)), rs.getObject(6, UUID.class), instant(rs, 7));
    }

    private static PinRow pinRow(ResultSet rs, int row) throws SQLException {
        return new PinRow(rs.getObject(1, UUID.class), SubjectType.valueOf(rs.getString(2)),
                rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                instant(rs, 6));
    }

    private static SuggestionRow suggestionRow(ResultSet rs) throws SQLException {
        int input = rs.getInt(9);
        Integer inputTokens = rs.wasNull() ? null : input;
        int output = rs.getInt(10);
        Integer outputTokens = rs.wasNull() ? null : output;
        return new SuggestionRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                Status.valueOf(rs.getString(3)), SuggestionMode.valueOf(rs.getString(4)), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), inputTokens, outputTokens,
                rs.getObject(11, UUID.class), instant(rs, 12), instant(rs, 13), instant(rs, 14), instant(rs, 15));
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
