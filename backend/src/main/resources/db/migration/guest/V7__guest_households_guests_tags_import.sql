-- V7: guest — households, guests, tags, guest-tag links and CSV import batches (slice 7.3).
-- Design: docs/database/DATABASE_DESIGN.md §1 (conventions), §4.3 (tables), §6 (PII);
--         docs/database/TENANCY_AND_SECURITY.md §2 (composite FKs), §4.3 (purge function), §5.3
--         (grants); docs/database/CONCURRENCY.md §0.2 (L3 household, L4 guest), §7, §9; D-19, D-20,
--         D-32 (uq_guest_wedding_household_id, the target of invitation.rsvp_response's household
--         FK in planned V9). Version assigned by the orchestrator (MIGRATIONS §3).
-- Runs as wf_owner. No ALTER DEFAULT PRIVILEGES: every table and function is granted explicitly
-- below (TENANCY §5.2), and the closed-world catalog test fails on any drift.

SET lock_timeout = '5s';

-- ---------------------------------------------------------------------------------------------
-- guest.household (GST-1, D-07). One invitation per household (invitation.invitation, V8). The
-- wedding FK crosses modules, so it is DEFERRABLE INITIALLY DEFERRED and NO ACTION (D-20); the
-- guest module deletes its own rows on WeddingDeleted.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE guest.household (
  id                 uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id         uuid        NOT NULL,
  display_name       text        NOT NULL,
  contact_email      text,
  contact_phone      text,
  plus_one_allowance smallint    NOT NULL DEFAULT 0,
  notes              text,
  anonymized_at      timestamptz,
  version            bigint      NOT NULL DEFAULT 0,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_household PRIMARY KEY (id),
  CONSTRAINT uq_household_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT fk_household_wedding FOREIGN KEY (wedding_id)
    REFERENCES wedding.wedding (id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_household_display_name CHECK (char_length(display_name) BETWEEN 1 AND 200),
  CONSTRAINT ck_household_contact_email CHECK (char_length(contact_email) <= 320),
  CONSTRAINT ck_household_contact_phone CHECK (contact_phone ~ '^\+[1-9][0-9]{1,14}$'),
  CONSTRAINT ck_household_plus_one_allowance CHECK (plus_one_allowance BETWEEN 0 AND 10),
  CONSTRAINT ck_household_notes CHECK (char_length(notes) <= 2000)
);

-- List sorting by name (listHouseholds, GST-1).
CREATE INDEX ix_household_wedding_display_name ON guest.household (wedding_id, lower(display_name));

-- ---------------------------------------------------------------------------------------------
-- guest.guest (GST-2, GST-6, D-19, RSVP-4). (wedding_id, household_id) → household is an
-- intra-module composite FK (no cross-household link to another wedding). name_key, email_key
-- and phone_key are computed in Java (NFKD, diacritics stripped, whitespace collapsed, lower
-- case; phone digits), because unaccent isn't IMMUTABLE; they are PII like the columns they
-- come from (DATABASE_DESIGN §6).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE guest.guest (
  id            uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id    uuid        NOT NULL,
  household_id  uuid        NOT NULL,
  first_name    text        NOT NULL,
  last_name     text,
  age_group     text        NOT NULL DEFAULT 'ADULT',
  needs_seat    boolean     NOT NULL DEFAULT true,
  email         text,
  phone         text,
  notes         text,
  origin        text        NOT NULL DEFAULT 'MANUAL',
  name_key      text        NOT NULL,
  email_key     text,
  phone_key     text,
  anonymized_at timestamptz,
  version       bigint      NOT NULL DEFAULT 0,
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_guest PRIMARY KEY (id),
  CONSTRAINT uq_guest_wedding_id_id UNIQUE (wedding_id, id),
  -- D-32: the target of invitation.rsvp_response (wedding_id, household_id, guest_id) (planned
  -- V9). Its leading columns also serve "members of a household" (no separate index needed).
  CONSTRAINT uq_guest_wedding_household_id UNIQUE (wedding_id, household_id, id),
  CONSTRAINT fk_guest_household FOREIGN KEY (wedding_id, household_id)
    REFERENCES guest.household (wedding_id, id) ON DELETE NO ACTION,
  CONSTRAINT ck_guest_first_name CHECK (char_length(first_name) BETWEEN 1 AND 100),
  CONSTRAINT ck_guest_last_name CHECK (char_length(last_name) <= 100),
  CONSTRAINT ck_guest_age_group CHECK (age_group IN ('ADULT', 'CHILD', 'INFANT')),
  -- D-19: adults and children always take a seat; an infant only when needs_seat is set.
  CONSTRAINT ck_guest_needs_seat CHECK (age_group = 'INFANT' OR needs_seat),
  CONSTRAINT ck_guest_email CHECK (char_length(email) <= 320),
  CONSTRAINT ck_guest_phone CHECK (phone ~ '^\+[1-9][0-9]{1,14}$'),
  CONSTRAINT ck_guest_notes CHECK (char_length(notes) <= 2000),
  CONSTRAINT ck_guest_origin CHECK (origin IN ('MANUAL', 'IMPORT', 'PLUS_ONE')),
  CONSTRAINT ck_guest_name_key CHECK (char_length(name_key) <= 1000),
  CONSTRAINT ck_guest_email_key CHECK (char_length(email_key) <= 320),
  CONSTRAINT ck_guest_phone_key CHECK (phone_key ~ '^[0-9]{2,15}$')
);

-- Duplicate detection (GST-6) and the name search (searchGuests, G-4).
CREATE INDEX ix_guest_wedding_name_key ON guest.guest (wedding_id, name_key);

-- ---------------------------------------------------------------------------------------------
-- guest.tag and guest.guest_tag (GST-4). Tag names are unique per wedding, case-insensitively
-- (uq_tag_name → 409 name-taken). Link rows are pure links that no other module references, so
-- they cascade with their guest or tag (intra-module).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE guest.tag (
  id         uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id uuid        NOT NULL,
  name       text        NOT NULL,
  version    bigint      NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_tag PRIMARY KEY (id),
  CONSTRAINT uq_tag_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT fk_tag_wedding FOREIGN KEY (wedding_id)
    REFERENCES wedding.wedding (id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_tag_name CHECK (char_length(name) BETWEEN 1 AND 50)
);

CREATE UNIQUE INDEX uq_tag_name ON guest.tag (wedding_id, lower(name));

CREATE TABLE guest.guest_tag (
  wedding_id uuid        NOT NULL,
  guest_id   uuid        NOT NULL,
  tag_id     uuid        NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_guest_tag PRIMARY KEY (wedding_id, guest_id, tag_id),
  CONSTRAINT fk_guest_tag_guest FOREIGN KEY (wedding_id, guest_id)
    REFERENCES guest.guest (wedding_id, id) ON DELETE CASCADE,
  CONSTRAINT fk_guest_tag_tag FOREIGN KEY (wedding_id, tag_id)
    REFERENCES guest.tag (wedding_id, id) ON DELETE CASCADE
);

-- The tag filter (listGuests?tagId=) and tag deletion's cascade.
CREATE INDEX ix_guest_tag_wedding_tag ON guest.guest_tag (wedding_id, tag_id);

-- ---------------------------------------------------------------------------------------------
-- guest.import_batch (GST-5, GST-6, US-03; LLD §5.5). The preview is PII and is nulled on commit
-- or cancel; uncommitted batches are deleted 24 h after the upload by the purge function. The
-- original file bytes are never stored. Guests don't reference the batch (origin = 'IMPORT').
-- ---------------------------------------------------------------------------------------------
CREATE TABLE guest.import_batch (
  id                 uuid        NOT NULL DEFAULT uuidv7(),
  wedding_id         uuid        NOT NULL,
  status             text        NOT NULL DEFAULT 'PREVIEWED',
  file_sha256        bytea       NOT NULL,
  row_count          integer     NOT NULL,
  valid_count        integer     NOT NULL,
  error_count        integer     NOT NULL,
  duplicate_count    integer     NOT NULL,
  preview            jsonb,
  result             jsonb,
  created_by_user_id uuid        NOT NULL,
  expires_at         timestamptz NOT NULL,
  committed_at       timestamptz,
  version            bigint      NOT NULL DEFAULT 0,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_import_batch PRIMARY KEY (id),
  CONSTRAINT uq_import_batch_wedding_id_id UNIQUE (wedding_id, id),
  CONSTRAINT fk_import_batch_wedding FOREIGN KEY (wedding_id)
    REFERENCES wedding.wedding (id) ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT ck_import_batch_status CHECK (status IN ('PREVIEWED', 'COMMITTED', 'CANCELLED')),
  CONSTRAINT ck_import_batch_file_sha256 CHECK (octet_length(file_sha256) = 32),
  CONSTRAINT ck_import_batch_row_count CHECK (row_count BETWEEN 0 AND 2000),
  CONSTRAINT ck_import_batch_counts CHECK (valid_count BETWEEN 0 AND row_count
                                           AND error_count BETWEEN 0 AND row_count
                                           AND duplicate_count BETWEEN 0 AND row_count),
  -- No caller can extend a preview's life past 24 h (HLD §10).
  CONSTRAINT ck_import_batch_expires_at
    CHECK (expires_at > created_at AND expires_at <= created_at + interval '24 hours'),
  CONSTRAINT ck_import_batch_committed_at CHECK ((status = 'COMMITTED') = (committed_at IS NOT NULL)),
  CONSTRAINT ck_import_batch_preview CHECK (status = 'PREVIEWED' OR preview IS NULL)
);

-- The hourly purge of uncommitted previews.
CREATE INDEX ix_import_batch_expires_at ON guest.import_batch (expires_at) WHERE status = 'PREVIEWED';

-- ---------------------------------------------------------------------------------------------
-- Grants (TENANCY §5.3). guest_tag: no UPDATE (link rows are never updated). import_batch gets
-- DELETE too (amends §5.3, which listed S I U; the cross-wedding purge stays a function): wedding
-- deletion (LLD §4.2) and retention (LLD §4.1, §6.9) delete a wedding's batches in the guest
-- module's own transaction, and the wedding FK is NO ACTION, so they must be able to.
-- ---------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE, DELETE ON guest.household, guest.guest, guest.tag, guest.import_batch TO wf_app;
GRANT SELECT, INSERT, DELETE ON guest.guest_tag TO wf_app;
GRANT SELECT ON guest.household, guest.guest, guest.tag, guest.guest_tag, guest.import_batch TO wf_readonly;

-- ---------------------------------------------------------------------------------------------
-- SECURITY DEFINER function (TENANCY §4.3): owned by wf_owner, search_path pinned, every object
-- schema-qualified, EXECUTE revoked from PUBLIC and granted to wf_app in this same transaction.
-- No time-typed argument: the cutoff is expires_at itself, which a CHECK caps at created_at + 24 h.
-- ---------------------------------------------------------------------------------------------
CREATE FUNCTION guest.purge_expired_import_batches() RETURNS integer
LANGUAGE sql VOLATILE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  WITH deleted AS (
    DELETE FROM guest.import_batch b
     WHERE b.status = 'PREVIEWED' AND b.expires_at < pg_catalog.now()
    RETURNING 1
  )
  SELECT pg_catalog.count(*)::integer FROM deleted
$$;
ALTER FUNCTION guest.purge_expired_import_batches() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION guest.purge_expired_import_batches() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION guest.purge_expired_import_batches() TO wf_app;
