# WeddingFlow — Database Operations

| | |
|---|---|
| Status | **ACCEPTED** (Phase 2 initial-schema gate approved by the owner 2026-12-16). Nothing here is provisioned; the demo VM is a Phase 10 item and needs separate approval (D-25, CLAUDE.md). Decisions **D-26…D-34** (2026-12-16) apply; where the text below says "Q-15…Q-23" or "proposed/recommended" for those, read the decision (Q-n → D-(n+11)) |
| Last updated | 2026-12-22 (§2.4: the backup, restore and drill scripts as built) |
| Decisions applied | D-11, D-23 (retention), D-25 / ADR-006 (single VM, off-site `pg_dump`), PRD §6 (RPO ≤ 24 h, RTO ≤ 4 h, restore tested before the public demo), CLAUDE.md (synthetic data only) |

PostgreSQL behaviour cited as `[PG: page]` = `https://www.postgresql.org/docs/18/<page>.html`, checked 2026-12-16.

---

## 1. What runs where (demo)
One PostgreSQL 18 container on the demo VM holds two databases: `weddingflow` (owner `wf_owner`) and `keycloak` (owner `keycloak`). Roles and connection details are in [MIGRATIONS_AND_ENVIRONMENTS §4–5](MIGRATIONS_AND_ENVIRONMENTS.md#4-how-roles-are-created). Expected size: well under 1 GB (ADR-006).

---

## 2. Backup and restore

### 2.1 Nightly encrypted backup (ADR-006)
| Item | Design |
|---|---|
| Schedule | Daily 02:30 UTC, host cron on the VM |
| What | `pg_dump -Fc` of `weddingflow` and of `keycloak`, plus `pg_dumpall --globals-only --no-role-passwords` (roles and attributes, **without** password hashes; passwords are re-set from the secrets at restore time). ADR-006 says `--globals-only`; adding `--no-role-passwords` is a refinement so the off-site copy holds no credential hashes |
| As whom | The `postgres` superuser over the container's local socket (`docker compose exec -T postgres …`). A superuser bypasses RLS, so `pg_dump` (which by default sets `row_security` to off and throws an error if the user can't bypass row security [PG: app-pgdump]) sees every row |
| Encryption | Streamed through `age` to the backup **public** key: `pg_dump … \| age -R /etc/weddingflow/backup-recipients.txt -o <file>.age`. No plaintext dump touches the disk. The private key lives **off the VM** (the owner's password manager plus one offline copy) |
| Upload | `rclone copy` to Cloudflare R2 (or Backblaze B2) free tier (ADR-006). Use a bucket key that **can write but not delete**, where the provider supports it (B2 application keys have per-capability permissions), so a compromised VM can't erase the backups |
| Retention | 14 daily + 8 weekly copies (ADR-006), enforced by **bucket lifecycle rules**, not by the VM |
| Manifest | The script also writes `<file>.manifest.json` (dump size, `pg_dump` version, Flyway's latest applied version, row counts per table), encrypted the same way, for restore verification |
| Monitoring | The script runs with `set -euo pipefail`. On success it pings a heartbeat URL (free uptime service, chosen in Phase 10); a missed ping alerts. A dump smaller than a sanity threshold fails the run |
| Cost | €0 (free-tier object storage, ADR-006) |

**RPO ≤ 24 h** follows from the daily schedule. Optional provider VM snapshots (Hetzner +20%, ADR-006) shorten RTO but aren't needed to meet it.

### 2.2 Restore runbook (RTO ≤ 4 h)
| Step | Action | Budget |
|---|---|---|
| 1 | Provision a VM (or reuse the damaged one), install Docker and Compose, clone the deployment repo | 45 min |
| 2 | Restore `.env` secrets from the password manager (DB role passwords, token keys `WF_TOKEN_KEYS`, client secrets) | 15 min |
| 3 | Start `postgres` only with a **fresh** volume: the bootstrap script (MIGRATIONS §4) creates roles and empty databases | 5 min |
| 4 | Download the chosen `*.age` files; decrypt with the private key on the operator's machine or via a stdin pipe | 10 min |
| 5 | `pg_restore --exit-on-error --single-transaction -U postgres -d weddingflow weddingflow.dump` (and the same for `keycloak`). Owners are preserved because the roles already exist; the globals dump is reference only | 10 min |
| 6 | Run the `migrate` service: Flyway `validate`, then `migrate` if the image is newer than the dump | 5 min |
| 7 | Compare row counts with the manifest; start `app`, `keycloak`, `caddy`; smoke test (login with the demo account, open the dashboard, open one RSVP link) | 30 min |
| 8 | Post-restore data duties (§2.3); DNS change if the IP changed (TTL 300 s) | 30 min |
| | **Total** | **≈ 2.5 h** (inside the 4 h RTO) |

**Restore test:** done once before the public demo (PRD §6) and then quarterly, onto a scratch environment (a local Compose stack is enough), following the runbook verbatim and timing each step. The result (date, backup used, duration, problems) goes into an ops log. A backup is only counted as working once a restore of it has succeeded, which also proves that the `age` private key is still available.

### 2.3 Privacy duties after a restore
- **Re-run retention** right after the restore. The retention and lifecycle jobs are idempotent (CONCURRENCY §11), so anything that became due since the backup is anonymized again.
- **Erasures (PRV-3) made after the backup are lost with the data.** If the pre-incident database is still readable (a logical error rather than a lost disk), replay its `audit_entry` rows with `action = 'GUEST_ERASED'` and `occurred_at` after the backup time. If the database is gone, up to 24 h of erasures may be undone. That's a known gap, raised as Q-20.
- **Backups contain PII for up to their retention** (8 weeks), including data already anonymized in the live database. To be disclosed in the privacy notice (PRV-6, A-10). Q-20.

### 2.4 Backups and restore: runbook (as built, Phase 10 part 1)
The scripts in `infra/backup/` implement §2.1–2.2 for any Compose project, locally first. They run every database command inside the `postgres` container as the `postgres` superuser over its local socket, so they read, pass and print **no credentials**. They work on the project in `COMPOSE_PROJECT_NAME` (default `weddingflow`, from `compose.yaml`). Needs: `docker` with Compose, and `openssl` for the drill.

| Script | What it does |
|---|---|
| `infra/backup/backup.sh [--out DIR] [--keep N]` | `pg_dump -Fc` of `weddingflow` and `keycloak`, `pg_dumpall --globals-only --no-role-passwords`, an inspection file per database, `manifest.json` and `SHA256SUMS`, into `DIR/weddingflow-<UTC timestamp>/` (default `DIR`: `WF_BACKUP_DIR`, else `<repo>/backups/`, which `.gitignore` already covers). The folder is mode 700, and is written as `….partial` and renamed only on success. `--keep N` then deletes all but the newest N backup folders |
| `infra/backup/restore.sh <folder> [--db weddingflow\|keycloak] [--target NAME] [--force]` | Verifies every checksum, creates a **new** database (default `<db>_restore_<timestamp>`, owner `wf_owner` or `keycloak`, `CONNECT` grants as the bootstrap gives them), runs `pg_restore --exit-on-error --single-transaction`, then compares the result with the backup. It never touches an existing database, the live one included, unless `--force` is given. Then it restores into a side database `<target>_incoming`, runs the same checks there, and only when they pass refuses new connections to the target, closes its sessions and renames both in one transaction: the restored copy becomes `<target>`, the old one `<target>_previous` (kept until you drop it). A failed restore or check leaves the existing target untouched |
| `infra/backup/drill.sh [--with-keycloak]` | The restore test of §2.2 on a throwaway Compose project (`wf-drill`, its own volume, random local ports, throwaway passwords). It starts `postgres` (and Keycloak), runs `migrate` from the local `weddingflow-app:local` image, seeds synthetic rows with SQL, backs up twice with `--keep 1`, checks the two refusals (the live database without `--force`, and a tampered dump), restores into new databases, checks `--force` over the copy (the swap, and that `_previous` holds the old data), counts every table in the source and the copy, and ends with `down -v`, also on failure. CI runs it (without Keycloak) in the "Stack images build" job with the image it has just built |

**What "the restore matches" means.** Each dump is taken inside one `REPEATABLE READ` transaction whose snapshot `pg_dump` shares (`--snapshot`). In the same snapshot the backup records an *inspection*: the row count of every table, which tables have RLS enabled and forced, every policy, the grants on every table, sequence and function, and the latest successful Flyway version. So the counts are exact even while the app is writing. After a restore, `restore.sh` runs the same inspection on the new database. Any difference fails the run and lists the differing lines (names and numbers only, never row data). For `weddingflow` it also fails if no table has RLS enabled and forced, or if any table has only one of the two flags. This replaces the "row counts per table" of the §2.1 manifest. `manifest.json` keeps the metadata (versions, sizes).

**Routine use (local).**
```bash
infra/backup/backup.sh --keep 7                        # backups/weddingflow-<timestamp>/
infra/backup/restore.sh backups/weddingflow-<ts>       # → weddingflow_restore_<ts>, checked
docker compose exec postgres dropdb -U postgres weddingflow_restore_<ts>   # when done with it
infra/backup/drill.sh --with-keycloak                  # the end-to-end drill (about 30 s)
```

**Replacing the live databases** (`--force` checks the copy in `<target>_incoming` before it swaps anything in, so a failed restore never leaves the live database missing):
1. `docker compose --profile stack stop app keycloak` (or stop the host-run app), so nothing writes during the swap. The swap closes any session still open on the target, so a running app would only see its connections drop.
2. `infra/backup/restore.sh <folder> --target weddingflow --force`, and for Keycloak `infra/backup/restore.sh <folder> --db keycloak --target keycloak --force`.
3. `docker compose --profile stack run --rm migrate` (Flyway `validate`, then `migrate` if the image is newer than the dump), then start `keycloak` and `app` and run the smoke test of §2.2 step 7, then the privacy duties of §2.3.
4. When the smoke test passes, drop the old databases: `docker compose exec postgres dropdb -U postgres weddingflow_previous` (and `keycloak_previous`). To go back instead, stop the app and rename them back by hand (`ALTER DATABASE … RENAME`). A later `--force` refuses to run while a `_previous` exists.

**What is and isn't backed up.**

| Item | Backed up? | How it comes back |
|---|---|---|
| `weddingflow` (all module schemas, Flyway history, the event publication registry, Spring Session rows) | Yes, `weddingflow.dump` | `restore.sh`. Sessions in it are old and expire on their own (D-24); users sign in again |
| `keycloak` (realm settings, clients, users, credential hashes, federated links) | Yes, `keycloak.dump` | `restore.sh --db keycloak`. It holds password hashes, so off the machine it travels only encrypted (§2.1) |
| Roles and their attributes | `globals.sql`, reference only, **without** password hashes | The bootstrap creates the roles on a fresh volume; passwords come from the secrets |
| Secrets: `.env`, DB role passwords, `WF_TOKEN_KEYS`, the OIDC client secret | **No**, never in a backup | The password manager (§2.2 step 2). Without the same `WF_TOKEN_KEYS`, stored invitation tokens can't be decrypted, so restored RSVP links stop working |
| The realm import (`infra/keycloak/import/`) | In git | Only a fallback if the `keycloak` dump is lost. It has no users, and recreated users get new ids, so they would no longer match `identity.app_user` (issuer + subject) |
| Mailpit, Caddy, images | No | Mailpit is a local mail catcher with nothing to keep. Images are rebuilt from git |

**Not done locally (the demo VM's part of §2.1).** `age` encryption, the off-site upload, the heartbeat ping, the cron schedule and bucket-lifecycle retention arrive with the hosting step, which needs its own approval (D-25, CLAUDE.md). Locally, the dumps are plaintext in a git-ignored, mode-700 folder; the data is synthetic (CLAUDE.md). `--keep N` is the local stand-in for the 14 daily + 8 weekly lifecycle rules. **RPO ≤ 24 h and RTO ≤ 4 h** (PRD §6) are unchanged. The drill restores a small database in seconds, so on the VM the RTO budget is dominated by provisioning (§2.2 steps 1–2), not by `pg_restore`.

---

## 3. Retention and anonymization (D-11, D-23, PRV-2)

| Rule | Implementation |
|---|---|
| `PLANNING → COMPLETED` at 00:00 the day after the event, in the wedding's zone (D-23) | Hourly lifecycle job: `wedding.lifecycle_due()` (cutoffs fixed inside the definer function) → per wedding, a conditional `UPDATE … WHERE status = :from` + `WeddingStatusChanged` |
| `COMPLETED → ARCHIVED` at event + 30 days, read-only (D-11, WED-4) | Same job, `(event_date + 30)` in the wedding's zone. Read-only is enforced by `WeddingAccess` (ADR-003) |
| Guest PII anonymized 12 months after the event; for `CANCELLED`, after the earlier of the cancellation date and the event date (D-11, D-23) | Daily retention job → `wedding.retention_due()` → per wedding: set `retention_published_at` + publish `WeddingRetentionDue` → `guest` and `invitation` consumers anonymize their own rows (`WHERE anonymized_at IS NULL`). Exact columns: [DATABASE_DESIGN §6](DATABASE_DESIGN.md#6-pii-inventory-and-retention). Concurrency: [CONCURRENCY §11](CONCURRENCY.md#11-retention-and-anonymization-job-prv-2-d-11-d-23-us-08) |
| Aggregates kept (PRV-2) | `age_group`, `needs_seat`, `attending`, `meal_option_id`, assignments and tables are kept, so DSH counts don't change (US-08) |
| Transient PII | Import previews: nulled on commit/cancel, deleted after 24 h. Email rows: deleted 90 days after finishing. All purge cutoffs are fixed inside the purge functions (TENANCY §4.3). Closed co-owner invites: deleted after 30 days. Idempotency keys: 24 h. Sessions: 24 h idle / 7 d (D-24) |
| Audit log kept 24 months (D-30) | Daily audit purge job → `audit.purge_expired_audit_entries()` (interval fixed inside the definer function, TENANCY §4.3) deletes entries older than 24 months and returns the count. It is the only way audit rows are removed (`wf_app` has `INSERT` only), and the log survives wedding deletion (D-20) |
| Erasure on request (PRV-3) | `GuestErased` (in-transaction): the same column treatment for one guest, plus history scrubbing; audit `GUEST_ERASED` (ids only) |

**Observability:** an Actuator health contributor and a metric report (a) weddings returned by `retention_due` that are still unpublished after 48 h, and (b) incomplete `WeddingRetentionDue` publications (HLD §6.4). Either one alerts. Placeholders are fixed strings (`'Guest'`, `'Household'`), so the export (GST-7) of an anonymized wedding is visibly anonymized.

---

## 4. DBeaver and ad-hoc access

| Rule | Detail |
|---|---|
| Role | **`wf_readonly`** only. It can't write (`default_transaction_read_only`, SELECT-only grants), can't read sessions, and is subject to RLS (TENANCY §5.4) |
| Network | Postgres is published only on the VM's `127.0.0.1`. DBeaver connects through an SSH tunnel (DBeaver's built-in SSH tunnel, or `ssh -L 15432:127.0.0.1:5432 <vm>`), key-based SSH only |
| DBeaver settings | Connection type "Production" (colour-coded, confirms SQL execution), "Read-only connection" checked, auto-commit on, and "Open separate connection for each editor" **off**, so a context set with `set_config` applies to the editor you're typing in |
| Reading wedding data after slice 7.6 | `SELECT set_config('app.wedding_id', '<wedding uuid>', false);` once per session; run it again to switch. The wedding list (`wedding.wedding`) and `audit.audit_entry` are readable without it |
| Never | Connect as `wf_app` (that's the runtime's credential), as `wf_owner` (except for a migration repair, as break-glass), or as `postgres` (except for backup/restore). Every break-glass session is written up in the ops log |
| Data handling | Don't export result sets to local files. The data is synthetic (CLAUDE.md), but the habit matters for a future real deployment |
| Audit trail | `log_connections = on` records every session (user, time, client). Statement-level audit (e.g. `pgaudit`) isn't installed: it's an extension and not justified for a synthetic-data demo |

---

## 5. Synthetic seed data

- **Synthetic only** (CLAUDE.md). Domains are RFC 2606 / RFC 6761 reserved names (`example.com`, `*.test`). Names come from small embedded lists of common EN and HE first and last names in the repo. No faker library: that would be a dependency needing approval, and the lists are enough.
- **Not Flyway.** Seed data isn't schema; putting it in migrations would ship it to every environment's history. Seeding is an application component active only with the `dev-seed` profile (LOCAL, DEMO).
- **Through the modules' public APIs, not raw SQL.** Invariants, events (`HouseholdCreated` → invitation), token hashing and encryption (D-14) all run as in production, so seeded RSVP links work and seeding exercises the real code paths.
- **Deterministic:** a fixed random seed per scenario, so screenshots, E2E tests (PRD §8.2) and bug reports are reproducible. Idempotent: the seeder skips a scenario whose marker wedding already exists.
- **Scenarios:**

  | Scenario | Purpose |
  |---|---|
  | `couple-demo` | "Dana & Alex": ~180 guests in ~70 households, tags, 4 meal options, ~60% responded (some declined, some plus-ones), 15 tables with about half the attending guests seated, 2 flagged seats (D-15). The account the hosted demo shows |
  | `capacity-max` | 1,000 guests, 100 tables (A-03 ceiling) for the performance targets (PRD §6: list ≤ 500 ms, dashboard ≤ 500 ms) and the Phase 10 load test |
  | `lifecycle` | Weddings in every status, including one past retention, to exercise the jobs |

- **Seeded households have no contact e-mail on the demo VM**, so nothing seeded can make a real provider send to a reserved domain (bounces hurt sender reputation, ADR-006 R4). Locally, Mailpit catches everything, so local seeds use `*.test` addresses.
- **Keycloak:** the realm import JSON holds the synthetic demo users (HLD §11.1). User ids are fixed, so the seeder can link profiles deterministically.
- **Tests** don't use the seeder: each test builds its own wedding with builders (TENANCY §7 relies on per-test weddings).

---

## 6. Main operational risks

| # | Risk | Likelihood / impact | Mitigation |
|---|---|---|---|
| O1 | Backups silently failing (expired bucket key, full disk, changed image) | Medium / high | Heartbeat alert on every run; quarterly restore test; manifest row-count check |
| O2 | Loss of the `age` private key → every backup is unreadable | Low / critical | Two offline copies; the restore test proves the key works |
| O3 | Owner credential exposure | Low / high | Only the one-shot `migrate` container holds it (ADR-008); the runtime has only `wf_app` |
| O4 | Disk full (Postgres volume, Docker logs, WAL) | Medium / high | Docker log rotation; disk alert at 80%; dumps streamed off the box, never kept locally |
| O5 | Connection exhaustion (pool too small under lock contention, or Keycloak's pool too large) | Low / medium | Fixed pools (MIGRATIONS §5.5); `lock_timeout`/`statement_timeout`; Hikari pending-thread metric |
| O6 | Retention job stuck → PII kept past 12 months (D-11) | Low / high (compliance) | Health contributor + metric (§3); idempotent re-run |
| O7 | Event publication backlog (incomplete `RsvpSubmitted` → missing D-15 flags) | Low / medium | HLD §6.4 resubmission + `events.incomplete.count` alert |
| O8 | Email queue backlog under the 100/day free-tier cap (ADR-006 R4) | High for big sends | Queue depth and oldest-pending-age metrics; the couple sees `SENDING`; copy-link fallback (INV-5) |
| O9 | Keycloak and the app compete for one Postgres | Low / medium | Separate databases and pools; Postgres memory limits (MIGRATIONS §5.5) |
| O10 | Erasures lost on a full restore; PII lingering in backups (§2.3) | Low / medium (compliance) | Q-20; post-restore retention re-run; privacy-notice disclosure |
| O11 | A migration that locks a hot table during deploy | Low at A-03 scale | `lock_timeout` in every migration; expand/contract; the old app keeps serving if the migration fails |
| O12 | PostgreSQL major upgrade (18 → 19) when Keycloak supports it (ADR-002) | Planned | `pg_dump`/`pg_restore` into a new major (the same path as the restore runbook) after a restore test; not in the MVP |

Routine maintenance: autovacuum with default settings is sufficient at this size. No `pg_stat_statements` (an extension needing `shared_preload_libraries`). Slow queries are visible through `log_min_duration_statement = 500ms` (without parameters, MIGRATIONS §5.5).

---

## 7. Observability (Phase 10, as built)

Everything here uses what Spring Boot, Actuator and Micrometer already ship (no tracing bridge, no Prometheus registry, no log shipper: ADR-006's "minimal" observability). The design is HLD §12 (NFR table, Observability row), API.md §A9 and THREAT_MODEL TM-I2/TM-I10.

### 7.1 Log format
- **Local development** (`./mvnw spring-boot:run`, IDE, tests): Boot's plain-text console pattern, with `[<traceId> <weddingId>]` after the logger name (`logging.pattern.correlation` in `application.yml`). Outside a request or a wedding the brackets are empty.
- **Container image** (the Compose `app` and `migrate` services, the demo): one **ECS JSON** object per line on stdout (Spring Boot structured logging, `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs` in `backend/Dockerfile`). ECS 8.11 with nested objects: `@timestamp`, `log.level`, `log.logger`, `process.pid`, `process.thread.name`, `service.name` (`weddingflow`), `message`, `error.type`/`error.message`/`error.stack_trace` for an exception, and the MDC keys `traceId` and `weddingId` as top-level members (present only when set). Example: `{"@timestamp":"…","log":{"level":"INFO","logger":"…EmailDispatcher"},"process":{"pid":1,"thread":{"name":"…"}},"service":{"name":"weddingflow"},"message":"email 01a2… sent (attempt 1)","weddingId":"a7f2…","ecs":{"version":"8.11"}}`. To read plain text from a container, set `LOGGING_STRUCTURED_FORMAT_CONSOLE=` (empty) on it.
- **Rotation:** the Compose `app` service uses Docker's `json-file` driver with `max-size: 10m`, `max-file: 5` (≤ 50 MB per container; risk O4). THREAT_MODEL §8 proposes ≤ 14 days of application logs; at demo traffic 50 MB is far more than that, so the size cap is the binding limit.

### 7.2 What a log line may hold
- **Allowed:** ids (trace, wedding, message, invitation, invite, suggestion), enum codes, counts, durations, exception class names, the rate limit's name.
- **Never:** names, emails, phone numbers, notes, dietary notes, meal choices, CSV rows, invitation or invite tokens, cookies, `Authorization` headers, SMTP credentials, email subjects or bodies, the AI prompt or reply (HLD §9.1, TM-I2, TM-I10, TM-I16).
- **Correlation:** every request gets a random 128-bit trace id (`TraceIdFilter`; no inbound id is honoured, API.md §A9). It is in the MDC (`traceId`), the `X-Trace-Id` response header, every Problem's `traceId` member and `audit_entry.correlation_id`. While a wedding is bound to the thread (`TenantContext`), its id is in the MDC as `weddingId`; the user id is not logged.
- **Guards:** `ArchitectureTest.no_request_logging_filters` (no `CommonsRequestLoggingFilter` or sibling, which could log headers and bodies); `LoggingConfigurationTest` (no committed config raises a logger to DEBUG/TRACE, turns on `log-request-details`, `show-sql`, `mail.debug` or the Tomcat access log, and neither `compose.yaml`, `.env.example` nor the Dockerfile sets `ANTHROPIC_LOG` or a debug level); the existing log scans (`RsvpEndpointIT`, `MemberInviteEndpointIT`, `GuestEmailsIT`: no token or email in the captured output); `ArchitectureTest.token_holders_redact_to_string`; the JDBC URL's `logServerErrorDetail=false` (PostgreSQL's `DETAIL`, which can quote row values, stays out of exception messages).
- **Don't, in a deployed environment:** DEBUG on `org.springframework.web`, `org.springframework.security`, `org.hibernate.orm.jdbc.bind`, `org.apache.coyote` or `jakarta.mail`; `ANTHROPIC_LOG=debug` (logs the whole AI request and reply). Each one puts tokens or personal data in the logs.

### 7.3 Metrics
Served by Actuator on the **management port only** (`WF_MANAGEMENT_PORT`, default 8081; D-65), read-only, `GET` only: `/actuator/metrics` lists the names, `/actuator/metrics/<name>?tag=<key>:<value>` shows one. The port is never published by the Compose file or the image, and binds `127.0.0.1` in the `local` profile. Tags are low-cardinality on purpose: never wedding, user or message ids.

| Meter | Type | Tags | Where |
|---|---|---|---|
| `weddingflow.email.outcomes` | counter | `kind` (`MEMBER_INVITE`, `INVITATION`, `RSVP_CONFIRMATION`), `outcome` (`sent`, `retry`, `failed`, `cancelled`), `reason` (the closed `EmailFailureCode` of a `failed` outcome, else `none`) | email worker (`EmailDispatcher`) |
| `weddingflow.rsvp.submissions` | counter | `link` (`household`, `personal`) | saved public RSVPs (`PublicRsvpController`; refused and retried ones don't count) |
| `weddingflow.ratelimit.rejections` | counter | `limit` (`P1`…`W6`, API.md §A8) | `RateLimiter` |
| `events.incomplete.count` | gauge | — | uncompleted event publications (HLD §6.4; risk O7), one indexed count per read |
| `db.retries` | counter | `cause`, `sqlstate` | transient-error retries (LLD §7.2) |
| `http.server.requests` | timer | `method`, `uri` (the route template), `status`, `outcome`, `exception` | Boot |
| `hikaricp.connections.*` | gauges, timers | `pool` (`wf-app`) | Boot; `hikaricp.connections.pending` is risk O5's signal |
| `jvm.*`, `process.*`, `system.*`, `tomcat.*`, `executor.*` | various | — | Boot |

Not built yet (follow-ups): the AI suggestion's duration and outcome by provider (the seam, `SuggestionRunner`, is being changed by open PRs), the email queue's depth and oldest pending age (risk O8: `notification.email_message` is under forced RLS, so a cross-wedding count needs a `SECURITY DEFINER` function and a migration), and the retention-job metric of §3.

### 7.4 Health
`/actuator/health/liveness` = `livenessState` only (a database outage must not restart the app); `/actuator/health/readiness` = `readinessState` + `db` (DOWN → 503; the Compose healthcheck uses it); `/actuator/health` = status only. The SMTP health check is off (`management.health.mail.enabled: false`) so a probe never connects to the provider; mail trouble shows in `weddingflow.email.outcomes` and the worker's ERROR log instead. `ManagementPortIT` pins all of it.

### 7.5 Viewing them locally
```bash
# The app from the IDE or ./mvnw spring-boot:run (local profile: management on 127.0.0.1:8081)
curl -s localhost:8081/actuator/health/readiness
curl -s localhost:8081/actuator/metrics | jq '.names[] | select(startswith("weddingflow") or startswith("events"))'
curl -s 'localhost:8081/actuator/metrics/weddingflow.email.outcomes?tag=outcome:failed' | jq
curl -s localhost:8081/actuator/metrics/http.server.requests | jq '.availableTags'

# The Compose stack (docker compose --profile stack up): the port isn't published, so ask from inside
docker compose exec app bash -c 'exec 3<>/dev/tcp/127.0.0.1/8081 && printf "GET /actuator/metrics/weddingflow.rsvp.submissions HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n" >&3 && cat <&3'

# ECS logs from the stack (-R with fromjson? skips the startup banner's plain lines): one request by its trace id (from the X-Trace-Id header or a Problem's traceId)
docker compose logs --no-log-prefix app | jq -cR 'fromjson? | select(.traceId == "<trace id>")'
# Warnings and errors with the wedding they happened in
docker compose logs --no-log-prefix app | jq -cR 'fromjson? | select(.log.level == "WARN" or .log.level == "ERROR") | {"@timestamp", level: .log.level, message, traceId, weddingId}'
```
