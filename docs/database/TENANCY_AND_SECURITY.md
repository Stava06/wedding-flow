# WeddingFlow — Database Tenancy and Security

| | |
|---|---|
| Status | **ACCEPTED** (Phase 2 initial-schema gate approved by the owner 2026-12-16). Decisions **D-26…D-34** (2026-12-16) apply; where the text below says "Q-15…Q-23" or "proposed/recommended" for those, read the decision (Q-n → D-(n+11)) |
| Last updated | 2026-12-21 (V14 tables in §3.2 and §5.3) |
| Decisions applied | D-04, D-10, D-14, D-20, **D-21**, D-22; [ADR-003](../adr/ADR-003-multi-tenancy.md); accepted [ADR-008](../adr/ADR-008-migrations-and-db-roles.md), [ADR-009](../adr/ADR-009-database-tenant-isolation.md) |
| Tables referenced | [DATABASE_DESIGN](DATABASE_DESIGN.md) |

PostgreSQL behaviour cited as `[PG: page]` = `https://www.postgresql.org/docs/18/<page>.html`, checked 2026-12-16.

---

## 1. Isolation layers and what each one stops

| # | Layer | Stops | Doesn't stop | Since |
|---|---|---|---|---|
| 1 | `WeddingAccess.require` (membership check, 404 for non-members, IAM-5) | A user reaching a wedding they aren't a member of | A query inside an authorized request that forgets `wedding_id` | Slice 7.1/7.2 |
| 2 | Scoped lookups `WHERE wedding_id = :ctx AND id = :id` (ADR-003 §3) | Client-supplied ids from another wedding (US-02) | Code that forgets the rule | 7.1 |
| 3 | **Composite FKs** `(wedding_id, x_id) → (wedding_id, id)` | **Storing** a link between rows of two weddings (SEAT-6, RSVP-3 meals, RSVP answers) | Reads; a root row inserted with the wrong `wedding_id` | V1 of each table |
| 4 | **RLS** keyed on `app.wedding_id` / `app.user_id` | A forgotten `WHERE` returning or changing another wedding's rows; root rows written under the wrong wedding (`WITH CHECK`) | SQL injection (the attacker can call `set_config`); covert channels through constraint errors (§2.3) | Slice 7.6 (D-10) |
| 5 | Roles and GRANTs | The app altering schema, truncating, bypassing RLS, rewriting audit; the ops role writing or reading sessions | A compromised owner credential (kept out of the runtime, [ADR-008](../adr/ADR-008-migrations-and-db-roles.md)) | V1 |

Layers 3–5 are the database's share. None replaces layer 1: RLS returns *nothing* for a wrong wedding, but only the app guard returns the right 404 without revealing existence.

---

## 2. Composite FKs block cross-wedding links

### 2.1 The SEAT-6 example
```sql
-- target keys (non-deferrable, as an FK target must be [PG: sql-createtable])
ALTER TABLE guest.guest           ADD CONSTRAINT guest_wedding_id_uk  UNIQUE (wedding_id, id);
ALTER TABLE seating.seating_table ADD CONSTRAINT table_wedding_plan_uk UNIQUE (wedding_id, plan_id, id);

ALTER TABLE seating.seat_assignment
  ADD CONSTRAINT seat_assignment_table_fk
      FOREIGN KEY (wedding_id, plan_id, table_id)
      REFERENCES seating.seating_table (wedding_id, plan_id, id) ON DELETE CASCADE,
  ADD CONSTRAINT seat_assignment_guest_fk                          -- cross-module, D-20
      FOREIGN KEY (wedding_id, guest_id)
      REFERENCES guest.guest (wedding_id, id)
      DEFERRABLE INITIALLY DEFERRED;
```
Scenario (US-06, third bullet): wedding A's request tries to seat guest `g_B` (of wedding B) at table `t_A`.
- The row would be `(wedding_id = A, table_id = t_A, guest_id = g_B)`.
- `(A, g_B)` doesn't exist in `guest.guest(wedding_id, id)`, because `g_B`'s row is `(B, g_B)`. The deferred FK fails at commit with `23503 foreign_key_violation`, and the whole transaction rolls back.
- Writing `wedding_id = B` instead fails the table FK `(B, plan_A, t_A)`, which is checked immediately. After slice 7.6 it also fails RLS `WITH CHECK (wedding_id = ctx)` first, with `42501`.
- So no single row can link a table of one wedding with a guest of another, whatever ids the client sends. The app layer still catches it first (scoped lookup → 404, US-02); the FK is the backstop that makes the bad state unstorable.

**D-116 (V19).** `guest.guest (wedding_id, relation_type_id) → guest.relation_type (wedding_id, id)` and `guest.guest_link (wedding_id, guest_a_id | guest_b_id) → guest.guest (wedding_id, id)` are composite in the same way: a guest can't carry another wedding's relation type, and a link can't join guests of two weddings. The app answers both with 404 first (scoped lookups under `FOR KEY SHARE`, `GuestRelationsIT`).

### 2.2 Cross-household integrity (RSVP-2)
The public RSVP body contains guest ids, which are client-supplied. Composite FKs on `wedding_id` stop a household from answering for a guest of **another wedding**, but not for a guest of **another household in the same wedding** (an intra-wedding IDOR). Today that is enforced by the application: under the household lock, the RSVP transaction re-reads the household's members and rejects any id that isn't one of them ([CONCURRENCY §5](CONCURRENCY.md#5-household-rsvp-rsvp-4569-us-05) step 5), and test T3b covers it.

A database backstop is possible: `FOREIGN KEY (wedding_id, household_id, guest_id) REFERENCES guest.guest (wedding_id, household_id, id)` with a matching `UNIQUE` on `guest.guest`. But it targets neither a primary key nor a `(wedding_id, id)` key, so it falls outside **D-20** as worded. **Decided (D-32): adopted** as the single exception to D-20; see DATABASE_DESIGN `guest.guest` for the DDL. The application check stays, so the API returns a clean error before the FK would fire at commit. Because of this FK, moving a guest between households (GST-8) must change the guest's answer in the same transaction, which is what the `GuestHouseholdChanged` in-transaction event does: D-27 deleted it; since D-100 (2026-12-21) it re-attaches the answer to the target household, so the answer moves with the guest.

**D-106, personal links.** A personal link narrows this further: under the household lock, the save re-reads the household and accepts answers only for the link's own person and the plus-ones that person brought; any other member's id → 409 `stale-rsvp`. `invitation.personal_invitation` carries the same D-32-style deferrable FK `(wedding_id, household_id, guest_id) → guest.guest`, so a personal link can't point at a guest outside its household, and a plus-one's `brought_by_guest_id` has a same-household FK `(wedding_id, household_id, brought_by_guest_id) → guest.guest (wedding_id, household_id, id)` (V15).

### 2.3 Constraint checks bypass RLS: the covert-channel review
"Referential integrity checks, such as unique or primary key constraints and foreign key references, always bypass row security" [PG: ddl-rowsecurity]; the FK check runs as the referenced table's owner (`ri_triggers.c`, REL_18_STABLE: "we'll do the check as that table's owner"). This is what makes cross-module FKs work under RLS. It also opens existence oracles, reviewed here:

| Constraint | Oracle | Verdict |
|---|---|---|
| Composite FKs with `wedding_id` | Error is `23503` whether the id exists in another wedding or not at all, because the key includes `wedding_id = ctx` | No leak |
| `invitation.token_hash`, `member_invite.token_hash` unique | A duplicate reveals another row's hash | 256-bit random tokens; collision is not a practical oracle |
| `identity.app_user (issuer, subject)` | Not tenant data | — |
| `platform.idempotency_key` PK `(wedding_id, idem_key)` | Scoped by the context's wedding | No leak |
| `notification.email_message.idempotency_key` unique (global) | Keys embed internal ids (`inv:{invitationId}:{requestId}`) chosen by the server, never by the client | No leak |
| Partial unique `(wedding_id, lower(name))` indexes | Scoped by wedding | No leak |

Rule for future tables: **no global unique constraint on a client-controlled value**. Uniqueness that involves client data must include `wedding_id`.

---

## 3. RLS policies (switched on in V11, slice 7.6)

D-10: policies are switched on in slice 7.6; the schema and the context plumbing are ready from V1. **Shipped as `platform/V11__platform_row_level_security.sql`**, exactly the policies below (one migration, one transaction; seating's V10 tables included). From 7.6 onwards, every new wedding-owned table ships with RLS **in the migration that creates it**, and a catalog test enforces this (§7, `RowLevelSecurityIT`).

### 3.1 Context functions
```sql
-- Not SECURITY DEFINER and no SET clause, so the planner can inline them and the
-- policy qual becomes an index condition on (wedding_id, ...). Confirm with EXPLAIN in the
-- Phase 6 spike. Left at the default PARALLEL UNSAFE: parallel plans don't matter at A-03 scale.
CREATE FUNCTION platform.ctx_wedding_id() RETURNS uuid
  LANGUAGE sql STABLE
  AS $$ SELECT NULLIF(pg_catalog.current_setting('app.wedding_id', true), '')::uuid $$;

CREATE FUNCTION platform.ctx_user_id() RETURNS uuid
  LANGUAGE sql STABLE
  AS $$ SELECT NULLIF(pg_catalog.current_setting('app.user_id', true), '')::uuid $$;

REVOKE ALL ON FUNCTION platform.ctx_wedding_id(), platform.ctx_user_id() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.ctx_wedding_id(), platform.ctx_user_id() TO wf_app, wf_readonly;
```
- `current_setting(name, true)` returns NULL instead of an error when the setting doesn't exist [PG: functions-admin]. **Missing context = no rows**, never an error and never all rows.
- `NULLIF(…, '')` covers the other empty state: once a custom setting has been set in a session (even transaction-locally), it keeps existing as an empty string after the transaction ends. This is observed behaviour, not quoted from the manual, so test T8 (§7) pins it.
- A malformed value raises `22P02` (invalid uuid): it fails closed.
- `wedding_id = NULL` is never true, so a missing context matches nothing in `USING` and fails every `WITH CHECK`.

### 3.2 Policy template for wedding-owned tables
Applied to: `wedding.meal_option`, `wedding.member_invite`, `guest.household`, `guest.guest`, `guest.tag`, `guest.guest_tag`, `guest.relation_type` and `guest.guest_link` (V19, D-116), `guest.import_batch`, `invitation.invitation`, `invitation.rsvp_response`, `invitation.rsvp_submission`, `seating.seating_plan`, `seating.seating_table`, `seating.seat_assignment`, `seating.venue_item` (V13 ships its own policy, as every table after V11 must), `seating.seating_rule`, `seating.seating_pin`, `seating.seating_suggestion` (V14, the AI seating suggestion, D-101…D-104), `notification.email_message`, `notification.email_attempt`, `platform.idempotency_key`.

```sql
ALTER TABLE guest.guest ENABLE ROW LEVEL SECURITY;
ALTER TABLE guest.guest FORCE ROW LEVEL SECURITY;           -- D-21: defence in depth
CREATE POLICY wedding_isolation ON guest.guest
  AS PERMISSIVE FOR ALL TO wf_app, wf_readonly
  USING      (wedding_id = platform.ctx_wedding_id())
  WITH CHECK (wedding_id = platform.ctx_wedding_id());
```
- Policies name roles explicitly (`TO wf_app, wf_readonly`). Any other non-bypass role gets the default deny ("If no policy exists for the table, a default-deny policy is used" [PG: ddl-rowsecurity]).
- `FOR ALL` gives `INSERT/UPDATE` an implicit `WITH CHECK` equal to `USING`; it's written out for clarity.
- **`INSERT … ON CONFLICT`** checks the rows proposed for insertion against the table's **SELECT** policies and throws if they fail (never silently skipped) [PG: sql-createpolicy]. Every upsert in this design (`idempotency_key`, `email_message` coalescing, `rsvp_response`) inserts rows with `wedding_id = ctx`, so it passes. The `identity.workspace` upsert needed a specific SELECT policy (§3.3).

### 3.3 Tables read before a wedding context exists (user-keyed)

```sql
-- wedding.wedding: the context wedding, or any wedding the user is a member of (GET /users/me, IAM-4)
ALTER TABLE wedding.wedding ENABLE ROW LEVEL SECURITY;
ALTER TABLE wedding.wedding FORCE ROW LEVEL SECURITY;
CREATE POLICY wedding_in_context ON wedding.wedding FOR ALL TO wf_app, wf_readonly
  USING (id = platform.ctx_wedding_id()) WITH CHECK (id = platform.ctx_wedding_id());
CREATE POLICY wedding_of_member ON wedding.wedding FOR SELECT TO wf_app
  USING (EXISTS (SELECT 1 FROM wedding.wedding_member m
                 WHERE m.wedding_id = wedding.id AND m.user_id = platform.ctx_user_id()));
CREATE POLICY wedding_ops_overview ON wedding.wedding FOR SELECT TO wf_readonly
  USING (true);                                   -- ops can list weddings; see §5.4

-- wedding.wedding_member: the context wedding's members (member admin), or the user's own rows
-- (WeddingAccess.require runs this before the wedding context is bound)
ALTER TABLE wedding.wedding_member ENABLE ROW LEVEL SECURITY;
ALTER TABLE wedding.wedding_member FORCE ROW LEVEL SECURITY;
CREATE POLICY member_in_context ON wedding.wedding_member FOR ALL TO wf_app, wf_readonly
  USING (wedding_id = platform.ctx_wedding_id()) WITH CHECK (wedding_id = platform.ctx_wedding_id());
CREATE POLICY member_self ON wedding.wedding_member FOR SELECT TO wf_app
  USING (user_id = platform.ctx_user_id());

-- identity.workspace_member and identity.workspace: keyed by user
ALTER TABLE identity.workspace_member ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.workspace_member FORCE ROW LEVEL SECURITY;
CREATE POLICY workspace_member_self ON identity.workspace_member FOR ALL TO wf_app
  USING (user_id = platform.ctx_user_id()) WITH CHECK (user_id = platform.ctx_user_id());

ALTER TABLE identity.workspace ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.workspace FORCE ROW LEVEL SECURITY;
CREATE POLICY workspace_visible ON identity.workspace FOR SELECT TO wf_app
  USING (personal_for_user_id = platform.ctx_user_id()          -- needed by the ON CONFLICT check (§3.2)
         OR EXISTS (SELECT 1 FROM identity.workspace_member m
                    WHERE m.workspace_id = workspace.id AND m.user_id = platform.ctx_user_id()));
CREATE POLICY workspace_create_personal ON identity.workspace FOR INSERT TO wf_app
  WITH CHECK (personal_for_user_id = platform.ctx_user_id());
-- the MVP only has personal workspaces: only their own user may rename or delete them (D-17/PRV-4)
CREATE POLICY workspace_modify_personal ON identity.workspace FOR UPDATE TO wf_app
  USING (personal_for_user_id = platform.ctx_user_id())
  WITH CHECK (personal_for_user_id = platform.ctx_user_id());
CREATE POLICY workspace_delete_personal ON identity.workspace FOR DELETE TO wf_app
  USING (personal_for_user_id = platform.ctx_user_id());
```
- The policy on `wedding` reads `wedding_member`, whose policies only reference its own columns, so there is no policy recursion.
- `UPDATE`/`DELETE` of a wedding need the `FOR ALL` policy (`id = ctx`) because an `UPDATE` also applies the `UPDATE` policy's `USING`; membership alone grants `SELECT` only [PG: sql-createpolicy].
- **Account deletion end to end (D-17, PRV-4, a should-have; amended by D-39/D-40, 2026-12-16; flow in LLD §6.8)**, one transaction with `app.user_id` = the deleting user. (1) For every wedding the user is a member of, **and** every wedding in the user's personal workspace that the user is no longer a member of (case A′: found through `wedding.weddings_in_my_personal_workspace()`, §4.3, because RLS hides a wedding from a non-member), in ascending wedding id: rebind `app.wedding_id` (`set_config(…, true)` again) and either transfer it, by setting `wedding.workspace_id` to a co-owner's personal workspace, or delete it (the WED-6 path, D-28), or, for a wedding in someone else's workspace, remove the membership with the last-owner check (CONCURRENCY §12). **If the user is the last `OWNER` of a `PLANNING`/`COMPLETED` wedding in someone else's workspace, the whole deletion is refused with 409 `last-owner` (D-39)** and nothing changes; the deletion preview shows it as a blocker so the user can promote someone first. *(Amended by D-47 / Phase 4, 2026-12-16: on an `ARCHIVED`/`CANCELLED` wedding the membership is removed even for the last `OWNER`; and a case-A′ wedding left without any `OWNER` is deleted instead of transferred, because `co_owner_personal_workspace_id` returns NULL.)* Then delete the user's `wedding_member` row, if any (the `member_in_context` policy). The co-owner's workspace id isn't visible under `workspace_visible`, so it comes from the caller-checked definer function `wedding.co_owner_personal_workspace_id(p_wedding_id, p_user_id) RETURNS uuid` (D-40, §4.3), which returns an id only, and only for an `OWNER` of a wedding the caller is a member of or whose workspace is the caller's personal workspace (the XFK on `wedding.workspace_id` would accept any existing workspace anyway). (2) Delete the user's `workspace_member` rows (`workspace_member_self`). (3) Delete the personal workspace: `workspace_delete_personal` matches by `personal_for_user_id`, so it still works after the membership row is gone. A membership-based policy wouldn't. (4) Delete `identity.app_user` (no RLS). This order keeps every FK satisfied: `workspace.personal_for_user_id → app_user` is intra-module `NO ACTION`, and the D-20 `wedding_member.user_id` and `wedding.workspace_id` FKs are checked at commit. Actor columns and audit rows keep the old user id as a pseudonymous value. Test: T14.
- **Creating a wedding:** the app generates the id, binds it as `app.wedding_id`, then inserts the wedding and the creator's `OWNER` membership. The XFK to `identity.workspace` is checked by PostgreSQL as the owner, so it isn't hidden by RLS; that the workspace is the caller's own is an **app rule** (personal workspace from `Workspaces.personalWorkspaceOf`), tested, not a policy. A restrictive policy was considered and rejected: the D-17 transfer legitimately moves a wedding into *another* user's workspace.

### 3.4 Tables without RLS, and why
| Table | Why no RLS | Compensating control |
|---|---|---|
| `identity.app_user` | Resolved from the validated ID token's `(iss, sub)` before any context exists (US-01 upsert); cross-user reads are legitimate (member lists, invite matching by email). No tenant column | App reads by `id` from `CurrentUser` only; never by a client-supplied id |
| `platform.spring_session*` | Framework-owned; no tenant | `wf_readonly` has no grant at all (the session id is a bearer credential) |
| `platform.event_publication` | Framework-owned; ids only, no PII (HLD §6) | Grants |
| `platform.flyway_schema_history` | Migration metadata | App has no grant |
| `audit.audit_entry` | RLS **is** enabled, but only with an `INSERT` policy for the app: `WITH CHECK (wedding_id IS NULL OR wedding_id = platform.ctx_wedding_id())`, plus `FOR SELECT TO wf_readonly USING (true)` (no PII in audit) | App has `INSERT` only |

### 3.5 What RLS does not protect against
- **SQL injection:** `set_config` is callable by any role, so injected SQL can set `app.wedding_id` to any value. RLS here protects against *bugs* (a missing `WHERE`), not against an attacker running arbitrary SQL as `wf_app`. The defence against injection is parameterized queries only (JPA, `JdbcClient` with bind parameters), checked by code review and an ArchUnit rule against string-concatenated SQL.
- `TRUNCATE` and `REFERENCES` "are not subject to row security" [PG: ddl-rowsecurity]: neither is granted to any runtime role.
- Superusers and `BYPASSRLS` roles "always bypass the row security system" [PG: ddl-rowsecurity]. That's `wf_owner` by D-21, and `postgres`. Neither is used by the runtime.

---

## 4. SECURITY DEFINER functions

These are the only ways the runtime crosses weddings, and each is narrow. Every one:
- is owned by `wf_owner` (BYPASSRLS, so the function sees all rows; FORCE doesn't apply to a bypass role);
- has `SET search_path = pg_catalog, pg_temp` and schema-qualifies every object. The manual's guidance is to exclude schemas writable by untrusted users and put `pg_temp` **last** [PG: sql-createfunction];
- is created, has `EXECUTE` revoked from `PUBLIC` and granted to `wf_app` **in the same transaction** (one Flyway migration), as the manual recommends, so there's no window where `PUBLIC` can call it [PG: sql-createfunction];
- returns ids and the minimum facts needed. Never token material, PII or whole rows.

### 4.1 Public RSVP token lookup (RSVP-1, RSVP-7, D-14, D-22)
```sql
CREATE FUNCTION invitation.resolve_invitation_token(p_token_hash bytea)
RETURNS TABLE (wedding_id uuid, invitation_id uuid, household_id uuid, token_generation integer)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT i.wedding_id, i.id, i.household_id, i.token_generation
    FROM invitation.invitation i
   WHERE pg_catalog.octet_length(p_token_hash) = 32
     AND i.token_hash = p_token_hash
     AND i.revoked_at IS NULL
$$;
ALTER FUNCTION invitation.resolve_invitation_token(bytea) OWNER TO wf_owner;
REVOKE ALL ON FUNCTION invitation.resolve_invitation_token(bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION invitation.resolve_invitation_token(bytea) TO wf_app;
```
Flow: hash the presented token in Java → call the function → if there's no row, return the generic `invalid-invitation` 404 → otherwise bind `WeddingContext(wedding_id)` and run the rest of the request under normal RLS. INV-7 (wedding not `PLANNING`) is checked by the app through `WeddingQueries` **after** the context is set, and gets the same generic 404. Keeping the status check out of the function keeps the `invitation` function from reading the `wedding` schema.

**D-106 (V16):** `invitation.resolve_personal_invitation_token(bytea)` is the same shape for personal links: it returns `(wedding_id, personal_invitation_id, invitation_id, household_id, guest_id, token_generation)` for a 32-byte hash of a live (not revoked, not anonymized) personal link, with the same owner, `search_path`, and `EXECUTE` for `wf_app` only. The filter calls it only after the household lookup found nothing, so an invalid link costs two index lookups and still answers the same generic 404.

### 4.2 Co-owner invite lookup (IAM-6, HLD §8.5)
```sql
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
-- same OWNER / REVOKE / GRANT block
```
Acceptance then runs with `app.wedding_id` = the returned wedding and `app.user_id` = the signed-in user: a conditional `UPDATE member_invite … WHERE id = :id AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at > now()` (single use), an `INSERT` into `wedding_member`, and an audit row, all in one transaction. Whether the user's verified email must match the invite's email is Q-15. *(Amended by D-47 / Phase 4, 2026-12-16, API.md §B2: after binding the returned wedding, and before the conditional `UPDATE`, acceptance checks the wedding's status; `ARCHIVED` or `CANCELLED` → the same generic 404 `invalid-invite` as every other failure. Cancellation and archiving revoke pending invites anyway (LLD §5.1); this check is the backstop for an invite created in the race with the transition, CONCURRENCY §15.1.)*

### 4.3 Cross-wedding job discovery and purges (HLD §10, ADR-003 §7)
**How jobs run without BYPASSRLS.** The scheduled jobs live in the same JVM and use the same `wf_app` pool. They never read tenant tables across weddings directly. Each job calls one discovery function that returns **ids only**, then processes each wedding in its own transaction with `app.wedding_id` bound, under normal RLS. A separate job role with `BYPASSRLS` was rejected: it would put a full-bypass credential in the runtime and need a second `DataSource`, in exchange for saving a handful of functions.

**Cutoffs are computed inside each function, never passed in.** These functions bypass RLS across **all** weddings, so a wrong time argument (a test `Clock` leaking into production, a sign error, `now()` where `now() - 90 days` was meant) would purge or, worse, irreversibly anonymize every tenant at once, and RLS can't catch it. So none of them takes a time parameter. Each one uses `pg_catalog.now()` and a **fixed interval written into the function body**. Changing a retention period is a reviewed migration, not a configuration value. Tests control time through fixture data (event dates, `created_at`/`finished_at` values in the past), never through a parameter. The only remaining parameters (batch size and lease) are clamped to fixed bounds.

| Function | Returns / does | Used by |
|---|---|---|
| `wedding.lifecycle_due()` | `(wedding_id, from_status, to_status)` for `PLANNING` weddings with `(event_date + 1)::timestamp AT TIME ZONE time_zone <= now()` (D-23: 00:00 the day after the event, wedding tz), and `COMPLETED` ones with `(event_date + 30)::timestamp AT TIME ZONE time_zone <= now()` (WED-4, D-11) | lifecycle job (hourly) |
| `wedding.retention_due()` | `(wedding_id)` where `retention_published_at IS NULL` and `(anchor + interval '12 months')::timestamp AT TIME ZONE time_zone <= now()`, anchor = `event_date` for `COMPLETED`/`ARCHIVED`, `LEAST((cancelled_at AT TIME ZONE time_zone)::date, event_date)` for `CANCELLED` (D-11, D-23). `PLANNING` weddings are never returned | retention job (daily) |
| `notification.claim_due_emails(p_limit int, p_lease interval)` | Atomically claims up to `LEAST(GREATEST(p_limit, 1), 100)` due rows with `attempts < 6` (`PENDING` and `not_before <= now()`, or `SENDING` with an expired lease), `FOR UPDATE SKIP LOCKED`; sets `status = 'SENDING'`, `attempts = attempts + 1`, `claimed_until = now() + LEAST(GREATEST(p_lease, '1 minute'), '15 minutes')`; returns `(id, wedding_id, attempts)` | email dispatcher (every 5 s) |
| `notification.reap_dead_emails()` | Marks `SENDING` rows with an expired lease and `attempts >= 6` as `FAILED` (`last_error_code = 'MAX_ATTEMPTS'`, `finished_at = now()`); returns `(id, wedding_id, kind, content_ref, request_ref)` (ids and the enum only, **D-40 Δ1**) so the worker can publish `EmailFailed{permanent = true}` for each **in the reaping transaction** (LLD §7.5) | email dispatcher |
| `notification.sent_count_today()` | `integer`: `SENT` attempts since 00:00 UTC today (daily provider quota, ADR-006). Failures and cancellations don't count, since they never used the provider's quota (V5, the #30 review follow-up; V4 counted every attempt except `CANCELLED`). Read-only, a count | email dispatcher |
| `notification.purge_finished_emails()` | Deletes `SENT/FAILED/CANCELLED` rows with `finished_at < now() - interval '90 days'` (HLD §10); returns the count | daily |
| `guest.purge_expired_import_batches()` | Deletes `PREVIEWED` batches with `expires_at < now()` (`expires_at` is set at insert to `created_at + 24 h` and can't be later than that: `CHECK (expires_at <= created_at + interval '24 hours')`); returns the count | hourly |
| `platform.purge_expired_idempotency_keys()` | Deletes rows with `expires_at < now()` (`CHECK (expires_at <= created_at + interval '24 hours')`) | hourly |
| `audit.purge_expired_audit_entries()` | Deletes rows with `occurred_at < now() - interval '24 months'` (D-30; interval fixed in the body); returns the count. The only way audit rows are removed: `wf_app` keeps `INSERT` only | daily |
| `wedding.purge_closed_member_invites()` | Deletes invites accepted, revoked or expired more than `interval '30 days'` ago | daily |
| `wedding.weddings_in_my_personal_workspace()` | `SETOF uuid`: ids of the weddings whose `workspace_id` is the personal workspace of `platform.ctx_user_id()`. Ids only; keyed by the caller, takes no user argument (**D-40 Δ3**, LLD §6.8 case A′) | account deletion |
| `wedding.co_owner_personal_workspace_id(p_wedding_id uuid, p_user_id uuid)` | `uuid` of `p_user_id`'s personal workspace, **only when** `p_user_id` is an `OWNER` of `p_wedding_id` **and** either `platform.ctx_user_id()` is a member of `p_wedding_id` or the wedding's `workspace_id` is the caller's personal workspace; otherwise NULL. Id only; used only by the D-17 transfer (§3.3). Replaces `identity.personal_workspace_id` (**D-40 Δ3**) | account deletion |

**The two account-deletion functions (D-40 Δ3)** live in the `wedding` schema and **read `identity.workspace`** (and `wedding.wedding`/`wedding_member`). That is a cross-module read inside a definer function, in the allowed DAG direction (`wedding → identity`, HLD §5.1), returning ids only. They follow the §4 hardening like every other definer function (`SET search_path = pg_catalog, pg_temp`, every object schema-qualified, owner `wf_owner`, `EXECUTE` only for `wf_app`). The caller is identified only through `app.user_id`, so neither can be pointed at another user's data: a caller who is neither a member of the wedding nor the owner of its workspace gets NULL, and so does a `p_user_id` that isn't an `OWNER`. They replace the Phase 2 `identity.personal_workspace_id(p_user_id)`, which returned any user's personal workspace id (the "restrict to co-owners of the caller" review follow-up). **D-40 Δ2 (a second audit purge) was dropped:** `audit.purge_expired_audit_entries()` above is the only audit purge.

A tampered or buggy caller can at most ask for "now", which only does what the schedule would do anyway. Test T7b checks this in the catalog (none of these functions has a `timestamptz`, `date` or `interval` argument except the clamped `p_lease`) and in behaviour (fixtures just inside each boundary are untouched).

The claim function, the most delicate one, as shipped in V4. The row selection is a `MATERIALIZED` CTE, evaluated exactly once. The Phase 2 draft used `WHERE m.id IN (SELECT … LIMIT n FOR UPDATE SKIP LOCKED)`, which can claim **more** than `n` rows: the planner may rescan the subquery, and every rescan skips the rows it has just locked and returns new ones (seen in CI: limit 2, 3 rows claimed; see PostgreSQL bug #15715). The CTE form is the one PostgreSQL's developers recommend for this pattern.
```sql
CREATE FUNCTION notification.claim_due_emails(p_limit integer, p_lease interval)
RETURNS TABLE (id uuid, wedding_id uuid, attempts smallint)
LANGUAGE sql VOLATILE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  WITH due AS MATERIALIZED (                             -- evaluated once: never more than the limit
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
         attempts      = m.attempts + 1,                 -- counted at claim: a message that crashes
                                                         -- the worker still uses up its attempts
         claimed_until = pg_catalog.now()
                         + LEAST(GREATEST(p_lease, interval '1 minute'), interval '15 minutes'),
         updated_at    = pg_catalog.now()
    FROM due
   WHERE m.id = due.id
  RETURNING m.id, m.wedding_id, m.attempts
$$;
```
After claiming, the worker handles each message in its own transaction with `app.wedding_id = wedding_id`: render through the SPI (which re-validates the source and may cancel) only while its lease hasn't expired, re-check the claim with a guarded update that also extends the lease right before the send (a pass over a batch can outlive the claim-time lease; #30 review follow-up), call the provider outside any DB transaction, then record the attempt (`attempt_no` = the returned `attempts`) and the outcome under RLS. A transient failure sets `status = 'PENDING'` and a backoff `not_before` (HLD §10). On the 6th failed attempt the row becomes `FAILED`. A message whose processing keeps crashing the worker therefore stops after 6 claims: its last lease expires, `reap_dead_emails` marks it `FAILED`, and it is never claimed again (the `attempts < 6` filter).

**Event-driven work** (`RsvpSubmitted`, `WeddingRetentionDue`, `EmailDispatched`, …) needs no function: every durable event carries `weddingId` (HLD §6), and the listener binds it before touching data.

**The AI seating suggestion run** (V14, D-101) is the same: it starts after the creating transaction commits, on a virtual thread, with the wedding id it was given, and binds it with `TenantContext.callAs` around each of its two short transactions (read the plan, store the draft); the AI call in between holds no connection and no context. Stale runs are failed lazily, by the wedding's own next request, so no cross-tenant sweep or definer function is needed.

---

## 5. Database roles and GRANTs

### 5.1 Roles (D-21)
| Role | Attributes | Used by | Owns |
|---|---|---|---|
| `postgres` | superuser (image default) | Bootstrap script, backups (`pg_dump`/`pg_dumpall` over the local socket), break-glass | — |
| `wf_owner` | `LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION BYPASSRLS` | **Flyway only** (the one-shot migrate step, [ADR-008](../adr/ADR-008-migrations-and-db-roles.md)) | Database `weddingflow`, every schema, table and function in it |
| `wf_app` | `LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT`; member of no role | The application runtime, including scheduled jobs | nothing |
| `wf_readonly` | `LOGIN … NOBYPASSRLS NOINHERIT`; `default_transaction_read_only = on` | The operator, through DBeaver over an SSH tunnel ([OPERATIONS §4](OPERATIONS.md#4-dbeaver-and-ad-hoc-access)) | nothing |
| `keycloak` | `LOGIN NOSUPERUSER …` | Keycloak | Database `keycloak` only; no `CONNECT` on `weddingflow` |

- "Only superuser roles or roles with `BYPASSRLS` can specify `BYPASSRLS`" [PG: sql-createrole]; the bootstrap uses the superuser. So `wf_owner` is created by the superuser bootstrap, never by Flyway, which connects *as* `wf_owner` and can't create itself ([MIGRATIONS §4](MIGRATIONS_AND_ENVIRONMENTS.md#4-how-roles-are-created)).
- Role attributes such as `BYPASSRLS` aren't inherited through membership [PG: sql-createrole]. `wf_app` being a member of no role (checked by test T11) means it can't `SET ROLE` into anything either.
- **FORCE under D-21:** `wf_owner` has `BYPASSRLS`, which overrides FORCE, and `wf_app`/`wf_readonly` aren't owners, so FORCE filters no current role. It's kept so that a future owner without `BYPASSRLS` would be filtered by default (ADR-003 §5).

Runtime safety settings (bootstrap, `ALTER ROLE … SET`):
```sql
ALTER ROLE wf_app      SET statement_timeout = '15s';
ALTER ROLE wf_app      SET lock_timeout = '5s';                 -- bounds lock waits; 55P03 → 503 + Retry-After, the SPA retries (CONCURRENCY §0.3, D-36)
ALTER ROLE wf_app      SET idle_in_transaction_session_timeout = '60s';
ALTER ROLE wf_readonly SET default_transaction_read_only = on;
ALTER ROLE wf_readonly SET statement_timeout = '60s';
```
The CSV import commit (≤ 2,000 rows) is expected to take well under 15 s. It's measured in the slice, and the import transaction may raise its own limit with `SET LOCAL statement_timeout`.

### 5.2 Database and schema privileges (V1 migration and bootstrap)
```sql
-- bootstrap (superuser)
CREATE DATABASE weddingflow OWNER wf_owner;
REVOKE ALL ON DATABASE weddingflow FROM PUBLIC;              -- also removes PUBLIC's default TEMPORARY
GRANT CONNECT ON DATABASE weddingflow TO wf_app, wf_readonly;  -- no TEMPORARY: no temp tables, so pg_temp stays empty
-- in weddingflow (superuser): nobody uses public
REVOKE ALL ON SCHEMA public FROM PUBLIC;

-- V1 (as wf_owner; Flyway has already created the schemas listed in spring.flyway.schemas)
GRANT USAGE ON SCHEMA platform, identity, wedding, guest, invitation, seating, notification, audit
  TO wf_app, wf_readonly;
```
No `CREATE` on any schema for `wf_app` or `wf_readonly`. No `ALTER DEFAULT PRIVILEGES`: every migration that creates a table grants on it **explicitly**, and the privilege-matrix test (T6) fails on any drift. That's deliberate: default privileges would silently grant `DELETE` on the next audit-like table.

### 5.3 Table privilege matrix (exact)
`S` = SELECT, `I` = INSERT, `U` = UPDATE, `D` = DELETE. Nobody but `wf_owner` has `TRUNCATE`, `REFERENCES`, `TRIGGER` or `MAINTAIN`.

| Table | `wf_app` | `wf_readonly` | Notes |
|---|---|---|---|
| `identity.app_user` | S I U D | S | D: account deletion (PRV-4) |
| `identity.workspace` | S I U D | S | |
| `identity.workspace_member` | S I U D | S | |
| `wedding.wedding` | S I U D | S | D: WED-6 |
| `wedding.meal_option` | S I U | S | retire, never delete; removed with the wedding by cascade, which runs as the owner |
| `wedding.wedding_member` | S I U D | S | |
| `wedding.member_invite` | S I U | S | deleted only by the purge function |
| `guest.household`, `guest.guest`, `guest.tag` | S I U D | S | |
| `guest.guest_tag` | S I D | S | link rows are never updated |
| `guest.relation_type`, `guest.guest_link` (V19, D-116) | S I U D | S | U: rename or re-categorize a type, a link's label; D: a type, a link, a wedding's at retention |
| `guest.import_batch` | S I U **D** | S | D: a wedding's batches with the wedding (WED-6) and at retention (PRV-2), in the guest module's own transaction (the wedding FK is `NO ACTION`); the cross-wedding expiry purge stays a function. *Amended in slice 7.3 (V7), approved by the owner as **D-76** (2026-12-18, "Approve (Recommended)"); the design listed S I U. Why a plain `DELETE`: the wedding FK is `NO ACTION DEFERRABLE` with no cascade (D-20), so the guest module must remove the rows itself; a definer function taking a wedding id would be a cross-tenant capability callable for any wedding and would bypass RLS (V11), while a plain `DELETE` stays scoped by the tenant policy* |
| `invitation.invitation` | S I U D | S | |
| `invitation.rsvp_response` | S I U D | S | |
| `invitation.rsvp_submission` | S I U D | S | U: scrub (PRV-3); D: retention |
| `invitation.personal_invitation` (V16, D-106) | S I U D | S | D: switch off, guest deleted or moved to a household without personal links; cascades with the household's invitation |
| `seating.seating_plan`, `seating.seating_table`, `seating.seat_assignment`, `seating.venue_item` (V13), `seating.seating_rule`, `seating.seating_pin`, `seating.seating_suggestion` (V14) | S I U D | S | |
| `notification.email_message` | S I U D | S | D: `cancelAll` on wedding deletion |
| `notification.email_attempt` | S I | S | append-only; D by cascade from `email_message` (runs as the owner) |
| `audit.audit_entry` | **I** | S | append-only by privilege (PRV-5) |
| `platform.idempotency_key` | S I **U** | — | U: the placeholder row is completed in the same transaction (CONCURRENCY §8); purge by function |
| `platform.event_publication` | S I U D | S | Modulith registry |
| `platform.spring_session`, `platform.spring_session_attributes` | S I U D | **—** | bearer credentials |
| `platform.flyway_schema_history` | — | S | |

Functions: `EXECUTE` on `platform.ctx_*` to `wf_app, wf_readonly`; on every `SECURITY DEFINER` function in §4 to `wf_app` only.

`identity.workspace` keeps `S I U D` for `wf_app`; `UPDATE`/`DELETE` are usable only through the personal-workspace policies in §3.3.

### 5.4 The read-only role under RLS
`wf_readonly` is subject to the same wedding-keyed policies. After slice 7.6, reading one wedding's data takes an explicit, deliberate step: `SELECT set_config('app.wedding_id', '<uuid>', false);` in the DBeaver session. It's a session-level setting, acceptable for a human session but **forbidden in application code** (§6). Cross-wedding visibility is limited to the `wedding.wedding` list (`wedding_ops_overview`) and `audit.audit_entry`, which hold no guest PII (the wedding row's `contact_email`, V12, is the couple's own address, like the account emails below), plus `identity.app_user` (account holders' profiles; no RLS, §3.4). Without a context it sees no rows of `workspace`/`workspace_member` (no policy for it there). This matches P5 (operator access "tightly limited"). It is friction, not a hard wall, since the operator can set any wedding id. Connections are logged (`log_connections = on`, [OPERATIONS §4](OPERATIONS.md#4-dbeaver-and-ad-hoc-access)).

---

## 6. Context mechanics and connection-pool safety

1. **Where it's set.** A transaction-begin hook (the Phase 3 LLD picks the exact place; the HLD suggests a custom `HibernateJpaDialect.beginTransaction`) runs one statement right after `BEGIN`:
   ```sql
   SELECT set_config('app.user_id', ?, true), set_config('app.wedding_id', ?, true);
   ```
   with `''` for an absent value. `is_local = true`: "the new value will only apply during the current transaction" [PG: functions-admin]. Bind parameters are allowed, which `SET LOCAL` doesn't support (HLD §8).
2. **When the context is bound inside an open transaction** (provisioning learns `app.user_id` after the upsert; the public RSVP learns `app.wedding_id` from the token lookup; wedding creation binds the new id), the binder calls the same `set_config(…, true)` immediately (HLD §13, Phase 3).
3. **Every transaction is covered:** `REQUIRES_NEW` gets its own connection and `BEGIN`, and async `@ApplicationModuleListener` transactions bind `WeddingContext` from the event's `weddingId` first. *(Slice 7.6: the listeners do this with `TenantContext.callAs(event.weddingId(), …)`. Their transaction is already open when the body runs, so `callAs` applies the wedding with `set_config(…, true)` at once and sets the previous value back after the work, flushing pending JPA writes before each switch. Before 7.6 it only set the thread-local, which the begin hook had already read, so these listeners would have seen no rows under RLS.)* `JdbcClient` queries in a JPA transaction use the same connection (Spring exposes the JPA transaction's connection to JDBC access through `HibernateJpaDialect`), so they see the same settings.
4. **Pool safety.** A transaction-local setting reverts at `COMMIT` or `ROLLBACK`, so a pooled connection never carries a context into the next borrower. Code outside a transaction runs in autocommit: no hook, no context, **zero rows** (fail closed). `open-in-view: false` keeps lazy loading from happening outside the transaction. Banned in application code: `SET app.…`, `set_config(…, false)`, `SET ROLE`, `SET SESSION AUTHORIZATION`. An ArchUnit/grep check covers the code, and test T8 covers the pool.
5. **Read-only transactions** may call `set_config`. It changes a setting, not data, so it isn't blocked by `default_transaction_read_only` (expected behaviour, pinned by test T13, which runs as `wf_readonly`).

---

## 7. Tests that prove isolation

All run against PostgreSQL 18 in Testcontainers with the real roles. The app under test connects as `wf_app`, never as the container superuser; a startup assertion in the test profile checks `current_user = 'wf_app'` (otherwise every RLS test would pass vacuously).

Slice 7.6 status: T2, T5 (RLS part), T8 (rows) and T9 are in `backend/src/test/java/com/weddingflow/platform/db/RowLevelSecurityIT.java`. Two weddings are filled through the real API, and every check loops over the catalog's tenant tables (a `wedding_id` column, plus `wedding.wedding`), so a new table is covered without editing the test. Besides T2's reads and inserts, it checks that under context A an `UPDATE`/`DELETE` of B's rows touches 0 rows and that moving A's rows to B fails with `42501`. Schema tests that write directly as `wf_app` set the context with the test-only `PostgresTestContainer.actAs`. Assertions that read across users or weddings use the superuser.

| # | Test | Proves | Slice |
|---|---|---|---|
| T1 | Generated API suite: every wedding-scoped operation in the OpenAPI spec, called as a member of another wedding → 404 and no side effects (ADR-003 §8, PRD §8.3) | Layers 1–2 | 7.1+ |
| T2 | For each wedding-owned table: with context A, `SELECT` returns only A's rows; with no context, 0 rows; `INSERT` with `wedding_id = B` under context A → `42501` | RLS `USING`/`WITH CHECK` | 7.6 |
| T3 | Insert a seat assignment `(A, table_A, guest_B)` → `23503` at commit; an RSVP answer with a meal option of wedding B → `23503` | Composite FKs (SEAT-6, RSVP-3) | 7.5, 7.8 |
| T3b | Public `PUT /rsvp` with a guest id of another household of the same wedding → 409 and nothing written (app rule). **T3c:** the same insert by direct SQL as `wf_app`, bypassing the app check → `23503` at commit (D-32 FK) | RSVP-2 | 7.5 |
| T4 | Catalog: `pg_roles.rolbypassrls` is false for `wf_app`/`wf_readonly` and true for `wf_owner`; no relation or function is owned by `wf_app` | D-21 roles | V1 |
| T5 | Catalog: every table with a `wedding_id` column has `relrowsecurity` **and** `relforcerowsecurity` and at least one policy (except `audit_entry`'s insert-only shape); every FK whose two tables are in different schemas is `condeferrable AND condeferred`, has `confdeltype = 'a'` (NO ACTION), and references a PK or `(wedding_id, …)` key | D-10, D-20 | 7.6 (FK part: V1) |
| T6 | Privilege matrix: `has_table_privilege` for every (role, table, privilege) equals §5.3 exactly; `PUBLIC` has nothing | Grants | V1 |
| T7 | Definer functions: `prosecdef`, `proconfig` contains `search_path=pg_catalog, pg_temp`, owner `wf_owner`, `has_function_privilege('public', …, 'EXECUTE')` false; behaviour: unknown, revoked and malformed hashes return no row | §4 hardening | 7.2, 7.5 |
| T7b | Definer functions can't be steered across tenants: the catalog check shows no time-typed argument on any §4.3 function except the clamped `p_lease`; fixtures just inside each boundary (a wedding 11 months 29 days after its event, an e-mail finished 89 days ago, an import 23 h old) are neither returned nor deleted; `claim_due_emails(1000000, '10 years')` claims ≤ 100 rows with a lease ≤ 15 minutes; a row claimed 6 times without an attempt record ends `FAILED` and is never claimed again | §4.3 | 7.2, 7.4 |
| T8 | Pool leak: on a 1-connection pool, run a transaction with context A, then a transaction with no context → `current_setting('app.wedding_id', true)` is `NULL` or `''`, and reads return 0 rows | §6 | V1 (hook), 7.6 |
| T9 | D-21 backfill: with FORCE RLS on, a migration-style `UPDATE` run as `wf_owner` touches every row; the same `UPDATE` as `wf_app` without context touches 0 | BYPASSRLS vs FORCE | 7.6 |
| T10 | Async listener: deliver an event for wedding A and assert the listener's writes carry A and that it reads nothing of B | §6.3 | 7.5 |
| T11 | `pg_auth_members` has no row with `member = wf_app`; `SET ROLE wf_owner` as `wf_app` → `42501` | No escalation | V1 |
| T12 | As `wf_app`: `UPDATE`/`DELETE`/`SELECT` on `audit.audit_entry` → `42501` | Append-only audit | 7.2 |
| T13 | As `wf_readonly`: any `INSERT` → `25006`; `SELECT` on `platform.spring_session` → `42501`; `set_config` works | Ops role | V1 |
| T14 | Account deletion (D-17, D-39, D-40, D-47; LLD §6.8), one deletion per scenario: (1) a shared own wedding → moves to the co-owner's personal workspace (case A); (2) an own-workspace wedding the user is no longer a member of → transferred (case A′); (3) two own weddings without a co-owner in the same deletion → both fully gone, the commit passes every deferred FK; (4) a membership in another workspace → removed (case C); (5) the user is the last `OWNER` of a `PLANNING`/`COMPLETED` wedding in another workspace → 409 `last-owner`, nothing changed (D-39); (5a) **D-47:** the user is the last `OWNER` of a **cancelled** wedding in another workspace → the deletion succeeds and the membership is removed; the wedding stays in its workspace, read-only, without an `OWNER`; (5b) **D-47, case A′ without an `OWNER`:** the user was removed from a wedding in their own workspace, which was then cancelled and whose last `OWNER` left → the preview lists it under `deletions`, the account deletion deletes the wedding (binding without `require`, LLD §3.2), and the commit passes every deferred FK; (5c) **D-47, case B with a non-`OWNER` user:** the workspace owner was demoted to `EDITOR` of their own wedding, which was then cancelled and whose last `OWNER` left → the preview lists it under `deletions` and the account deletion deletes it with the user's own role (no `require(OWNER, …)`, no 403), and every deferred FK passes; (6) afterwards the co-owner sees only their own data, and the user's workspace, memberships and profile are gone. Plus: `co_owner_personal_workspace_id` returns NULL for a non-`OWNER` `p_user_id` and for a caller who is neither a member nor the workspace owner | §3.3, §4.3 | PRV-4 slice |
