-- V4: notification — the outbound email queue and its attempt log (slice 7.2, D-34).
-- Version assigned by the orchestrator (MIGRATIONS §3 lists it as V5; V3 is audit, V5 wedding).
-- Design: docs/database/DATABASE_DESIGN.md §4.7 (tables); docs/database/TENANCY_AND_SECURITY.md
--         §4, §4.3 (definer functions, incl. D-40 Δ1 for reap_dead_emails), §5.3 (grants);
--         docs/database/CONCURRENCY.md §14 (claim, coalescing); docs/architecture/LLD.md §3.6,
--         §5.3, §7.5 (states, worker transactions); HLD §6.3 (no body, subject or token at rest).
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every table and function is granted explicitly
-- below (TENANCY §5.2), and the closed-world catalog test fails on any drift. RLS arrives in V9
-- (slice 7.6, MIGRATIONS §3); wedding_id is already the tenant key.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- notification.email_message: one row per email to send (NTF-1/2, INV-4, NTF-5, D-18).
-- The content is rendered at send time through the owning module's EmailContentProvider
-- (HLD §6.3), so there is no body, subject or token column, by design (D-14).
-- wedding_id has no FK to wedding.wedding (DATABASE_DESIGN §4.7: notification sits below
-- wedding in the module DAG, rows are a transient queue, and wedding deletion goes through
-- OutboundEmails.cancelAll).
-- attempts is incremented at claim time (claim_due_emails), so a message that crashes the
-- worker still uses up its attempts; at 6 it is no longer claimable.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE notification.email_message (
  id                  uuid        NOT NULL,
  wedding_id          uuid        NOT NULL,
  kind                text        NOT NULL,
  content_ref         uuid        NOT NULL,
  content_version     bigint,
  request_ref         uuid,
  recipient_email     text        NOT NULL,
  locale              text        NOT NULL,
  idempotency_key     text,
  coalesce_key        text,
  status              text        NOT NULL DEFAULT 'PENDING',
  attempts            smallint    NOT NULL DEFAULT 0,
  not_before          timestamptz NOT NULL DEFAULT now(),
  first_enqueued_at   timestamptz NOT NULL DEFAULT now(),
  claimed_until       timestamptz,
  provider_message_id text,
  last_error_code     text,
  sent_at             timestamptz,
  finished_at         timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_email_message PRIMARY KEY (id),
  -- Target of email_attempt's composite FK (the project's (wedding_id, id) rule).
  CONSTRAINT uq_email_message_wedding_id_id UNIQUE (wedding_id, id),
  -- INV-4 / IAM-6: arbiter of ON CONFLICT (idempotency_key) DO NOTHING. NULLs are distinct,
  -- so coalesced rows (no key) never collide.
  CONSTRAINT uq_email_message_idempotency_key UNIQUE (idempotency_key),
  CONSTRAINT ck_email_message_kind CHECK (kind IN ('INVITATION', 'MEMBER_INVITE', 'RSVP_CONFIRMATION')),
  CONSTRAINT ck_email_message_recipient_email CHECK (char_length(recipient_email) BETWEEN 3 AND 320),
  CONSTRAINT ck_email_message_locale CHECK (locale IN ('en', 'he')),
  CONSTRAINT ck_email_message_idempotency_key CHECK (char_length(idempotency_key) BETWEEN 1 AND 255),
  CONSTRAINT ck_email_message_coalesce_key CHECK (char_length(coalesce_key) BETWEEN 1 AND 255),
  CONSTRAINT ck_email_message_key_present CHECK (idempotency_key IS NOT NULL OR coalesce_key IS NOT NULL),
  CONSTRAINT ck_email_message_status
    CHECK (status IN ('PENDING', 'SENDING', 'SENT', 'FAILED', 'CANCELLED')),
  -- HLD §10: at most 6 attempts.
  CONSTRAINT ck_email_message_attempts CHECK (attempts BETWEEN 0 AND 6),
  CONSTRAINT ck_email_message_lease CHECK (status <> 'SENDING' OR claimed_until IS NOT NULL),
  -- Terminal rows carry finished_at, which the 90-day purge keys on; live rows don't.
  CONSTRAINT ck_email_message_finished
    CHECK ((status IN ('SENT', 'FAILED', 'CANCELLED')) = (finished_at IS NOT NULL)),
  CONSTRAINT ck_email_message_sent_at CHECK (status <> 'SENT' OR sent_at IS NOT NULL),
  CONSTRAINT ck_email_message_provider_message_id CHECK (char_length(provider_message_id) <= 200),
  CONSTRAINT ck_email_message_last_error_code CHECK (char_length(last_error_code) <= 64)
);

-- D-18 / CONCURRENCY §14: at most one PENDING email per coalescing key; the arbiter of the
-- coalescing upsert (ON CONFLICT (coalesce_key) WHERE status = 'PENDING').
CREATE UNIQUE INDEX uq_email_message_pending_coalesce_key
  ON notification.email_message (coalesce_key) WHERE status = 'PENDING';
-- claim_due_emails: due PENDING rows, oldest first.
CREATE INDEX ix_email_message_pending_not_before
  ON notification.email_message (not_before) WHERE status = 'PENDING';
-- claim_due_emails / reap_dead_emails: SENDING rows whose lease expired.
CREATE INDEX ix_email_message_sending_claimed_until
  ON notification.email_message (claimed_until) WHERE status = 'SENDING';
-- purge_finished_emails.
CREATE INDEX ix_email_message_finished_at ON notification.email_message (finished_at);
-- OutboundEmails.cancel(wedding, kind, contentRef).
CREATE INDEX ix_email_message_wedding_id_content_ref
  ON notification.email_message (wedding_id, content_ref);

-- ---------------------------------------------------------------------------------------------
-- notification.email_attempt (NTF-2: "every email attempt is recorded"). Append-only for the
-- app; rows go with their message (cascade, executed as the table owner) on cancelAll and purge.
-- attempt_no is the message's attempts value at claim time.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE notification.email_attempt (
  id                  uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id          uuid        NOT NULL,
  message_id          uuid        NOT NULL,
  attempt_no          smallint    NOT NULL,
  attempted_at        timestamptz NOT NULL DEFAULT now(),
  outcome             text        NOT NULL,
  error_code          text,
  provider_message_id text,
  CONSTRAINT pk_email_attempt PRIMARY KEY (id),
  CONSTRAINT uq_email_attempt_message_id_attempt_no UNIQUE (message_id, attempt_no),
  CONSTRAINT fk_email_attempt_message FOREIGN KEY (wedding_id, message_id)
    REFERENCES notification.email_message (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT ck_email_attempt_attempt_no CHECK (attempt_no BETWEEN 1 AND 6),
  CONSTRAINT ck_email_attempt_outcome
    CHECK (outcome IN ('SENT', 'TRANSIENT_FAILURE', 'PERMANENT_FAILURE', 'CANCELLED')),
  CONSTRAINT ck_email_attempt_error_code CHECK (char_length(error_code) <= 64),
  CONSTRAINT ck_email_attempt_provider_message_id CHECK (char_length(provider_message_id) <= 200)
);

-- sent_count_today (daily provider quota, ADR-006).
CREATE INDEX ix_email_attempt_attempted_at ON notification.email_attempt (attempted_at);
-- The FK's referencing side, for the cascade on delete.
CREATE INDEX ix_email_attempt_wedding_id_message_id ON notification.email_attempt (wedding_id, message_id);

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3). email_message: wf_app S I U D (D: cancelAll on wedding deletion);
-- email_attempt: wf_app S I (append-only). wf_readonly: S on both.
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE ON notification.email_message TO wf_app;
GRANT SELECT, INSERT ON notification.email_attempt TO wf_app;
GRANT SELECT ON notification.email_message, notification.email_attempt TO wf_readonly;

-- ---------------------------------------------------------------------------------------------
-- Cross-wedding worker functions (TENANCY §4.3). SECURITY DEFINER hardening per TENANCY §4:
-- owner wf_owner, fixed search_path with pg_temp last, every object schema-qualified, ids and
-- counts only (never recipient addresses), no time argument except the clamped p_lease, and
-- EXECUTE revoked from PUBLIC and granted to wf_app in this transaction.
-- ---------------------------------------------------------------------------------------------

-- Claims up to 100 due rows: PENDING and due, or SENDING with an expired lease (a crashed
-- worker), both only while attempts < 6. FOR UPDATE SKIP LOCKED: concurrent workers (a rolling
-- deploy) never claim the same row (CONCURRENCY §14).
-- The selection is a MATERIALIZED CTE, evaluated exactly once. The TENANCY §4.3 draft's
-- "WHERE id IN (SELECT … LIMIT n FOR UPDATE SKIP LOCKED)" can claim more than n rows: the planner
-- may rescan the subquery, and every rescan skips the rows it has just locked and returns new
-- ones (observed in CI: limit 2, 3 rows claimed).
CREATE FUNCTION notification.claim_due_emails(p_limit integer, p_lease interval)
  RETURNS TABLE (id uuid, wedding_id uuid, attempts smallint)
  LANGUAGE sql VOLATILE SECURITY DEFINER
  SET search_path = pg_catalog, pg_temp
  AS $$
    WITH due AS MATERIALIZED (
      SELECT e.id
        FROM notification.email_message e
       WHERE e.attempts < 6
         AND (   (e.status = 'PENDING' AND e.not_before <= pg_catalog.now())
              OR (e.status = 'SENDING' AND e.claimed_until < pg_catalog.now()))
       ORDER BY e.not_before
       LIMIT LEAST(GREATEST(p_limit, 1), 100)
         FOR UPDATE SKIP LOCKED
    )
    UPDATE notification.email_message m
       SET status        = 'SENDING',
           attempts      = m.attempts + 1,
           claimed_until = pg_catalog.now()
                           + LEAST(GREATEST(p_lease, interval '1 minute'), interval '15 minutes'),
           updated_at    = pg_catalog.now()
      FROM due
     WHERE m.id = due.id
    RETURNING m.id, m.wedding_id, m.attempts
  $$;
ALTER FUNCTION notification.claim_due_emails(integer, interval) OWNER TO wf_owner;
REVOKE ALL ON FUNCTION notification.claim_due_emails(integer, interval) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION notification.claim_due_emails(integer, interval) TO wf_app;

-- A message whose 6th lease expired without an outcome becomes FAILED (MAX_ATTEMPTS). Returns
-- ids and the kind only (D-40 Δ1), so the worker publishes EmailFailed{permanent} for each in
-- the same transaction (LLD §7.5).
CREATE FUNCTION notification.reap_dead_emails()
  RETURNS TABLE (id uuid, wedding_id uuid, kind text, content_ref uuid, request_ref uuid)
  LANGUAGE sql VOLATILE SECURITY DEFINER
  SET search_path = pg_catalog, pg_temp
  AS $$
    UPDATE notification.email_message m
       SET status          = 'FAILED',
           last_error_code = 'MAX_ATTEMPTS',
           finished_at     = pg_catalog.now(),
           updated_at      = pg_catalog.now()
     WHERE m.status = 'SENDING'
       AND m.claimed_until < pg_catalog.now()
       AND m.attempts >= 6
    RETURNING m.id, m.wedding_id, m.kind, m.content_ref, m.request_ref
  $$;
ALTER FUNCTION notification.reap_dead_emails() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION notification.reap_dead_emails() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION notification.reap_dead_emails() TO wf_app;

-- Attempts that reached the provider since 00:00 UTC today (ADR-006 daily cap). CANCELLED
-- attempts are render-time cancellations that never reached the provider, so they don't count.
CREATE FUNCTION notification.sent_count_today()
  RETURNS integer
  LANGUAGE sql STABLE SECURITY DEFINER
  SET search_path = pg_catalog, pg_temp
  AS $$
    SELECT pg_catalog.count(*)::integer
      FROM notification.email_attempt a
     WHERE a.attempted_at >= (pg_catalog.date_trunc('day', pg_catalog.now() AT TIME ZONE 'UTC')
                              AT TIME ZONE 'UTC')
       AND a.outcome <> 'CANCELLED'
  $$;
ALTER FUNCTION notification.sent_count_today() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION notification.sent_count_today() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION notification.sent_count_today() TO wf_app;

-- Finished rows hold recipient addresses (PII): deleted 90 days after finishing (HLD §10,
-- THREAT_MODEL retention). The interval is fixed here, never a parameter (TENANCY §4.3).
-- Attempts go with their message through the FK cascade.
CREATE FUNCTION notification.purge_finished_emails()
  RETURNS integer
  LANGUAGE sql VOLATILE SECURITY DEFINER
  SET search_path = pg_catalog, pg_temp
  AS $$
    WITH deleted AS (
      DELETE FROM notification.email_message m
       WHERE m.status IN ('SENT', 'FAILED', 'CANCELLED')
         AND m.finished_at < pg_catalog.now() - interval '90 days'
      RETURNING 1
    )
    SELECT pg_catalog.count(*)::integer FROM deleted
  $$;
ALTER FUNCTION notification.purge_finished_emails() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION notification.purge_finished_emails() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION notification.purge_finished_emails() TO wf_app;
