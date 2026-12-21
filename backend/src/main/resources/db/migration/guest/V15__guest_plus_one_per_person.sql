-- V15: guest — the plus-one allowance per person and the plus-one's bringer (D-106, GST-2, RSVP-4).
-- Design: docs/database/DATABASE_DESIGN.md §4.3 (guest.guest), §4.4a (personal links);
--         docs/database/CONCURRENCY.md §7 (moves and deletions with plus-ones), §5a;
--         docs/architecture/LLD.md §6.10. Version assigned by the orchestrator (MIGRATIONS §3).
-- Runs as wf_owner. Additive only: existing rows get allowance 0 and no bringer, so every existing
-- household keeps exactly the behaviour it had (household.plus_one_allowance stays the
-- household-link pool, D-106 as built).

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- guest.guest
--   plus_one_allowance   D-106: how many plus-ones this person may bring ("Dana +1"). Only an
--                        adult who isn't a plus-one may have one. Used by the person's personal
--                        link and by the household link alike.
--   brought_by_guest_id  D-106: the member who brought this plus-one. NULL = a household-pool
--                        plus-one (the pre-D-106 kind) or not a plus-one at all. The FK keeps the
--                        bringer in the same wedding AND the same household (intra-module, like
--                        D-32's shape), so a move of the bringer must move its plus-ones in the
--                        same statement, and a deletion of the bringer must first detach them
--                        (GuestSql.detachPlusOnes: they become MANUAL guests, as D-38 does).
-- ---------------------------------------------------------------------------------------------
ALTER TABLE guest.guest
  ADD COLUMN plus_one_allowance  smallint NOT NULL DEFAULT 0,
  ADD COLUMN brought_by_guest_id uuid,
  ADD CONSTRAINT ck_guest_plus_one_allowance CHECK (plus_one_allowance BETWEEN 0 AND 10),
  ADD CONSTRAINT ck_guest_plus_one_allowance_adult
    CHECK (plus_one_allowance = 0 OR (age_group = 'ADULT' AND origin <> 'PLUS_ONE')),
  ADD CONSTRAINT ck_guest_brought_by_plus_one CHECK (brought_by_guest_id IS NULL OR origin = 'PLUS_ONE'),
  ADD CONSTRAINT ck_guest_brought_by_not_self CHECK (brought_by_guest_id <> id),
  ADD CONSTRAINT fk_guest_brought_by FOREIGN KEY (wedding_id, household_id, brought_by_guest_id)
    REFERENCES guest.guest (wedding_id, household_id, id) ON DELETE NO ACTION;

-- The FK's referencing side (deletions and moves of a bringer look up its plus-ones) and
-- "the plus-ones of this member" on the RSVP form.
CREATE INDEX ix_guest_wedding_brought_by ON guest.guest (wedding_id, brought_by_guest_id)
  WHERE brought_by_guest_id IS NOT NULL;
