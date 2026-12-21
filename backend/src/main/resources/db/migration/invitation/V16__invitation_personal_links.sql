-- V16: invitation — personal RSVP links: "each adult answers separately" (D-106, INV-10…INV-13,
-- RSVP-11…RSVP-13).
-- Design: docs/database/DATABASE_DESIGN.md §4.4a; docs/database/TENANCY_AND_SECURITY.md §2.2,
--         §4.1, §5.3; docs/database/CONCURRENCY.md §0.2 (L2), §5a, §16; docs/architecture/LLD.md
--         §6.10. Version assigned by the orchestrator (MIGRATIONS §3).
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every table and function is granted explicitly.
-- Additive only: personal_links defaults to false, so every existing household keeps its one
-- household link and nothing else.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- invitation.invitation.personal_links: the household's switch "each adult answers separately".
-- Written only under the household invitation's L2 (CONCURRENCY §5a).
-- ---------------------------------------------------------------------------------------------
ALTER TABLE invitation.invitation
  ADD COLUMN personal_links boolean NOT NULL DEFAULT false;

-- ---------------------------------------------------------------------------------------------
-- invitation.personal_invitation (D-106): one adult's own link, answering only for that adult and
-- the plus-ones they bring. Created lazily, the first time the couple reveals, sends or
-- regenerates it, under the household invitation's L2; deleted with its guest, with its household
-- invitation (cascade), when the switch is turned off, or when its guest moves to a household
-- without the switch. The token follows INV-2 exactly: SHA-256 for the lookup, AES-256-GCM
-- (AAD = wedding_id‖id) for "copy link", never the plaintext.
--   * (wedding_id, household_id, guest_id) → guest.guest: the person is in this wedding AND this
--     household (cross-module, key-only, deferrable): the second exception of D-20's kind, the
--     same shape as D-32 (rsvp_response), so a move re-points the row in the same transaction.
--   * (wedding_id, household_id) → invitation.invitation: intra-module, ON DELETE CASCADE, so a
--     deleted household's (or wedding's) invitation takes its personal links with it.
--   * rsvp_version: this link's own form version (RSVP-6 per scope). A personal submission also
--     bumps the household invitation's version; a household submission bumps the version of the
--     personal links whose scope it changed (CONCURRENCY §5a).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE invitation.personal_invitation (
  id                uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id        uuid        NOT NULL,
  household_id      uuid        NOT NULL,
  guest_id          uuid        NOT NULL,
  token_hash        bytea,
  token_ciphertext  bytea,
  token_kid         text,
  token_generation  integer     NOT NULL DEFAULT 1,
  token_issued_at   timestamptz,
  revoked_at        timestamptz,
  delivery_status   text        NOT NULL DEFAULT 'NOT_SENT',
  send_request_id   uuid,
  last_sent_at      timestamptz,
  last_failure_code text,
  first_opened_at   timestamptz,
  last_responded_at timestamptz,
  rsvp_version      bigint      NOT NULL DEFAULT 0,
  anonymized_at     timestamptz,
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_personal_invitation PRIMARY KEY (id),
  CONSTRAINT uq_personal_invitation_wedding_id_id UNIQUE (wedding_id, id),
  -- One personal link per person.
  CONSTRAINT uq_personal_invitation_wedding_guest UNIQUE (wedding_id, guest_id),
  CONSTRAINT uq_personal_invitation_token_hash UNIQUE (token_hash),
  CONSTRAINT fk_personal_invitation_guest_household FOREIGN KEY (wedding_id, household_id, guest_id)
    REFERENCES guest.guest (wedding_id, household_id, id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT fk_personal_invitation_invitation FOREIGN KEY (wedding_id, household_id)
    REFERENCES invitation.invitation (wedding_id, household_id) ON DELETE CASCADE,
  CONSTRAINT ck_personal_invitation_token_hash CHECK (octet_length(token_hash) = 32),
  CONSTRAINT ck_personal_invitation_token_ciphertext CHECK (octet_length(token_ciphertext) = 60),
  CONSTRAINT ck_personal_invitation_token_kid CHECK (char_length(token_kid) BETWEEN 1 AND 32),
  CONSTRAINT ck_personal_invitation_token_generation CHECK (token_generation > 0),
  CONSTRAINT ck_personal_invitation_token_columns
    CHECK ((token_hash IS NULL) = (token_ciphertext IS NULL) AND (token_hash IS NULL) = (token_kid IS NULL)),
  CONSTRAINT ck_personal_invitation_token_while_valid
    CHECK ((token_hash IS NULL) = (revoked_at IS NOT NULL OR anonymized_at IS NOT NULL)),
  CONSTRAINT ck_personal_invitation_delivery_status
    CHECK (delivery_status IN ('NOT_SENT', 'SENDING', 'SENT', 'FAILED')),
  CONSTRAINT ck_personal_invitation_sending_request
    CHECK (delivery_status <> 'SENDING' OR send_request_id IS NOT NULL),
  CONSTRAINT ck_personal_invitation_last_failure_code CHECK (char_length(last_failure_code) <= 64),
  CONSTRAINT ck_personal_invitation_rsvp_version CHECK (rsvp_version >= 0)
);

-- The household's personal links (the invitation list, the switch, moves) and the FK to the
-- household invitation.
CREATE INDEX ix_personal_invitation_wedding_household ON invitation.personal_invitation (wedding_id, household_id);

-- ---------------------------------------------------------------------------------------------
-- invitation.rsvp_submission.personal_guest_id: the history says which personal link answered
-- (NULL = the household link). No FK, like submission_id: the history outlives a deleted guest
-- and is scrubbed or deleted by erasure and retention as before (DATABASE_DESIGN §6).
-- ---------------------------------------------------------------------------------------------
ALTER TABLE invitation.rsvp_submission
  ADD COLUMN personal_guest_id uuid;

-- ---------------------------------------------------------------------------------------------
-- Row-level security (TENANCY §3.2; MIGRATIONS §3: a new tenant table ships with its policy).
-- ---------------------------------------------------------------------------------------------
ALTER TABLE invitation.personal_invitation ENABLE ROW LEVEL SECURITY;
ALTER TABLE invitation.personal_invitation FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON invitation.personal_invitation
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3).
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE ON invitation.personal_invitation TO wf_app;
GRANT SELECT ON invitation.personal_invitation TO wf_readonly;

-- ---------------------------------------------------------------------------------------------
-- TENANCY §4.1: the public lookup of a personal token (RSVP-1, RSVP-7, D-106). As
-- resolve_invitation_token: SECURITY DEFINER (no tenant context exists yet), ids and the
-- generation only, no token material, no PII; the switch, the person's eligibility and the
-- wedding's status are checked by the app after binding.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION invitation.resolve_personal_invitation_token(p_token_hash bytea)
RETURNS TABLE (wedding_id uuid, personal_invitation_id uuid, invitation_id uuid, household_id uuid,
               guest_id uuid, token_generation integer)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT p.wedding_id, p.id, i.id, p.household_id, p.guest_id, p.token_generation
    FROM invitation.personal_invitation p
    JOIN invitation.invitation i ON i.wedding_id = p.wedding_id AND i.household_id = p.household_id
   WHERE pg_catalog.octet_length(p_token_hash) = 32
     AND p.token_hash = p_token_hash
     AND p.revoked_at IS NULL
$$;
ALTER FUNCTION invitation.resolve_personal_invitation_token(bytea) OWNER TO wf_owner;
REVOKE ALL ON FUNCTION invitation.resolve_personal_invitation_token(bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION invitation.resolve_personal_invitation_token(bytea) TO wf_app;
