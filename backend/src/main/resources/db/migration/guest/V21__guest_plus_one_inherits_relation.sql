-- V21: guest — plus-ones inherit their host's relation (D-122; PRD GST-16), a one-time backfill.
-- Design: docs/database/MIGRATIONS_AND_ENVIRONMENTS.md §3 (V21 row); docs/database/CONCURRENCY.md §7a.
-- Version assigned by the orchestrator (MIGRATIONS §3).
-- Runs as wf_owner (BYPASSRLS), so it sees every wedding; each row is still matched to its host
-- within the same wedding only (h.wedding_id = p.wedding_id), and the copied relation_type_id is
-- the host's, which the composite FK (wedding_id, relation_type_id) already ties to that wedding.
-- Data only, no schema change, nothing deleted. Since D-122 the application copies the host's
-- values when a plus-one is created and whenever the host's values change; this backfills the
-- plus-ones created before that:
--   a plus-one with a host (brought_by_guest_id), not erased, whose side, relation, relation type
--   and closeness are all empty, gets all four from its host, when the host has at least one set.
-- A plus-one with any value of its own is left alone (the couple set it), as is a household-pool
-- plus-one (no host). Idempotent: a second run matches no row (the copied plus-ones are no longer
-- all empty, and the rest still don't qualify). Versions move, as for any edit, so a form open on
-- an old version gets 409 stale-version instead of overwriting the copied values.

SET lock_timeout = '5s';

UPDATE guest.guest p
   SET side             = h.side,
       relation         = h.relation,
       relation_type_id = h.relation_type_id,
       closeness        = h.closeness,
       version          = p.version + 1,
       updated_at       = now()
  FROM guest.guest h
 WHERE h.wedding_id = p.wedding_id
   AND h.id = p.brought_by_guest_id
   AND p.brought_by_guest_id IS NOT NULL
   AND p.anonymized_at IS NULL
   AND p.side IS NULL AND p.relation IS NULL AND p.relation_type_id IS NULL AND p.closeness IS NULL
   AND (h.side IS NOT NULL OR h.relation IS NOT NULL OR h.relation_type_id IS NOT NULL
        OR h.closeness IS NOT NULL);
