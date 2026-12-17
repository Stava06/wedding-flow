-- V3: audit — the append-only audit log of security-relevant actions (PRV-5, INV-5, D-20, D-30).
-- Design: docs/database/DATABASE_DESIGN.md §4.8 (table), §6 (retention);
--         docs/database/TENANCY_AND_SECURITY.md §3 (RLS arrives in V9, slice 7.6), §4.3 (purge),
--         §5.3 (grants), §7 T12; docs/architecture/LLD.md §3.7 (AuditLog), §4.5 (purge job).
-- Numbering: the design planned V4 for this file; merge order must equal version order under
-- outOfOrder=false, and audit merges before notification (V4) and wedding (V5) (MIGRATIONS §3).
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every grant is explicit (TENANCY §5.2), and the
-- closed-world catalog test fails on any drift.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- audit.audit_entry. Append-only by privilege: wf_app has INSERT only, no SELECT/UPDATE/DELETE
-- (T12), so rows are inserted with app-generated ids and no RETURNING. wedding_id has no FK
-- (D-20): the row outlives the wedding. actor_user_id is a pseudonymous id with no FK (PRV-4).
-- details holds ids and counts only, never PII or tokens; the typed AuditEntry records enforce
-- that, not the DB. Shape: {"ids":{name:uuid},"counts":{name:int},"actor":{...}}, each member
-- present only when non-empty (LLD §3.7).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE audit.audit_entry (
  id             uuid        NOT NULL DEFAULT uuidv7(),
  occurred_at    timestamptz NOT NULL DEFAULT now(),
  wedding_id     uuid,
  actor_kind     text        NOT NULL,
  actor_user_id  uuid,
  action         text        NOT NULL,
  target_type    text,
  target_id      uuid,
  details        jsonb,
  correlation_id text,
  CONSTRAINT pk_audit_entry PRIMARY KEY (id),
  CONSTRAINT ck_audit_entry_actor_kind CHECK (actor_kind IN ('USER', 'GUEST_LINK', 'SYSTEM')),
  CONSTRAINT ck_audit_entry_actor_user CHECK ((actor_kind = 'USER') = (actor_user_id IS NOT NULL)),
  CONSTRAINT ck_audit_entry_action CHECK (action ~ '^[A-Z_]{3,64}$'),
  CONSTRAINT ck_audit_entry_target_type CHECK (char_length(target_type) <= 64),
  CONSTRAINT ck_audit_entry_correlation_id CHECK (char_length(correlation_id) <= 64)
);

-- Ops investigations per wedding and per actor, and erasure replay (OPERATIONS §2).
CREATE INDEX ix_audit_entry_wedding_id_occurred_at ON audit.audit_entry (wedding_id, occurred_at);
CREATE INDEX ix_audit_entry_actor_user_id_occurred_at ON audit.audit_entry (actor_user_id, occurred_at);

-- ---------------------------------------------------------------------------------------------
-- Retention (D-30, TENANCY §4.3): the only way audit rows are removed. SECURITY DEFINER hardening
-- per TENANCY §4: owner wf_owner, fixed search_path with pg_temp last, every object
-- schema-qualified, no time argument (the 24-month interval is fixed in the body), EXECUTE
-- revoked from PUBLIC and granted to wf_app only. Returns the number of rows deleted.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION audit.purge_expired_audit_entries() RETURNS integer
  LANGUAGE sql VOLATILE SECURITY DEFINER
  SET search_path = pg_catalog, pg_temp
  AS $$
    WITH deleted AS (
      DELETE FROM audit.audit_entry e
       WHERE e.occurred_at < pg_catalog.now() - interval '24 months'
      RETURNING 1
    )
    SELECT pg_catalog.count(*)::integer FROM deleted
  $$;
ALTER FUNCTION audit.purge_expired_audit_entries() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION audit.purge_expired_audit_entries() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION audit.purge_expired_audit_entries() TO wf_app;

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3): wf_app I (append-only, PRV-5); wf_readonly S (no PII in audit).
-- ---------------------------------------------------------------------------------------------
GRANT INSERT ON audit.audit_entry TO wf_app;
GRANT SELECT ON audit.audit_entry TO wf_readonly;
