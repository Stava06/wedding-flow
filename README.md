# WeddingFlow

[![CI](https://github.com/Stava06/wedding-flow/actions/workflows/ci.yml/badge.svg)](https://github.com/Stava06/wedding-flow/actions/workflows/ci.yml)
[![Claude PR review](https://github.com/Stava06/wedding-flow/actions/workflows/claude-review.yml/badge.svg)](https://github.com/Stava06/wedding-flow/actions/workflows/claude-review.yml)

**WeddingFlow is a multi-tenant SaaS for planning a wedding: the guest list, invitations and RSVPs, and the seating plan, in one place. Claude Code agents built it under a human owner, through a gated, reviewed pull-request workflow.**

- **Guests and households.** Couples import guests from CSV or add them one by one, group them into households (or add solo guests), tag them, and export the list.
- **RSVP with personal links.** Each household, or each adult, gets a private link. Guests answer without an account, choose meals and add plus-ones. Their tokens are stored only as a hash plus an encrypted copy, never in plaintext.
- **Seating planner.** Tables and venue items on a floor map that you drag or move with the keyboard, with rotation, numbering, group tables, undo and redo, and a printable map.
- **AI seating assistant.** Claude (or a local Ollama model) drafts a plan from the couple's rules and wishes. A deterministic rule checker on the server enforces capacity, households and pins. Nothing changes until the couple applies the draft.
- **Hebrew, right to left, accessible.** English and Hebrew catalogs with a mirrored RTL layout (the Hebrew still awaits a native-speaker proofread). The target is WCAG 2.2 AA, and axe checks run in the unit and browser tests.

| Dashboard | Seating floor map | AI seating assistant |
|---|---|---|
| [![Dashboard](docs/images/dashboard.png)](docs/images/dashboard.png) | [![Seating floor map](docs/images/seating-floor-map.png)](docs/images/seating-floor-map.png) | [![AI seating assistant: reviewing a draft](docs/images/ai-seating-assistant.png)](docs/images/ai-seating-assistant.png) |

<sub>The screenshots show the production build against the end-to-end tests' in-memory fake API, with synthetic data. The AI draft in the third one comes from the tests' deterministic fake advisor, not from a model.</sub>

## Why it's interesting technically

| | What it means here | Proof |
|---|---|---|
| **Modular monolith** | Spring Boot 4.2 on Java 25 with Spring Modulith. Eight feature modules talk only through public interfaces or domain events, with no cycles. Spring Modulith verification and ArchUnit rules fail the build otherwise | [ADR-001](docs/adr/ADR-001-architecture-style.md), [HLD §4–5](docs/architecture/HLD.md#4-module-map), `ModularityTest`, `ArchitectureTest` |
| **Tenant isolation in three layers** | PostgreSQL with one schema per module and shared tables keyed by `wedding_id`. Tenant context comes from the authenticated membership, never from IDs the client sends. Composite `(wedding_id, id)` foreign keys block cross-wedding references, and row-level security is forced on every tenant table | [ADR-003](docs/adr/ADR-003-multi-tenancy.md), [ADR-009](docs/adr/ADR-009-database-tenant-isolation.md), [TENANCY_AND_SECURITY](docs/database/TENANCY_AND_SECURITY.md), `RowLevelSecurityIT` |
| **Flyway is the only way the schema changes** | Hibernate only validates. A one-shot `migrate` step runs as the owner role; the app runs as `wf_app` without it. CI rejects edits to an applied migration | [ADR-008](docs/adr/ADR-008-migrations-and-db-roles.md), [MIGRATIONS](docs/database/MIGRATIONS_AND_ENVIRONMENTS.md), [`check-migrations.sh`](.github/scripts/check-migrations.sh) |
| **BFF, no tokens in the browser** | Keycloak OIDC (authorization code + PKCE) behind the Spring BFF; the browser holds only an HttpOnly `__Host-` session cookie. CSRF protection and back-channel logout | [ADR-004](docs/adr/ADR-004-authentication.md), [HLD §7](docs/architecture/HLD.md#7-authentication-d-09-d-16) |
| **Contract-first discipline, code-first source** | springdoc generates the OpenAPI spec; [`contracts/openapi.yaml`](contracts/openapi.yaml) is committed and CI fails on drift. The web client is generated from it (Orval) | [ADR-005 §2](docs/adr/ADR-005-api-design.md#2-contract-workflow-d-12), [API](docs/api/API.md) |
| **RFC 9457 errors** | Every error is a Problem Details response with a documented type | [ADR-005 §3](docs/adr/ADR-005-api-design.md#3-errors-rfc-9457), [PROBLEM_TYPES](docs/api/PROBLEM_TYPES.md) |
| **Concurrency by design** | READ COMMITTED, one documented global lock order so the concurrent flows can't deadlock, a `version` field (409 on a stale write) and required idempotency keys. Integration tests race the flows | [CONCURRENCY §0.2](docs/database/CONCURRENCY.md#02-the-lock-hierarchy-deadlock-freedom) |
| **Accessible, bilingual front end** | React 19, TypeScript, Vite, React Aria Components and Tailwind; `react-intl` with English and Hebrew; logical CSS only (a lint rule bans left/right classes); a strict CSP with no inline scripts | [ACCESSIBILITY_AND_I18N](docs/ux/ACCESSIBILITY_AND_I18N.md), [UX](docs/ux/UX.md) |
| **Browser tests with axe** | Playwright runs the main flows against the production build, with axe checks in light and dark themes and in right to left | [`web/e2e/`](web/e2e/), [`web/README.md`](web/README.md) |
| **Pluggable, privacy-safe AI** | One `SeatingAdvisor` port with Claude API, local Ollama and disabled adapters. The prompt carries per-request aliases (G1, H1, T1…), never names, contacts or IDs. The model only proposes; a deterministic checker validates and repairs the draft | [LLD §3.5](docs/architecture/LLD.md#35-seating), [THREAT_MODEL TM-I16](docs/security/THREAT_MODEL.md), [D-101…D-104, D-113](docs/OPEN_QUESTIONS.md#resolved) |

## How this repo is built: agentic engineering

The code, tests and docs are written by [Claude Code](https://code.claude.com) agents. A human owner sets the direction, answers every gate and merges the code.

```mermaid
flowchart TD
    owner(["Owner (human)"])
    orch["Orchestrator<br/>(main Claude Code session)"]
    author["Author agent<br/>own git worktree and branch"]
    pr["Pull request into main<br/>(PR template filled in)"]
    ci["CI: backend, web,<br/>migrations, images"]
    bot["claude[bot] review<br/>(GitHub Action)"]
    local["Local pr-reviewer agent<br/>(deep checks, runs the stack)"]
    verdict{"Verdict on the<br/>head commit"}
    merge(["Owner merges<br/>(orchestrator: reviewed docs-only,<br/>CI and design-only PRs)"])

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

- **Orchestrator and author agents.** The main Claude Code session plans the work and hands each task to one author agent. That agent works in its own git worktree, on its own `<type>/<topic>` branch, and opens a pull request. Nobody commits to `main`. The orchestrator assigns Flyway version numbers so that parallel branches don't clash. Design phases used dedicated agents ([`software-architect`](.claude/agents/software-architect.md), [`database-architect`](.claude/agents/database-architect.md)).
- **Independent review.** The [Claude PR Review Action](.github/workflows/claude-review.yml) reviews every non-draft PR that changes more than Markdown docs, and posts one review as `claude[bot]`. It follows [`.claude/agents/pr-reviewer.md`](.claude/agents/pr-reviewer.md), the single source of the review rules. The review's first line is the verdict: `READY TO MERGE` or `CHANGES REQUESTED`. A local `pr-reviewer` agent does what the Action can't: run the stack, reproduce races, and review docs-only PRs and changes to the review workflow itself. The author fixes findings on the same branch until the verdict on the head commit is ready.
- **Who may merge what.** [`CLAUDE.md`](CLAUDE.md) sets the rules. The orchestrator may squash-merge only docs-only planning PRs, CI-only PRs and design-only PRs, and only with a `READY TO MERGE` verdict on the current head and green checks. The owner merges everything else: code, migrations, dependencies, the contract, and any change to the agents' own rules. Author and reviewer agents never merge.
- **Decisions are recorded.** Every owner answer becomes a numbered decision (D-xx) in [`OPEN_QUESTIONS.md`](docs/OPEN_QUESTIONS.md#resolved), or an ADR under [`docs/adr/`](docs/adr/). A PR that records one quotes the owner's answer verbatim.
- **Phase gates.** Agents stop and ask before they finalize scope, an architecture or database design, move to implementation, add a major dependency or a paid service, install system tools, make a destructive database change or deploy. Merging a PR never counts as approving a gate.
- **Usage limits.** The automatic review runs when a PR is opened or marked ready, not on every push; a re-review is on demand (the `claude-review` label). Each review is capped at about 30 turns and 20 minutes.

**In numbers** (as of 2026-12-22, from `gh` and the repository):

| | |
|---|---|
| Merged pull requests | **103** (#1–#103), from 2026-12-15 to 2026-12-21 (UTC) |
| Reviews with a verdict | **142** on 98 of those PRs: 105 `READY TO MERGE`, 37 `CHANGES REQUESTED`. 58 came from `claude[bot]` (from PR #46 on), and 84 from the local `pr-reviewer` agent, which posts from the owner's account |
| Recorded decisions | **113** (D-01…D-115; D-105 and D-107 have no rows) |
| ADRs | **9** accepted ([`docs/adr/`](docs/adr/)) |
| Flyway migrations | **18** (V1–V18) |
| Tests | Run on `main` at `c7291ab` for this README: backend **1,001** unit and architecture tests (1 skipped) and **488** Testcontainers integration tests (`./mvnw -B verify`); web **3,185** Vitest tests in 42 files. Plus **137** Playwright tests (as reported in PR #102) |

<details>
<summary><b>Setting up the review Action (owner, once)</b></summary>

1. Run `claude setup-token` locally and add its output as the repository secret `CLAUDE_CODE_OAUTH_TOKEN` (*Settings → Secrets and variables → Actions → New repository secret*). Never paste the token into a chat, an issue or a file, and never commit it.
2. Install the [Claude GitHub App](https://github.com/apps/claude) on this repository (or run `/install-github-app` in Claude Code). The workflow exchanges a GitHub OIDC token for the app's token, so reviews are posted as `claude[bot]`.
3. Create the label: `gh label create claude-review --description "Ask Claude for a (re-)review"`.

Until the secret exists, the workflow skips with a notice. A re-review: add the `claude-review` label to the PR, or run the workflow by hand (*Actions → Claude PR review → Run workflow*) with the PR number. The Claude GitHub App only runs the workflow as it is on `main`, so after a change to `claude-review.yml` merges, update every open PR from `main` before asking for a review. PRs that change `claude-review.yml` itself are reviewed by the local agent. A label added to a draft PR isn't removed automatically.
</details>

## Architecture

Full design: [HLD](docs/architecture/HLD.md) (C4 context and container diagrams, module map, event catalog), [LLD](docs/architecture/LLD.md), [database design](docs/database/DATABASE_DESIGN.md), [API](docs/api/API.md), [threat model](docs/security/THREAT_MODEL.md) and the [ADRs](docs/adr/).

```mermaid
flowchart LR
    couple["Couple's browser<br/>(React SPA)"]
    guest["Guest's browser<br/>(RSVP link, no account)"]

    subgraph host["One host (Docker Compose locally)"]
        caddy["Caddy<br/>static SPA, CSP and security headers,<br/>proxies /api /oauth2 /login /logout"]
        subgraph app["Spring Boot BFF: modular monolith"]
            mods["identity · wedding · guest · invitation<br/>seating · notification · audit · dashboard"]
        end
        migrate["migrate (one-shot)<br/>Flyway as wf_owner"]
        kc["Keycloak<br/>(OIDC)"]
        subgraph pg["PostgreSQL"]
            schemas["one schema per module,<br/>RLS on every tenant table"]
            kcdb[("keycloak database")]
        end
        mail["Mailpit locally,<br/>an SMTP provider when hosted"]
    end
    ai["AI seating advisor (optional)<br/>Claude API, or Ollama on the host"]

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
    app -. "aliased prompt, no PII" .-> ai
```

| Module | Responsibility |
|---|---|
| `identity` | User profile keyed by OIDC issuer and subject, the personal workspace, BFF login, logout, CSRF and sessions |
| `wedding` | The wedding and its lifecycle, meal options, membership and co-owner invites, and the tenant access guard every request goes through |
| `guest` | Households, guests, tags, CSV import (preview, then commit), export and erasure |
| `invitation` | Household and personal invitations, their tokens and delivery state, and the public RSVP |
| `seating` | The plan, tables, venue items, seats and capacity rules; the AI suggestion and its rule checker |
| `notification` | The outbound email queue (outbox), retries and backoff; content is rendered at send time |
| `audit` | Append-only log of security-relevant actions, written in the caller's transaction |
| `dashboard` | No tables: composes the other modules' query APIs |
| `shared`, `platform` | Typed IDs and value types; infrastructure (Flyway, Problem Details, transactions, idempotency, crypto, rate limits) |

## Run it locally

Everything runs in containers on your machine; nothing is hosted or paid.

**Prerequisites:** Docker with Compose v2 (Docker Desktop, or Colima on macOS: keep the checkout under `$HOME`, and give the VM 4 CPUs and 8 GB with `colima start --cpu 4 --memory 8`). No JDK or Node is needed for the stack; the images build the app and the SPA. The first build takes several minutes. The seed script needs `jq` and `curl`.

```sh
cp .env.example .env                                   # once; throwaway local-only secrets, git-ignored
docker compose --profile stack up -d --build --wait    # build, migrate, start everything
infra/seed/seed.sh                                     # optional: synthetic users and a wedding
```

| What | Address |
|---|---|
| The app (SPA and API on one origin, through Caddy) | http://localhost:8088 |
| Mailpit (every email the stack sends) | http://localhost:8025 |
| Keycloak (sign-in pages; admin console with the admin user from `.env`) | http://localhost:8180 |
| PostgreSQL (`wf_readonly` for tools) | `127.0.0.1:5432` |

**Sign in.** `seed.sh` creates three Keycloak users with verified emails and a wedding, "Seed wedding: Alice and Ben", with meal options, four households, a co-owner and an editor. All the data is synthetic (`@example.test`), and the passwords are for this local stack only:

| User | Password | Role on the seed wedding |
|---|---|---|
| `alice.seed@example.test` | `seed-alice-local-stack-only` | OWNER |
| `ben.seed@example.test` | `seed-ben-local-stack-only` | OWNER (co-owner) |
| `carol.seed@example.test` | `seed-carol-local-stack-only` | EDITOR |

Or create a single user without the email step: `infra/seed/create-user.sh dana@example.test Dana Test` (password `wf-local-stack-test-user-only`). You can also register through *Create account*: Mailpit catches the verification email.

**Demo data, a realistic wedding** (optional, re-runnable; needs Node 26, no `pnpm install`): `pnpm --dir web seed:demo` (`--reset` deletes it and seeds again, `--delete` only deletes it). It creates "Demo wedding: Maya & Daniel", owned by `alice.seed@example.test`, with about 120 synthetic guests, tags, RSVPs (about 70 % attending), a venue with 12 tables and half the attending guests seated, and a rule and a pin for the AI seating assistant, all through the real login and API, and only on `localhost`. Details: [infra/seed/README.md](infra/seed/README.md).

**AI seating (optional).** It is off by default. For a free, offline model, install [Ollama](https://ollama.com), run `ollama pull qwen3:8b`, set `WF_SEATING_AI_PROVIDER=ollama` in `.env`, and run the `up` command again. The app reaches the host's Ollama at `http://host.docker.internal:11434`. Setting `ANTHROPIC_API_KEY` instead uses the Claude API, which is paid. Details: [`backend/README.md`](backend/README.md#ai-seating-suggestion-with-a-local-model-ollama-d-113).

**Run the tests.**

Backend, in `backend/` (JDK 25; Docker for Testcontainers):

```sh
./mvnw -B verify    # unit, architecture and Testcontainers integration tests, then the OpenAPI drift check
```

Web, in `web/` (Node 26 and pnpm):

```sh
pnpm install && pnpm api:generate                # the API client is generated from contracts/openapi.yaml
pnpm lint && pnpm typecheck && pnpm test         # ESLint with the i18n check, tsc, Vitest with axe
pnpm build && pnpm exec playwright install chromium && pnpm test:e2e   # Playwright and axe on the production build
```

With Colima, Testcontainers needs `DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"` and `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock` ([`backend/README.md`](backend/README.md)). For day-to-day coding, run the app and the Vite dev server on the host ([`backend/README.md`](backend/README.md), [`web/README.md`](web/README.md)).

### Run the full stack

More about the stack: stop, update and reset; the smoke test; resources, ports and troubleshooting.

```sh
docker compose --profile stack down                   # stop and remove the containers; all data is kept
docker compose --profile stack up -d --build --wait   # after a git pull: rebuild, migrate, restart
(cd web && pnpm test:stack)                           # manual smoke test: register, verify, create a wedding, sign out
```

Data lives in the `pgdata` volume (both the app's and Keycloak's databases). `docker compose --profile stack down -v` **deletes that volume and with it every user, wedding and guest; it can't be undone.** The next `up` bootstraps the roles, imports the realm and migrates from scratch.

<details>
<summary><b>How the stack fits together, resources, ports and troubleshooting</b></summary>

- **`migrate`** runs once per `up`: the app image with the `migrate` command runs Flyway as `wf_owner` and exits 0 ([ADR-008](docs/adr/ADR-008-migrations-and-db-roles.md), [MIGRATIONS §5.3](docs/database/MIGRATIONS_AND_ENVIRONMENTS.md#53-demo-single-vm-adr-006-d-25)). It is the only container that gets the `wf_owner` password. `app` starts only after it completed successfully. `migrate` and `app` share one image and tag (`weddingflow-app:local`), so `--build` rebuilds both together and the migrations always match the code that runs on them.
- **`app`** is the BFF as `wf_app`, Flyway off, with the `local` profile (the only profile that accepts `.env.example`'s throwaway token key) and its own Keycloak client, `weddingflow-bff-stack`. It trusts `X-Forwarded-*` only from Caddy's fixed address on a private `edge` network (default `10.231.88.10` in `10.231.88.0/24`; if that subnet clashes with one on your machine, set `WF_EDGE_SUBNET`, `WF_EDGE_IP_RANGE` and `WF_CADDY_IP` in `.env`, see `.env.example`). The app's `WF_TRUSTED_PROXIES` is derived as `${WF_CADDY_IP}/32`; outside Compose, give every entry a CIDR prefix such as `/32`, because Tomcat reads a value without `/` as a regular expression. The app container has no published port; its health check uses the management port inside the container (D-65).
- **`web`** is the standard Caddy image with the SPA build and [`infra/caddy/Caddyfile`](infra/caddy/Caddyfile): history fallback, the production CSP and security headers of [API.md §A12](docs/api/API.md#a12-security-headers-and-csp) (without HSTS and `upgrade-insecure-requests`, which need TLS), a 2 MB request body limit on the API, and `/api`, `/oauth2`, `/login`, `/logout` proxied to the app.
- All ports bind to `127.0.0.1`. Browsers treat `http://localhost` as a secure context, so the BFF's `__Host-` `Secure` cookies work without TLS (checked in Chromium by the smoke test). The smoke test needs Node 26 and pnpm, and once `pnpm install && pnpm exec playwright install chromium` in `web/`.
- **`create-user.sh`** creates the user in Keycloak with a verified email, or resets an existing one (set `WF_TEST_PASSWORD` to choose a password of at least 15 characters). Only reserved test domains such as `@example.test` are accepted. It then signs the user in once through the BFF so the app's `identity.app_user` row exists; with the app on the host, set `WF_SIGNIN_URL=http://localhost:8080`.
- **Registering yourself:** choose *Create account*, then *Register* on the Keycloak page. Open the "Verify email" message in Mailpit and follow the link; Keycloak then asks for a password of at least 15 characters (D-43) and you land in the app, signed in.

**Resources.** On macOS, Colima's default 2 GB VM is too tight for two JVMs plus image builds; a 4 CPU / 8 GB VM is plenty: the running stack measured about 1.1 GB (Keycloak about 600 MB, the app about 340 MB with a 1.25 GB limit, PostgreSQL, Caddy and Mailpit under 100 MB each), and the Maven and pnpm builds need a little more while they run. The Docker CLI's `buildx` plugin is optional: without it Compose uses the classic builder, which these Dockerfiles support.

**A Keycloak volume from before the stack existed** (Keycloak imports the realm file only on its first start): add the missing `weddingflow-bff-stack` client and, if the realm has none, its Mailpit mail server, without touching anything else in the realm. `seed.sh` runs this too.

```sh
infra/keycloak/sync-realm-clients.sh
```

**Other ports**, for example a second copy next to a running stack: set `WF_STACK_PORT`, `WF_KEYCLOAK_PORT`, `WF_MAILPIT_UI_PORT`, `WF_MAILPIT_SMTP_PORT` and `WF_POSTGRES_PORT` (and a project name, `docker compose -p <name> …`); the seed script and the smoke test read the same variables. The realm's stack client is created with the origin of the first import, so a different `WF_STACK_PORT` needs a fresh Keycloak volume, or the client's redirect URIs updated in the admin console.

**Only the infrastructure** (PostgreSQL 18, Keycloak 26.8 and Mailpit, for running the app on the host): `docker compose up -d --wait`. The database roles `wf_owner` (Flyway, `BYPASSRLS`), `wf_app` (runtime) and `wf_readonly` are created on the volume's first start by `backend/db/bootstrap/` ([design](docs/database/MIGRATIONS_AND_ENVIRONMENTS.md#4-how-roles-are-created)). If you already run PostgreSQL on 5432, stop it first.

**Base images** (pinned by tag and digest in the Dockerfiles; bump both together): `eclipse-temurin:25.0.5.1_2-jdk-noble` (build) and `eclipse-temurin:25.0.5.1_2-jre-noble` (runtime) for the app, `node:26.15.1-trixie-slim` (build) and `caddy:2.11.9` (runtime) for the web image.
</details>

## Quality bar

Every pull request runs one pipeline, [`ci.yml`](.github/workflows/ci.yml), whose single gate job, **CI passed**, is the required status check. It runs only the job groups a change needs, and every push to `main` runs all of them:
- **Workflows:** actionlint (with shellcheck on `run:` scripts) and shellcheck on `.github/scripts/`.
- **Dependencies:** dependency review fails a PR that adds a dependency with a known high or critical vulnerability.
- **Backend:** `./mvnw verify`: unit tests and Testcontainers integration tests against real PostgreSQL, including the Modulith and ArchUnit boundary tests, tenant isolation, row-level security and concurrency races; then the OpenAPI drift check.
- **Migrations:** naming conventions, and no change to a migration that is already on `main`.
- **Stack:** the Compose file validates, both images build, and Caddy's config validates.
- **Web:** ESLint (with the i18n catalog check and a ban on physical left/right CSS), type checking, Vitest with axe, the production build, static and in-browser CSP checks, and Playwright with axe in two shards.

A feature is done only when its acceptance criteria pass and the tests have actually run ([Definition of Done](docs/ROADMAP.md#definition-of-done-each-feature)).

`main` is protected by a ruleset: changes land only through a squash-merged pull request with a green **CI passed**, and force pushes and deletion are blocked. CodeQL, secret scanning with push protection, and Dependabot (alerts, security updates and weekly grouped version updates, [`dependabot.yml`](.github/dependabot.yml)) run on the repository. Vulnerabilities are reported privately; see [SECURITY.md](SECURITY.md).


## Project status

The MVP's feature slices (7.1–7.9: identity, weddings and members, guests and CSV, invitations, the public RSVP, row-level security, the dashboard, seating and email notifications) are merged. On top of them: seating v2 (venue setup, floor map, rotation, undo and redo), personal RSVP links, solo guests, and the first part of Phase 8, the AI seating suggestion. Formally, Phase 6 (Foundation) is still open. Nothing is deployed: a public deployment waits for Phase 10 and the owner's approval. Current state and next steps: [`docs/PROJECT_STATUS.md`](docs/PROJECT_STATUS.md).

| Document | What's in it |
|---|---|
| [PRD](docs/product/PRD.md) | Product requirements, user stories and acceptance criteria |
| [Roadmap](docs/ROADMAP.md) | Phases, gates and the Definition of Done |
| [Project status](docs/PROJECT_STATUS.md) | What's merged, in progress, blocked and next |
| [Open questions and decisions](docs/OPEN_QUESTIONS.md) | Every owner decision (D-xx) and what's still open |
| [Assumptions](docs/ASSUMPTIONS.md) | Decisions not yet validated |
| [HLD](docs/architecture/HLD.md) · [LLD](docs/architecture/LLD.md) | Architecture, modules, events, flows and module APIs |
| [ADRs](docs/adr/) | ADR-001…009: style, stack, tenancy, auth, API, hosting, schemas, migrations, RLS |
| [Database](docs/database/DATABASE_DESIGN.md) · [Tenancy](docs/database/TENANCY_AND_SECURITY.md) · [Concurrency](docs/database/CONCURRENCY.md) | Schema, isolation and locking |
| [API](docs/api/API.md) · [Problem types](docs/api/PROBLEM_TYPES.md) | REST conventions, endpoints and errors |
| [Threat model](docs/security/THREAT_MODEL.md) | Threats, mitigations and the tests that prove them |
| [UX](docs/ux/UX.md) · [Accessibility and i18n](docs/ux/ACCESSIBILITY_AND_I18N.md) | Screens, wireframes, a11y, RTL |
| [`CLAUDE.md`](CLAUDE.md) · [`.claude/agents/`](.claude/agents/) | The agents' rules and definitions |

## Licence and data

The repository has no licence file. It contains synthetic data only: every name and address in the seed scripts, the tests and the screenshots is made up, and the email addresses use reserved test domains such as `example.test`.
