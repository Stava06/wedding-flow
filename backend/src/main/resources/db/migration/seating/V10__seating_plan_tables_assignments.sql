-- V10: seating — the plan, its tables and the seat assignments (slice 7.8, manual seating).
-- Design: docs/database/DATABASE_DESIGN.md §4.5 (tables, keys, indexes); docs/database/
--         TENANCY_AND_SECURITY.md §2 (composite FKs, SEAT-6), §5.3 (grants); docs/database/
--         CONCURRENCY.md §0.2 (L6 table, L7 assignment), §2, §3, §4, §6, §7, §13; D-15, D-19, D-20,
--         D-46. Version assigned by the orchestrator (MIGRATIONS §3): seating is V10 and row-level
--         security for every table, seating included, moves to V11.
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every table is granted explicitly below
-- (TENANCY §5.2), and the closed-world catalog test fails on any drift.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- seating.seating_plan (SEAT-1, A-07): one per wedding in the MVP, created lazily with the first
-- table. The wedding FK crosses modules: DEFERRABLE INITIALLY DEFERRED, NO ACTION (D-20); the
-- seating module deletes its own rows on WeddingDeleted.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE seating.seating_plan (
  id         uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id uuid        NOT NULL,
  name       text        NOT NULL DEFAULT 'Main',
  version    bigint      NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_seating_plan PRIMARY KEY (id),
  CONSTRAINT uq_seating_plan_wedding_id_id UNIQUE (wedding_id, id),
  -- SEAT-1: one plan per wedding (dropped when Phase 8 adds plan versions).
  CONSTRAINT uq_seating_plan_wedding UNIQUE (wedding_id),
  CONSTRAINT fk_seating_plan_wedding FOREIGN KEY (wedding_id)
    REFERENCES wedding.wedding (id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_seating_plan_name CHECK (char_length(name) BETWEEN 1 AND 100)
);

-- ---------------------------------------------------------------------------------------------
-- seating.seating_table (SEAT-2, SEAT-5, SEAT-8). No seats_taken counter: capacity is checked by
-- counting under this row's L6 lock (CONCURRENCY §2). (wedding_id, plan_id, id) is the target of
-- the assignment's FK, so an assignment's table is in the same plan and wedding.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE seating.seating_table (
  id         uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id uuid        NOT NULL,
  plan_id    uuid        NOT NULL,
  name       text        NOT NULL,
  capacity   smallint    NOT NULL,
  shape      text        NOT NULL DEFAULT 'ROUND',
  pos_x      integer     NOT NULL DEFAULT 0,
  pos_y      integer     NOT NULL DEFAULT 0,
  version    bigint      NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_seating_table PRIMARY KEY (id),
  CONSTRAINT uq_seating_table_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT uq_seating_table_wedding_plan_id UNIQUE (wedding_id, plan_id, id),
  CONSTRAINT fk_seating_table_plan FOREIGN KEY (wedding_id, plan_id)
    REFERENCES seating.seating_plan (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT ck_seating_table_name CHECK (char_length(name) BETWEEN 1 AND 50),
  CONSTRAINT ck_seating_table_capacity CHECK (capacity BETWEEN 1 AND 30),
  CONSTRAINT ck_seating_table_shape CHECK (shape IN ('ROUND', 'RECT')),
  CONSTRAINT ck_seating_table_pos_x CHECK (pos_x BETWEEN -100000 AND 100000),
  CONSTRAINT ck_seating_table_pos_y CHECK (pos_y BETWEEN -100000 AND 100000)
);

-- D-46: table names are unique per plan, case-insensitively (→ 409 name-taken).
CREATE UNIQUE INDEX uq_seating_table_name ON seating.seating_table (wedding_id, plan_id, lower(name));

-- ---------------------------------------------------------------------------------------------
-- seating.seat_assignment (SEAT-4…7, D-15, D-19, GST-9). takes_seat is the guest's needs_seat,
-- written under the lock protocol (CONCURRENCY §2, §13), because seating may not read
-- guest.guest. The guest FK crosses modules (SEAT-6): DEFERRABLE INITIALLY DEFERRED, NO ACTION
-- (D-20); the GuestDeleted listener deletes the row first (CONCURRENCY §7). Deleting a table
-- cascades to its assignments (intra-module leaf rows): the guests become unseated.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE seating.seat_assignment (
  id                  uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id          uuid        NOT NULL,
  plan_id             uuid        NOT NULL,
  table_id            uuid        NOT NULL,
  guest_id            uuid        NOT NULL,
  takes_seat          boolean     NOT NULL,
  needs_attention     boolean     NOT NULL DEFAULT false,
  attention_reason    text,
  attention_since     timestamptz,
  assigned_by_user_id uuid        NOT NULL,
  assigned_at         timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_seat_assignment PRIMARY KEY (id),
  CONSTRAINT uq_seat_assignment_wedding_id_id UNIQUE (wedding_id, id),
  -- SEAT-4: one seat per guest per plan (→ 409 guest-already-seated).
  CONSTRAINT uq_seat_assignment_plan_guest UNIQUE (plan_id, guest_id),
  CONSTRAINT fk_seat_assignment_table FOREIGN KEY (wedding_id, plan_id, table_id)
    REFERENCES seating.seating_table (wedding_id, plan_id, id) ON DELETE CASCADE,
  CONSTRAINT fk_seat_assignment_guest FOREIGN KEY (wedding_id, guest_id)
    REFERENCES guest.guest (wedding_id, id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_seat_assignment_attention_reason CHECK (attention_reason IN ('DECLINED')),
  CONSTRAINT ck_seat_assignment_attention_reason_flag CHECK (needs_attention = (attention_reason IS NOT NULL)),
  CONSTRAINT ck_seat_assignment_attention_since_flag CHECK (needs_attention = (attention_since IS NOT NULL))
);

-- The capacity count under L6: count(*) FILTER (WHERE takes_seat) WHERE table_id = ?.
CREATE INDEX ix_seat_assignment_table ON seating.seat_assignment (table_id) INCLUDE (takes_seat);
-- The guest FK, GuestDeleted, the D-15 reconciliation and the guest-list facet.
CREATE INDEX ix_seat_assignment_wedding_guest ON seating.seat_assignment (wedding_id, guest_id);
-- The attention list and count (SEAT-7, DSH-4).
CREATE INDEX ix_seat_assignment_wedding_attention ON seating.seat_assignment (wedding_id) WHERE needs_attention;

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3).
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE ON seating.seating_plan, seating.seating_table, seating.seat_assignment
  TO wf_app;
GRANT SELECT ON seating.seating_plan, seating.seating_table, seating.seat_assignment TO wf_readonly;
