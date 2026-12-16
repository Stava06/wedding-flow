-- V2: identity — user profiles, workspaces and workspace membership (slice 7.1).
-- Design: docs/database/DATABASE_DESIGN.md §1 (conventions), §4.1 (tables);
--         docs/database/TENANCY_AND_SECURITY.md §3.3/§3.4 (RLS arrives in V9, slice 7.6), §5.3
--         (grants); docs/database/CONCURRENCY.md §1 (the provisioning upsert these keys serve).
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every table is granted explicitly below
-- (TENANCY §5.2), and the closed-world catalog test fails on any drift.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- identity.app_user: the user profile (IAM-1, IAM-3, IAM-4). (issuer, subject) is the identity
-- key, never the email; email, email_verified and display_name are copies of the ID token,
-- refreshed at each login. No version column: there is no profile-edit endpoint in the MVP.
-- No RLS (TENANCY §3.4): resolved from the validated ID token before any context exists.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE identity.app_user (
  id             uuid        NOT NULL DEFAULT uuidv7(),
  issuer         text        NOT NULL,
  subject        text        NOT NULL,
  email          text,
  email_verified boolean     NOT NULL DEFAULT false,
  display_name   text,
  locale         text        NOT NULL DEFAULT 'en',
  last_login_at  timestamptz,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_app_user PRIMARY KEY (id),
  -- Arbiter of the first-login upsert (CONCURRENCY §1, US-01).
  CONSTRAINT uq_app_user_issuer_subject UNIQUE (issuer, subject),
  CONSTRAINT ck_app_user_issuer CHECK (char_length(issuer) BETWEEN 1 AND 255),
  CONSTRAINT ck_app_user_subject CHECK (char_length(subject) BETWEEN 1 AND 255),
  CONSTRAINT ck_app_user_email CHECK (char_length(email) <= 320),
  CONSTRAINT ck_app_user_display_name CHECK (char_length(display_name) <= 200),
  CONSTRAINT ck_app_user_locale CHECK (locale IN ('en', 'he'))
);

-- Invite acceptance matches the invited address case-insensitively (IAM-6, D-26). Not unique:
-- Keycloak owns that rule, and two issuers may share an address.
CREATE INDEX ix_app_user_lower_email ON identity.app_user (lower(email));

-- ---------------------------------------------------------------------------------------------
-- identity.workspace (D-04): PERSONAL only in the MVP, exactly one per user.
-- personal_for_user_id is the arbiter of the idempotent provisioning upsert; NULLs are distinct,
-- so future non-personal workspaces don't collide. The FK is intra-module NO ACTION: account
-- deletion removes weddings, then the workspace, then the user (TENANCY §3.3).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE identity.workspace (
  id                   uuid        NOT NULL DEFAULT uuidv7(),
  kind                 text        NOT NULL DEFAULT 'PERSONAL',
  name                 text        NOT NULL,
  personal_for_user_id uuid,
  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_workspace PRIMARY KEY (id),
  CONSTRAINT uq_workspace_personal_for_user_id UNIQUE (personal_for_user_id),
  CONSTRAINT fk_workspace_personal_for_user FOREIGN KEY (personal_for_user_id)
    REFERENCES identity.app_user (id) ON DELETE NO ACTION,
  CONSTRAINT ck_workspace_kind CHECK (kind IN ('PERSONAL')),
  CONSTRAINT ck_workspace_name CHECK (char_length(name) BETWEEN 1 AND 200),
  CONSTRAINT ck_workspace_personal CHECK ((kind = 'PERSONAL') = (personal_for_user_id IS NOT NULL))
);

-- ---------------------------------------------------------------------------------------------
-- identity.workspace_member: the user is OWNER of their personal workspace. Leaf rows that no
-- other module references, so both FKs cascade (DATABASE_DESIGN §1, intra-module FKs).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE identity.workspace_member (
  workspace_id uuid        NOT NULL,
  user_id      uuid        NOT NULL,
  role         text        NOT NULL,
  created_at   timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_workspace_member PRIMARY KEY (workspace_id, user_id),
  CONSTRAINT fk_workspace_member_workspace FOREIGN KEY (workspace_id)
    REFERENCES identity.workspace (id) ON DELETE CASCADE,
  CONSTRAINT fk_workspace_member_user FOREIGN KEY (user_id)
    REFERENCES identity.app_user (id) ON DELETE CASCADE,
  CONSTRAINT ck_workspace_member_role CHECK (role IN ('OWNER', 'MEMBER'))
);

-- GET /users/me (IAM-4) and, from V9, the user-keyed RLS policy (TENANCY §3.3).
CREATE INDEX ix_workspace_member_user_id ON identity.workspace_member (user_id);

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3). wf_app: S I U D (D for account deletion, PRV-4; UPDATE/DELETE on
-- workspace are narrowed by the personal-workspace policies of V9). wf_readonly: S.
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE
  ON identity.app_user, identity.workspace, identity.workspace_member TO wf_app;
GRANT SELECT
  ON identity.app_user, identity.workspace, identity.workspace_member TO wf_readonly;
