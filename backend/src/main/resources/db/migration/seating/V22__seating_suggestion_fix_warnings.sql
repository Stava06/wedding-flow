-- V22: seating — the AI suggestion's third mode, FIX_WARNINGS (SEAT-23, D-103), and its failure
-- code NOTHING_TO_FIX (the plan has no warning to fix).
-- Design: docs/api/API.md §B9a ("Fix warnings"); docs/database/DATABASE_DESIGN.md §4.5
--         (seating.seating_suggestion); docs/architecture/LLD.md §6.5. Version assigned by the
--         orchestrator (MIGRATIONS §3).
-- No new table and no new column: the draft's moves and warnings are part of the V14 `result`
-- JSON (ids and codes only, no PII). Only the two closed lists widen; every existing row holds a
-- value of the old lists, so the new constraints validate without a rewrite.

SET lock_timeout = '5s';

ALTER TABLE seating.seating_suggestion
  DROP CONSTRAINT ck_seating_suggestion_mode,
  ADD CONSTRAINT ck_seating_suggestion_mode
    CHECK (mode IN ('FILL_EMPTY', 'START_OVER', 'FIX_WARNINGS')),
  DROP CONSTRAINT ck_seating_suggestion_error_code_value,
  ADD CONSTRAINT ck_seating_suggestion_error_code_value
    CHECK (error_code IN ('NOTHING_TO_SEAT', 'NOTHING_TO_FIX', 'NO_TABLES', 'AI_REFUSED', 'AI_INCOMPLETE',
                          'AI_INVALID_OUTPUT', 'AI_UNAVAILABLE', 'TIMED_OUT', 'INTERNAL_ERROR'));
