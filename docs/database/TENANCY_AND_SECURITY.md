# WeddingFlow — Database Tenancy and Security

| | |
|---|---|
| Status | **PROPOSED** (Phase 2, awaiting the initial-schema gate 🔒) |
| Last updated | 2026-12-16 |
| Decisions applied | D-04, D-10, D-14, D-20, **D-21**, D-22; [ADR-003](../adr/ADR-003-multi-tenancy.md); proposed [ADR-008](../adr/ADR-008-migrations-and-db-roles.md), [ADR-009](../adr/ADR-009-database-tenant-isolation.md) |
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

### 2.2 Cross-household integrity (RSVP-2)
The public RSVP body contains guest ids, which are client-supplied. Composite FKs on `wedding_id` stop a household from answering for a guest of **another wedding**, but not for a guest of **another household in the same wedding** (an intra-wedding IDOR). Today that is enforced by the application: under the household lock, the RSVP transaction re-reads the household's members and rejects any id that isn't one of them ([CONCURRENCY §5](CONCURRENCY.md#5-household-rsvp-rsvp-4569-us-05) step 5), and test T3b covers it.

A database backstop is possible: `FOREIGN KEY (wedding_id, household_id, guest_id) REFERENCES guest.guest (wedding_id, household_id, id)` with a matching `UNIQUE` on `guest.guest`. But it targets neither a primary key nor a `(wedding_id, id)` key, so it falls outside **D-20** as worded. It is proposed as a narrow exception in **Q-21** (recommended). If it's accepted, moving a guest between households (GST-8, a should-have) has to move or delete the answer in the same transaction, which needs an in-transaction event the HLD doesn't list yet (Q-16).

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

## 3. RLS policies (draft for slice 7.6)

D-10: policies are switched on in slice 7.6; the schema and the context plumbing are ready from V1. From 7.6 onwards, every new wedding-owned table ships with RLS **in the migration that creates it**, and a catalog test enforces this (§7).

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
Applied to: `wedding.meal_option`, `wedding.member_invite`, `guest.household`, `guest.guest`, `guest.tag`, `guest.guest_tag`, `guest.import_batch`, `invitation.invitation`, `invitation.rsvp_response`, `invitation.rsvp_submission`, `seating.seating_plan`, `seating.seating_table`, `seating.seat_assignment`, `notification.email_message`, `notification.email_attempt`, `platform.idempotency_key`.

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
```
- The policy on `wedding` reads `wedding_member`, whose policies only reference its own columns, so there is no policy recursion.
- `UPDATE`/`DELETE` of a wedding need the `FOR ALL` policy (`id = ctx`) because an `UPDATE` also applies the `UPDATE` policy's `USING`; membership alone grants `SELECT` only [PG: sql-createpolicy].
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
Acceptance then runs with `app.wedding_id` = the returned wedding and `app.user_id` = the signed-in user: a conditional `UPDATE member_invite … WHERE id = :id AND accepted_at IS NULL AND revoked_at IS NULL AND expires_at > now()` (single use), an `INSERT` into `wedding_member`, and an audit row, all in one transaction. Whether the user's verified email must match the invite's email is Q-15.

### 4.3 Cross-wedding job discovery and purges (HLD §10, ADR-003 §7)
**How jobs run without BYPASSRLS.** The scheduled jobs live in the same JVM and use the same `wf_app` pool. They never read tenant tables across weddings directly. Each job calls one discovery function that returns **ids only**, then processes each wedding in its own transaction with `app.wedding_id` bound, under normal RLS. A separate job role with `BYPASSRLS` was rejected: it would put a full-bypass credential in the runtime and need a second `DataSource`, in exchange for saving a handful of functions.

| Function | Returns / does | Used by |
|---|---|---|
| `wedding.lifecycle_due(p_now timestamptz)` | `(wedding_id, from_status, to_status)` for `PLANNING` weddings with `(event_date + 1)::timestamp AT TIME ZONE time_zone <= p_now` (D-23: 00:00 the day after the event, wedding tz), and `COMPLETED` ones with `(event_date + 30)::timestamp AT TIME ZONE time_zone <= p_now` (WED-4, D-11) | lifecycle job (hourly) |
| `wedding.retention_due(p_now timestamptz)` | `(wedding_id)` where `retention_published_at IS NULL` and the anchor date + 12 months has passed: anchor = `event_date` for `COMPLETED`/`ARCHIVED`; `LEAST((cancelled_at AT TIME ZONE time_zone)::date, event_date)` for `CANCELLED` (D-23) | retention job (daily) |
| `notification.claim_due_emails(p_limit int, p_lease interval)` | Atomically claims up to `LEAST(p_limit, 100)` due rows (`PENDING` and `not_before <= now()`, or `SENDING` with an expired lease) with `FOR UPDATE SKIP LOCKED`, sets `status = 'SENDING'`, `claimed_until = now() + p_lease`, returns `(id, wedding_id)` | email dispatcher (every 5 s) |
| `notification.sent_count_since(p_since timestamptz)` | `integer`: attempts since `p_since` (daily provider quota, ADR-006) | email dispatcher |
| `notification.purge_finished_emails(p_before timestamptz)` | Deletes `SENT/FAILED/CANCELLED` rows with `finished_at < p_before` (90 days); returns the count | daily |
| `guest.purge_expired_import_batches(p_now timestamptz)` | Deletes `PREVIEWED` batches with `expires_at < p_now`; nulls `preview` of any other leftover; returns the count | hourly |
| `platform.purge_expired_idempotency_keys(p_now timestamptz)` | Deletes rows with `expires_at < p_now` | hourly |
| `wedding.purge_closed_member_invites(p_before timestamptz)` | Deletes accepted/revoked/expired invites closed before `p_before` (30 days) | daily |

Draft of the claim function, the most delicate one:
```sql
CREATE FUNCTION notification.claim_due_emails(p_limit integer, p_lease interval)
RETURNS TABLE (id uuid, wedding_id uuid)
LANGUAGE sql VOLATILE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  UPDATE notification.email_message m
     SET status = 'SENDING', claimed_until = pg_catalog.now() + p_lease, updated_at = pg_catalog.now()
   WHERE m.id IN (SELECT e.id
                    FROM notification.email_message e
                   WHERE (e.status = 'PENDING' AND e.not_before <= pg_catalog.now())
                      OR (e.status = 'SENDING' AND e.claimed_until < pg_catalog.now())
                   ORDER BY e.not_before
                   LIMIT LEAST(p_limit, 100)
                     FOR UPDATE SKIP LOCKED)
  RETURNING m.id, m.wedding_id
$$;
```
After claiming, the worker handles each message in its own transaction with `app.wedding_id = wedding_id`: render through the SPI (which re-validates the source and may cancel), call the provider outside any DB transaction, then record the attempt and the outcome under RLS.

**Event-driven work** (`RsvpSubmitted`, `WeddingRetentionDue`, `EmailDispatched`, …) needs no function: every durable event carries `weddingId` (HLD §6), and the listener binds it before touching data.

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

- Only a superuser (or a `BYPASSRLS` role) can create a `BYPASSRLS` role [PG: sql-createrole]. So `wf_owner` is created by the superuser bootstrap, never by Flyway, which connects *as* `wf_owner` and can't create itself ([MIGRATIONS §4](MIGRATIONS_AND_ENVIRONMENTS.md#4-how-roles-are-created)).
- Role attributes such as `BYPASSRLS` aren't inherited through membership [PG: sql-createrole]. `wf_app` being a member of no role (checked by test T11) means it can't `SET ROLE` into anything either.
- **FORCE under D-21:** `wf_owner` has `BYPASSRLS`, which overrides FORCE, and `wf_app`/`wf_readonly` aren't owners, so FORCE filters no current role. It's kept so that a future owner without `BYPASSRLS` would be filtered by default (ADR-003 §5).

Runtime safety settings (bootstrap, `ALTER ROLE … SET`):
```sql
ALTER ROLE wf_app      SET statement_timeout = '15s';
ALTER ROLE wf_app      SET lock_timeout = '5s';                 -- bounds lock waits; 55P03 → retryable (CONCURRENCY §0)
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
| `guest.import_batch` | S I U | S | purge by function |
| `invitation.invitation` | S I U D | S | |
| `invitation.rsvp_response` | S I U D | S | |
| `invitation.rsvp_submission` | S I U D | S | U: scrub (PRV-3); D: retention |
| `seating.seating_plan`, `seating.seating_table`, `seating.seat_assignment` | S I U D | S | |
| `notification.email_message` | S I U D | S | D: `cancelAll` on wedding deletion |
| `notification.email_attempt` | S I | S | append-only |
| `audit.audit_entry` | **I** | S | append-only by privilege (PRV-5) |
| `platform.idempotency_key` | S I | — | purge by function |
| `platform.event_publication` | S I U D | S | Modulith registry |
| `platform.spring_session`, `platform.spring_session_attributes` | S I U D | **—** | bearer credentials |
| `platform.flyway_schema_history` | — | S | |

Functions: `EXECUTE` on `platform.ctx_*` to `wf_app, wf_readonly`; on every `SECURITY DEFINER` function in §4 to `wf_app` only.

### 5.4 The read-only role under RLS
`wf_readonly` is subject to the same wedding-keyed policies. After slice 7.6, reading one wedding's data takes an explicit, deliberate step: `SELECT set_config('app.wedding_id', '<uuid>', false);` in the DBeaver session. It's a session-level setting, acceptable for a human session but **forbidden in application code** (§6). Cross-wedding visibility is limited to the `wedding.wedding` list (`wedding_ops_overview`) and `audit.audit_entry`, which hold no guest PII, plus `identity.app_user` (account holders' profiles; no RLS, §3.4). Without a context it sees no rows of `workspace`/`workspace_member` (no policy for it there). This matches P5 (operator access "tightly limited"). It is friction, not a hard wall, since the operator can set any wedding id. Connections are logged (`log_connections = on`, [OPERATIONS §4](OPERATIONS.md#4-dbeaver-and-ad-hoc-access)).

---

## 6. Context mechanics and connection-pool safety

1. **Where it's set.** A transaction-begin hook (the Phase 3 LLD picks the exact place; the HLD suggests a custom `HibernateJpaDialect.beginTransaction`) runs one statement right after `BEGIN`:
   ```sql
   SELECT set_config('app.user_id', ?, true), set_config('app.wedding_id', ?, true);
   ```
   with `''` for an absent value. `is_local = true`: "the new value will only apply during the current transaction" [PG: functions-admin]. Bind parameters are allowed, which `SET LOCAL` doesn't support (HLD §8).
2. **When the context is bound inside an open transaction** (provisioning learns `app.user_id` after the upsert; the public RSVP learns `app.wedding_id` from the token lookup; wedding creation binds the new id), the binder calls the same `set_config(…, true)` immediately (HLD §13, Phase 3).
3. **Every transaction is covered:** `REQUIRES_NEW` gets its own connection and `BEGIN`, and async `@ApplicationModuleListener` transactions bind `WeddingContext` from the event's `weddingId` first. `JdbcClient` queries in a JPA transaction use the same connection (Spring exposes the JPA transaction's connection to JDBC access through `HibernateJpaDialect`), so they see the same settings.
4. **Pool safety.** A transaction-local setting reverts at `COMMIT` or `ROLLBACK`, so a pooled connection never carries a context into the next borrower. Code outside a transaction runs in autocommit: no hook, no context, **zero rows** (fail closed). `open-in-view: false` keeps lazy loading from happening outside the transaction. Banned in application code: `SET app.…`, `set_config(…, false)`, `SET ROLE`, `SET SESSION AUTHORIZATION`. An ArchUnit/grep check covers the code, and test T8 covers the pool.
5. **Read-only transactions** may call `set_config`. It changes a setting, not data, so it isn't blocked by `default_transaction_read_only` (expected behaviour, pinned by test T13, which runs as `wf_readonly`).

---

## 7. Tests that prove isolation

All run against PostgreSQL 18 in Testcontainers with the real roles. The app under test connects as `wf_app`, never as the container superuser; a startup assertion in the test profile checks `current_user = 'wf_app'` (otherwise every RLS test would pass vacuously).

| # | Test | Proves | Slice |
|---|---|---|---|
| T1 | Generated API suite: every wedding-scoped operation in the OpenAPI spec, called as a member of another wedding → 404 and no side effects (ADR-003 §8, PRD §8.3) | Layers 1–2 | 7.1+ |
| T2 | For each wedding-owned table: with context A, `SELECT` returns only A's rows; with no context, 0 rows; `INSERT` with `wedding_id = B` under context A → `42501` | RLS `USING`/`WITH CHECK` | 7.6 |
| T3 | Insert a seat assignment `(A, table_A, guest_B)` → `23503` at commit; an RSVP answer with a meal option of wedding B → `23503` | Composite FKs (SEAT-6, RSVP-3) | 7.5, 7.8 |
| T3b | Public `PUT /rsvp` with a guest id of another household of the same wedding → 409 and nothing written (app rule; also `23503` if Q-21 is accepted) | RSVP-2 | 7.5 |
| T4 | Catalog: `pg_roles.rolbypassrls` is false for `wf_app`/`wf_readonly` and true for `wf_owner`; no relation or function is owned by `wf_app` | D-21 roles | V1 |
| T5 | Catalog: every table with a `wedding_id` column has `relrowsecurity` **and** `relforcerowsecurity` and at least one policy (except `audit_entry`'s insert-only shape); every FK whose two tables are in different schemas is `condeferrable AND condeferred`, has `confdeltype = 'a'` (NO ACTION), and references a PK or `(wedding_id, …)` key | D-10, D-20 | 7.6 (FK part: V1) |
| T6 | Privilege matrix: `has_table_privilege` for every (role, table, privilege) equals §5.3 exactly; `PUBLIC` has nothing | Grants | V1 |
| T7 | Definer functions: `prosecdef`, `proconfig` contains `search_path=pg_catalog, pg_temp`, owner `wf_owner`, `has_function_privilege('public', …, 'EXECUTE')` false; behaviour: unknown, revoked and malformed hashes return no row | §4 hardening | 7.2, 7.5 |
| T8 | Pool leak: on a 1-connection pool, run a transaction with context A, then a transaction with no context → `current_setting('app.wedding_id', true)` is `NULL` or `''`, and reads return 0 rows | §6 | V1 (hook), 7.6 |
| T9 | D-21 backfill: with FORCE RLS on, a migration-style `UPDATE` run as `wf_owner` touches every row; the same `UPDATE` as `wf_app` without context touches 0 | BYPASSRLS vs FORCE | 7.6 |
| T10 | Async listener: deliver an event for wedding A and assert the listener's writes carry A and that it reads nothing of B | §6.3 | 7.5 |
| T11 | `pg_auth_members` has no row with `member = wf_app`; `SET ROLE wf_owner` as `wf_app` → `42501` | No escalation | V1 |
| T12 | As `wf_app`: `UPDATE`/`DELETE`/`SELECT` on `audit.audit_entry` → `42501` | Append-only audit | 7.2 |
| T13 | As `wf_readonly`: any `INSERT` → `25006`; `SELECT` on `platform.spring_session` → `42501`; `set_config` works | Ops role | V1 |
