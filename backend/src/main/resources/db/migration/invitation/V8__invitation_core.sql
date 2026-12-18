-- V8: invitation — one invitation per household, with its token and delivery state (slice 7.3).
-- Design: docs/database/DATABASE_DESIGN.md §4.4 (invitation.invitation, token encoding, INV-3
--         state facts); docs/database/TENANCY_AND_SECURITY.md §4.1 (resolve_invitation_token), §5.3
--         (grants); docs/database/CONCURRENCY.md §0.2 (L2), §8, §16; D-07, D-14, D-20, D-34 (the
--         table and its HouseholdCreated listener ship with slice 7.3; sending, reveal and
--         regenerate with 7.4). Version assigned by the orchestrator (MIGRATIONS §3).
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every table and function is granted explicitly.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- invitation.invitation (INV-1…7, RSVP-6, D-07, D-14). Created in the household's transaction by
-- the HouseholdCreated listener with a fresh token (INV-1); the token is never stored in
-- plaintext: token_hash = SHA-256(raw 32 bytes) for the lookup, token_ciphertext = nonce ‖
-- AES-256-GCM(raw, AAD = wedding_id‖id) ‖ tag (60 bytes) for the copyable link, token_kid names
-- the key. The household FK crosses modules: DEFERRABLE INITIALLY DEFERRED, NO ACTION (D-20); the
-- invitation is deleted by its own module's HouseholdDeleted listener (D-35).
-- Delivery and RSVP facts are separate columns written by different flows (DATABASE_DESIGN §4.4).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE invitation.invitation (
  id                uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id        uuid        NOT NULL,
  household_id      uuid        NOT NULL,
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
  CONSTRAINT pk_invitation PRIMARY KEY (id),
  CONSTRAINT uq_invitation_wedding_id_id UNIQUE (wedding_id, id),
  -- INV-1, D-07: exactly one invitation per household. Also the lookup by household (RSVP,
  -- HouseholdDeleted, GuestHouseholdChanged) and the target of rsvp_response's FK (planned V9).
  CONSTRAINT uq_invitation_wedding_household UNIQUE (wedding_id, household_id),
  -- The public lookup (through resolve_invitation_token only). 256-bit random tokens: a
  -- collision is no practical oracle (TENANCY §2.3).
  CONSTRAINT uq_invitation_token_hash UNIQUE (token_hash),
  CONSTRAINT fk_invitation_household FOREIGN KEY (wedding_id, household_id)
    REFERENCES guest.household (wedding_id, id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_invitation_token_hash CHECK (octet_length(token_hash) = 32),
  CONSTRAINT ck_invitation_token_ciphertext CHECK (octet_length(token_ciphertext) = 60),
  CONSTRAINT ck_invitation_token_kid CHECK (char_length(token_kid) BETWEEN 1 AND 32),
  CONSTRAINT ck_invitation_token_generation CHECK (token_generation > 0),
  CONSTRAINT ck_invitation_token_columns CHECK ((token_hash IS NULL) = (token_ciphertext IS NULL)
                                               AND (token_hash IS NULL) = (token_kid IS NULL)),
  -- Token material exists iff the link is neither revoked nor anonymized (INV-6, PRV-2).
  CONSTRAINT ck_invitation_token_while_valid
    CHECK ((token_hash IS NULL) = (revoked_at IS NOT NULL OR anonymized_at IS NOT NULL)),
  CONSTRAINT ck_invitation_delivery_status
    CHECK (delivery_status IN ('NOT_SENT', 'SENDING', 'SENT', 'FAILED')),
  -- INV-4: the request that moved it to SENDING (HLD §6.1 guard).
  CONSTRAINT ck_invitation_sending_request CHECK (delivery_status <> 'SENDING' OR send_request_id IS NOT NULL),
  CONSTRAINT ck_invitation_last_failure_code CHECK (char_length(last_failure_code) <= 64),
  CONSTRAINT ck_invitation_rsvp_version CHECK (rsvp_version >= 0)
);

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3).
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE ON invitation.invitation TO wf_app;
GRANT SELECT ON invitation.invitation TO wf_readonly;

-- ---------------------------------------------------------------------------------------------
-- §4.1: public RSVP token lookup (RSVP-1, RSVP-7, D-14, D-22), used by the public chain from
-- slice 7.5. Ids and the generation only; no token material, no PII. The wedding's status (INV-7)
-- is checked by the app after binding, so this function never reads the wedding schema.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION invitation.resolve_invitation_token(p_token_hash bytea)
RETURNS TABLE (wedding_id uuid, invitation_id uuid, household_id uuid, token_generation integer)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT i.wedding_id, i.id, i.household_id, i.token_generation
    FROM invitation.invitation i
   WHERE pg_catalog.octet_length(p_token_hash) = 32
     AND i.token_hash = p_token_hash
     AND i.revoked_at IS NULL
$$;
ALTER FUNCTION invitation.resolve_invitation_token(bytea) OWNER TO wf_owner;
REVOKE ALL ON FUNCTION invitation.resolve_invitation_token(bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION invitation.resolve_invitation_token(bytea) TO wf_app;
