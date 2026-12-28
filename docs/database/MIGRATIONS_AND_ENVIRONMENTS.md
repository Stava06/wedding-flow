# WeddingFlow — Migrations and Environments

| | |
|---|---|
| Status | **ACCEPTED** (Phase 2 initial-schema gate approved by the owner 2026-12-16). Decisions **D-26…D-34** (2026-12-16) apply; where the text below says "Q-15…Q-23" or "proposed/recommended" for those, read the decision (Q-n → D-(n+11)) |
| Last updated | 2026-12-16 |
| Decisions applied | CLAUDE.md (Flyway only, `ddl-auto: validate`, no edits to applied migrations, no `clean` on shared environments, versions assigned by the orchestrator); D-10, D-21, D-25; HLD §13.9; accepted [ADR-008](../adr/ADR-008-migrations-and-db-roles.md) |

PostgreSQL behaviour cited as `[PG: page]` = `https://www.postgresql.org/docs/18/<page>.html`, checked 2026-12-16.

Nothing in this document has been installed, run or provisioned. Docker, the JDK and Maven are not on the machine yet (PROJECT_STATUS); every command below is a plan for Phase 6.

---

## 1. Rules

1. **Flyway is the only way the schema changes.** Hibernate runs with `ddl-auto: validate`. Framework schema auto-creation is off (`spring.session.jdbc.initialize-schema=never`, `spring.modulith.events.jdbc.schema-initialization.enabled=false`), so framework tables are versioned migrations owned by `wf_owner`.
2. **An applied migration is never edited**, not even whitespace (Flyway's checksum validation fails on any change). A mistake is fixed by a new migration. CI enforces this: a check fails if a PR **modifies or deletes** an existing `V*.sql` file that exists on `main` (`.github/scripts/check-migrations.sh`: on a PR, `git diff --name-status --find-renames` against the **merge base** with `main`, so only the PR's own changes count; on a push to `main`, against the commit before the push; only added files pass. Two PRs that each add the same version both pass alone; the duplicate fails the convention check on the push run of whichever merges second, so update a stale PR branch before merging).
3. **One version sequence for the whole database**, across all modules (HLD §13.9). The orchestrator assigns numbers (CLAUDE.md); a PR that needs one asks for it. Flyway fails on duplicate versions, and `outOfOrder=false` makes a late-merged lower number fail loudly instead of being applied silently.
4. **Expand/contract for every change that could break a running version.** Expand (add nullable column / new table / new index) → deploy code that writes both → backfill → contract (add `NOT NULL`, drop old column) in a **later** release. The single-VM demo has short downtime during deploys, but the discipline costs little and keeps rollbacks possible (the previous app version still works on the expanded schema).
5. **Destructive changes** (drop column/table, narrowing types, deleting data) need explicit owner approval (CLAUDE.md approval gates) and are flagged in the PR template's "Destructive change" box.
6. **`flyway clean` is disabled everywhere** (`spring.flyway.clean-disabled=true`, which is also the default). The only exception is an explicit opt-in profile `local-reset` on a developer machine. Tests never clean: each test run gets a fresh Testcontainers database.
7. **Each migration is one transaction** (PostgreSQL has transactional DDL), and it creates its objects, their constraints, **their GRANTs**, and, from slice 7.6 on, **their RLS policies** together. A table never exists without its privileges and policies, not even for one deploy.
8. **Lock safety:** every migration starts with `SET lock_timeout = '5s';` so a migration that can't get a lock fails fast instead of queueing every app query behind it. At A-03 scale (≤ 100 weddings, tables of ≤ 100k rows) plain `CREATE INDEX` takes milliseconds. `CREATE INDEX CONCURRENTLY` (which can't run inside a transaction and needs Flyway's per-script `executeInTransaction=false`) is reserved for a real need.
9. **Data backfills that need secrets are not migrations.** SQL migrations run as `wf_owner` in the migrate step, which has no AES key (D-14). Anything that needs token generation or encryption (for example, creating invitations for existing households) is an idempotent application job (`INSERT … ON CONFLICT DO NOTHING`), released in the same PR as the migration.
10. **No repeatable (`R__`) migrations** in the MVP. Functions and policies change through versioned migrations, so their history is reviewable and ordered relative to the tables they depend on.
11. **No PostgreSQL extensions** (none needed; see DATABASE_DESIGN §7). Adding one is an ADR-level change, since `CREATE EXTENSION` usually needs a superuser.

---

## 2. Flyway layout

```
backend/src/main/resources/db/
  migration/                 # Flyway location (scanned recursively)
    platform/   V1__platform_baseline.sql
    identity/   V2__identity_users_and_workspaces.sql
    audit/      V3__audit_log.sql
    notification/ V4__notification_email_queue.sql
    notification/ V5__notification_quota_counts_real_sends.sql
    wedding/    V6__wedding_core.sql
    guest/      V7__guest_households_guests_tags_import.sql
    invitation/ V8__invitation_core.sql
    ...
```
The role and database bootstrap lives in `backend/db/bootstrap/`: it is not a Flyway location and is not packaged into the app jar (§4).
- Per-module folders keep ownership visible in reviews (CODEOWNERS-style). Flyway scans subfolders of a location, so `classpath:db/migration` finds them all. Versions are still one global sequence; the folder is just organization.
- File name: `V<n>__<module>_<what>.sql`; `<module>` must match the folder (checked by a small CI script).

Configuration (Spring Boot properties; Phase 6 validates the exact names against Boot 4.2):
```yaml
spring:
  flyway:
    enabled: true                       # false in the DEMO runtime container (§5.3)
    url: ${WF_DB_URL}
    user: wf_owner
    password: ${WF_OWNER_PASSWORD}
    schemas: platform,identity,wedding,guest,invitation,seating,notification,audit
    default-schema: platform            # flyway_schema_history lives in platform
    create-schemas: true                # schemas created by (and owned by) wf_owner
    clean-disabled: true
    validate-on-migrate: true
    out-of-order: false
    baseline-on-migrate: false
    locations: classpath:db/migration
  jpa:
    open-in-view: false
    hibernate.ddl-auto: validate
```
The schema history table goes in the first schema listed (or `defaultSchema`), and Flyway creates the listed schemas if they're missing ([Redgate Flyway docs: schema history table, default schema](https://documentation.red-gate.com/fd/flyway-default-schema-setting-277578987.html), checked 2026-12-16). Because `create-schemas` makes `wf_owner` the owner of every schema, no superuser is needed after bootstrap.

### 2.1 V1 — platform baseline (Phase 6)
Draft:
```sql
SET lock_timeout = '5s';

GRANT USAGE ON SCHEMA platform, identity, wedding, guest, invitation, seating, notification, audit
  TO wf_app, wf_readonly;

-- context functions (TENANCY §3.1)
CREATE FUNCTION platform.ctx_wedding_id() RETURNS uuid LANGUAGE sql STABLE
  AS $$ SELECT NULLIF(pg_catalog.current_setting('app.wedding_id', true), '')::uuid $$;
CREATE FUNCTION platform.ctx_user_id() RETURNS uuid LANGUAGE sql STABLE
  AS $$ SELECT NULLIF(pg_catalog.current_setting('app.user_id', true), '')::uuid $$;
REVOKE ALL ON FUNCTION platform.ctx_wedding_id(), platform.ctx_user_id() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.ctx_wedding_id(), platform.ctx_user_id() TO wf_app, wf_readonly;

-- Spring Session JDBC (verbatim shape, lower-case names; DATABASE_DESIGN §4.6)
CREATE TABLE platform.spring_session ( ... );
CREATE TABLE platform.spring_session_attributes ( ... );
GRANT SELECT, INSERT, UPDATE, DELETE ON platform.spring_session, platform.spring_session_attributes TO wf_app;

-- Spring Modulith event publication registry (DATABASE_DESIGN §4.6)
CREATE TABLE platform.event_publication ( ... );
GRANT SELECT, INSERT, UPDATE, DELETE ON platform.event_publication TO wf_app;
GRANT SELECT ON platform.event_publication TO wf_readonly;

-- API idempotency keys (+ purge function, TENANCY §4.3)
CREATE TABLE platform.idempotency_key ( ... );
GRANT SELECT, INSERT, UPDATE ON platform.idempotency_key TO wf_app;   -- UPDATE completes the placeholder row (CONCURRENCY §8)

GRANT SELECT ON platform.flyway_schema_history TO wf_readonly;
```

---

## 3. Planned migration sequence (proposal; numbers are assigned by the orchestrator)

**Renumbered (Phase 6, slice 7.2):** audit is V3, notification V4 and wedding V5 (the design had wedding V3, audit V4, notification V5), because merge order must equal version order under `outOfOrder=false`, and the three PRs merge in dependency order: `audit` and `notification` depend on no business module, and `wedding` depends on both (HLD §5.1). **Renumbered again (2026-12-17):** the #30 review follow-up (PR #33) merged first as **V5**, so wedding is **V6** and every later planned number moves up by one (guest V7, invitation V8, RSVP V9, RLS V10, seating V11). **Reordered (2026-12-21, slice 7.8):** the orchestrator assigned **V10 to seating** and moved row-level security to **V11**, so one RLS migration covers every wedding-owned table, seating included. Planned numbers stay proposals until the orchestrator assigns them; older decision records (D-34, D-40, D-46) quote the numbers of their day.

| V | Slice (ROADMAP) | Content | RLS |
|---|---|---|---|
| V1 | Phase 6 foundation | Schema grants, `platform.ctx_*` functions, `spring_session*`, `event_publication`, `idempotency_key` + `purge_expired_idempotency_keys` | — |
| V2 | 7.1 identity & workspace | `identity.app_user`, `workspace`, `workspace_member` | (added in V11) |
| V3 | 7.2 wedding (audit) | `audit.audit_entry` (first audited actions: membership changes, PRV-5) + `purge_expired_audit_entries` (D-30) | (V11) |
| V4 | **7.2** wedding (see note) | `notification.email_message`, `email_attempt`; `claim_due_emails`, `reap_dead_emails` (returns `kind, content_ref, request_ref` too, D-40 Δ1), `sent_count_today` (counts `SENT` attempts only, as redefined by V5), `purge_finished_emails` | (V11) |
| V5 | 7.2 (#30 review follow-up, PR #33) | Forward fix of `notification.sent_count_today()`: the daily quota counts only attempts the provider accepted (`SENT`), not failures that never reached it; same owner, grants and contract | (V11) |
| V6 | 7.2 wedding | `wedding.wedding`, `meal_option`, `wedding_member`, `member_invite`; `resolve_member_invite_token`, `lifecycle_due`, `retention_due`, `purge_closed_member_invites`, `weddings_in_my_personal_workspace`, `co_owner_personal_workspace_id` (D-40 Δ3; both read `identity.workspace` from V2, TENANCY §4.3) | (V11) |
| V7 | 7.3 guests & households + CSV (assigned; `V7__guest_households_guests_tags_import.sql`) | `guest.household`, `guest` (incl. `uq_guest_wedding_household_id`, D-32), `tag`, `guest_tag`, `import_batch`; `purge_expired_import_batches`. `import_batch` is granted `DELETE` too (TENANCY §5.3) | (V11) |
| V8 | 7.3 (see note, Q-23; assigned, `V8__invitation_core.sql`) | `invitation.invitation` (token and delivery columns) + `resolve_invitation_token` | (V11) |
| — | 7.4 invitations | No new tables: sending, reveal and regenerate use V4 and V8 | |
| V9 | 7.5 public RSVP | `invitation.rsvp_response` (incl. the D-32 household FK), `rsvp_submission` | (V11) |
| V10 | 7.8 manual seating (assigned; `V10__seating_plan_tables_assignments.sql`) | `seating.seating_plan`, `seating_table`, `seat_assignment`; unique index `uq_seating_table_name` on `seating_table (wedding_id, plan_id, lower(name))` (D-46, DATABASE_DESIGN §4.5) | (V11) |
| V11 | **7.6 RLS switched on** (assigned; `platform/V11__platform_row_level_security.sql`) | `ENABLE` + `FORCE ROW LEVEL SECURITY` and policies on every table from V2–V10, seating included (TENANCY §3) | ✓ |
| — | 7.7 dashboard | No new tables. Index additions, if measurements require them, get their own numbers | |
| V12 | 7.9 email notifications (assigned; `wedding/V12__wedding_contact_email.sql`) | `wedding.wedding.contact_email` (nullable, `ck_wedding_contact_email`), the couple's `Reply-To` for guest emails (A-09, D-85). No new table: the column inherits the V11 policies and V6 grants | (V11) |
| V13 | seating v2 (assigned; `seating/V13__seating_numbers_names_venue_items.sql`, D-95…D-99) | `seating_plan.default_table_capacity` (1–30, default 10); `seating_table.number` (backfilled per plan in id order, then `NOT NULL`, 1–9999) with `uq_seating_table_number` (`DEFERRABLE INITIALLY IMMEDIATE`, for renumbering), `couple_table` (at most one per plan, partial unique index), `group_tag_id`/`group_index` (the automatic name's seed), `name` made nullable (NULL = automatic name, D-97); drops `uq_seating_table_name` (D-46 superseded by D-97, names may repeat). New `seating.venue_item` (DANCE_FLOOR, STAGE, BAR, ENTRANCE) with its own `ENABLE` + `FORCE` RLS, `wedding_isolation` policy and grants, as every table after V11 must | ✓ (own) |
| V15 | D-106 plus-ones per person (assigned; `guest/V15__guest_plus_one_per_person.sql`) | `guest.guest.plus_one_allowance` (0–10, adults who aren't plus-ones only), `brought_by_guest_id` with the same-household FK `fk_guest_brought_by` and a partial index. Additive: existing plus-ones stay unattributed and keep counting against the household allowance, now the pool (DATABASE_DESIGN §4.3) | (V11) |
| V16 | D-106 personal links (assigned; `invitation/V16__invitation_personal_links.sql`) | `invitation.invitation.personal_links`; new `invitation.personal_invitation` (token, delivery and version columns, the deferrable guest FK, cascade with the household's invitation) with its own `ENABLE` + `FORCE` RLS, `wedding_isolation` policy and grants; `rsvp_submission.personal_guest_id`; `resolve_personal_invitation_token` (definer, `wf_app` only). Two migrations, not one, because each folder may touch only its own module's schema (ADR-007) | ✓ (own) |
| V17 | floor-map rotation (assigned; `seating/V17__seating_rotation.sql`, D-108) | `seating_table.rotation` and `venue_item.rotation` (`smallint NOT NULL DEFAULT 0`, `CHECK (rotation BETWEEN 0 AND 359)`). No new table: the columns inherit the V13 and V11 policies and grants. V14–V16 belong to other slices (`out-of-order: false`, so V17 merged after them) | (V11) |
| V18 | D-111 amendment, infant seated without family (assigned; `seating/V18__seating_attention_infant_without_family.sql`) | `seat_assignment.ck_seat_assignment_attention_reason` widened to `IN ('DECLINED', 'INFANT_WITHOUT_FAMILY')`. No new table, no backfill (the application re-checks a table at its next change). V17 (the floor-map rotation) merged first, as `out-of-order: false` requires | (V11) |
| V19 | guest relations (assigned; `guest/V19__guest_relations_and_links.sql`, D-116) | `guest.guest` gets `side`, `relation`, `relation_type_id` (composite FK to the new `guest.relation_type`, `ON DELETE SET NULL (relation_type_id)`) and `closeness`, each nullable with a CHECK, and `ck_guest_relation_one`; new `guest.relation_type` (unique name per wedding, case-insensitive) and `guest.guest_link` (a symmetric pair, `guest_a_id < guest_b_id`, unique per pair, cascading with either guest). Both new tables ship with RLS (ENABLE + FORCE + `wedding_isolation`) and grants (wf_app S I U D, wf_readonly S). Additive: existing guests stay "not set", which is how the seating helpers treated them | (V11) |
| V20 | D-118 the hall's table limit (assigned; `seating/V20__seating_plan_max_tables.sql`) | `seating_plan.max_tables` (`smallint`, nullable, `CHECK (max_tables BETWEEN 1 AND 150)`). Additive, no backfill: NULL keeps today's behaviour (the plan cap of 150). No new table: the column inherits the V11 policy and grants. V19 belongs to the guest-relations slice (D-116); with `out-of-order: false`, V20 merges after V19 | (V11) |
| V21 | D-122 plus-ones inherit their host's relation (assigned; `guest/V21__guest_plus_one_inherits_relation.sql`) | **Data only**, no schema change, nothing deleted: every plus-one with a host (`brought_by_guest_id`), not erased, whose `side`, `relation`, `relation_type_id` and `closeness` are all NULL, gets its host's four values when the host has any, matched within the same wedding (the composite FKs and `ck_guest_relation_one` hold because the values are the host's own). Versions bumped. Runs as `wf_owner` (BYPASSRLS) in one transaction; idempotent (a second run matches nothing). Pool plus-ones are left as they are. Tested in `PlusOneRelationBackfillIT` (seeded at V20, migrated, the script run again: 0 rows) | (V19) |
| V22 | SEAT-23 the AI suggestion's `FIX_WARNINGS` mode (assigned; `seating/V22__seating_suggestion_fix_warnings.sql`) | Widens two closed lists of `seating_suggestion`: `ck_seating_suggestion_mode` gains `FIX_WARNINGS` and `ck_seating_suggestion_error_code_value` gains `NOTHING_TO_FIX` (drop and re-add, `lock_timeout` 5 s; every existing row holds an old value, so validation is a scan with no rewrite). No new table or column: the draft's moves and warnings live in the V14 `result` JSON | (V14) |
| V24 | D-125 the couple records an answer (assigned; `invitation/V24__invitation_rsvp_submission_recorded_by.sql`) | `rsvp_submission.recorded_by_user_id uuid` (nullable, no FK) and `ck_rsvp_submission_recorded_not_personal` (`recorded_by_user_id IS NULL OR personal_guest_id IS NULL`; every existing row has `NULL`, so it validates without a rewrite). No new table: the column inherits the V11 policy and the V9 grants. V23 belongs to the dashboard-activity slice (PR #140); with `out-of-order: false`, V24 merges after V23 | (V16) |

**Note on V4 (e-mail queue in slice 7.2):** IAM-6 (a must-have in slice 7.2) sends the co-owner invite **by e-mail**, and HLD §6.3 routes that e-mail through `notification.email_message` with render-at-send-time. So the queue, the worker and the Mailpit transport (NTF-1) ship in 7.2, not 7.4. The alternative, copy-link-only invites until 7.4, was rejected: it would ship IAM-6 incomplete, need a temporary "reveal invite link" endpoint that 7.4 would then remove, and leave 7.2's demo without its e-mail step. `notification` depends on no other module (HLD §5.1), so moving it earlier creates no dependency problem. Slice 7.4 then reuses the queue for invitations.

**Note on V8 (planned V7 before the 2026-12-17 renumbering):** INV-1 says the invitation is created *together with* its household (in-transaction `HouseholdCreated`, HLD §6.2). If slice 7.3 ships households without the invitation table, slice 7.4 has to create invitations for every existing household, and that needs the AES key, so it can't be a SQL migration (rule 9). Recommendation: create `invitation.invitation` and its listener in 7.3 (V8), and leave sending, reveal and regenerate to 7.4. The alternative (table in 7.4 plus an application backfill job) works too, but it adds a one-off job for local data only.

**Slice 7.6 and later tables:** from V11 on, a catalog test (TENANCY T5) fails the build if any table with a `wedding_id` column lacks `relrowsecurity`/`relforcerowsecurity` or a policy. Seating (V10) is created before V11, so V11 covers it; every table created after V11 has to carry its own policies.

---

## 4. How roles are created

Flyway connects **as** `wf_owner`, so it can't create `wf_owner`. "Only superuser roles or roles with `BYPASSRLS` can specify `BYPASSRLS`" [PG: sql-createrole], and roles are cluster-wide objects that don't belong in a per-database migration history anyway. So:

| Object | Created by | When |
|---|---|---|
| Roles `wf_owner`, `wf_app`, `wf_readonly`, `keycloak`; their attributes and `ALTER ROLE … SET` defaults | **Bootstrap script** as the superuser | Once per cluster (fresh volume / fresh container) |
| Databases `weddingflow` (owner `wf_owner`), `keycloak` (owner `keycloak`); `REVOKE ALL ON DATABASE … FROM PUBLIC`; `GRANT CONNECT` | Bootstrap script | Once per cluster |
| Schemas, tables, functions, policies, **all object GRANTs** | Flyway as `wf_owner` | Every migration |
| Passwords | Bootstrap from environment variables; rotated with `ALTER ROLE … PASSWORD` by the superuser | Ops runbook |

Bootstrap script (draft; the same file is used locally, in Testcontainers and on the demo VM):
```sh
#!/bin/sh
# backend/db/bootstrap/01-roles-and-databases.sh (outside src/main/resources, so not in the app jar) — run once by the postgres superuser.
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
     -v owner_pw="$WF_OWNER_PASSWORD" -v app_pw="$WF_APP_PASSWORD" \
     -v ro_pw="$WF_READONLY_PASSWORD" -v kc_pw="$KEYCLOAK_DB_PASSWORD" <<'SQL'
CREATE ROLE wf_owner    LOGIN PASSWORD :'owner_pw' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION BYPASSRLS;
CREATE ROLE wf_app      LOGIN PASSWORD :'app_pw'   NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE wf_readonly LOGIN PASSWORD :'ro_pw'    NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT;
CREATE ROLE keycloak    LOGIN PASSWORD :'kc_pw'    NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

ALTER ROLE wf_app      SET statement_timeout = '15s';
ALTER ROLE wf_app      SET lock_timeout = '5s';
ALTER ROLE wf_app      SET idle_in_transaction_session_timeout = '60s';
ALTER ROLE wf_readonly SET default_transaction_read_only = on;
ALTER ROLE wf_readonly SET statement_timeout = '60s';

CREATE DATABASE weddingflow OWNER wf_owner;
CREATE DATABASE keycloak    OWNER keycloak;
REVOKE ALL ON DATABASE weddingflow FROM PUBLIC;
REVOKE ALL ON DATABASE keycloak    FROM PUBLIC;
GRANT CONNECT ON DATABASE weddingflow TO wf_app, wf_readonly;

\connect weddingflow
REVOKE ALL ON SCHEMA public FROM PUBLIC;
SQL
```
- The official image runs `/docker-entrypoint-initdb.d` scripts "only if you start the container with a data directory that is empty", as `POSTGRES_USER` (the superuser) (Docker Hub `postgres` docs, checked 2026-12-16). This is the right hook for one-time bootstrap. It also means that **changing the script doesn't affect an existing volume**: role changes after the first start are applied by hand (runbook) or by recreating a local volume (which needs approval per CLAUDE.md).
- Passwords come from environment variables (`.env`, never committed). Local development uses documented dev-only values in `.env.example`.
- `password_encryption` stays at the default `scram-sha-256`; `pg_hba.conf` (image default) requires password auth for network connections.

---

## 5. Environments

### 5.1 LOCAL (Docker Compose; HLD §11.1)
```yaml
# compose.yaml (excerpt, Phase 6)
services:
  postgres:
    image: postgres:18-alpine            # pin the exact patch tag in Phase 6 (ADR-002: 18.x)
    environment:
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD}
      WF_OWNER_PASSWORD: ${WF_OWNER_PASSWORD}
      WF_APP_PASSWORD: ${WF_APP_PASSWORD}
      WF_READONLY_PASSWORD: ${WF_READONLY_PASSWORD}
      KEYCLOAK_DB_PASSWORD: ${KEYCLOAK_DB_PASSWORD}
    volumes:
      - pgdata:/var/lib/postgresql        # PG 18+ images: mount here, not …/data
      - ./backend/db/bootstrap:/docker-entrypoint-initdb.d:ro
    ports: ["127.0.0.1:5432:5432"]
    healthcheck: { test: ["CMD-SHELL", "pg_isready -U postgres"], interval: 5s }
volumes: { pgdata: {} }
```
- **PostgreSQL 18 image change:** `PGDATA` is `/var/lib/postgresql/18/docker` and the volume must be mounted at `/var/lib/postgresql` ("The defined VOLUME was changed in 18 and above"; Docker Hub `postgres` docs, checked 2026-12-16). Many older Compose examples mount `/var/lib/postgresql/data`, which is wrong for 18.
- The app runs on the host (`./mvnw spring-boot:run`), runs Flyway at startup as `wf_owner`, then serves as `wf_app`.
- Reset: a scripted `DROP DATABASE weddingflow` + re-create as the superuser, or the `local-reset` profile (Flyway `clean`, local only). Deleting the volume needs approval (CLAUDE.md).

### 5.2 TEST (Testcontainers)
- Image: the same pinned `postgres:18-alpine` tag, through the Testcontainers 2.x PostgreSQL module (`org.testcontainers:testcontainers-postgresql`, ADR-002).
- The **same bootstrap script** is copied to `/docker-entrypoint-initdb.d`, with test passwords set as container env vars. Flyway runs as `wf_owner`; the application `DataSource` connects as **`wf_app`**. A test-profile startup check asserts `current_user = 'wf_app'`, because a test suite that runs as the container's superuser passes every RLS test vacuously (TENANCY §7).
- One container per test JVM (a singleton started from a base class), not per test class; data isolation comes from per-test wedding ids (every test creates its own wedding), not from truncation. Container reuse across runs (`testcontainers.reuse.enable`) is allowed locally, never in CI.
- **Migration tests** (CI, every PR):
  1. **Clean migrate + Hibernate validate:** empty DB → all migrations → Spring context starts with `ddl-auto: validate`.
  2. **Catalog tests** T4–T7, T11 (TENANCY §7): roles, ownership, RLS flags, deferrable cross-schema FKs, the privilege matrix, definer-function hardening.
  3. **D-21 backfill test** (T9): with FORCE RLS on, an owner-run `UPDATE` touches all rows; the same statement as `wf_app` without context touches none.
  4. **Upgrade test** (from the first tagged release on): migrate to the previous release's version (`target`), load a synthetic fixture, migrate to head, run assertions on the migrated data.
  5. **Immutability check** (git-based, rule 2) and the folder/module-name check.
  6. `flyway validate` against a DB migrated from `main` catches checksum drift that the git check might miss.

### 5.3 DEMO (single VM, ADR-006, D-25)
- Compose services: `postgres`, **`migrate`** (one-shot: the app image started with a `migrate` profile that runs Flyway and exits, `restart: "no"`), `app` (depends on `migrate` completing successfully; `spring.flyway.enabled=false`; holds **only** `wf_app` credentials), `keycloak`, `caddy`, backup cron.
- Why a separate migrate step ([ADR-008](../adr/ADR-008-migrations-and-db-roles.md)): the long-running, internet-facing process never holds the `BYPASSRLS` owner password. A compromise of the runtime then can't alter the schema, disable RLS or read past it. Locally and in tests, Flyway-on-startup remains for convenience.
- Postgres isn't reachable from the internet: no published port on the public interface; `127.0.0.1:5432` only, reached by the operator through an SSH tunnel ([OPERATIONS §4](OPERATIONS.md#4-dbeaver-and-ad-hoc-access)).
- Deploy order: pull images → `docker compose run --rm migrate` → `docker compose up -d app`. If the migration fails, the old app keeps running on the old schema (rule 4 makes that safe).

**As built (local full stack, `compose.yaml` profile `stack`; the demo VM reuses it in Phase 10):**
- **`migrate`** runs the app image (`backend/Dockerfile`) with the command `migrate` instead of a `migrate` profile in the full application: `WeddingFlowApplication.main` hands over to `MigrationCommand`, a Spring Boot context with **only** Flyway's auto-configuration, the `spring.flyway.*` settings of `application.yml` and the `migrate` profile. No web server, no runtime pool, no jobs, and none of the runtime secrets (`WF_APP_PASSWORD`, the OIDC client secret, `WF_TOKEN_KEYS`), which the full application would have needed just to start. Its environment is `WF_DB_HOST` and `WF_OWNER_PASSWORD` only. A failed migration exits non-zero. `MigrationCommandIT` migrates an empty database with it, runs it again (no-op, exit 0) and checks that a wrong owner password fails.
- **`app`** depends on `migrate` with `condition: service_completed_successfully`, runs with `SPRING_FLYWAY_ENABLED=false` and has no `WF_OWNER_PASSWORD` in its environment. Every `docker compose --profile stack up` re-runs `migrate` first (a no-op when the schema is current).
- Locally and in tests, Flyway at application start-up is unchanged (`./mvnw spring-boot:run -Dspring-boot.run.profiles=local`, the Testcontainers ITs).

### 5.4 Connection strings by role
| Role | Used by | LOCAL | DEMO (inside the Compose network) |
|---|---|---|---|
| `wf_owner` | Flyway | `jdbc:postgresql://localhost:5432/weddingflow?ApplicationName=wf-migrate` | `jdbc:postgresql://postgres:5432/weddingflow?ApplicationName=wf-migrate` (migrate container only) |
| `wf_app` | App runtime | `jdbc:postgresql://localhost:5432/weddingflow?ApplicationName=wf-app&reWriteBatchedInserts=true&logServerErrorDetail=false` | `jdbc:postgresql://postgres:5432/weddingflow?ApplicationName=wf-app&reWriteBatchedInserts=true&logServerErrorDetail=false` |
| `wf_readonly` | DBeaver | `localhost:5432/weddingflow` | `localhost:15432/weddingflow` through `ssh -L 15432:127.0.0.1:5432 vm` |
| `keycloak` | Keycloak | `jdbc:postgresql://localhost:5432/keycloak` | `jdbc:postgresql://postgres:5432/keycloak` |
| `postgres` | Bootstrap, backups, break-glass | local socket in the container | `docker compose exec postgres …` (local socket) |

- `logServerErrorDetail=false`: pgjdbc's property "Whether to include server error details in exceptions and log messages (for example inlined query parameters)", default `true` (https://jdbc.postgresql.org/documentation/use/, checked 2026-12-16). Without it, a unique violation's `Detail: Key (wedding_id, email)=(…, x@y) already exists` would be copied into `PSQLException`/`DataIntegrityViolationException` messages, which the app may log. The server-side `log_error_verbosity = terse` (§5.5) covers the Postgres log; this covers the application's. Constraint names (not details) are still available for mapping errors to Problem types.
- `ApplicationName` makes each client identifiable in `pg_stat_activity` and the logs. `reWriteBatchedInserts` lets pgjdbc collapse batched inserts (CSV import, §9 of CONCURRENCY).
- Traffic inside the single-host Docker network isn't TLS-encrypted. That's accepted for the demo (same host, isolated bridge network); TLS becomes required if the database ever moves off the host.

### 5.5 HikariCP and PostgreSQL sizing for the single-VM demo
| Pool | Size | Settings |
|---|---|---|
| App (`wf_app`) | **10, fixed** (`maximum-pool-size = minimum-idle = 10`) | `connection-timeout 5s`, `max-lifetime 30m`, `keepalive-time 5m`, `leak-detection-threshold 30s` (LOCAL/TEST only) |
| Flyway (`wf_owner`) | 1–2, transient | migrate container only |
| Keycloak | **15** (`db-pool-initial-size=5`, `db-pool-min-size=5`, `db-pool-max-size=15`; Keycloak's default `db-pool-max-size` is 100 per https://www.keycloak.org/server/db, checked 2026-12-16) | |
| Ops / backup | ≤ 3 | |

- **Why 10:** the VM has 4 vCPUs (ADR-006). For a pool that serves short OLTP transactions, about 2× the cores is the usual ceiling. With **virtual threads** (ADR-002), request concurrency isn't bounded by a thread pool, so the connection pool *is* the concurrency limiter, and a small pool keeps Postgres efficient under bursts. Lock waits (§2 of CONCURRENCY) hold a connection for at most `lock_timeout` = 5 s. The email worker never holds a connection while it calls the provider (the send happens outside the transaction, CONCURRENCY §14).
- PostgreSQL (container limit ~1 GB, ADR-006): `max_connections = 50` (10 + 15 + 2 + 3 + superuser reserve, with headroom), `shared_buffers = 256MB`, `effective_cache_size = 640MB`, `work_mem = 8MB`, `maintenance_work_mem = 64MB`. Logging: `log_connections = on`, `log_lock_waits = on`, `log_min_duration_statement = 500ms`, **`log_parameter_max_length = 0`** (the default `-1` logs bind values in full) and `log_parameter_max_length_on_error = 0` (the default), so bind values (names, emails, token hashes) never reach the server log ([PG: runtime-config-logging], checked 2026-12-16; CLAUDE.md: no PII or tokens in logs). Also **`log_error_verbosity = terse`**: a unique violation's `DETAIL` line contains the duplicate key values (for example, the e-mail in `member_invite`'s pending-invite index), and `terse` leaves `DETAIL` out of the server log. These values are starting points to confirm in the Phase 10 load test.
- TEST: app pool 5; LOCAL: 10.
