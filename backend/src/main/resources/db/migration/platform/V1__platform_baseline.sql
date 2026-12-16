-- V1: platform baseline (Phase 6 foundation).
-- Design: docs/database/MIGRATIONS_AND_ENVIRONMENTS.md §2.1 and §3 (V1 row),
--         docs/database/TENANCY_AND_SECURITY.md §3.1, §4, §4.3, §5.2, §5.3,
--         docs/database/DATABASE_DESIGN.md §4.6.
-- Runs as wf_owner. Flyway has already created (and wf_owner owns) every schema listed in
-- spring.flyway.schemas, and platform.flyway_schema_history.
-- No ALTER DEFAULT PRIVILEGES: every object is granted explicitly (TENANCY §5.2).

SET lock_timeout = '5s';

-- Schema usage (TENANCY §5.2). No CREATE for the runtime or read-only roles.
GRANT USAGE ON SCHEMA platform, identity, wedding, guest, invitation, seating, notification, audit
  TO wf_app, wf_readonly;

-- ---------------------------------------------------------------------------------------------
-- RLS context functions (TENANCY §3.1). Not SECURITY DEFINER and no SET clause, so the planner
-- can inline them into policy quals. Missing or empty context = NULL = no rows.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION platform.ctx_wedding_id() RETURNS uuid
  LANGUAGE sql STABLE
  AS $$ SELECT NULLIF(pg_catalog.current_setting('app.wedding_id', true), '')::uuid $$;

CREATE FUNCTION platform.ctx_user_id() RETURNS uuid
  LANGUAGE sql STABLE
  AS $$ SELECT NULLIF(pg_catalog.current_setting('app.user_id', true), '')::uuid $$;

REVOKE ALL ON FUNCTION platform.ctx_wedding_id(), platform.ctx_user_id() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.ctx_wedding_id(), platform.ctx_user_id() TO wf_app, wf_readonly;

-- ---------------------------------------------------------------------------------------------
-- Spring Session JDBC (DATABASE_DESIGN §4.6): the PostgreSQL schema shipped in
-- spring-session-jdbc 4.2.0 (org/springframework/session/jdbc/schema-postgresql.sql), with
-- lower-case names, in the platform schema. session_id is a bearer credential: no grant at all
-- to wf_readonly (TENANCY §3.4, §5.3).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE platform.spring_session (
  primary_id            char(36)     NOT NULL,
  session_id            char(36)     NOT NULL,
  creation_time         bigint       NOT NULL,
  last_access_time      bigint       NOT NULL,
  max_inactive_interval int          NOT NULL,
  expiry_time           bigint       NOT NULL,
  principal_name        varchar(100),
  CONSTRAINT spring_session_pk PRIMARY KEY (primary_id)
);

CREATE UNIQUE INDEX spring_session_ix1 ON platform.spring_session (session_id);
CREATE INDEX spring_session_ix2 ON platform.spring_session (expiry_time);
CREATE INDEX spring_session_ix3 ON platform.spring_session (principal_name);

CREATE TABLE platform.spring_session_attributes (
  session_primary_id char(36)     NOT NULL,
  attribute_name     varchar(200) NOT NULL,
  attribute_bytes    bytea        NOT NULL,
  CONSTRAINT spring_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name),
  CONSTRAINT spring_session_attributes_fk FOREIGN KEY (session_primary_id)
    REFERENCES platform.spring_session (primary_id) ON DELETE CASCADE
);

GRANT SELECT, INSERT, UPDATE, DELETE
  ON platform.spring_session, platform.spring_session_attributes TO wf_app;

-- ---------------------------------------------------------------------------------------------
-- Spring Modulith event publication registry (DATABASE_DESIGN §4.6): the v2 PostgreSQL schema
-- shipped in spring-modulith-events-jdbc 2.2.0 (…/events/jdbc/schemas/v2/schema-postgresql.sql),
-- schema-qualified. Completion mode UPDATE, so no archive table. Ids only, no PII, no RLS.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE platform.event_publication (
  id                     uuid        NOT NULL,
  listener_id            text        NOT NULL,
  event_type             text        NOT NULL,
  serialized_event       text        NOT NULL,
  publication_date       timestamptz NOT NULL,
  completion_date        timestamptz,
  status                 text,
  completion_attempts    int,
  last_resubmission_date timestamptz,
  PRIMARY KEY (id)
);

CREATE INDEX event_publication_serialized_event_hash_idx
  ON platform.event_publication USING hash (serialized_event);
CREATE INDEX event_publication_by_completion_date_idx
  ON platform.event_publication (completion_date);

GRANT SELECT, INSERT, UPDATE, DELETE ON platform.event_publication TO wf_app;
GRANT SELECT ON platform.event_publication TO wf_readonly;

-- ---------------------------------------------------------------------------------------------
-- API idempotency keys (DATABASE_DESIGN §4.6, CONCURRENCY §8). Wedding-owned: RLS policies
-- arrive with slice 7.6 (TENANCY §3.2, MIGRATIONS §3 V9). wedding_id has no FK: platform sits
-- below wedding, and rows expire within 24 h.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE platform.idempotency_key (
  wedding_id      uuid        NOT NULL,
  idem_key        text        NOT NULL,
  user_id         uuid        NOT NULL,
  endpoint        text        NOT NULL,
  request_hash    bytea       NOT NULL,
  response_status smallint    NOT NULL,
  response_body   jsonb,
  created_at      timestamptz NOT NULL DEFAULT now(),
  expires_at      timestamptz NOT NULL,
  CONSTRAINT pk_idempotency_key PRIMARY KEY (wedding_id, idem_key),
  CONSTRAINT ck_idempotency_key_idem_key
    CHECK (char_length(idem_key) BETWEEN 1 AND 255 AND idem_key ~ '^[A-Za-z0-9._:-]+$'),
  -- 0 = placeholder, replaced in the same transaction before commit
  CONSTRAINT ck_idempotency_key_response_status
    CHECK (response_status = 0 OR response_status BETWEEN 200 AND 599),
  CONSTRAINT ck_idempotency_key_placeholder_body
    CHECK (response_status <> 0 OR response_body IS NULL),
  CONSTRAINT ck_idempotency_key_expires_at
    CHECK (expires_at > created_at AND expires_at <= created_at + interval '24 hours')
);

CREATE INDEX ix_idempotency_key_expires_at ON platform.idempotency_key (expires_at);

-- UPDATE completes the placeholder row (CONCURRENCY §8). No DELETE: purge by function only.
-- wf_readonly: no grant (TENANCY §5.3).
GRANT SELECT, INSERT, UPDATE ON platform.idempotency_key TO wf_app;

-- Cross-wedding purge (TENANCY §4.3). SECURITY DEFINER hardening per TENANCY §4: owner wf_owner,
-- fixed search_path with pg_temp last, every object schema-qualified, no time argument (the
-- cutoff is now()), EXECUTE revoked from PUBLIC and granted to wf_app in this transaction.
CREATE FUNCTION platform.purge_expired_idempotency_keys() RETURNS integer
  LANGUAGE sql VOLATILE SECURITY DEFINER
  SET search_path = pg_catalog, pg_temp
  AS $$
    WITH deleted AS (
      DELETE FROM platform.idempotency_key k
       WHERE k.expires_at < pg_catalog.now()
      RETURNING 1
    )
    SELECT pg_catalog.count(*)::integer FROM deleted
  $$;
ALTER FUNCTION platform.purge_expired_idempotency_keys() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION platform.purge_expired_idempotency_keys() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.purge_expired_idempotency_keys() TO wf_app;

-- ---------------------------------------------------------------------------------------------
-- Flyway's history table: readable by the operator only (TENANCY §5.3). The app has no grant.
-- ---------------------------------------------------------------------------------------------
GRANT SELECT ON platform.flyway_schema_history TO wf_readonly;
-- TEMPORARY: proves the CI immutability check; reverted in the next commit.
