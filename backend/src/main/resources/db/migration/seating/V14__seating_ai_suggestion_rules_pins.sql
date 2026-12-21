-- V14: the AI seating suggestion (SEAT-18…22, D-101…D-104): the couple's seating rules and pins
-- (hard constraints), the free-text instructions for the AI, and the suggestion drafts.
-- Design: docs/database/DATABASE_DESIGN.md §4.5; docs/database/CONCURRENCY.md §4d (apply);
--         docs/database/TENANCY_AND_SECURITY.md §3.2, §5.3. Version assigned by the orchestrator
--         (MIGRATIONS §3).
-- Runs as wf_owner. Every new table is wedding-owned: composite (wedding_id, id) key, FKs through
-- the plan, ENABLE + FORCE row-level security with the wedding_isolation policy, explicit grants.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- seating.seating_plan: the couple's free-text instructions for the AI (D-104 c). Read only by
-- the suggestion; never a hard constraint. NULL = none. Couple-authored text that is sent to the
-- Claude API (D-102, THREAT_MODEL §8.6): the UI tells couples not to put personal details here.
-- ---------------------------------------------------------------------------------------------
ALTER TABLE seating.seating_plan
  ADD COLUMN suggestion_instructions text,
  ADD CONSTRAINT ck_seating_plan_suggestion_instructions
    CHECK (char_length(suggestion_instructions) BETWEEN 1 AND 2000);

-- ---------------------------------------------------------------------------------------------
-- seating.seating_rule (D-104 a): TOGETHER or APART between two subjects, each a guest, a
-- household or a tag. A hard constraint for the suggestion's checker. The subject ids point into
-- the guest module, so there is no FK (module rule, DATABASE_DESIGN §4.5, like group_tag_id):
-- the GuestDeleted listener deletes a deleted guest's rules, and a rule whose household or tag is
-- gone is ignored when read. The pair is stored in a canonical order (a < b), so one unique
-- constraint gives one rule per pair whatever its kind (→ 409 seating-rule-exists).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE seating.seating_rule (
  id                 uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id         uuid        NOT NULL,
  plan_id            uuid        NOT NULL,
  kind               text        NOT NULL,
  subject_a_type     text        NOT NULL,
  subject_a_id       uuid        NOT NULL,
  subject_b_type     text        NOT NULL,
  subject_b_id       uuid        NOT NULL,
  created_by_user_id uuid        NOT NULL,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_seating_rule PRIMARY KEY (id),
  CONSTRAINT uq_seating_rule_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT uq_seating_rule_pair UNIQUE (wedding_id, plan_id, subject_a_type, subject_a_id, subject_b_type,
                                          subject_b_id),
  CONSTRAINT fk_seating_rule_plan FOREIGN KEY (wedding_id, plan_id)
    REFERENCES seating.seating_plan (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT ck_seating_rule_kind CHECK (kind IN ('TOGETHER', 'APART')),
  CONSTRAINT ck_seating_rule_subject_a_type CHECK (subject_a_type IN ('GUEST', 'HOUSEHOLD', 'TAG')),
  CONSTRAINT ck_seating_rule_subject_b_type CHECK (subject_b_type IN ('GUEST', 'HOUSEHOLD', 'TAG')),
  CONSTRAINT ck_seating_rule_pair_order CHECK ((subject_a_type, subject_a_id) < (subject_b_type, subject_b_id))
);

-- ---------------------------------------------------------------------------------------------
-- seating.seating_pin (D-104 b): a subject must sit at one table, or near one venue item of the
-- floor map. Exactly one target. The targets are seating rows, so they have real FKs and the pin
-- goes with them (deleting the table or the item deletes the pin). One pin per subject
-- (→ 409 seating-rule-exists).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE seating.seating_pin (
  id                 uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id         uuid        NOT NULL,
  plan_id            uuid        NOT NULL,
  subject_type       text        NOT NULL,
  subject_id         uuid        NOT NULL,
  table_id           uuid,
  venue_item_id      uuid,
  created_by_user_id uuid        NOT NULL,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_seating_pin PRIMARY KEY (id),
  CONSTRAINT uq_seating_pin_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT uq_seating_pin_subject UNIQUE (wedding_id, plan_id, subject_type, subject_id),
  CONSTRAINT fk_seating_pin_plan FOREIGN KEY (wedding_id, plan_id)
    REFERENCES seating.seating_plan (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT fk_seating_pin_table FOREIGN KEY (wedding_id, plan_id, table_id)
    REFERENCES seating.seating_table (wedding_id, plan_id, id) ON DELETE CASCADE,
  CONSTRAINT fk_seating_pin_venue_item FOREIGN KEY (wedding_id, venue_item_id)
    REFERENCES seating.venue_item (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT ck_seating_pin_subject_type CHECK (subject_type IN ('GUEST', 'HOUSEHOLD', 'TAG')),
  CONSTRAINT ck_seating_pin_one_target CHECK (num_nonnulls(table_id, venue_item_id) = 1)
);

-- The FKs' cascades from a deleted table or venue item.
CREATE INDEX ix_seating_pin_table ON seating.seating_pin (table_id) WHERE table_id IS NOT NULL;
CREATE INDEX ix_seating_pin_venue_item ON seating.seating_pin (venue_item_id) WHERE venue_item_id IS NOT NULL;

-- ---------------------------------------------------------------------------------------------
-- seating.seating_suggestion (D-101, D-103): one AI suggestion run and its draft.
--   status       PENDING → RUNNING → READY | FAILED; READY → APPLIED. Discarding deletes the row
--                (also while it runs: the worker's final conditional UPDATE then finds nothing).
--   mode         FILL_EMPTY keeps every seated guest; START_OVER re-plans everyone (D-103).
--   base_revision  sha-256 (hex) of the plan's seating state the draft was built on: the tables'
--                ids and capacities and every assignment. Apply compares it under its locks
--                (CONCURRENCY §4d).
--   result       the checked draft with real ids, never aliases or names:
--                {"assignments":[{"guestId","tableId"}], "unplaced":[{"guestId","reason","note"}],
--                 "tableNotes":[{"tableId","note"}]}. No PII: ids, reason codes, and the AI's
--                notes, which never see a name (D-102).
--   error_code   why it FAILED (closed list, PROBLEM_TYPES §6a).
--   input_tokens, output_tokens  the Claude API usage, for cost tracking.
-- At most one PENDING or RUNNING suggestion per wedding (→ 409 suggestion-in-progress); a run
-- older than the stale threshold is failed by the next create (LLD §3.5).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE seating.seating_suggestion (
  id                 uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id         uuid        NOT NULL,
  plan_id            uuid        NOT NULL,
  status             text        NOT NULL DEFAULT 'PENDING',
  mode               text        NOT NULL,
  base_revision      text,
  result             jsonb,
  summary            text,
  error_code         text,
  input_tokens       integer,
  output_tokens      integer,
  created_by_user_id uuid        NOT NULL,
  applied_by_user_id uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  started_at         timestamptz,
  finished_at        timestamptz,
  applied_at         timestamptz,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_seating_suggestion PRIMARY KEY (id),
  CONSTRAINT uq_seating_suggestion_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT fk_seating_suggestion_plan FOREIGN KEY (wedding_id, plan_id)
    REFERENCES seating.seating_plan (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT ck_seating_suggestion_status CHECK (status IN ('PENDING', 'RUNNING', 'READY', 'FAILED', 'APPLIED')),
  CONSTRAINT ck_seating_suggestion_mode CHECK (mode IN ('FILL_EMPTY', 'START_OVER')),
  CONSTRAINT ck_seating_suggestion_base_revision CHECK (base_revision ~ '^[0-9a-f]{64}$'),
  CONSTRAINT ck_seating_suggestion_result CHECK ((status IN ('READY', 'APPLIED')) = (result IS NOT NULL)),
  CONSTRAINT ck_seating_suggestion_result_object CHECK (jsonb_typeof(result) = 'object'),
  CONSTRAINT ck_seating_suggestion_summary CHECK (char_length(summary) <= 2000),
  CONSTRAINT ck_seating_suggestion_error_code CHECK ((status = 'FAILED') = (error_code IS NOT NULL)),
  CONSTRAINT ck_seating_suggestion_error_code_value CHECK (error_code IN ('NOTHING_TO_SEAT', 'NO_TABLES',
    'AI_REFUSED', 'AI_INCOMPLETE', 'AI_INVALID_OUTPUT', 'AI_UNAVAILABLE', 'TIMED_OUT', 'INTERNAL_ERROR')),
  CONSTRAINT ck_seating_suggestion_applied CHECK ((status = 'APPLIED') = (applied_at IS NOT NULL)
                                                  AND (applied_at IS NULL) = (applied_by_user_id IS NULL)),
  CONSTRAINT ck_seating_suggestion_tokens CHECK (input_tokens >= 0 AND output_tokens >= 0)
);

-- D-103 cost limit: one PENDING or RUNNING suggestion per wedding (→ 409 suggestion-in-progress).
CREATE UNIQUE INDEX uq_seating_suggestion_active ON seating.seating_suggestion (wedding_id)
  WHERE status IN ('PENDING', 'RUNNING');
-- The list (newest first) and the per-wedding retention delete.
CREATE INDEX ix_seating_suggestion_wedding_created ON seating.seating_suggestion (wedding_id, created_at);

-- TENANCY §3.2: every new wedding-owned table ships with its policy (V11 rule, T5).
ALTER TABLE seating.seating_rule ENABLE ROW LEVEL SECURITY;
ALTER TABLE seating.seating_rule FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON seating.seating_rule
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE seating.seating_pin ENABLE ROW LEVEL SECURITY;
ALTER TABLE seating.seating_pin FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON seating.seating_pin
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE seating.seating_suggestion ENABLE ROW LEVEL SECURITY;
ALTER TABLE seating.seating_suggestion FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON seating.seating_suggestion
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

-- TENANCY §5.3.
GRANT SELECT, INSERT, UPDATE, DELETE ON seating.seating_rule, seating.seating_pin, seating.seating_suggestion
  TO wf_app;
GRANT SELECT ON seating.seating_rule, seating.seating_pin, seating.seating_suggestion TO wf_readonly;
