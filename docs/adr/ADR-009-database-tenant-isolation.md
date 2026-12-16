# ADR-009 — Database tenant isolation: composite FKs and RLS mechanics

| | |
|---|---|
| Status | **Accepted** (2026-12-16, Phase 2 initial-schema gate approved by the owner) |
| Deciders | Product owner (approval), database architect (proposal) |
| Related | ADR-003 (Accepted: wedding is the isolation unit; RLS after the first slice), D-10, D-14, D-20, D-21, D-22, IAM-5, SEAT-6, RSVP-2, US-02; HLD §8, R2; [TENANCY_AND_SECURITY](../database/TENANCY_AND_SECURITY.md) |

## Context
ADR-003 decided *what* isolates tenants (wedding key, app guard, composite FKs, RLS from slice 7.6) and left the database mechanics to Phase 2: how the context reaches PostgreSQL, which tables get which policies, how code that runs before a context exists (membership lookup, `/users/me`, public token lookup, co-owner invite acceptance, cross-wedding jobs) works without `BYPASSRLS`, and how the result is proved. PostgreSQL facts this relies on (PG 18 manual, checked 2026-12-16): FK, unique and PK checks bypass RLS; superusers and `BYPASSRLS` roles always bypass it; owners bypass it unless `FORCE`; a table with RLS and no policy denies everything; `INSERT … ON CONFLICT` checks proposed rows against `SELECT` policies; `TRUNCATE` isn't subject to RLS; `SECURITY DEFINER` functions must pin `search_path` with `pg_temp` last.

## Problem
Choose the context mechanism, the policy model and the escape hatches, so that a forgotten `WHERE wedding_id` can never return or change another wedding's rows, while public, pre-context and background paths keep working, and pooled connections never leak context.

## Alternatives
| Topic | Options | Choice |
|---|---|---|
| Context carrier | (a) **Custom settings `app.wedding_id`/`app.user_id` via `set_config(…, true)` at transaction begin**; (b) `SET ROLE` to a per-tenant role; (c) session-level `SET` at connection checkout | **(a)**. (b) needs a role per wedding; (c) leaks context across pooled connections if a reset is ever missed |
| Policy key for membership tables | (a) **User-keyed policies (`app.user_id`) plus wedding-keyed ones**; (b) a `SECURITY DEFINER` membership lookup | **(a)** for `wedding_member`, `wedding` (members can see their weddings), `workspace`, `workspace_member`: plain SQL stays usable for `/users/me` |
| Public token and invite lookup | (a) **Narrow `SECURITY DEFINER` functions `token_hash → ids`**; (b) a permissive policy on `token_hash` | **(a)**. (b) would need a context-free policy on a tenant table |
| Cross-wedding jobs | (a) **Definer discovery and purge functions returning ids or counts; the work runs per wedding with context set**; (b) a job role with `BYPASSRLS`; (c) `BYPASSRLS` on `wf_app` | **(a)**. (b) puts a full-bypass credential in the runtime and needs a second pool; (c) defeats RLS |
| Cross-household guard for RSVP answers | (a) App rule under the household lock; (b) a 3-column composite FK `(wedding_id, household_id, guest_id)` | **Both (D-32):** (b) adopted as the single D-20 exception; (a) stays as the first line for clean 4xx errors |

## Decision
1. **Context:** a transaction-begin hook runs `SELECT set_config('app.user_id', ?, true), set_config('app.wedding_id', ?, true)`; binding a context inside an open transaction calls the same thing. Session-level `SET`/`set_config(…, false)`, `SET ROLE` and `SET SESSION AUTHORIZATION` are banned in application code.
2. **Functions:** `platform.ctx_wedding_id()`/`ctx_user_id()` = `NULLIF(current_setting(name, true), '')::uuid`, `STABLE`, inlinable. A missing context returns no rows.
3. **Policies (slice 7.6, then in the creating migration of every new table):** `ENABLE` + `FORCE`, a policy `TO wf_app, wf_readonly` with `USING`/`WITH CHECK (wedding_id = ctx_wedding_id())` on every wedding-owned table; user-keyed `SELECT` policies on `wedding`, `wedding_member`, `workspace`, `workspace_member`; INSERT-only policy on `audit_entry`. No RLS on `app_user`, `spring_session*`, `event_publication`, `flyway_schema_history`, each with a stated reason (TENANCY §3.4).
4. **Definer functions** (owned by `wf_owner`, `SET search_path = pg_catalog, pg_temp`, `EXECUTE` revoked from `PUBLIC` and granted to `wf_app` in the same migration): `resolve_invitation_token`, `resolve_member_invite_token`, `lifecycle_due`, `retention_due`, `claim_due_emails`, `reap_dead_emails`, `sent_count_today`, `weddings_in_my_personal_workspace`, `co_owner_personal_workspace_id` (amended by D-40, 2026-12-16, replacing `personal_workspace_id`; TENANCY §4.3), and five purge functions (`purge_finished_emails`, `purge_expired_import_batches`, `purge_expired_idempotency_keys`, `purge_expired_audit_entries`, `purge_closed_member_invites`). They return ids and counts only. None of them takes a caller-supplied time cutoff: each computes its cutoff from `now()` plus an interval fixed in its body, so a buggy caller can't purge or anonymize every tenant early (TENANCY §4.3).
5. **Composite FKs:** `UNIQUE (wedding_id, id)` on every wedding-owned parent; `(wedding_id, x_id) → (wedding_id, id)` for every intra-wedding reference; cross-module ones `DEFERRABLE INITIALLY DEFERRED` (D-20). No global unique constraint on a client-controlled value (covert-channel rule).
6. **Proof:** the T1–T13 tests in TENANCY §7, including catalog tests that fail the build if a `wedding_id` table lacks FORCE RLS or a policy, and the pool-leak test.

## Rationale
Transaction-local settings are the only carrier that is both parameterizable and automatically reset on every pooled connection. User-keyed policies keep the pre-context reads simple SQL. Definer functions turn every legitimate cross-tenant need into a small, reviewable, tested surface, instead of a role that can see everything.

## Consequences
- Every transaction carries one extra round trip (`set_config`).
- New wedding-owned tables cost an `ENABLE/FORCE/POLICY` block; the catalog test makes forgetting it a build failure.
- The read-only ops role must set `app.wedding_id` explicitly to read a wedding's data (deliberate friction, P5).

## Risks
- **RLS doesn't stop SQL injection** (injected SQL can call `set_config`). Mitigation: parameterized SQL only, enforced by review and ArchUnit.
- **The empty-string behaviour of an unset custom setting** is observed rather than documented; it's pinned by a test.
- **Definer functions are privileged code.** Mitigation: hardening checks in tests (`prosecdef`, `proconfig`, no `PUBLIC` execute), ids-only results, review of every change.

## Status
Accepted — Phase 2 initial-schema gate approved by the owner on 2026-12-16 (with decisions D-26…D-34).
