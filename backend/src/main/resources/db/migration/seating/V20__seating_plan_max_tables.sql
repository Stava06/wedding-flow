-- V20: the hall's table limit (D-118, SEAT-33). An optional per-plan cap on the number of tables,
-- set in the venue setup. NULL = no hall limit: the plan cap of 150 tables (SEAT-11) still holds.
-- Design: docs/database/DATABASE_DESIGN.md §4.5; docs/database/CONCURRENCY.md §4b (the count is
--         checked under the plan's L5a lock). Version assigned by the orchestrator (MIGRATIONS §3).
-- No new table: the column inherits seating_plan's V11 RLS policy and grants. No backfill.
-- Lowering the limit below the plan's table count is refused by the application under L5a
-- (409 hall-table-limit-below-tables); a CHECK can't see the other table's rows.

SET lock_timeout = '5s';

ALTER TABLE seating.seating_plan
  ADD COLUMN max_tables smallint,
  ADD CONSTRAINT ck_seating_plan_max_tables CHECK (max_tables BETWEEN 1 AND 150);
