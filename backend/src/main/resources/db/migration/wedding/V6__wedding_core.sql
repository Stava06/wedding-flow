-- V6: wedding — weddings, meal options, wedding membership and co-owner invites (slice 7.2).
-- Design: docs/database/DATABASE_DESIGN.md §1 (conventions), §4.2 (tables);
--         docs/database/TENANCY_AND_SECURITY.md §3.3 (RLS arrives in slice 7.6, planned V10), §4.2/§4.3
--         (definer functions), §5.3 (grants); docs/database/CONCURRENCY.md §0.2 (L1, L1a), §12;
--         D-23, D-26, D-40 Δ3, D-47. MIGRATIONS §3 planned this as V3; renumbered to V6 by the
--         orchestrator (V3 audit, V4 notification and V5 notification quota merge first).
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every table and function is granted explicitly
-- below (TENANCY §5.2), and the closed-world catalog test fails on any drift.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- wedding.wedding (WED-1…5, WED-7, D-23). Its id is the tenant key. The workspace FK crosses
-- modules, so it is DEFERRABLE INITIALLY DEFERRED and NO ACTION (D-20). Lifecycle transitions
-- are conditional updates (WHERE status = :from), not triggers.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE wedding.wedding (
  id                     uuid        NOT NULL DEFAULT uuidv7(),
  workspace_id           uuid        NOT NULL,
  display_name           text        NOT NULL,
  partner1_name          text        NOT NULL,
  partner2_name          text,
  event_date             date        NOT NULL,
  start_time             time,
  time_zone              text        NOT NULL,
  venue_name             text,
  venue_address          text,
  currency               text        NOT NULL,
  rsvp_deadline          date,
  expected_guest_count   integer,
  locale                 text        NOT NULL DEFAULT 'en',
  invitation_message     text,
  status                 text        NOT NULL DEFAULT 'PLANNING',
  completed_at           timestamptz,
  archived_at            timestamptz,
  cancelled_at           timestamptz,
  retention_published_at timestamptz,
  version                bigint      NOT NULL DEFAULT 0,
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_wedding PRIMARY KEY (id),
  CONSTRAINT fk_wedding_workspace FOREIGN KEY (workspace_id)
    REFERENCES identity.workspace (id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_wedding_display_name CHECK (char_length(display_name) BETWEEN 1 AND 200),
  CONSTRAINT ck_wedding_partner1_name CHECK (char_length(partner1_name) BETWEEN 1 AND 200),
  CONSTRAINT ck_wedding_partner2_name CHECK (char_length(partner2_name) <= 200),
  CONSTRAINT ck_wedding_time_zone CHECK (char_length(time_zone) BETWEEN 1 AND 64),
  CONSTRAINT ck_wedding_venue_name CHECK (char_length(venue_name) <= 200),
  CONSTRAINT ck_wedding_venue_address CHECK (char_length(venue_address) <= 500),
  CONSTRAINT ck_wedding_currency CHECK (currency ~ '^[A-Z]{3}$'),
  CONSTRAINT ck_wedding_rsvp_deadline CHECK (rsvp_deadline <= event_date),
  CONSTRAINT ck_wedding_expected_guest_count CHECK (expected_guest_count BETWEEN 0 AND 5000),
  CONSTRAINT ck_wedding_locale CHECK (locale IN ('en', 'he')),
  CONSTRAINT ck_wedding_invitation_message CHECK (char_length(invitation_message) <= 2000),
  CONSTRAINT ck_wedding_status CHECK (status IN ('PLANNING', 'COMPLETED', 'ARCHIVED', 'CANCELLED')),
  CONSTRAINT ck_wedding_cancelled_at CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL)),
  CONSTRAINT ck_wedding_completed_at CHECK (status <> 'COMPLETED' OR completed_at IS NOT NULL),
  CONSTRAINT ck_wedding_archived_at
    CHECK (status <> 'ARCHIVED' OR (completed_at IS NOT NULL AND archived_at IS NOT NULL))
);

-- Weddings of a workspace (D-17 transfer, weddings_in_my_personal_workspace); the FK's index.
CREATE INDEX ix_wedding_workspace_id ON wedding.wedding (workspace_id);
-- Lifecycle and retention discovery (lifecycle_due, retention_due).
CREATE INDEX ix_wedding_status_event_date ON wedding.wedding (status, event_date);

-- ---------------------------------------------------------------------------------------------
-- wedding.meal_option (WED-5). "Deleting" retires it (retired_at), so RSVP answers and DSH-2
-- totals keep pointing at it; hard deletion only with the wedding (cascade, runs as the owner).
-- (wedding_id, id) is the target of invitation.rsvp_response's composite FK (planned V9).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE wedding.meal_option (
  id         uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id uuid        NOT NULL,
  name       text        NOT NULL,
  sort_order smallint    NOT NULL DEFAULT 0,
  retired_at timestamptz,
  version    bigint      NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_meal_option PRIMARY KEY (id),
  CONSTRAINT uq_meal_option_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT fk_meal_option_wedding FOREIGN KEY (wedding_id)
    REFERENCES wedding.wedding (id) ON DELETE CASCADE,
  CONSTRAINT ck_meal_option_name CHECK (char_length(name) BETWEEN 1 AND 100),
  CONSTRAINT ck_meal_option_sort_order CHECK (sort_order BETWEEN 0 AND 1000)
);

-- No two active options with the same name (case-insensitive) → 409 name-taken.
CREATE UNIQUE INDEX uq_meal_option_active_name
  ON wedding.meal_option (wedding_id, lower(name)) WHERE retired_at IS NULL;

-- ---------------------------------------------------------------------------------------------
-- wedding.wedding_member (IAM-5, IAM-6, A-05). The PK serves WeddingAccess.require (one probe
-- per request); (user_id) serves GET /users/me and, from the RLS migration (planned V10), the user-keyed RLS policy. The user
-- FK crosses modules (D-20). Invariant (CONC §12, D-47): >= 1 OWNER while PLANNING/COMPLETED,
-- enforced by the L1 lock protocol, not by a constraint.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE wedding.wedding_member (
  wedding_id uuid        NOT NULL,
  user_id    uuid        NOT NULL,
  role       text        NOT NULL,
  version    bigint      NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_wedding_member PRIMARY KEY (wedding_id, user_id),
  CONSTRAINT fk_wedding_member_wedding FOREIGN KEY (wedding_id)
    REFERENCES wedding.wedding (id) ON DELETE CASCADE,
  CONSTRAINT fk_wedding_member_user FOREIGN KEY (user_id)
    REFERENCES identity.app_user (id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_wedding_member_role CHECK (role IN ('OWNER', 'EDITOR', 'VIEWER'))
);

CREATE INDEX ix_wedding_member_user_id ON wedding.wedding_member (user_id);

-- ---------------------------------------------------------------------------------------------
-- wedding.member_invite (IAM-6, D-14, D-26). The token is never stored in plaintext: token_hash
-- (SHA-256, lookup through resolve_member_invite_token only) and token_ciphertext (AES-256-GCM,
-- AAD = wedding_id‖id, decrypted at email render time) exist only while the invite is pending
-- and are wiped on accept and revoke. email is the lower-cased address (PII; purged 30 days after
-- the invite closes).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE wedding.member_invite (
  id                  uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id          uuid        NOT NULL,
  email               text        NOT NULL,
  role                text        NOT NULL,
  token_hash          bytea,
  token_ciphertext    bytea,
  token_kid           text,
  expires_at          timestamptz NOT NULL,
  accepted_at         timestamptz,
  accepted_by_user_id uuid,
  revoked_at          timestamptz,
  invited_by_user_id  uuid        NOT NULL,
  created_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_member_invite PRIMARY KEY (id),
  CONSTRAINT uq_member_invite_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT uq_member_invite_token_hash UNIQUE (token_hash),
  CONSTRAINT fk_member_invite_wedding FOREIGN KEY (wedding_id)
    REFERENCES wedding.wedding (id) ON DELETE CASCADE,
  CONSTRAINT ck_member_invite_email CHECK (char_length(email) BETWEEN 3 AND 320 AND email = lower(email)),
  CONSTRAINT ck_member_invite_role CHECK (role IN ('OWNER', 'EDITOR')),
  CONSTRAINT ck_member_invite_token_hash CHECK (octet_length(token_hash) = 32),
  CONSTRAINT ck_member_invite_token_ciphertext CHECK (octet_length(token_ciphertext) = 60),
  CONSTRAINT ck_member_invite_token_kid CHECK (char_length(token_kid) BETWEEN 1 AND 32),
  -- IAM-6: 7 days at most, so the purge's 30-day horizon is bounded too.
  CONSTRAINT ck_member_invite_expires_at CHECK (expires_at <= created_at + interval '7 days'),
  CONSTRAINT ck_member_invite_closed_once CHECK (accepted_at IS NULL OR revoked_at IS NULL),
  CONSTRAINT ck_member_invite_accepted_by CHECK ((accepted_at IS NULL) = (accepted_by_user_id IS NULL)),
  CONSTRAINT ck_member_invite_token_columns CHECK ((token_hash IS NULL) = (token_ciphertext IS NULL)
                                                  AND (token_hash IS NULL) = (token_kid IS NULL)),
  CONSTRAINT ck_member_invite_token_while_pending
    CHECK (token_hash IS NOT NULL OR accepted_at IS NOT NULL OR revoked_at IS NOT NULL)
);

-- One open invite per address and wedding → 409 invite-pending. Expiry can't be in the
-- predicate (now() isn't immutable): a new invite revokes an expired one in the same transaction.
CREATE UNIQUE INDEX uq_member_invite_open_email
  ON wedding.member_invite (wedding_id, email) WHERE accepted_at IS NULL AND revoked_at IS NULL;

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3). meal_option: no DELETE (retired, never deleted; the wedding's cascade
-- runs as the owner). member_invite: no DELETE (purge_closed_member_invites only).
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE ON wedding.wedding, wedding.wedding_member TO wf_app;
GRANT SELECT, INSERT, UPDATE ON wedding.meal_option, wedding.member_invite TO wf_app;
GRANT SELECT ON wedding.wedding, wedding.meal_option, wedding.wedding_member, wedding.member_invite
  TO wf_readonly;

-- ---------------------------------------------------------------------------------------------
-- SECURITY DEFINER functions (TENANCY §4). Each: owned by wf_owner, search_path pinned to
-- pg_catalog, pg_temp, every object schema-qualified, EXECUTE revoked from PUBLIC and granted to
-- wf_app in this same transaction, ids and minimal facts only. No time-typed argument: cutoffs
-- are fixed intervals in the bodies (TENANCY §4.3, T7b).
-- ---------------------------------------------------------------------------------------------

-- §4.2: co-owner invite lookup by token hash (IAM-6). Only pending, unexpired invites.
CREATE FUNCTION wedding.resolve_member_invite_token(p_token_hash bytea)
RETURNS TABLE (wedding_id uuid, invite_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT v.wedding_id, v.id
    FROM wedding.member_invite v
   WHERE pg_catalog.octet_length(p_token_hash) = 32
     AND v.token_hash = p_token_hash
     AND v.accepted_at IS NULL AND v.revoked_at IS NULL
     AND v.expires_at > pg_catalog.now()
$$;
ALTER FUNCTION wedding.resolve_member_invite_token(bytea) OWNER TO wf_owner;
REVOKE ALL ON FUNCTION wedding.resolve_member_invite_token(bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION wedding.resolve_member_invite_token(bytea) TO wf_app;

-- §4.3: lifecycle discovery (WED-3/4, D-23). PLANNING → COMPLETED at 00:00 the day after the
-- event, COMPLETED → ARCHIVED at event date + 30 days, both in the wedding's time zone.
CREATE FUNCTION wedding.lifecycle_due()
RETURNS TABLE (wedding_id uuid, from_status text, to_status text)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT w.id, w.status, 'COMPLETED'
    FROM wedding.wedding w
   WHERE w.status = 'PLANNING'
     AND ((w.event_date + 1)::timestamp AT TIME ZONE w.time_zone) <= pg_catalog.now()
  UNION ALL
  SELECT w.id, w.status, 'ARCHIVED'
    FROM wedding.wedding w
   WHERE w.status = 'COMPLETED'
     AND ((w.event_date + 30)::timestamp AT TIME ZONE w.time_zone) <= pg_catalog.now()
$$;
ALTER FUNCTION wedding.lifecycle_due() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION wedding.lifecycle_due() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION wedding.lifecycle_due() TO wf_app;

-- §4.3: retention discovery (PRV-2, D-11, D-23). 12 months after the event (COMPLETED,
-- ARCHIVED) or after the earlier of the cancellation date and the event date (CANCELLED), in the
-- wedding's time zone; never PLANNING; each wedding once (retention_published_at).
CREATE FUNCTION wedding.retention_due()
RETURNS TABLE (wedding_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT w.id
    FROM wedding.wedding w
   WHERE w.retention_published_at IS NULL
     AND w.status IN ('COMPLETED', 'ARCHIVED', 'CANCELLED')
     AND ((CASE WHEN w.status = 'CANCELLED'
                THEN LEAST((w.cancelled_at AT TIME ZONE w.time_zone)::date, w.event_date)
                ELSE w.event_date END
           + interval '12 months')::timestamp AT TIME ZONE w.time_zone) <= pg_catalog.now()
$$;
ALTER FUNCTION wedding.retention_due() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION wedding.retention_due() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION wedding.retention_due() TO wf_app;

-- §4.3: deletes invites accepted, revoked or expired more than 30 days ago (DATABASE_DESIGN §6);
-- returns the count. wf_app has no DELETE on member_invite.
CREATE FUNCTION wedding.purge_closed_member_invites() RETURNS integer
LANGUAGE sql VOLATILE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  WITH deleted AS (
    DELETE FROM wedding.member_invite v
     WHERE v.accepted_at < pg_catalog.now() - interval '30 days'
        OR v.revoked_at  < pg_catalog.now() - interval '30 days'
        OR (v.accepted_at IS NULL AND v.revoked_at IS NULL
            AND v.expires_at < pg_catalog.now() - interval '30 days')
    RETURNING 1
  )
  SELECT pg_catalog.count(*)::integer FROM deleted
$$;
ALTER FUNCTION wedding.purge_closed_member_invites() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION wedding.purge_closed_member_invites() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION wedding.purge_closed_member_invites() TO wf_app;

-- §4.3, D-40 Δ3: ids of the weddings in the caller's personal workspace (account deletion case
-- A′: RLS hides a wedding from a non-member). Keyed by app.user_id only; no user argument.
-- Reads identity.workspace, in the allowed direction wedding → identity.
CREATE FUNCTION wedding.weddings_in_my_personal_workspace() RETURNS SETOF uuid
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT w.id
    FROM wedding.wedding w
    JOIN identity.workspace ws ON ws.id = w.workspace_id
   WHERE ws.personal_for_user_id = platform.ctx_user_id()
$$;
ALTER FUNCTION wedding.weddings_in_my_personal_workspace() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION wedding.weddings_in_my_personal_workspace() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION wedding.weddings_in_my_personal_workspace() TO wf_app;

-- §4.3, D-40 Δ3: p_user_id's personal workspace id, only when p_user_id is an OWNER of
-- p_wedding_id and the caller (app.user_id) is a member of that wedding or owns the personal
-- workspace it belongs to; otherwise NULL. Used only by the D-17 transfer.
CREATE FUNCTION wedding.co_owner_personal_workspace_id(p_wedding_id uuid, p_user_id uuid) RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT ws.id
    FROM identity.workspace ws
   WHERE ws.personal_for_user_id = p_user_id
     AND EXISTS (SELECT 1 FROM wedding.wedding_member o
                  WHERE o.wedding_id = p_wedding_id AND o.user_id = p_user_id AND o.role = 'OWNER')
     AND (   EXISTS (SELECT 1 FROM wedding.wedding_member c
                      WHERE c.wedding_id = p_wedding_id AND c.user_id = platform.ctx_user_id())
          OR EXISTS (SELECT 1 FROM wedding.wedding w
                       JOIN identity.workspace mine ON mine.id = w.workspace_id
                      WHERE w.id = p_wedding_id AND mine.personal_for_user_id = platform.ctx_user_id()))
$$;
ALTER FUNCTION wedding.co_owner_personal_workspace_id(uuid, uuid) OWNER TO wf_owner;
REVOKE ALL ON FUNCTION wedding.co_owner_personal_workspace_id(uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION wedding.co_owner_personal_workspace_id(uuid, uuid) TO wf_app;
