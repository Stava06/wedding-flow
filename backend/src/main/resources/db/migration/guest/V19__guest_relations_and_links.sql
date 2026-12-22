-- V19: guest — side, relation and closeness per guest, owner-defined relation types, and
-- guest-to-guest links (D-116; PRD GST-10…GST-12, SEAT-29…SEAT-32).
-- Design: docs/database/DATABASE_DESIGN.md §4.3 (guest.guest, guest.relation_type, guest.guest_link);
--         docs/database/TENANCY_AND_SECURITY.md §2, §3.2, §5.3; docs/database/CONCURRENCY.md §7a;
--         docs/architecture/LLD.md §6.11. Version assigned by the orchestrator (MIGRATIONS §3).
-- Runs as wf_owner. Additive only: every existing guest gets no side, no relation and no
-- closeness (all NULL, "not set"), which is exactly how the seating helpers treated them before.
-- New tables ship with RLS (ENABLE + FORCE + the wedding policy) and explicit grants (V11 rule).

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- guest.relation_type (D-116): the couple's own relation types per wedding ("Army", "Neighbours"),
-- beyond the built-in FAMILY / FRIENDS / WORK / OTHER. Each has a category, one of the built-in
-- four, so the seating helpers know an "Army" guest is a friend (category FRIENDS). Names are
-- unique per wedding case-insensitively (uq_relation_type_name → 409 name-taken) and may not be a
-- built-in code (checked in Java, so the CSV relation column stays unambiguous). Names are
-- couple-authored labels and may contain names: sent to the AI as written, like tag names (D-102).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE guest.relation_type (
  id         uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id uuid        NOT NULL,
  name       text        NOT NULL,
  category   text        NOT NULL,
  version    bigint      NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_relation_type PRIMARY KEY (id),
  CONSTRAINT uq_relation_type_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT fk_relation_type_wedding FOREIGN KEY (wedding_id)
    REFERENCES wedding.wedding (id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_relation_type_name CHECK (char_length(name) BETWEEN 1 AND 50),
  CONSTRAINT ck_relation_type_category CHECK (category IN ('FAMILY', 'FRIENDS', 'WORK', 'OTHER'))
);

CREATE UNIQUE INDEX uq_relation_type_name ON guest.relation_type (wedding_id, lower(name));

-- ---------------------------------------------------------------------------------------------
-- guest.guest
--   side              BRIDE / GROOM / BOTH; NULL = not set. A solo guest (D-112) may be BOTH.
--   relation          a built-in relation; NULL when not set or when relation_type_id is set.
--   relation_type_id  an owner-defined relation type of the same wedding (composite FK). At most
--                     one of relation and relation_type_id is set; the guest's effective category
--                     is coalesce(relation, relation_type.category). Deleting a type first turns
--                     its guests into the type's built-in category (GuestRelationSql.deleteRelationType);
--                     the FK's SET NULL (relation_type_id) is only the backstop for a race.
--   closeness         IMMEDIATE / EXTENDED / ACQUAINTANCE; NULL = not set.
-- ---------------------------------------------------------------------------------------------
ALTER TABLE guest.guest
  ADD COLUMN side             text,
  ADD COLUMN relation         text,
  ADD COLUMN relation_type_id uuid,
  ADD COLUMN closeness        text,
  ADD CONSTRAINT ck_guest_side CHECK (side IN ('BRIDE', 'GROOM', 'BOTH')),
  ADD CONSTRAINT ck_guest_relation CHECK (relation IN ('FAMILY', 'FRIENDS', 'WORK', 'OTHER')),
  ADD CONSTRAINT ck_guest_relation_one CHECK (relation IS NULL OR relation_type_id IS NULL),
  ADD CONSTRAINT ck_guest_closeness CHECK (closeness IN ('IMMEDIATE', 'EXTENDED', 'ACQUAINTANCE')),
  ADD CONSTRAINT fk_guest_relation_type FOREIGN KEY (wedding_id, relation_type_id)
    REFERENCES guest.relation_type (wedding_id, id) ON DELETE SET NULL (relation_type_id);

-- The FK's referencing side (a type's deletion finds its guests) and the relation filter.
CREATE INDEX ix_guest_wedding_relation_type ON guest.guest (wedding_id, relation_type_id)
  WHERE relation_type_id IS NOT NULL;

-- ---------------------------------------------------------------------------------------------
-- guest.guest_link (D-116): two guests of the same wedding the couple linked ("Dana is Avi's
-- cousin"), with an optional label. Symmetric: stored once, the lower id first (ck_guest_link_order
-- also forbids a self-link), unique per pair (uq_guest_link_pair → 409 conflict LINK_EXISTS).
-- Pure link rows that no other module references: they cascade with either guest (intra-module),
-- and an erasure or the retention anonymization deletes them (the label is couple-authored text).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE guest.guest_link (
  id          uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id  uuid        NOT NULL,
  guest_a_id  uuid        NOT NULL,
  guest_b_id  uuid        NOT NULL,
  label       text,
  version     bigint      NOT NULL DEFAULT 0,
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_guest_link PRIMARY KEY (id),
  CONSTRAINT uq_guest_link_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT uq_guest_link_pair UNIQUE (wedding_id, guest_a_id, guest_b_id),
  CONSTRAINT fk_guest_link_guest_a FOREIGN KEY (wedding_id, guest_a_id)
    REFERENCES guest.guest (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT fk_guest_link_guest_b FOREIGN KEY (wedding_id, guest_b_id)
    REFERENCES guest.guest (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT ck_guest_link_order CHECK (guest_a_id < guest_b_id),
  CONSTRAINT ck_guest_link_label CHECK (char_length(label) BETWEEN 1 AND 50)
);

-- The second guest's side of the pair (uq_guest_link_pair serves the first): "the links of this
-- guest" and the cascade from a deleted guest.
CREATE INDEX ix_guest_link_wedding_guest_b ON guest.guest_link (wedding_id, guest_b_id);

-- ---------------------------------------------------------------------------------------------
-- Row-level security (TENANCY §3.2): wedding-owned tables, the context wedding only.
-- ---------------------------------------------------------------------------------------------
ALTER TABLE guest.relation_type ENABLE ROW LEVEL SECURITY;
ALTER TABLE guest.relation_type FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON guest.relation_type
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE guest.guest_link ENABLE ROW LEVEL SECURITY;
ALTER TABLE guest.guest_link FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON guest.guest_link
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3). guest_link gets UPDATE: its label is editable (versioned).
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE ON guest.relation_type, guest.guest_link TO wf_app;
GRANT SELECT ON guest.relation_type, guest.guest_link TO wf_readonly;
