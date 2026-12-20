-- V9: invitation — the household's RSVP answers and their history (slice 7.5, public RSVP).
-- Design: docs/database/DATABASE_DESIGN.md §4.4 (rsvp_response, rsvp_submission), §6 (PII);
--         docs/database/TENANCY_AND_SECURITY.md §2.2 (cross-household integrity), §5.3 (grants);
--         docs/database/CONCURRENCY.md §0.2 (L5), §5, §7; D-15, D-20, D-32. Version assigned by the
--         orchestrator (MIGRATIONS §3).
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every table is granted explicitly.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- invitation.rsvp_response (RSVP-3, RSVP-4, D-15). One row per guest who has answered; no row =
-- no answer. Three composite FKs:
--   * D-32, the one D-20 exception: the guest must be in the same wedding AND the same household
--     (cross-module, key-only, deferrable). It implies the 2-column (wedding_id, guest_id) FK.
--   * the household's invitation (intra-module): answers go with the invitation.
--   * the meal option of the same wedding (cross-module, deferrable; NULL skips the check).
-- submission_id has deliberately no FK: retention deletes the history, the answers stay (PRV-2).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE invitation.rsvp_response (
  wedding_id     uuid        NOT NULL,
  guest_id       uuid        NOT NULL,
  household_id   uuid        NOT NULL,
  attending      boolean     NOT NULL,
  meal_option_id uuid,
  dietary_notes  text,
  answered_at    timestamptz NOT NULL DEFAULT now(),
  submission_id  uuid        NOT NULL,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_rsvp_response PRIMARY KEY (wedding_id, guest_id),
  CONSTRAINT fk_rsvp_response_guest_household FOREIGN KEY (wedding_id, household_id, guest_id)
    REFERENCES guest.guest (wedding_id, household_id, id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT fk_rsvp_response_invitation FOREIGN KEY (wedding_id, household_id)
    REFERENCES invitation.invitation (wedding_id, household_id) ON DELETE CASCADE,
  CONSTRAINT fk_rsvp_response_meal_option FOREIGN KEY (wedding_id, meal_option_id)
    REFERENCES wedding.meal_option (wedding_id, id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_rsvp_response_meal_when_attending CHECK (attending OR meal_option_id IS NULL),
  CONSTRAINT ck_rsvp_response_notes_when_attending CHECK (attending OR dietary_notes IS NULL),
  CONSTRAINT ck_rsvp_response_dietary_notes CHECK (char_length(dietary_notes) <= 500)
);

-- The household form and the invitation list's attending counts (G-5).
CREATE INDEX ix_rsvp_response_wedding_household ON invitation.rsvp_response (wedding_id, household_id);

-- ---------------------------------------------------------------------------------------------
-- invitation.rsvp_submission — the RSVP history (RSVP-9). One row per accepted PUT, also when
-- nothing changed (CONCURRENCY §5 step 7). changes = [{guestId, field, from, to}]: dietary text
-- and plus-one names are PII, scrubbed on erasure and anonymization (scrubbed_at), deleted at
-- retention (DATABASE_DESIGN §6). No IP or device data (PRV-1).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE invitation.rsvp_submission (
  id                 uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id         uuid        NOT NULL,
  invitation_id      uuid        NOT NULL,
  submitted_at       timestamptz NOT NULL DEFAULT now(),
  token_generation   integer     NOT NULL,
  rsvp_version_after bigint      NOT NULL,
  changes            jsonb,
  scrubbed_at        timestamptz,
  CONSTRAINT pk_rsvp_submission PRIMARY KEY (id),
  CONSTRAINT uq_rsvp_submission_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT fk_rsvp_submission_invitation FOREIGN KEY (wedding_id, invitation_id)
    REFERENCES invitation.invitation (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT ck_rsvp_submission_token_generation CHECK (token_generation > 0),
  CONSTRAINT ck_rsvp_submission_rsvp_version_after CHECK (rsvp_version_after > 0),
  CONSTRAINT ck_rsvp_submission_changes CHECK (changes IS NULL OR jsonb_typeof(changes) = 'array')
);

-- The per-household history, newest first (listRsvpSubmissions, RSVP-9).
CREATE INDEX ix_rsvp_submission_wedding_invitation_submitted
  ON invitation.rsvp_submission (wedding_id, invitation_id, submitted_at DESC);

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3): S I U D for the app (U: answers and the PRV-3 scrub; D: removed
-- plus-ones, moves, retention), S for the read-only role.
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE ON invitation.rsvp_response TO wf_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON invitation.rsvp_submission TO wf_app;
GRANT SELECT ON invitation.rsvp_response TO wf_readonly;
GRANT SELECT ON invitation.rsvp_submission TO wf_readonly;
