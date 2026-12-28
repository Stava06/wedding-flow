-- V24: invitation — the couple records a household's answer (D-125, amends D-54): the RSVP history
-- says which wedding member entered it.
-- Design: docs/database/DATABASE_DESIGN.md §4.4 (rsvp_submission); docs/api/API.md §B6
--         (recordRsvp); docs/architecture/LLD.md §6.4. Version assigned by the orchestrator
--         (MIGRATIONS §3); runs after V23.
-- recorded_by_user_id: the member who saved it in the portal; NULL = the guest answered through a
-- link (household or personal). No FK, like personal_guest_id (V16): the history outlives a member
-- who leaves or deletes their account (D-47), and identity's users are another module's table
-- (D-20). It is a user id, not PII; the name is resolved at read time from the wedding's current
-- members. The table's RLS policy (V11) and grants (V9) cover the new column; nothing to add.

SET lock_timeout = '5s';

ALTER TABLE invitation.rsvp_submission
  ADD COLUMN recorded_by_user_id uuid;

-- A recorded submission is never a personal link's.
ALTER TABLE invitation.rsvp_submission
  ADD CONSTRAINT ck_rsvp_submission_recorded_not_personal
    CHECK (recorded_by_user_id IS NULL OR personal_guest_id IS NULL);
