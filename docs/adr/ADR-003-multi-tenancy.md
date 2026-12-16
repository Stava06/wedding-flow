# ADR-003 — Multi-tenancy model

| | |
|---|---|
| Status | **Accepted** (2026-12-16, Phase 1 gate approved by the owner) |
| Related | D-04, D-10, IAM-5, SEAT-6, US-02; [HLD §8](../architecture/HLD.md#8-multi-tenancy-d-10); Phase 2 `database/TENANCY_AND_SECURITY.md` |

## Context
A workspace owns weddings (D-04). Users reach a wedding through a **wedding membership** (`OWNER`/`EDITOR`/`VIEWER`). Guests reach exactly one household through a token (A-08). Almost all business data is wedding-owned. Planner workspaces (Phase 9) will own many weddings and add couples as wedding members. A tenant-isolation bug would leak guest PII (PRD §10).

## Problem
Define the isolation unit, how the tenant is resolved per request, and which layers enforce isolation, without over-building for the MVP.

## Alternatives
| Option | For | Against |
|---|---|---|
| **A. Shared tables, `wedding_id` discriminator, app guard + composite FKs, RLS later** | One schema set; cheap; fine-grained (per wedding, which matches the membership model); RLS adds a DB-enforced second wall | Every query must be scoped; RLS needs careful role and context setup |
| B. Schema per tenant | Strong separation | Thousands of schemas, migrations × N, and the wrong unit: a planner workspace spans weddings, and couples join single weddings |
| C. Database per tenant | Strongest separation | Cost and operations are impossible at ≤ $20/month |
| D. `workspace_id` as the tenant key | Matches "workspace is the tenant" | Access is granted per *wedding* (a couple invited into a planner's workspace sees only their wedding). Scoping by workspace would over-grant |
| E. Hibernate `@TenantId` / filters | Automatic scoping in JPA | Doesn't cover `JdbcClient` aggregate queries; implicit magic; RLS gives a stronger and more uniform guarantee |

## Decision
**Option A**, with these rules:
1. **Isolation unit = wedding.** The tenant key on wedding-owned tables is `wedding_id`. The workspace is the *ownership and billing container*; the wedding is the *access-control unit*. Workspace-level tables (`identity` schema) are scoped by membership in that workspace.
2. **Resolution:** wedding-scoped endpoints are `/api/v1/weddings/{weddingId}/…`. `WeddingAccess.require(weddingId, minRole)` checks membership for `CurrentUser(iss, sub)`.
   - Not a member → **404** (IAM-5). The same Problem body is returned for "doesn't exist".
   - Member but insufficient role → 403.
   - The guard yields a `WeddingContext`. A transaction-begin hook then runs `SELECT set_config('app.wedding_id', :id, true)` at the start of **every** transaction (including `REQUIRES_NEW` and async listeners), not inside the guard itself (HLD §8). `set_config` is used because `SET LOCAL` can't take bind parameters.
   - **WED-4:** for write intents, the guard rejects an `ARCHIVED` wedding with 409 `wedding-archived`. This is the single enforcement point for "archived is read-only". *(Amended by D-37, 2026-12-16: a `CANCELLED` wedding is read-only too and also gets 409 for write intents; wedding deletion, PRV-3 single-guest erasure and the export stay allowed, LLD §3.2.)* The membership query runs on **every** request: no caching across requests, so a revocation takes effect immediately.
3. **Query scoping:** every lookup of a child resource is `(wedding_id, id)`. IDs in paths and bodies are treated as untrusted.
4. **DB structural guard:** composite unique `(wedding_id, id)` on wedding-owned parents; composite FKs `(wedding_id, parent_id) → parent(wedding_id, id)` for every intra-wedding reference.
5. **RLS (D-10):** the schema is RLS-ready from V1. The app connects as a non-owner role without `BYPASSRLS`. Policies `USING (wedding_id = NULLIF(current_setting('app.wedding_id', true), '')::uuid)` are enabled in slice 7.6. The missing-ok form means a missing context returns no rows rather than an error. **Migrations run as the owner role, which has `BYPASSRLS` (D-21)**; without the bypass, a data backfill would match 0 rows and still succeed. `BYPASSRLS` overrides `FORCE ROW LEVEL SECURITY`, and the app and read-only roles aren't owners, so under D-21 **FORCE filters no current role**. It's kept only as defence in depth, in case table ownership ever moves to a role without `BYPASSRLS`. Tests cover both directions. Membership tables, which are read *before* a wedding context exists, get user-keyed policies (`app.user_id`).
6. **Public RSVP path:** the tenant is unknown until the token resolves. Resolution goes through one narrow mechanism (proposal: a `SECURITY DEFINER` function returning `(wedding_id, invitation_id)` for a token hash), and the context is then set as above.
7. **Cross-tenant jobs** (lifecycle, retention, email dispatch) iterate per wedding and set the context for each one, or use a dedicated job role whose RLS policies are documented. Chosen in Phase 2.
8. **Isolation test suite:** a parameterized integration test calls every wedding-scoped operation in the OpenAPI spec as a member of a *different* wedding and asserts 404 with no side effects (PRD §8.3).

## Rationale
The wedding is the unit that membership, tokens and retention all hang off, so it's the right tenant key. The app guard gives correct HTTP semantics (404). Composite FKs make cross-wedding references impossible to *store*. RLS makes a forgotten `WHERE` clause return nothing instead of leaking. Shipping the first slice before enabling RLS (D-10) lets the policies be designed against real queries.

## Consequences
- `wedding_id` is denormalized onto every wedding-owned row, including deep children (assignments, RSVP responses). That's a small storage cost and it makes the composite FKs and RLS possible.
- Workspace-level data (profile, workspaces) is protected by the app guard only (RLS policies keyed by user are a Phase 2 option).
- Planner workspaces will need a "workspace admin sees all its weddings" rule. That becomes an extra membership path in `WeddingAccess`; the data model doesn't change.

## Risks
- **Cross-module composite FKs:** SEAT-6 requires `seating.assignment(wedding_id, guest_id) → guest.guest(wedding_id, id)`, which crosses a module schema boundary (HLD R1; decided as D-20).
- **The RLS context leaks across pooled connections** if session-level `set_config(…, false)`/`SET` is used, or if code runs outside a transaction. Mitigation: only the transaction-local form, from the begin hook; add a test that a fresh connection sees no rows.
- **Cross-module FK delete order:** `ON DELETE RESTRICT` is checked immediately, and Hibernate doesn't guarantee flush order across repositories. **Decided (D-20):** `NO ACTION DEFERRABLE INITIALLY DEFERRED`, checked at commit.
- **404 vs 403 consistency:** endpoints must not reveal existence through timing or different error bodies. Covered by the isolation suite.

## Status
Accepted — Phase 1 architecture gate approved by the owner on 2026-12-16 (with decisions D-20…D-25).
