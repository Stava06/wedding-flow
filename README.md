# WeddingFlow

[![CI](https://github.com/Stava06/wedding-flow/actions/workflows/ci.yml/badge.svg)](https://github.com/Stava06/wedding-flow/actions/workflows/ci.yml)
[![Claude PR review](https://github.com/Stava06/wedding-flow/actions/workflows/claude-review.yml/badge.svg)](https://github.com/Stava06/wedding-flow/actions/workflows/claude-review.yml)

> **Status:** planning is complete and Phase 6 (Foundation) is in progress; see [Project status](docs/PROJECT_STATUS.md). The whole product runs locally with one command ([Run the full stack](#run-the-full-stack)).

WeddingFlow is a multi-tenant SaaS platform for planning and running weddings. Couples can manage their guest list, send household invitations, collect RSVPs from guests without accounts, and build a seating plan, all from one place. The MVP's one journey is *sign up → create a wedding → import guests → send invitations → collect RSVPs → seat guests → watch progress* ([PRD](docs/product/PRD.md)).

It is also a portfolio project focused on engineering depth:
- strict tenant isolation, enforced in the application and in PostgreSQL;
- concurrency-safe seating;
- secure tokenized guest access;
- reliable domain events;
- later, a seating optimization engine.

It is built by Claude Code agents under a human owner who approves every gate and merges the code (see [How this repo is built](#how-this-repo-is-built)).

## Feature status

As of 2026-12-21, from [`docs/ROADMAP.md`](docs/ROADMAP.md), [`docs/PROJECT_STATUS.md`](docs/PROJECT_STATUS.md) and the merged pull requests.

| Area | Status | Pull requests |
|---|---|---|
| Phases 0–5: discovery, architecture, database, low-level, API and UX design | Done, every gate approved by the owner | #1–#14 |
| Phase 6: foundation (Compose stack, backend and web scaffolds, CI, full local stack) | In progress; the core is merged | #15, #18–#24, #37, #40 |
| 7.1 Identity, workspace, BFF sign-in and sign-out | Done | #25, #29 |
| 7.2 Weddings, membership, co-owner invites, audit log, email queue | Done | #26, #30, #31, #33, #36 |
| 7.3 Guests, households, tags, CSV import and export | Done | #38, #39, #44, #46, #48, #50 |
| 7.4 Invitations: send, copy link, revoke, regenerate | Done | #52, #54, #55, #56, #58 |
| Hebrew catalog and right-to-left layout | Done | #57 |
| 7.5 Public RSVP page for guests | Next | — |
| 7.6 Row-level security switched on · 7.7 dashboard · 7.8 manual seating · 7.9 email notifications | Planned | — |
| Phase 8 seating engine · 9 more modules · 10 production readiness · 11 mobile | Planned | — |

Nothing is deployed yet: a public deployment waits for Phase 10 and the owner's approval.

## Stack (accepted in Phase 1, ADR-002)
- **Backend:** Java 25, Spring Boot, Spring Modulith (modular monolith), Spring Security, Spring Data JPA, Flyway, PostgreSQL
- **Web:** React, TypeScript, Vite, Tailwind, TanStack Query, React Aria Components (D-59), `react-intl`
- **Identity:** Keycloak (OIDC), with a BFF session for the web app
- **Tooling:** Testcontainers, ArchUnit, Playwright, Docker Compose, GitHub Actions

## Architecture at a glance

Full design: [HLD](docs/architecture/HLD.md), [LLD](docs/architecture/LLD.md), [database design](docs/database/DATABASE_DESIGN.md), [API](docs/api/API.md), [threat model](docs/security/THREAT_MODEL.md) and the [ADRs](docs/adr/).

```mermaid
flowchart LR
    couple["Couple's browser<br/>(React SPA)"]
    guest["Guest's browser<br/>(RSVP link, no account)"]

    subgraph host["One host (Docker Compose locally; a single VM is planned for the demo)"]
        caddy["Caddy<br/>static SPA, CSP and security headers,<br/>proxies /api /oauth2 /login /logout"]
        subgraph app["Spring Boot BFF: modular monolith"]
            mods["identity · wedding · guest · invitation<br/>seating · notification · audit · dashboard"]
        end
        migrate["migrate (one-shot)<br/>Flyway as wf_owner"]
        kc["Keycloak<br/>(OIDC)"]
        subgraph pg["PostgreSQL"]
            schemas["one schema per module<br/>platform, identity, wedding, guest,<br/>invitation, notification, audit, ..."]
            kcdb[("keycloak database")]
        end
        mail["Mailpit locally,<br/>an SMTP provider when hosted"]
    end

    couple -- "HttpOnly session cookie" --> caddy
    guest --> caddy
    caddy --> app
    couple -. "sign-in pages" .-> kc
    app -- "OIDC code flow + PKCE" --> kc
    app -- "wf_app (runtime role)" --> schemas
    migrate --> schemas
    kc --> kcdb
    app -- "email queue worker" --> mail
    kc -- "verification mail" --> mail
```

### Modules

Each module is a package `com.weddingflow.<module>` with a public API and everything else under `internal/` ([HLD §4](docs/architecture/HLD.md#4-module-map)).

| Module | Responsibility |
|---|---|
| `identity` | User profile keyed by OIDC issuer and subject, the personal workspace, BFF login, logout, CSRF and sessions |
| `wedding` | The wedding aggregate and lifecycle, meal options, membership and co-owner invites, and the tenant access guard every request goes through |
| `guest` | Households, guests, tags, CSV import (preview, then commit) and erasure |
| `invitation` | One invitation per household, its token and delivery state, and the public RSVP |
| `seating` | The seating plan, tables, assignments and capacity invariants (slice 7.8; Phase 8 adds the optimizer) |
| `notification` | The outbound email queue (outbox), retries and backoff, SMTP and provider adapters; content is rendered at send time |
| `audit` | Append-only log of security-relevant actions, written inside the caller's transaction |
| `dashboard` | No tables: composes the other modules' query APIs for progress and the guest-list export |
| `shared`, `platform` | Typed IDs and value types; infrastructure (Flyway, Problem Details, transactions, idempotency, crypto) |

### Key engineering choices

| Choice | What it means here | Where |
|---|---|---|
| Modular monolith with enforced boundaries | Modules call each other only through public interfaces or domain events, with no cycles. Spring Modulith verification and ArchUnit rules fail the build otherwise. Durable events use Modulith's event publication registry | [ADR-001](docs/adr/ADR-001-architecture-style.md), [HLD §5](docs/architecture/HLD.md#5-module-dependencies-and-interaction-style), `ModularityTest`, `ArchitectureTest` |
| Flyway is the only way the schema changes | Hibernate only validates. A separate one-shot `migrate` step runs as the owner role; the app runs as `wf_app` with Flyway off. CI rejects edits to an applied migration | [ADR-008](docs/adr/ADR-008-migrations-and-db-roles.md), [MIGRATIONS](docs/database/MIGRATIONS_AND_ENVIRONMENTS.md), [`check-migrations.sh`](.github/scripts/check-migrations.sh) |
| Shared-table tenancy keyed by `wedding_id` | Tenant context comes from authenticated membership, never from client IDs. Composite `(wedding_id, id)` foreign keys make a cross-wedding reference impossible in the database. Row-level security is designed and switches on in slice 7.6 | [ADR-003](docs/adr/ADR-003-multi-tenancy.md), [ADR-009](docs/adr/ADR-009-database-tenant-isolation.md), [TENANCY_AND_SECURITY](docs/database/TENANCY_AND_SECURITY.md) |
| BFF session cookie, not tokens in the browser | Keycloak OIDC with authorization code and PKCE, an HttpOnly `__Host-` session cookie, CSRF protection, back-channel logout. Bearer JWT is kept for the future mobile app | [ADR-004](docs/adr/ADR-004-authentication.md), [HLD §7](docs/architecture/HLD.md#7-authentication-d-09-d-16) |
| RFC 9457 Problem Details | Every error has a documented problem type | [ADR-005 §3](docs/adr/ADR-005-api-design.md#3-errors-rfc-9457), [PROBLEM_TYPES](docs/api/PROBLEM_TYPES.md) |
| Code-first OpenAPI with a drift check | springdoc generates the contract; [`contracts/openapi.yaml`](contracts/openapi.yaml) is committed and CI fails on drift. The web client is generated from it (Orval) | [ADR-005 §2](docs/adr/ADR-005-api-design.md#2-contract-workflow-d-12) |
| Optimistic concurrency | Editable resources carry a `version`; a stale write gets 409 | [ADR-005 §4](docs/adr/ADR-005-api-design.md#4-optimistic-concurrency-version-field-not-etagif-match) |
| Idempotency keys | Invitation sends and CSV import commits require an `Idempotency-Key`; a replay returns the stored result (D-33) | [CONCURRENCY §8](docs/database/CONCURRENCY.md#8-idempotent-invitation-send-inv-4) |
| One global lock order | READ COMMITTED everywhere, and every multi-row transaction locks in one documented order (L0 → L8), so the concurrent flows can't deadlock. Integration tests race them and assert no deadlock | [CONCURRENCY §0.2](docs/database/CONCURRENCY.md#02-the-lock-hierarchy-deadlock-freedom) |
| Guest and invite tokens never stored in plaintext | A SHA-256 hash for lookup plus an AES-256-GCM copy bound to its row, decrypted only when the email is rendered at send time. Unknown, revoked and expired links get the same 404 | [HLD §9](docs/architecture/HLD.md#9-guest-tokens-and-public-rsvp-security-d-14-rsvp-7-rsvp-8), [HLD §6.3](docs/architecture/HLD.md#63-why-emails-with-links-are-rendered-at-send-time) |
| Accessibility and i18n from the start | React Aria components, axe checks in unit and browser tests, a strict CSP with no inline scripts, English and Hebrew catalogs with a right-to-left layout | [ACCESSIBILITY_AND_I18N](docs/ux/ACCESSIBILITY_AND_I18N.md), [UX](docs/ux/UX.md) |

## How this repo is built

The code and docs are written by [Claude Code](https://code.claude.com) agents, under a human owner:
- An **orchestrator** session plans the work and hands each task to an **author agent**, which works on its own branch and git worktree and opens a pull request. Design work used dedicated agents ([`software-architect`](.claude/agents/software-architect.md), [`database-architect`](.claude/agents/database-architect.md)).
- Every non-draft pull request that changes more than Markdown docs is **reviewed automatically by Claude** (with the exceptions under *Cost policy* below) ([`claude-review.yml`](.github/workflows/claude-review.yml)), following the reviewer rules in [`.claude/agents/pr-reviewer.md`](.claude/agents/pr-reviewer.md). The review is posted as `claude[bot]` and starts with a verdict, `READY TO MERGE` or `CHANGES REQUESTED`. A local reviewer agent does deeper checks, such as running the stack. Authors fix findings on the same branch until the verdict is ready.
- The **owner** approves every phase gate (scope, architecture, database design, dependencies, tool installs) and merges code. The rules agents follow, including who may merge what, are in [`CLAUDE.md`](CLAUDE.md).
- Decisions are recorded with the owner's answers in [Open questions](docs/OPEN_QUESTIONS.md#resolved) (D-xx) and in the ADRs under [`docs/adr/`](docs/adr/).

```mermaid
flowchart TD
    owner(["Owner (human)"])
    orch["Orchestrator<br/>(main Claude Code session)"]
    author["Author agent<br/>own git worktree and branch"]
    pr["Pull request into main<br/>(PR template filled in)"]
    ci["CI: backend, web,<br/>migrations, images"]
    bot["claude[bot] review<br/>(GitHub Action, owner's subscription)"]
    local["Local pr-reviewer agent<br/>(deep checks, runs the stack)"]
    verdict{"Verdict on the<br/>head commit"}
    merge(["Owner merges<br/>(orchestrator: reviewed docs-only and CI PRs)"])

    owner -- "task, gate answers (D-xx)" --> orch
    orch -- "one task" --> author
    author --> pr
    pr --> ci
    pr --> bot
    pr -. "on demand" .-> local
    bot --> verdict
    local --> verdict
    verdict -- "CHANGES REQUESTED" --> author
    verdict -- "READY TO MERGE" --> merge
    orch -. "questions at a gate" .-> owner
```

**Gates.** Agents stop and ask the owner before they finalize scope, an architecture or database design, move to implementation, add a major dependency or a paid service, install system tools, make a destructive database change or deploy. Each answer is recorded verbatim as a numbered decision. Merging a pull request never counts as approving a gate.

**In numbers** (as of 2026-12-21, from `gh` and [`docs/OPEN_QUESTIONS.md`](docs/OPEN_QUESTIONS.md)):
- 58 merged pull requests (#1–#58, 2026-12-15 to 2026-12-20); nobody commits to `main` directly.
- 85 reviews with a verdict on 53 of them: 30 `CHANGES REQUESTED` and 55 `READY TO MERGE`. Reviews before PR #41 came from the local `pr-reviewer` agent; 7 have come from `claude[bot]` since.
- 85 recorded decisions (D-01…D-85), 9 accepted ADRs, 8 Flyway migrations (V1–V8).

**Cost policy.** To keep usage within the Claude subscription's limits, the automatic review runs when a pull request is opened, reopened or marked ready for review, not on every push, and skips Markdown-only docs changes. A re-review is on demand: add the `claude-review` label to the pull request, or run the workflow by hand (*Actions → Claude PR review → Run workflow*) with its number. Each review is capped at about 30 turns and 20 minutes. After a change to `claude-review.yml` merges, update every open pull request from `main` before asking for a review: the Claude GitHub App only runs when the pull request's copy of the workflow matches `main`. Pull requests that change `CLAUDE.md` are always reviewed. Pull requests that change `claude-review.yml` itself are skipped (the Claude GitHub App only runs the workflow as it is on `main`) and are reviewed by the local `pr-reviewer` agent. A label added to a draft pull request is not removed automatically; remove it by hand.

<details>
<summary><b>Setup (owner, once)</b></summary>

1. Run `claude setup-token` locally and add its output as the repository secret `CLAUDE_CODE_OAUTH_TOKEN` (*Settings → Secrets and variables → Actions → New repository secret*). Never paste the token into a chat, an issue or a file, and never commit it.
2. Install the [Claude GitHub App](https://github.com/apps/claude) on this repository (or run `/install-github-app` in Claude Code). The workflow exchanges a GitHub OIDC token for the app's token, so reviews are posted as `claude[bot]`.
3. Create the label: `gh label create claude-review --description "Ask Claude for a (re-)review"`.

Nothing else needs to be enabled. Until the secret exists, the workflow skips with a notice.
</details>

## Quality bar

Every pull request runs one pipeline, [`ci.yml`](.github/workflows/ci.yml), whose single gate job, **CI passed**, is the required status check. It runs only the job groups a change needs (a docs-only PR builds nothing; anything it can't classify runs everything), and every push to `main` runs all of them:
- **Workflows:** actionlint (with shellcheck on the `run:` scripts of every workflow) and shellcheck on `.github/scripts/`.
- **Backend:** `./mvnw verify` with unit tests and integration tests against real PostgreSQL through Testcontainers, including the Spring Modulith and ArchUnit boundary tests, tenant-isolation and concurrency races; then the OpenAPI drift check against `contracts/openapi.yaml`.
- **Migrations:** naming conventions, and no change to a migration that is already on `main`.
- **Stack:** the Compose file validates, both images build, and Caddy's config validates.
- **Web** (four parallel jobs, the Playwright suite in two shards): ESLint (including the i18n catalog completeness check and a ban on physical left/right CSS classes), type checking, Vitest unit, component and axe tests, the production build, static and in-browser CSP checks, and Playwright end-to-end and axe tests (light and dark themes, and right-to-left).

Test counts as of 2026-12-21, from the test runs reported in the latest pull requests that changed each side: backend **242 unit tests and 320 integration tests** (PR #54); web **1,640 Vitest tests** in 29 files and **85 Playwright tests** (PR #58).

## Documentation
- [Product Requirements (PRD)](docs/product/PRD.md)
- [Roadmap](docs/ROADMAP.md)
- [Project status](docs/PROJECT_STATUS.md)
- [Assumptions](docs/ASSUMPTIONS.md) · [Open questions](docs/OPEN_QUESTIONS.md)
- Design: [HLD](docs/architecture/HLD.md) · [LLD](docs/architecture/LLD.md) · [Database](docs/database/) · [API](docs/api/API.md) · [Threat model](docs/security/THREAT_MODEL.md) · [UX](docs/ux/UX.md) · [ADRs](docs/adr/)

## Local development

Requirements: Docker with Compose v2 (for example Docker Desktop, or Colima on macOS; Colima shares only your home directory with its VM, so keep the checkout under `$HOME`). The backend needs JDK 25 and uses the Maven wrapper ([`backend/README.md`](backend/README.md)); the web app needs Node 26 and pnpm ([`web/README.md`](web/README.md)).

```sh
cp .env.example .env        # throwaway local-only passwords; .env is git-ignored
docker compose up -d --wait # PostgreSQL 18, Keycloak 26.8, Mailpit
```

| Service | Address | Notes |
|---|---|---|
| PostgreSQL | `127.0.0.1:5432`, database `weddingflow` | Roles `wf_owner` (Flyway, `BYPASSRLS`), `wf_app` (runtime), `wf_readonly` (tools) are created on first start by `backend/db/bootstrap/` ([design](docs/database/MIGRATIONS_AND_ENVIRONMENTS.md#4-how-roles-are-created)) |
| Keycloak | http://localhost:8180 | Dev mode on its own `keycloak` database; admin credentials from `.env` |
| Mailpit | http://localhost:8025 | Catches all outgoing email (SMTP on `127.0.0.1:1025`) |

Every port binds to `127.0.0.1` only; if you already run PostgreSQL locally on 5432, stop it first. The bootstrap script runs only when the database volume is empty, so changing it doesn't affect an existing volume.

## Run the full stack

One command runs everything in containers on your machine: PostgreSQL, Keycloak, Mailpit, a one-shot Flyway `migrate` step, the Spring Boot app and Caddy serving the web app. Nothing is hosted and nothing is paid. Use it to try the product end to end (register a user, create a wedding); for day-to-day coding, run the app and the dev server on the host as described in [`backend/README.md`](backend/README.md) and [`web/README.md`](web/README.md).

**Prerequisites:** Docker with Compose v2. No JDK or Node is needed on the host: the images build the app and the SPA. The first build downloads Maven and npm dependencies and takes several minutes. The seed script and the smoke test also need `jq` and `curl` (both ship with macOS 15+), and the smoke test needs the web toolchain (Node 26, pnpm).

```sh
cp .env.example .env                                   # once; throwaway local-only secrets
docker compose --profile stack up -d --build --wait    # build the images, migrate, start everything
```

| What | Address |
|---|---|
| The app (SPA and API on one origin, through Caddy) | http://localhost:8088 |
| Mailpit (every email: Keycloak's verification mails, co-owner invites, invitations) | http://localhost:8025 |
| Keycloak (sign-in pages; admin console with the admin user from `.env`) | http://localhost:8180 |
| PostgreSQL (`wf_readonly` for tools such as DBeaver) | `127.0.0.1:5432` |

All ports bind to `127.0.0.1`. The app container has no published port; its health check uses the management port inside the container (D-65).

**Create a test user without the email step** (for quick manual testing; works for the full stack and for `pnpm dev`):

```sh
infra/seed/create-user.sh dana@example.test Dana Test
```

It creates the user in Keycloak with a verified email and the local-only password `wf-local-stack-test-user-only` (set `WF_TEST_PASSWORD` to choose another of at least 15 characters), or resets an existing one. Only reserved test domains such as `@example.test` are accepted. Keycloak owns accounts, and the app creates the user's `identity.app_user` row on the first sign-in, so the script then signs the user in once through the BFF and the row appears right away. It uses the full stack by default; with the app on the host (`./mvnw spring-boot:run`) set `WF_SIGNIN_URL=http://localhost:8080`. If no app is running it skips that step and the row appears on the user's first real sign-in. A row inserted into the app's database by hand can't sign in.

**Seed synthetic data** (optional, re-runnable):

```sh
infra/seed/seed.sh
```

It creates three Keycloak users with verified emails and, signed in as them through the real BFF login and API, a wedding "Seed wedding: Alice and Ben" with meal options, four households, Ben as a co-owner and Carol as an editor (both through the real invite emails in Mailpit). Everything is synthetic (`@example.test`). Throwaway passwords, for this local stack only:

| User | Password | Role on the seed wedding |
|---|---|---|
| `alice.seed@example.test` | `seed-alice-local-stack-only` | OWNER (created it) |
| `ben.seed@example.test` | `seed-ben-local-stack-only` | OWNER (co-owner) |
| `carol.seed@example.test` | `seed-carol-local-stack-only` | EDITOR |

**Register a user yourself:** open http://localhost:8088, choose *Create account*, then *Register* on the Keycloak page and enter an email address and your name (any address: Mailpit catches every mail, nothing leaves your machine). Keycloak asks you to verify the email: open Mailpit (http://localhost:8025), open the "Verify email" message and follow the link. Keycloak then asks for your password (at least 15 characters, D-43; Keycloak 26.8 asks for it only after the address is verified) and you land in the app, signed in, ready to create a wedding.

**Smoke test** (manual, not in CI): registers a brand-new user through Keycloak's form, follows the verification link from Mailpit, creates a wedding and signs out to `/signed-out`, failing on any CSP violation.

```sh
cd web && pnpm install && pnpm exec playwright install chromium   # once
pnpm test:stack
```

**Stop, update, reset:**

```sh
docker compose --profile stack down              # stop and remove the containers; all data is kept
docker compose --profile stack up -d --build --wait   # after a git pull: rebuild, migrate, restart
```

Data lives in the `pgdata` volume (both databases: the app's and Keycloak's users). `docker compose --profile stack down -v` **deletes that volume and with it every user, wedding and guest; it cannot be undone.** Do it only when you want an empty stack; the next `up` bootstraps the roles, imports the realm and migrates from scratch.

<details>
<summary><b>How the stack fits together, resources, ports and troubleshooting</b></summary>

- **`migrate`** runs once per `up`: the app image with the `migrate` command runs Flyway as `wf_owner` and exits 0 ([ADR-008](docs/adr/ADR-008-migrations-and-db-roles.md), [MIGRATIONS §5.3](docs/database/MIGRATIONS_AND_ENVIRONMENTS.md#53-demo-single-vm-adr-006-d-25)). It is the only container that gets the `wf_owner` password. `app` starts only after it completed successfully. `migrate` and `app` share one image and tag (`weddingflow-app:local`), so `--build` rebuilds both together and the migrations always match the code that runs on them.
- **`app`** is the BFF as `wf_app`, Flyway off, with the `local` profile (the only profile that accepts `.env.example`'s throwaway token key) and its own Keycloak client, `weddingflow-bff-stack`. It trusts `X-Forwarded-*` only from Caddy's fixed address on a private `edge` network (default `10.231.88.10` in `10.231.88.0/24`; if that subnet clashes with one on your machine, set `WF_EDGE_SUBNET`, `WF_EDGE_IP_RANGE` and `WF_CADDY_IP` in `.env`, see `.env.example`). The app's `WF_TRUSTED_PROXIES` is derived as `${WF_CADDY_IP}/32`; outside Compose, give every entry a CIDR prefix such as `/32`, because Tomcat reads a value without `/` as a regular expression.
- **`web`** is the standard Caddy image with the SPA build and [`infra/caddy/Caddyfile`](infra/caddy/Caddyfile): history fallback, the production CSP and security headers of [API.md §A12](docs/api/API.md#a12-security-headers-and-csp) (without HSTS and `upgrade-insecure-requests`, which need TLS), a 2 MB request body limit on the API, and `/api`, `/oauth2`, `/login`, `/logout` proxied to the app.
- Browsers treat `http://localhost` as a secure context, so the BFF's `__Host-` `Secure` cookies work without TLS (checked in Chromium by the smoke test).

**Resources.** On macOS, Colima's default 2 GB VM is too tight for two JVMs plus image builds; the 4 CPU / 8 GB VM this project uses (`colima start --cpu 4 --memory 8`) is plenty: the running stack measured about 1.1 GB (Keycloak about 600 MB, the app about 340 MB with a 1.25 GB limit, PostgreSQL, Caddy and Mailpit under 100 MB each), and the Maven and pnpm builds need a little more while they run. The Docker CLI's `buildx` plugin is optional: without it Compose uses the classic builder, which these Dockerfiles support. Later builds reuse the cached layers.

**A Keycloak volume from before the stack existed** (Keycloak imports the realm file only on its first start): add the missing `weddingflow-bff-stack` client and, if the realm has none, its Mailpit mail server (without it, self-registration never gets its verification email), without touching anything else in the realm. `seed.sh` runs this too.

```sh
infra/keycloak/sync-realm-clients.sh
```

**Other ports**, for example a second copy next to a running stack: set `WF_STACK_PORT`, `WF_KEYCLOAK_PORT`, `WF_MAILPIT_UI_PORT`, `WF_MAILPIT_SMTP_PORT` and `WF_POSTGRES_PORT` (and a project name, `docker compose -p <name> …`); the seed script and the smoke test read the same variables. The realm's stack client is created with the origin of the first import, so a different `WF_STACK_PORT` needs a fresh Keycloak volume, or the client's redirect URIs updated in the admin console.

**Base images** (pinned by tag and digest in the Dockerfiles; bump both together): `eclipse-temurin:25.0.5.1_2-jdk-noble` (build) and `eclipse-temurin:25.0.5.1_2-jre-noble` (runtime) for the app, `node:26.15.1-trixie-slim` (build) and `caddy:2.11.9` (runtime) for the web image.
</details>
