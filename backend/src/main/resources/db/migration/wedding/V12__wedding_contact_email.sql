-- V12: wedding — the couple's contact email (slice 7.9; A-09, D-85).
-- Design: docs/database/DATABASE_DESIGN.md §4.2 (wedding.wedding), docs/api/API.md §B3,
--         docs/architecture/HLD.md §6.3. Guest emails (INVITATION, RSVP_CONFIRMATION) are sent from
--         the platform's no-reply address with Reply-To set to this address when it is set.
-- Runs as wf_owner. A new nullable column without a default is a catalog-only change.
--
-- RLS and grants (TENANCY_AND_SECURITY §3.3, §5.3): no new table. The column inherits
-- wedding.wedding's V11 policies (wedding_in_context for wf_app and wf_readonly,
-- wedding_of_member for wf_app, wedding_ops_overview for wf_readonly) and V6's table-level grants
-- (wf_app SELECT/INSERT/UPDATE/DELETE, wf_readonly SELECT). It is the couple's own contact data,
-- like the partner names on the same row, not guest PII; the operator's cross-wedding list view
-- already sees account holders' emails in identity.app_user (TENANCY §5.4).

SET lock_timeout = '5s';

ALTER TABLE wedding.wedding ADD COLUMN contact_email text;

-- The API's limit (API.md §A4: at most 320 characters); the shape is checked by the domain.
ALTER TABLE wedding.wedding
  ADD CONSTRAINT ck_wedding_contact_email CHECK (char_length(contact_email) BETWEEN 3 AND 320);
