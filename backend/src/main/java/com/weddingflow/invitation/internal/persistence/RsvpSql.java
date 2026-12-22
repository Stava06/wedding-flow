package com.weddingflow.invitation.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Statements of the RSVP tables (V9, DATABASE_DESIGN §4.4): {@code rsvp_response} (one row per
 * guest who answered) and {@code rsvp_submission} (the history, RSVP-9). Writes run under the
 * invitation's L2 (CONCURRENCY §5, L5). Constant SQL, scoped by {@code wedding_id}. Dietary notes
 * are selected only when the caller asks for them (D-57).
 */
@Repository
public class RsvpSql {

    private final JdbcClient jdbc;

    RsvpSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** One stored answer. {@code dietaryNotes} is {@code null} when not selected. */
    public record ResponseRow(UUID guestId, UUID householdId, boolean attending, UUID mealOptionId,
                              String dietaryNotes, Instant answeredAt) {

        @Override
        public String toString() {
            return "ResponseRow[guestId=" + guestId + ", attending=" + attending + "]";
        }
    }

    public List<ResponseRow> householdResponses(UUID wedding, UUID household) {
        return jdbc.sql("""
                SELECT guest_id, household_id, attending, meal_option_id, dietary_notes, answered_at
                  FROM invitation.rsvp_response WHERE wedding_id = :wedding AND household_id = :household
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query((rs, n) -> response(rs, true))
                .list();
    }

    /** The answers of the given guests (G-1); notes only for {@code EDITOR}+ (D-57). */
    public List<ResponseRow> responses(UUID wedding, Collection<UUID> guests, boolean includeNotes) {
        return jdbc.sql(includeNotes ? """
                        SELECT guest_id, household_id, attending, meal_option_id, dietary_notes, answered_at
                          FROM invitation.rsvp_response WHERE wedding_id = :wedding AND guest_id = ANY (:guests)
                        """ : """
                        SELECT guest_id, household_id, attending, meal_option_id, NULL AS dietary_notes, answered_at
                          FROM invitation.rsvp_response WHERE wedding_id = :wedding AND guest_id = ANY (:guests)
                        """)
                .param("wedding", wedding)
                .param("guests", guests.toArray(UUID[]::new))
                .query((rs, n) -> response(rs, includeNotes))
                .list();
    }

    /**
     * GST-7: every stored answer of the wedding in one statement, notes included. Only the export
     * reads it, and the export is {@code EDITOR}+ (D-42), who may see notes (D-57).
     */
    public List<ResponseRow> allResponses(UUID wedding) {
        return jdbc.sql("""
                SELECT guest_id, household_id, attending, meal_option_id, dietary_notes, answered_at
                  FROM invitation.rsvp_response WHERE wedding_id = :wedding
                """)
                .param("wedding", wedding)
                .query((rs, n) -> response(rs, true))
                .list();
    }

    /** CONCURRENCY §5 step 7: insert or replace one guest's answer (L5). */
    public void upsert(UUID wedding, UUID household, UUID guest, boolean attending, UUID mealOptionId,
                       String dietaryNotes, UUID submission, Instant now) {
        jdbc.sql("""
                INSERT INTO invitation.rsvp_response
                       (wedding_id, guest_id, household_id, attending, meal_option_id, dietary_notes, answered_at,
                        submission_id, created_at, updated_at)
                VALUES (:wedding, :guest, :household, :attending, :meal, :notes, :now, :submission, :now, :now)
                ON CONFLICT (wedding_id, guest_id) DO UPDATE
                   SET household_id = EXCLUDED.household_id, attending = EXCLUDED.attending,
                       meal_option_id = EXCLUDED.meal_option_id, dietary_notes = EXCLUDED.dietary_notes,
                       answered_at = EXCLUDED.answered_at, submission_id = EXCLUDED.submission_id,
                       updated_at = EXCLUDED.updated_at
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("household", household)
                .param("attending", attending)
                .param("meal", mealOptionId)
                .param("notes", dietaryNotes)
                .param("now", utc(now))
                .param("submission", submission)
                .update();
    }

    /** GST-9, CONCURRENCY §7: a deleted guest leaves no answer behind. */
    public int deleteResponse(UUID wedding, UUID guest) {
        return jdbc.sql("DELETE FROM invitation.rsvp_response WHERE wedding_id = :wedding AND guest_id = :guest")
                .param("wedding", wedding)
                .param("guest", guest)
                .update();
    }

    /**
     * D-100 (amends D-27): the answers of guests who moved to another household go with them. The
     * rows are re-attached to the target household (and so to its invitation), so the D-32 FK holds
     * at commit; attendance, meal, notes, {@code answered_at} and {@code submission_id} are kept
     * (the submission stays in the source household's history, which has no FK to the answer).
     */
    public int moveResponses(UUID wedding, Collection<UUID> guests, UUID targetHousehold, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.rsvp_response SET household_id = :target, updated_at = :now
                 WHERE wedding_id = :wedding AND guest_id = ANY (:guests) AND household_id <> :target
                """)
                .param("target", targetHousehold)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("guests", guests.toArray(UUID[]::new))
                .update();
    }

    /**
     * RSVP-9: one history row per accepted submission; {@code changes} is a JSON array.
     * {@code personalGuestId}: D-106, the person whose personal link answered ({@code null} = the
     * household link); {@code tokenGeneration} is then that link's.
     */
    public void insertSubmission(UUID id, UUID wedding, UUID invitation, Instant now, int tokenGeneration,
                                 long rsvpVersionAfter, String changesJson, UUID personalGuestId) {
        jdbc.sql("""
                INSERT INTO invitation.rsvp_submission
                       (id, wedding_id, invitation_id, submitted_at, token_generation, rsvp_version_after, changes,
                        personal_guest_id)
                VALUES (:id, :wedding, :invitation, :now, :generation, :version, CAST(:changes AS jsonb), :personal)
                """)
                .param("personal", personalGuestId)
                .param("id", id)
                .param("wedding", wedding)
                .param("invitation", invitation)
                .param("now", utc(now))
                .param("generation", tokenGeneration)
                .param("version", rsvpVersionAfter)
                .param("changes", changesJson)
                .update();
    }

    /** One history entry; {@code changesJson} is {@code null} once scrubbed (API.md §B6). */
    public record SubmissionRow(UUID id, Instant submittedAt, int tokenGeneration, String changesJson,
                                UUID personalGuestId) {
    }

    /**
     * {@code listRsvpSubmissions}, newest first. For a {@code VIEWER} the {@code dietaryNotes}
     * entries are filtered out in SQL, so the note text is never read (D-67, LLD §3.4).
     */
    public List<SubmissionRow> submissions(UUID wedding, UUID invitation, boolean includeNotes, int limit,
                                           long offset) {
        return jdbc.sql(includeNotes ? """
                        SELECT id, submitted_at, token_generation, personal_guest_id,
                               CASE WHEN scrubbed_at IS NULL THEN changes::text END AS changes
                          FROM invitation.rsvp_submission WHERE wedding_id = :wedding AND invitation_id = :invitation
                         ORDER BY submitted_at DESC, id DESC LIMIT :limit OFFSET :offset
                        """ : """
                        SELECT id, submitted_at, token_generation, personal_guest_id,
                               CASE WHEN scrubbed_at IS NULL
                                    THEN jsonb_path_query_array(changes, '$[*] ? (@.field != "dietaryNotes")')::text
                               END AS changes
                          FROM invitation.rsvp_submission WHERE wedding_id = :wedding AND invitation_id = :invitation
                         ORDER BY submitted_at DESC, id DESC LIMIT :limit OFFSET :offset
                        """)
                .param("wedding", wedding)
                .param("invitation", invitation)
                .param("limit", limit)
                .param("offset", offset)
                .query((rs, n) -> new SubmissionRow(rs.getObject("id", UUID.class), instant(rs, "submitted_at"),
                        rs.getInt("token_generation"), rs.getString("changes"),
                        rs.getObject("personal_guest_id", UUID.class)))
                .list();
    }

    /**
     * One wedding-wide activity entry (DSH-5). The counts are computed from {@code changes} in SQL,
     * so no note text or name is ever read; they are {@code null} once the entry is scrubbed (PRV-3).
     */
    public record ActivityRow(UUID id, UUID invitationId, UUID householdId, Instant submittedAt, UUID personalGuestId,
                              Integer nowAttending, Integer nowDeclined, Integer plusOnesAdded,
                              Integer plusOnesRemoved, Integer mealChanges) {
    }

    /**
     * DSH-5: the wedding's submissions, newest first ({@code ix_rsvp_submission_wedding_submitted},
     * V23). A {@code firstName} entry from nothing is a plus-one added, to nothing one removed (the
     * RSVP diff's shape, RsvpService); members always have a first name. Only field names and the
     * {@code from}/{@code to} of {@code attending} and {@code mealOptionId} are compared, never
     * returned.
     */
    public List<ActivityRow> activity(UUID wedding, int limit, long offset) {
        return jdbc.sql("""
                SELECT s.id, s.invitation_id, i.household_id, s.submitted_at, s.personal_guest_id,
                       c.now_attending, c.now_declined, c.plus_ones_added, c.plus_ones_removed, c.meal_changes
                  FROM invitation.rsvp_submission s
                  JOIN invitation.invitation i ON i.wedding_id = s.wedding_id AND i.id = s.invitation_id
                  LEFT JOIN LATERAL (
                       SELECT count(*) FILTER (WHERE e->>'field' = 'attending' AND e->>'to' = 'true') AS now_attending,
                              count(*) FILTER (WHERE e->>'field' = 'attending' AND e->>'to' = 'false') AS now_declined,
                              count(*) FILTER (WHERE e->>'field' = 'firstName' AND e->>'from' IS NULL
                                                 AND e->>'to' IS NOT NULL) AS plus_ones_added,
                              count(*) FILTER (WHERE e->>'field' = 'firstName' AND e->>'from' IS NOT NULL
                                                 AND e->>'to' IS NULL) AS plus_ones_removed,
                              count(*) FILTER (WHERE e->>'field' = 'mealOptionId' AND e->>'to' IS NOT NULL) AS meal_changes
                         FROM jsonb_array_elements(s.changes) AS e
                  ) c ON s.scrubbed_at IS NULL AND s.changes IS NOT NULL
                 WHERE s.wedding_id = :wedding
                 ORDER BY s.submitted_at DESC, s.id DESC LIMIT :limit OFFSET :offset
                """)
                .param("wedding", wedding)
                .param("limit", limit)
                .param("offset", offset)
                .query((rs, n) -> new ActivityRow(rs.getObject("id", UUID.class),
                        rs.getObject("invitation_id", UUID.class), rs.getObject("household_id", UUID.class),
                        instant(rs, "submitted_at"), rs.getObject("personal_guest_id", UUID.class),
                        count(rs, "now_attending"), count(rs, "now_declined"), count(rs, "plus_ones_added"),
                        count(rs, "plus_ones_removed"), count(rs, "meal_changes")))
                .list();
    }

    public long countActivity(UUID wedding) {
        return jdbc.sql("SELECT count(*) FROM invitation.rsvp_submission WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(Long.class)
                .single();
    }

    private static Integer count(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Math.toIntExact(value);
    }

    public long countSubmissions(UUID wedding, UUID invitation) {
        return jdbc.sql("""
                SELECT count(*) FROM invitation.rsvp_submission WHERE wedding_id = :wedding AND invitation_id = :invitation
                """)
                .param("wedding", wedding)
                .param("invitation", invitation)
                .query(Long.class)
                .single();
    }

    /** G-5: per household, the guests answered attending, leaving out {@code excluded} (erased, D-84). */
    public Map<UUID, Integer> attendingCounts(UUID wedding, Collection<UUID> excluded) {
        Map<UUID, Integer> counts = new HashMap<>();
        jdbc.sql("""
                SELECT household_id, count(*)::int FROM invitation.rsvp_response
                 WHERE wedding_id = :wedding AND attending AND guest_id <> ALL (:excluded)
                 GROUP BY household_id
                """)
                .param("wedding", wedding)
                .param("excluded", excluded.toArray(UUID[]::new))
                .query((rs, n) -> counts.put(rs.getObject(1, UUID.class), rs.getInt(2)))
                .list();
        return counts;
    }

    /** Every guest with an answer. */
    public List<UUID> guestsAnswered(UUID wedding) {
        return jdbc.sql("SELECT guest_id FROM invitation.rsvp_response WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(UUID.class)
                .list();
    }

    /**
     * L2 {@code FOR SHARE} on the household's invitation (seating, CONCURRENCY §2 step 2, §6).
     * {@code false} when the household has no invitation.
     */
    public boolean shareLockInvitation(UUID wedding, UUID household) {
        return jdbc.sql("""
                SELECT 1 FROM invitation.invitation WHERE wedding_id = :wedding AND household_id = :household
                   FOR SHARE
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /**
     * L2 {@code FOR SHARE} on the listed households' invitations, in ascending invitation id
     * (D-29; the rows are locked as the sorted result is produced). Seating v2's group seating
     * (CONCURRENCY §4a).
     */
    public void shareLockInvitations(UUID wedding, Collection<UUID> households) {
        if (households.isEmpty()) {
            return;
        }
        jdbc.sql("""
                SELECT id FROM invitation.invitation WHERE wedding_id = :wedding AND household_id = ANY (:households)
                 ORDER BY id
                   FOR SHARE
                """)
                .param("wedding", wedding)
                .param("households", households.toArray(UUID[]::new))
                .query(UUID.class)
                .list();
    }

    /** One guest's current answer, {@code null} without one (a new statement after the L2 lock). */
    public Boolean attending(UUID wedding, UUID guest) {
        return jdbc.sql("SELECT attending FROM invitation.rsvp_response WHERE wedding_id = :wedding AND guest_id = :guest")
                .param("wedding", wedding)
                .param("guest", guest)
                .query(Boolean.class)
                .optional()
                .orElse(null);
    }

    /** The listed guests' answers ({@code guest_id → attending}); guests without one are absent. */
    public Map<UUID, Boolean> attendingOf(UUID wedding, Collection<UUID> guests) {
        Map<UUID, Boolean> answers = new HashMap<>();
        if (guests.isEmpty()) {
            return answers;
        }
        jdbc.sql("SELECT guest_id, attending FROM invitation.rsvp_response "
                        + "WHERE wedding_id = :wedding AND guest_id = ANY (:guests)")
                .param("wedding", wedding)
                .param("guests", guests.toArray(UUID[]::new))
                .query(rs -> {
                    answers.put(rs.getObject(1, UUID.class), rs.getBoolean(2));
                });
        return answers;
    }

    /** One group of answers: attending or not, and the meal option (attending only). */
    public record AnswerCount(boolean attending, UUID mealOptionId, int guests) {
    }

    /** DSH-1/DSH-2: the wedding's answers grouped by attendance and meal option (primary key scan). */
    public List<AnswerCount> answerCounts(UUID wedding) {
        return jdbc.sql("""
                SELECT attending, meal_option_id, count(*) FROM invitation.rsvp_response
                 WHERE wedding_id = :wedding GROUP BY attending, meal_option_id
                """)
                .param("wedding", wedding)
                .query((rs, n) -> new AnswerCount(rs.getBoolean(1), rs.getObject(2, UUID.class), rs.getInt(3)))
                .list();
    }

    /** The guests who answered this way. */
    public List<UUID> guestsAnswered(UUID wedding, boolean attending) {
        return jdbc.sql("SELECT guest_id FROM invitation.rsvp_response WHERE wedding_id = :wedding AND attending = :attending")
                .param("wedding", wedding)
                .param("attending", attending)
                .query(UUID.class)
                .list();
    }

    /** G-1 {@code MEAL}: the attending guests whose answer has this meal option. */
    public List<UUID> guestsWithMeal(UUID wedding, UUID mealOption) {
        return jdbc.sql("""
                SELECT guest_id FROM invitation.rsvp_response
                 WHERE wedding_id = :wedding AND attending AND meal_option_id = :meal
                """)
                .param("wedding", wedding)
                .param("meal", mealOption)
                .query(UUID.class)
                .list();
    }

    // ---- privacy (PRV-1…3) ----------------------------------------------------------------------

    /** PRV-3: an erased guest's dietary notes are removed; attendance and meal stay for the aggregates. */
    public int clearNotes(UUID wedding, UUID guest) {
        return jdbc.sql("""
                UPDATE invitation.rsvp_response SET dietary_notes = NULL, updated_at = now()
                 WHERE wedding_id = :wedding AND guest_id = :guest AND dietary_notes IS NOT NULL
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .update();
    }

    /**
     * PRV-3 (DATABASE_DESIGN §6): the household's history loses its free text and names (the
     * {@code from}/{@code to} of {@code dietaryNotes}, {@code firstName} and {@code lastName}
     * entries); the field names stay, {@code scrubbed_at} is set. The API then shows
     * {@code changes: null} for those entries' submissions.
     */
    public int scrubHistory(UUID wedding, UUID invitation, Instant now) {
        return jdbc.sql("""
                UPDATE invitation.rsvp_submission s
                   SET changes = (SELECT coalesce(jsonb_agg(CASE WHEN e->>'field' IN ('dietaryNotes', 'firstName', 'lastName')
                                                               THEN e || '{"from": null, "to": null}'::jsonb
                                                               ELSE e END ORDER BY o), '[]'::jsonb)
                                    FROM jsonb_array_elements(s.changes) WITH ORDINALITY AS t(e, o)),
                       scrubbed_at = :now
                 WHERE s.wedding_id = :wedding AND s.invitation_id = :invitation AND s.changes IS NOT NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("invitation", invitation)
                .update();
    }

    /** PRV-2 (retention): every dietary note of the wedding removed, the history deleted (HLD §10). */
    public void retain(UUID wedding) {
        jdbc.sql("""
                UPDATE invitation.rsvp_response SET dietary_notes = NULL, updated_at = now()
                 WHERE wedding_id = :wedding AND dietary_notes IS NOT NULL
                """)
                .param("wedding", wedding)
                .update();
        jdbc.sql("DELETE FROM invitation.rsvp_submission WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .update();
    }

    private static ResponseRow response(ResultSet rs, boolean notes) throws SQLException {
        return new ResponseRow(rs.getObject("guest_id", UUID.class), rs.getObject("household_id", UUID.class),
                rs.getBoolean("attending"), rs.getObject("meal_option_id", UUID.class),
                notes ? rs.getString("dietary_notes") : null, instant(rs, "answered_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
