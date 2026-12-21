-- V13: seating v2 — table numbers, automatic names, the plan's default table size, the couple's
-- table and venue items on the floor map (D-95…D-99, SEAT-11…SEAT-17).
-- Design: docs/database/DATABASE_DESIGN.md §4.5; docs/database/CONCURRENCY.md §0.2 (L5a plan),
--         §4a (create from a group), §4b (numbering); docs/database/TENANCY_AND_SECURITY.md §3.2,
--         §5.3. Version assigned by the orchestrator (MIGRATIONS §3).
-- Runs as wf_owner (BYPASSRLS), so the number backfill below sees every wedding's rows.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- seating.seating_plan: the default table size (D-95). Used by the guest-count suggestion, the
-- table inventory's default row and "create a table from a group" (D-96).
-- ---------------------------------------------------------------------------------------------
ALTER TABLE seating.seating_plan
  ADD COLUMN default_table_capacity smallint NOT NULL DEFAULT 10,
  ADD CONSTRAINT ck_seating_plan_default_table_capacity CHECK (default_table_capacity BETWEEN 1 AND 30);

-- ---------------------------------------------------------------------------------------------
-- seating.seating_table
--   number        D-98: unique per plan, the table's identity on the chart; backfilled per plan
--                 in id order (UUIDv7, so creation order).
--   name          D-97: now nullable. NULL = automatic (named at read time after the groups
--                 seated there); a value = the couple's custom name, kept until reset to NULL.
--                 Names need not be unique any more: D-46's index is dropped.
--   couple_table  D-99: the couple's table is a real table (guests can sit at it), flagged;
--                 at most one per plan.
--   group_tag_id, group_index
--                 D-96/D-97: a table created from a tag remembers the tag (and its index when
--                 the group was split: "School friends 2"), so the automatic name can call the
--                 tag's guests by the tag's current name. No FK: guest.tag belongs to another
--                 module and a deleted tag must not block or cascade here; an id with no tag is
--                 ignored when the name is computed.
-- ---------------------------------------------------------------------------------------------
ALTER TABLE seating.seating_table
  ADD COLUMN number       integer,
  ADD COLUMN couple_table boolean NOT NULL DEFAULT false,
  ADD COLUMN group_tag_id uuid,
  ADD COLUMN group_index  smallint;

UPDATE seating.seating_table t
   SET number = n.rn
  FROM (SELECT id, row_number() OVER (PARTITION BY wedding_id, plan_id ORDER BY id) AS rn
          FROM seating.seating_table) n
 WHERE t.id = n.id;

ALTER TABLE seating.seating_table
  ALTER COLUMN number SET NOT NULL,
  ALTER COLUMN name DROP NOT NULL,
  ADD CONSTRAINT ck_seating_table_number CHECK (number BETWEEN 1 AND 9999),
  ADD CONSTRAINT ck_seating_table_group_index CHECK (group_index BETWEEN 1 AND 999),
  ADD CONSTRAINT ck_seating_table_group_index_tag CHECK (group_index IS NULL OR group_tag_id IS NOT NULL),
  -- D-98 (→ 409 table-number-taken). DEFERRABLE INITIALLY IMMEDIATE: still checked per
  -- statement, but at the end of the statement, so "renumber by position" can permute numbers
  -- in one UPDATE (a plain unique index checks row by row and fails on a swap).
  ADD CONSTRAINT uq_seating_table_number UNIQUE (wedding_id, plan_id, number) DEFERRABLE INITIALLY IMMEDIATE;

-- D-97: numbers are the unique identity; names are labels and may repeat (supersedes D-46).
DROP INDEX seating.uq_seating_table_name;

-- D-99: at most one couple's table per plan (→ 409 couple-table-exists).
CREATE UNIQUE INDEX uq_seating_table_couple ON seating.seating_table (wedding_id, plan_id) WHERE couple_table;

-- ---------------------------------------------------------------------------------------------
-- seating.venue_item (D-99, SEAT-16): fixed items of the hall on the floor map. Leaf rows of the
-- plan: deleting the plan (wedding deletion) cascades. Versioned like seating_table (ADR-005 §4).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE seating.venue_item (
  id         uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id uuid        NOT NULL,
  plan_id    uuid        NOT NULL,
  kind       text        NOT NULL,
  label      text,
  pos_x      integer     NOT NULL DEFAULT 0,
  pos_y      integer     NOT NULL DEFAULT 0,
  width      integer     NOT NULL,
  height     integer     NOT NULL,
  version    bigint      NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_venue_item PRIMARY KEY (id),
  CONSTRAINT uq_venue_item_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT fk_venue_item_plan FOREIGN KEY (wedding_id, plan_id)
    REFERENCES seating.seating_plan (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT ck_venue_item_kind CHECK (kind IN ('DANCE_FLOOR', 'STAGE', 'BAR', 'ENTRANCE')),
  CONSTRAINT ck_venue_item_label CHECK (char_length(label) BETWEEN 1 AND 50),
  CONSTRAINT ck_venue_item_pos_x CHECK (pos_x BETWEEN -100000 AND 100000),
  CONSTRAINT ck_venue_item_pos_y CHECK (pos_y BETWEEN -100000 AND 100000),
  CONSTRAINT ck_venue_item_width CHECK (width BETWEEN 10 AND 5000),
  CONSTRAINT ck_venue_item_height CHECK (height BETWEEN 10 AND 5000)
);

-- The plan FK (cascade) and the canvas read.
CREATE INDEX ix_venue_item_wedding_plan ON seating.venue_item (wedding_id, plan_id);

-- TENANCY §3.2: every new wedding-owned table ships with its policy (V11 rule, T5).
ALTER TABLE seating.venue_item ENABLE ROW LEVEL SECURITY;
ALTER TABLE seating.venue_item FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON seating.venue_item
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

-- TENANCY §5.3.
GRANT SELECT, INSERT, UPDATE, DELETE ON seating.venue_item TO wf_app;
GRANT SELECT ON seating.venue_item TO wf_readonly;
