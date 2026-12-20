-- V11: slice 7.6, row-level security switched on (D-10, D-21; TENANCY_AND_SECURITY §3, ADR-009).
--
-- Every table created by V2-V10 that holds tenant data gets ENABLE + FORCE ROW LEVEL SECURITY and
-- the policies of TENANCY §3.2-§3.4, in this one transaction. The context functions
-- platform.ctx_wedding_id() / ctx_user_id() exist since V1: a missing or empty setting yields NULL,
-- so a transaction without a context sees no rows and fails every WITH CHECK (fail closed).
--
-- wf_owner (Flyway) has BYPASSRLS, which overrides FORCE; the SECURITY DEFINER functions of
-- TENANCY §4 are owned by wf_owner and keep seeing every row. FORCE is defence in depth for a
-- future owner without BYPASSRLS (ADR-003 §5). Any role not named in a policy gets default deny.
--
-- From this migration on, every new table with a wedding_id column ships with its policies in the
-- migration that creates it;
-- RowLevelSecurityIT.everyTenantTableHasForcedRowLevelSecurityAndAPolicy (T5) fails the build
-- otherwise (MIGRATIONS §3).

-- §3.2 Wedding-owned tables: one policy, the context wedding only.

ALTER TABLE wedding.meal_option ENABLE ROW LEVEL SECURITY;
ALTER TABLE wedding.meal_option FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON wedding.meal_option
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE wedding.member_invite ENABLE ROW LEVEL SECURITY;
ALTER TABLE wedding.member_invite FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON wedding.member_invite
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE guest.household ENABLE ROW LEVEL SECURITY;
ALTER TABLE guest.household FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON guest.household
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE guest.guest ENABLE ROW LEVEL SECURITY;
ALTER TABLE guest.guest FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON guest.guest
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE guest.tag ENABLE ROW LEVEL SECURITY;
ALTER TABLE guest.tag FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON guest.tag
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE guest.guest_tag ENABLE ROW LEVEL SECURITY;
ALTER TABLE guest.guest_tag FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON guest.guest_tag
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE guest.import_batch ENABLE ROW LEVEL SECURITY;
ALTER TABLE guest.import_batch FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON guest.import_batch
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE invitation.invitation ENABLE ROW LEVEL SECURITY;
ALTER TABLE invitation.invitation FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON invitation.invitation
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE invitation.rsvp_response ENABLE ROW LEVEL SECURITY;
ALTER TABLE invitation.rsvp_response FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON invitation.rsvp_response
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE invitation.rsvp_submission ENABLE ROW LEVEL SECURITY;
ALTER TABLE invitation.rsvp_submission FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON invitation.rsvp_submission
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE seating.seating_plan ENABLE ROW LEVEL SECURITY;
ALTER TABLE seating.seating_plan FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON seating.seating_plan
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE seating.seating_table ENABLE ROW LEVEL SECURITY;
ALTER TABLE seating.seating_table FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON seating.seating_table
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE seating.seat_assignment ENABLE ROW LEVEL SECURITY;
ALTER TABLE seating.seat_assignment FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON seating.seat_assignment
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE notification.email_message ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification.email_message FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON notification.email_message
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE notification.email_attempt ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification.email_attempt FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON notification.email_attempt
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());

ALTER TABLE platform.idempotency_key ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.idempotency_key FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_isolation ON platform.idempotency_key
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());


-- §3.3 Tables read before a wedding context exists (user-keyed).

-- wedding.wedding: the context wedding (all commands), any wedding the user is a member of
-- (SELECT only: GET /users/me, IAM-4), and every wedding for the operator's read-only role.
-- UPDATE/DELETE need the context policy, because UPDATE also applies its USING.
ALTER TABLE wedding.wedding ENABLE ROW LEVEL SECURITY;
ALTER TABLE wedding.wedding FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_in_context ON wedding.wedding
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (id = platform.ctx_wedding_id())
  WITH CHECK (id = platform.ctx_wedding_id());
CREATE POLICY wedding_of_member ON wedding.wedding
  AS PERMISSIVE FOR SELECT TO wf_app
  USING (EXISTS (SELECT 1 FROM wedding.wedding_member m
                  WHERE m.wedding_id = wedding.id AND m.user_id = platform.ctx_user_id()));
CREATE POLICY wedding_ops_overview ON wedding.wedding
  AS PERMISSIVE FOR SELECT TO wf_readonly
  USING (true);

-- wedding.wedding_member: the context wedding's members, or the user's own rows (SELECT only;
-- WeddingAccess.require reads them before the wedding context is bound). Its policies reference
-- only its own columns, so the wedding policy above that reads it can't recurse.
ALTER TABLE wedding.wedding_member ENABLE ROW LEVEL SECURITY;
ALTER TABLE wedding.wedding_member FORCE ROW LEVEL SECURITY;
CREATE POLICY member_in_context ON wedding.wedding_member
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());
CREATE POLICY member_self ON wedding.wedding_member
  AS PERMISSIVE FOR SELECT TO wf_app
  USING (user_id = platform.ctx_user_id());

-- identity.workspace_member: the user's own memberships. No policy for wf_readonly (§5.4).
ALTER TABLE identity.workspace_member ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.workspace_member FORCE ROW LEVEL SECURITY;
CREATE POLICY workspace_member_self ON identity.workspace_member
  AS PERMISSIVE FOR ALL TO wf_app
  USING      (user_id = platform.ctx_user_id())
  WITH CHECK (user_id = platform.ctx_user_id());

-- identity.workspace: visible when it is the user's personal workspace (needed by the provisioning
-- upsert's ON CONFLICT check, §3.2) or the user is a member; only the personal workspace's own
-- user may create, rename or delete it (MVP: personal workspaces only, D-17/PRV-4).
ALTER TABLE identity.workspace ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.workspace FORCE ROW LEVEL SECURITY;
CREATE POLICY workspace_visible ON identity.workspace
  AS PERMISSIVE FOR SELECT TO wf_app
  USING (personal_for_user_id = platform.ctx_user_id()
         OR EXISTS (SELECT 1 FROM identity.workspace_member m
                     WHERE m.workspace_id = workspace.id AND m.user_id = platform.ctx_user_id()));
CREATE POLICY workspace_create_personal ON identity.workspace
  AS PERMISSIVE FOR INSERT TO wf_app
  WITH CHECK (personal_for_user_id = platform.ctx_user_id());
CREATE POLICY workspace_modify_personal ON identity.workspace
  AS PERMISSIVE FOR UPDATE TO wf_app
  USING      (personal_for_user_id = platform.ctx_user_id())
  WITH CHECK (personal_for_user_id = platform.ctx_user_id());
CREATE POLICY workspace_delete_personal ON identity.workspace
  AS PERMISSIVE FOR DELETE TO wf_app
  USING (personal_for_user_id = platform.ctx_user_id());

-- §3.4 audit.audit_entry: the app may only append, for the context wedding or with no wedding
-- (account-level events); the operator reads everything (no PII in audit). wf_app has INSERT only
-- by privilege (PRV-5); the purge is the definer function from V3.
ALTER TABLE audit.audit_entry ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit.audit_entry FORCE ROW LEVEL SECURITY;
CREATE POLICY audit_append ON audit.audit_entry
  AS PERMISSIVE FOR INSERT TO wf_app
  WITH CHECK (wedding_id IS NULL OR wedding_id = platform.ctx_wedding_id());
CREATE POLICY audit_ops_read ON audit.audit_entry
  AS PERMISSIVE FOR SELECT TO wf_readonly
  USING (true);

-- Not under RLS (§3.4): identity.app_user (no tenant column, resolved before any context),
-- platform.spring_session* and platform.event_publication (framework-owned, no tenant data),
-- platform.flyway_schema_history. Their compensating controls are the grants (CatalogIT T6).
