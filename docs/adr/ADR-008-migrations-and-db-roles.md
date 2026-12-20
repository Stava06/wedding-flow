# ADR-008 — Migration strategy and database roles

| | |
|---|---|
| Status | **Accepted** (2026-12-16, Phase 2 initial-schema gate approved by the owner) |
| Deciders | Product owner (approval), database architect (proposal) |
| Related | CLAUDE.md (Flyway only, `ddl-auto: validate`, no edits to applied migrations, no `clean` on shared environments, orchestrator-assigned versions); **D-21**; D-10; ADR-002 (Flyway 12.11 via the Boot BOM, PostgreSQL 18); ADR-006; [MIGRATIONS_AND_ENVIRONMENTS](../database/MIGRATIONS_AND_ENVIRONMENTS.md); [TENANCY_AND_SECURITY §5](../database/TENANCY_AND_SECURITY.md#5-database-roles-and-grants) |

## Context
D-21 fixed the shape: a dedicated migration/owner role with `BYPASSRLS`, used only for migrations; an app runtime role without bypass; `FORCE ROW LEVEL SECURITY` kept as defence in depth. Still open: how roles come into existence (Flyway can't create the role it connects as, and only superusers or roles that already have `BYPASSRLS` can create a `BYPASSRLS` role, per the PostgreSQL 18 `CREATE ROLE` reference; WeddingFlow uses the superuser), where migrations run, how versions are organized across 8 modules, and which change rules apply.

## Problem
Define the migration pipeline and the role model so that the schema is reproducible in every environment, a compromised runtime can't change the schema or bypass RLS, and multi-module development doesn't produce migration conflicts.

## Alternatives
| Topic | Options | Choice |
|---|---|---|
| Who creates roles and databases | (a) **A superuser bootstrap script** (Docker `initdb.d`, the same script in Testcontainers and on the VM); (b) Flyway with a `CREATEROLE` owner; (c) manual SQL per environment | **(a)**. (b) can't create a `BYPASSRLS` role and puts cluster-global objects into a per-database history; (c) drifts |
| Where migrations run in the demo | (a) Flyway at app startup with owner credentials; (b) **a one-shot `migrate` container (same image, `migrate` command; amended, see Status) before the app starts**; (c) the Flyway CLI image | **(b)**. (a) leaves the `BYPASSRLS` owner password in the internet-facing runtime; (c) adds a second artifact whose Flyway version can drift from the app's BOM. Locally and in tests, (a) is kept for convenience |
| Version organization | (a) **One global sequence, per-module folders**; (b) one Flyway instance and history per module schema | **(a)**. (b) allows cross-module FKs (D-20) to be created before their target exists, and gives N histories to reason about. CLAUDE.md already requires orchestrator-assigned global numbers |
| Grants | (a) **Explicit `GRANT` per object in the migration that creates it**, checked by a privilege-matrix test; (b) `ALTER DEFAULT PRIVILEGES` | **(a)**. (b) would silently grant `UPDATE/DELETE` on append-only tables such as `audit_entry` |
| Owner role shape | (a) **One `wf_owner` LOGIN role with `BYPASSRLS`, owning everything**; (b) a NOLOGIN owner plus a LOGIN migrator that `SET ROLE`s | **(a)**. Role attributes aren't inherited through membership (PG `CREATE ROLE`), so (b) adds a `SET ROLE` step for no gain at this scale |

## Decision
1. **Roles** (created by the bootstrap script as the superuser): `wf_owner` (LOGIN, `BYPASSRLS`, no superuser/createdb/createrole; owns database `weddingflow` and every object in it; used only by Flyway), `wf_app` (LOGIN, `NOBYPASSRLS`, `NOINHERIT`, member of no role; runtime and jobs; per-role `statement_timeout 15s`, `lock_timeout 5s`, `idle_in_transaction_session_timeout 60s`), `wf_readonly` (LOGIN, `NOBYPASSRLS`, `default_transaction_read_only = on`; DBeaver), `keycloak` (owns database `keycloak` only). Exact grants: TENANCY §5.3.
2. **Flyway**: one location `db/migration` with per-module folders, one global version sequence assigned by the orchestrator, history in `platform.flyway_schema_history`, `clean-disabled`, `validate-on-migrate`, `out-of-order=false`. Every migration sets `lock_timeout`, and creates its objects with their GRANTs (and, from slice 7.6, their RLS policies) in one transaction.
3. **Change rules**: never edit an applied migration (CI blocks modification or deletion of an existing `V*.sql` on `main`); expand/contract; destructive changes need owner approval; backfills that need secrets (D-14) are idempotent app jobs, not SQL migrations; no `R__` migrations; no extensions.
4. **Demo pipeline**: `docker compose run --rm migrate` → `up -d app`; the runtime container has `spring.flyway.enabled=false` and only `wf_app` credentials.
5. **Tests**: clean migrate + Hibernate `validate` on every PR; catalog tests (roles, ownership, RLS flags, deferrable cross-schema FKs, privilege matrix, definer hardening); the D-21 backfill test; an upgrade test from the previous release once releases exist.

## Rationale
The bootstrap/migration split follows from what PostgreSQL allows (only superusers create `BYPASSRLS` roles) and from what belongs in a database's history (schema objects and grants, not cluster roles). Keeping the owner credential out of the runtime is what gives D-21 its value: RLS can't be bypassed or switched off by a compromised app, because the app has neither the bypass attribute nor ownership.

## Consequences
- A change to role attributes after a volume exists isn't applied by re-running Compose (`initdb.d` runs only on an empty data directory). It's a runbook step (`ALTER ROLE` as the superuser).
- New tables always need an explicit `GRANT` line; forgetting one fails the privilege-matrix test, not production.
- The DEMO deploy has one more step (the migrate run). A failed migration leaves the old app running on the old schema.

## Risks
- **Testcontainers suites that connect as the container superuser** would make every RLS test pass vacuously. Mitigation: a startup assertion that `current_user = 'wf_app'` in the test profile.
- **Flyway/Boot property names** (`spring.flyway.default-schema`, `create-schemas`, `clean-disabled`) are to be re-verified against Boot 4.2 and Flyway 12.11 in the Phase 6 spike.
- **Owner password reuse across environments.** Mitigation: per-environment secrets in `.env` (never committed).

## Status
Accepted — Phase 2 initial-schema gate approved by the owner on 2026-12-16 (with decisions D-26…D-34).

*Amendment (2026-12-18, PR #40 as built; recorded by the post-stack follow-up PR).* The one-shot step runs the app image with the `migrate` **command** (the container's argument), not a Spring `migrate` profile: the command runs Flyway as `wf_owner` and exits, so no profile can switch it on by accident in the long-running app, whose own Flyway stays off (`SPRING_FLYWAY_ENABLED=false`). The decision (b) and its rationale are unchanged.
