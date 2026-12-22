-- V23: the wedding-wide RSVP activity feed (DSH-5, getDashboardActivity), newest first.
-- Design: docs/database/DATABASE_DESIGN.md §4.4 (planned there as the DSH-5 index);
--         docs/api/API.md §B8. Version assigned by the orchestrator (MIGRATIONS §3).
-- No new table or column: rsvp_submission keeps its V11 RLS policy and V9 grants.
-- Plain CREATE INDEX (MIGRATIONS rule 8): at A-03 scale the table is small and the build takes
-- milliseconds; CONCURRENTLY can't run inside Flyway's transaction.
-- id DESC is the feed's tie-break (submissions in the same microsecond), so ORDER BY
-- submitted_at DESC, id DESC LIMIT n reads the index in order without a sort.

SET lock_timeout = '5s';

CREATE INDEX ix_rsvp_submission_wedding_submitted
  ON invitation.rsvp_submission (wedding_id, submitted_at DESC, id DESC);
