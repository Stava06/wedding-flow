-- V16: rotation of tables and venue items on the floor map (D-108, SEAT-16/17).
-- Design: docs/database/DATABASE_DESIGN.md §4.5. Version assigned by the orchestrator
-- (MIGRATIONS §3; V14 and V15 are taken by other slices).
--
-- rotation: degrees clockwise about the shape's centre, 0–359, a whole number. The SPA rotates in
-- 15° steps but any whole angle is valid (the couple can type one). Stored for every shape: a
-- round table keeps its angle (the SPA draws it unrotated), so switching a table to RECT and back
-- does not lose it. The position (pos_x, pos_y) is still the unrotated shape's top-left corner.
--
-- ADD COLUMN with a constant DEFAULT and a CHECK is a metadata-only change on PostgreSQL 11+ plus
-- one validating scan; both tables hold at most a few hundred rows per wedding. The existing
-- wedding_isolation RLS policies are row policies, so they cover the new columns unchanged, and
-- the table-level grants (TENANCY §5.3) already include them.

SET lock_timeout = '5s';

ALTER TABLE seating.seating_table
  ADD COLUMN rotation smallint NOT NULL DEFAULT 0,
  ADD CONSTRAINT ck_seating_table_rotation CHECK (rotation BETWEEN 0 AND 359);

ALTER TABLE seating.venue_item
  ADD COLUMN rotation smallint NOT NULL DEFAULT 0,
  ADD CONSTRAINT ck_venue_item_rotation CHECK (rotation BETWEEN 0 AND 359);
