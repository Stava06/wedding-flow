# WeddingFlow — High-Level Design (HLD)

| | |
|---|---|
| Status | **ACCEPTED** (Phase 1 gate approved by the owner 2026-12-16); **amended in Phases 3 and 4** (accepted with the combined Phase 3+4 gate, 2026-12-16; see [§14](#14-amended-in-phase-3)) |
| Last updated | 2026-12-17 (`GuestAnswerProvider`, UX gap G-1) |
| Scope | The MVP in [PRD §7](../product/PRD.md#7-mvp-scope); binding decisions D-01…D-47 ([OPEN_QUESTIONS](../OPEN_QUESTIONS.md#resolved)) |
| ADRs | [001 Style](../adr/ADR-001-architecture-style.md) · [002 Stack](../adr/ADR-002-technology-stack.md) · [003 Tenancy](../adr/ADR-003-multi-tenancy.md) · [004 Auth](../adr/ADR-004-authentication.md) · [005 API](../adr/ADR-005-api-design.md) · [006 Hosting](../adr/ADR-006-hosted-demo-topology.md) |

This document fixes the **shape** of the system: its containers, modules, the dependencies between them, its events, and its security boundaries. It does not fix tables, columns, indexes or locking (Phase 2, `docs/database/`), or class-level design and state machines (Phase 3, [LLD](LLD.md)). Where something belongs to a later phase, it is listed in [§13 Inputs for Phase 2 and later](#13-inputs-for-phase-2-and-later).

---

## 1. Architecture summary

- **One deployable backend:** a Spring Boot modular monolith (Spring Modulith) with **8 business modules** and a shared kernel (`shared`, `platform`) ([§4](#4-module-map)). Modules talk only through published Java APIs (synchronous) or domain events. Dependencies form a DAG that Modulith verifies in CI ([§5](#5-module-dependencies-and-interaction-style)).
- **One PostgreSQL instance** per environment. The application database has one schema per module and shared-table multi-tenancy keyed by `wedding_id`. Keycloak uses a **separate database** on the same instance.
- **Keycloak** is the OIDC provider (email/password + Google brokering, D-08/D-16). The monolith is an **OIDC confidential client acting as a BFF** (D-09). The browser holds only an HttpOnly session cookie. Sessions are stored in PostgreSQL through Spring Session JDBC.
- **The React SPA and the API are served from one origin**, behind a reverse proxy. This is a hard requirement of the BFF cookie model ([§7.4](#74-same-origin-requirement)).
- **Asynchronous work stays in the process:** Modulith's event publication registry (a transactional outbox in Postgres) for domain events, plus a Postgres-backed email queue with `FOR UPDATE SKIP LOCKED`. There is no broker, Redis or job framework, because no MVP requirement needs one.
- **Hosted demo:** one small VM running Docker Compose (Caddy, app, Keycloak, Postgres), with transactional email from a free-tier provider and off-site `pg_dump` backups ([ADR-006](../adr/ADR-006-hosted-demo-topology.md)).

---

## 2. System context (C4 level 1)

Mermaid's `C4Context` syntax is marked experimental, so this diagram and the next use flowcharts that follow C4 conventions.

```mermaid
flowchart LR
    couple["👤 Couple member<br/>(P1, authenticated user)"]
    guest["👤 Guest<br/>(P2, no account; holds a household token)"]
    admin["👤 Platform operator<br/>(P5, ops access only)"]

    wf["🟦 WeddingFlow<br/>Plan a wedding: guests, invitations,<br/>RSVPs, seating, dashboard"]

    google["⬜ Google Identity<br/>(OIDC, brokered by Keycloak)"]
    email["⬜ Email provider<br/>(transactional API/SMTP; Mailpit locally)"]
    inbox["⬜ Guest / couple mailbox"]

    couple -- "HTTPS (browser, session cookie)" --> wf
    guest -- "HTTPS (RSVP page, token link)" --> wf
    admin -- "SSH / Keycloak admin console / SQL<br/>(audited, no app UI in MVP)" --> wf
    wf -- "OIDC federation" --> google
    wf -- "send invitation, confirmation,<br/>co-owner invite, verification email" --> email
    email --> inbox
    inbox -. "link click" .-> guest
```

The external systems are deliberately few. There is no payment, SMS, maps or analytics provider. The RSVP page loads **no third-party scripts** (RSVP-8).

---

## 3. Containers (C4 level 2)

```mermaid
flowchart TB
    subgraph browser["Browser"]
        spa["🟦 Web SPA<br/>React + Vite + TanStack Query<br/>Couple portal + public RSVP page"]
    end

    subgraph host["Single host / Compose project"]
        proxy["🟦 Reverse proxy<br/>Caddy: TLS, single origin, static SPA,<br/>security headers, request body limit"]
        api["🟦 WeddingFlow API (BFF)<br/>Spring Boot + Spring Modulith<br/>REST /api/v1, OIDC client, sessions,<br/>schedulers, email worker"]
        kc["🟦 Keycloak<br/>Realm 'weddingflow': users, passwords,<br/>email verification, Google broker"]
        pg[("🟦 PostgreSQL<br/>db 'weddingflow': schema per module,<br/>sessions, event_publication<br/>db 'keycloak'")]
    end

    mail["⬜ Email provider"]
    backup["⬜ Object storage<br/>(off-site pg_dump)"]
    google["⬜ Google"]

    spa -- "same-origin XHR: /api/v1/**, cookie + CSRF header" --> proxy
    proxy -- "/api, /oauth2, /login, /logout" --> api
    proxy -- "auth.&lt;domain&gt; (OIDC redirects)" --> kc
    api -- "back-channel: token exchange, JWKS,<br/>admin API (account deletion)" --> kc
    api -- "JDBC (app role)" --> pg
    kc -- "JDBC" --> pg
    kc -- "brokered login" --> google
    api -- "HTTPS API / SMTP" --> mail
    kc -- "SMTP (verification, password reset)" --> mail
    pg -. "nightly pg_dump (cron)" .-> backup
```

| Container | Technology (versions in ADR-002) | Responsibility | State |
|---|---|---|---|
| Web SPA | React, TypeScript, Vite, TanStack Query, Tailwind | Couple portal (LTR/RTL); public RSVP page (mobile-first, no third-party scripts) | None. No tokens in JS; only the CSRF cookie value is readable |
| Reverse proxy | Caddy | TLS (ACME), single origin, serves the SPA build, HSTS/CSP/Referrer-Policy, request body size limit (`request_body max_size`); no rate limiting (D-41: the app's limits are the only ones, [API.md §A8](../api/API.md#a8-rate-limits)) | Certificates |
| WeddingFlow API | Java, Spring Boot, Spring Modulith, Spring Security, Spring Session JDBC, Flyway | All business logic, BFF login, REST API, schedulers, email dispatch | Stateless apart from the DB. Sessions are in Postgres, so a restart doesn't log users out |
| Keycloak | Keycloak (Quarkus distribution) | Identity: registration, credentials, verification, Google broker, brute-force protection | Its own database |
| PostgreSQL | PostgreSQL | All persistent state | Volume, plus nightly off-site dump |

---

## 4. Module map

### 4.1 Modules

Base package `com.weddingflow`. Each module exposes a public API package and keeps everything else under `internal/`. Cross-module types are only IDs, value objects and DTOs; JPA entities never leave a module.

| # | Module | Owns (data, behaviour) | Public API surface (high level) | Requirements |
|---|---|---|---|---|
| 0 | `shared` (shared kernel, not a business module) | Typed IDs (`WeddingId`, `GuestId`…), `Money`, Problem-type constants, pagination types, `Clock`, `WeddingContext` holder | Value types only; no Spring beans with business logic | — |
| 1 | `identity` | User profile (keyed by OIDC `iss`+`sub`), **workspace and workspace membership**, idempotent first-login provisioning, Spring Security configuration (BFF login/logout, CSRF, session) | `CurrentUser current()`; `UserDirectory` (profile by id or verified email); `Workspaces` (`personalWorkspaceOf(userId)`, `isMember`) | IAM-1…3, IAM-7, D-04 |
| 2 | `wedding` | Wedding aggregate (details, timezone, currency, deadline, language), lifecycle `PLANNING→COMPLETED→ARCHIVED` / `CANCELLED`, meal options, **wedding membership and co-owner invites** (invite token stored as hash + AES-GCM copy, like invitation tokens), the tenant access guard (including the WED-4 read-only rule for `ARCHIVED`, extended to `CANCELLED` by D-37), `GET /users/me` | `WeddingAccess.require(weddingId, minRole, intent) → WeddingContext` (404 when not a member; 409 `wedding-archived` for writes to an `ARCHIVED` or `CANCELLED` wedding, D-37; wedding deletion, PRV-3 erasure and the export stay allowed; the `MEMBERSHIP` intent (role changes, leaving) is allowed on read-only weddings too, D-47); `WeddingQueries` (public details, status, tz, deadline, meal options, locale); implements `EmailContentProvider` (co-owner invite email, IAM-6); events `WeddingStatusChanged`, `WeddingRetentionDue`, in-transaction `WeddingDeleted` (D-28); orchestrates account deletion (§5.3) | IAM-4…6, WED-1…5, WED-7 |
| 3 | `guest` | Households, guests, tags, CSV import (preview → commit), duplicate detection, plus-one creation, guest erasure | `HouseholdQueries`, `GuestQueries` (household members, seat requirement, existence-in-wedding); `GuestCommands.addPlusOne(...)`; SPI `GuestFacetProvider` (implemented by `invitation` and `seating`); SPI `GuestAnswerProvider` (implemented by `invitation`, G-1); in-transaction events `HouseholdCreated`, `HouseholdDeleted`, `GuestDeleted`, `GuestSeatRequirementChanged`, `GuestErased`, `GuestHouseholdChanged` (D-27) | GST-1…6, GST-9, PRV-1, PRV-3 |
| 4 | `invitation` (includes RSVP) | Invitation per household, token hash + encrypted copy, delivery state, reveal/revoke/regenerate link, send requests, **public RSVP**, RSVP responses and history, deadline enforcement | `InvitationQueries` (state counts); `RsvpQueries` (attendance by guest ids, counts, meal totals, per-guest answers for export; `lockAttendanceForSeating(guestId)` takes `FOR SHARE` on the household's invitation row, see §5.2); implements `EmailContentProvider`, `GuestFacetProvider` and `GuestAnswerProvider` (G-1); event `RsvpSubmitted` | INV-1…8, RSVP-1…10, NTF-5 (content) |
| 5 | `seating` | The single seating plan, tables, assignments, attention flags (D-15), capacity invariants | `SeatingQueries` (seated guest ids, progress, attention count); implements `GuestFacetProvider` | SEAT-1…9 |
| 6 | `notification` | Email queue (outbox), coalescing, attempts and backoff, provider adapters (`EmailTransport`: SMTP/Mailpit, provider HTTP API) | `OutboundEmails.enqueue(EmailRequest)`, `cancel(contentRef)`, `cancelAll(weddingId)` (D-28); SPI `EmailContentProvider` (render at send time); events `EmailDispatched`, `EmailFailed`, `EmailCancelled` | NTF-1, NTF-2, INV-4 (delivery) |
| 7 | `audit` | Append-only audit log of security-relevant actions | `AuditLog.record(AuditEntry)`, called synchronously **inside the caller's transaction** (trade-offs in §4.2) | PRV-5, INV-5 |
| 8 | `dashboard` | No tables. Read-only composition of other modules' query APIs: the dashboard and the **guest list + RSVP CSV export** (GST-7), which needs data from both `guest` and `invitation` | REST `GET /weddings/{id}/dashboard`, `GET /weddings/{id}/exports/guests.csv` | DSH-1…4, DSH-6, GST-7 |

Infrastructure code that isn't a business capability (Flyway configuration, Jackson and Problem Details setup, observability) lives in `com.weddingflow.platform`, which is also declared a shared module.

### 4.2 Merge and split decisions

| Decision | Why |
|---|---|
| **Workspace is merged into `identity`**, not into `wedding` and not a separate module | IAM-3 must create the profile *and* the personal workspace atomically and idempotently on the first request. Keeping both in one module makes that one local transaction. `wedding` depends on `identity` (a wedding is owned by a workspace), so putting the workspace in `wedding` would force `identity → wedding` and create a cycle. In the MVP the workspace has almost no behaviour of its own. Planner workspaces (Phase 9) may justify extracting a `workspace` module; that refactoring is internal to one module and cheap. |
| **RSVP is merged into `invitation`** | The PRD defines the invitation as the thing that "holds the personal link token, the delivery state and the RSVP" (§3). Split apart, `rsvp` needs `invitation` for token resolution, and `invitation` needs `rsvp` events to move to `OPENED`/`RESPONDED`. Modulith counts listening to another module's event type as a dependency, so this would be a cycle. One module also gives one security boundary for everything the token can reach. Internally it is split into `token`, `delivery` and `response` packages. |
| **Tags and CSV import/export stay in `guest`** | They only operate on guest data. A separate `import` module would need write access to households and guests anyway. |
| **Meal options stay in `wedding`** | They are wedding configuration (WED-5), read by `invitation` and `dashboard`. |
| **`dashboard` is a module with no tables** | DSH-6 requires aggregation over source data with no copy. Module rules forbid reading another module's tables, so each module runs SQL aggregation over its own tables behind a query API, and `dashboard` composes the results. That keeps the "no copy" rule honest without breaking boundaries. Cost: 4–5 indexed aggregate queries per dashboard call, well within the 500 ms budget at 1,000 guests. |
| **`audit` is a low-level module called synchronously**, not an event sink | INV-5 says "audited". An audit entry written after commit by an async listener can, in theory, be lost or arrive late, and an event sink would depend on every module. A synchronous call in the same transaction is atomic and inverts the dependency: everyone → `audit`, and `audit` → nothing. |
| **GST-7 export lives in `dashboard`**, not `guest` | The export contains RSVP answers, meals and dietary notes, which `guest` can't read without depending on `invitation` (a cycle). `dashboard` already sits above both, so it composes `GuestQueries` and `RsvpQueries` and applies formula-injection escaping. The module is a read-side composition layer (it could later be renamed `reporting`). |
| **Audit trade-offs** | (1) Auditing a read (exports, link reveal) means the request's transaction is read-write, because an `INSERT` fails in a `readOnly` transaction on PostgreSQL. The export runs in a read-write transaction that records the audit entry before streaming starts, so an aborted download is still logged as an attempt. (2) Denied or rolled-back actions leave **no** audit row, because the entry rolls back with the transaction. Authorization failures (404/403) and rate-limit hits are recorded as structured security log events instead (no PII). Both are accepted for the MVP. |
| **`seating` stays separate even though it is small in the MVP** | Phase 8 (optimizer, constraints, versions, async jobs) lands entirely here. |
| **No `public`/`rsvp-web` module** | The public RSVP controllers live in `invitation` under a distinct URL prefix (`/api/v1/public/**`) with their own security filter chain ([§9](#9-guest-tokens-and-public-rsvp-security-d-14-rsvp-7-rsvp-8)). |

---

## 5. Module dependencies and interaction style

### 5.1 Dependency graph (acyclic)

An arrow means "depends on" (calls an API, implements an SPI, or listens to an event type). Arrows to `shared` and `platform` are omitted.

```mermaid
flowchart BT
    identity
    notification
    audit
    identity --> audit
    wedding --> identity
    wedding --> notification
    wedding --> audit
    guest --> wedding
    guest --> audit
    invitation --> guest
    invitation --> wedding
    invitation --> notification
    invitation --> audit
    seating --> guest
    seating --> invitation
    seating --> wedding
    seating --> audit
    dashboard --> wedding
    dashboard --> guest
    dashboard --> invitation
    dashboard --> seating
    dashboard --> audit
```

Topological order (no cycles): `notification`, `audit` → `identity` → `wedding` → `guest` → `invitation` → `seating` → `dashboard`.

**Dependency inversion is used three times** to keep the graph acyclic:
1. `guest` defines `GuestFacetProvider`. `invitation` (RSVP status, meal) and `seating` (seated / needs attention, with the table) implement it, so the guest list (GST-3) can filter and show those facets without `guest` depending on either module. The same applies to `GuestAnswerProvider` (UX gap G-1, LLD §3.3), which `invitation` implements so the household view can show each member's answer; it returns dietary notes only when the caller is `EDITOR`+ (D-57). At the design ceiling of 1,000 guests, filtering by an id set returned by the provider is cheap. Revisit if a planner-wide guest search is ever needed.
2. `notification` defines `EmailContentProvider`. The owning module renders an email **at send time**, so tokens are never stored in the email queue or the event log ([§6.3](#63-why-emails-with-links-are-rendered-at-send-time)).
3. `wedding` publishes lifecycle and retention events. Each module anonymizes its own data ([§10](#10-background-jobs)), so `wedding` never needs to know about guests.

**Enforcement:** `ApplicationModules.of(WeddingFlowApplication.class).verify()` runs as a unit test (it fails on cycles and on access to `internal` packages). ArchUnit rules add: no `@Entity` in public API packages; no `JdbcTemplate`/repository use of another module's schema; controllers never return entities; `public` controllers live only under `/api/v1/public`.

### 5.2 Synchronous calls versus events

| Interaction | Style | Why |
|---|---|---|
| Any module → `wedding.WeddingAccess.require` | Sync | Authorization must happen before the business logic runs, and its result decides 404 |
| `invitation` → `guest` (household members, add plus-one) | Sync, in the RSVP transaction | RSVP-4 creates guests atomically with the submission; the allowance check is guest data |
| `seating` → `invitation.RsvpQueries.lockAttendanceForSeating` (is the guest attending?) | Sync, **with a shared lock** | SEAT-7: only attending guests may be newly assigned (or moved). Closes the D-15 write skew; see below |
| `guest` → `invitation`: `GuestHouseholdChanged` (GST-8 move, D-27) | In-transaction event, published **before** `guest` locks anything | `invitation` immediately locks the invitations of every source household and the target (ascending id) and bumps their `rsvp_version`; it re-attaches the moved guests' answers to the target household in the end-of-transaction phase (D-35; D-100 amends D-27, which deleted them), so the D-32 FK holds at commit. A moved `PLUS_ONE` guest becomes `MANUAL` in `guest`'s move `UPDATE` (D-38) ([LLD §6.6](LLD.md#66-guest-move-to-another-household-gst-8-d-27)) |
| `wedding` → `invitation`, `guest`, `seating`: `WeddingDeleted` (WED-6, D-28) | In-transaction event | Each module deletes its own rows in the deleting transaction (D-20). `notification` sits below `wedding`, so `wedding` calls `OutboundEmails.cancelAll(weddingId)` directly instead |
| `wedding` → `identity.Accounts.deleteAccount` (account deletion, D-17) | Sync, same transaction | `wedding` orchestrates, because `identity` is below it (§5.3) |
| `guest` → `invitation`: `HouseholdCreated` | **In-transaction event** (plain `@EventListener`) | INV-1 says the invitation is created *together with* the household. A failure rolls both back. Works for a 2,000-row import in one transaction |
| `guest` → `seating`, `invitation`: `GuestDeleted`, `HouseholdDeleted`, `GuestErased` | In-transaction event | GST-9 requires the seat to disappear in the same transaction. Erasure must not leave PII behind in another module |
| `guest` → `seating`: `GuestSeatRequirementChanged` | In-transaction event; the listener may veto by throwing | Turning on an infant's `needs_seat` could break SEAT-5. Seating rejects it, and the change rolls back |
| `invitation` → `seating`: `RsvpSubmitted` | **Async, durable** (`@ApplicationModuleListener`, after commit, event publication registry) | D-15 flag. The public RSVP transaction must not fail or slow down because of seating |
| `invitation`/`wedding` → `notification.enqueue` | Sync, in the caller's transaction | The email row commits atomically with the state change (`SENDING`), which is the outbox pattern |
| `notification` → `invitation`: `EmailDispatched`/`EmailFailed`/`EmailCancelled` | Async, durable | Delivery updates the invitation state (INV-3) |
| `wedding` → all: `WeddingStatusChanged`, `WeddingRetentionDue` | Async, durable | Scheduled jobs; each consumer is idempotent |
| Any → `audit.record` | Sync, same transaction | Atomic audit (see §4.2) |
| `dashboard` → query APIs | Sync; read-only transaction for the dashboard, read-write for the GST-7 export (it writes an audit row, PRV-5) | DSH-6, GST-7 |

**D-15 write skew and how it's closed.** Without a lock, this interleaving is possible. (T1) The couple assigns guest G and reads `attending = true`. (T2) G declines and commits. (T3) The `RsvpSubmitted` consumer reconciles, sees no committed seat, and sets no flag. Then T1 commits. G is seated and declined, with no flag, forever. Each transaction misses the other's write, so reconciling can't fix it. The fix makes the two writes conflict on one row:
- the RSVP transaction already locks the household's invitation row `FOR UPDATE` (RSVP-6);
- the assignment transaction calls `lockAttendanceForSeating(guestId)`, which runs `SELECT … FOR SHARE` on the same invitation row and then reads the guest's answer with a new statement (READ COMMITTED takes a fresh snapshot per statement).

If the RSVP transaction holds the lock first, the assignment waits, then sees the decline and is rejected. If the assignment holds it first, the RSVP waits until the seat is committed, so the consumer that runs after the RSVP commits sees the seat and sets the flag.

**Lock order (amended in Phase 3, D-29).** Every transaction that takes more than one row lock takes them in one global order, and rows of the same class in ascending `id`: request serialization points (`idempotency_key`, `import_batch`) → wedding → co-owner invites (`member_invite`, added in Phase 4) → **invitation** → household → **guest** → **seating table** → seat assignment, with RSVP answers/history between guest and seating table and the email queue last ([CONCURRENCY §0.2](../database/CONCURRENCY.md#02-the-lock-hierarchy-deadlock-freedom)). So the assignment transaction takes `FOR SHARE` on the invitation row and the guest row **before** it locks the seating table for capacity. The earlier order (seating table before invitation) deadlocked three ways once the guest row is locked to read `needs_seat` (D-19): an assignment, an RSVP removing a plus-one, and a `needs_seat` change. The D-15 argument above is unchanged, because the RSVP transaction still never locks a seating table row. In-transaction listeners that must lock a level above the producer's rows are published before the producer locks anything, and do their writes to lower levels in an end-of-transaction phase ([LLD §4.2](LLD.md#42-in-transaction-events-plain-eventlistener-same-thread-same-transaction)).

"In-transaction events" are not recorded in the event publication registry (only transactional listeners are). They are the in-process equivalent of a callback that keeps the dependency direction right, so they are listed in the catalog for completeness but carry no delivery guarantee beyond the transaction.

### 5.3 Account deletion (D-17, PRV-4; amended in Phase 3)

`identity` sits below `wedding` in the DAG (it depends only on `audit`, §5.1), so `wedding` orchestrates the deletion in **one transaction** and calls `identity.Accounts.deleteAccount` last. The endpoints (`GET /users/me/deletion-preview`, `POST /api/v1/users/me/deletion`, API.md §B1) live in `wedding`, like `GET /users/me`. Each wedding is handled under its wedding-row lock, in ascending id order:

| Case | Condition | Action |
|---|---|---|
| Own wedding **with** a co-owner | The wedding belongs to the user's personal workspace and another `OWNER` exists | **Transfer** it to that co-owner's personal workspace (the earliest-joined other owner), then remove the user's membership |
| Own workspace, **no longer a member** (A′) | The wedding belongs to the user's personal workspace, but a co-owner removed the user. On a `PLANNING`/`COMPLETED` wedding another `OWNER` always exists (CONCURRENCY §12); on an `ARCHIVED`/`CANCELLED` one the last `OWNER` may have left (D-47) | **Transfer** it as above (no membership to remove). The wedding is found through `wedding.weddings_in_my_personal_workspace()`, because RLS hides it from a non-member; the target workspace comes from `wedding.co_owner_personal_workspace_id(…)` (D-40). **If no `OWNER` is left** (only possible on a read-only wedding, D-47), `co_owner_personal_workspace_id` returns NULL and the wedding is **deleted** as in the next row, listed among the preview's deletions (D-17) |
| Own wedding **without** a co-owner | In the user's workspace, no other `OWNER` | **Delete** it (WED-6 path, `WeddingDeleted`), after the warning listing what will be lost |
| Other weddings | The user is a member of a wedding in another workspace | **Remove the membership** with the last-owner check. **Blocker (D-39):** if the user is the last `OWNER` of a `PLANNING`/`COMPLETED` wedding, the whole deletion is refused (409 `last-owner`, naming the wedding) and the preview shows it as a blocker, so the user can promote someone first. That wedding isn't the user's to delete. **On an `ARCHIVED`/`CANCELLED` wedding (D-47)** there is no blocker: the membership is removed even when the user is the last `OWNER`, and the wedding stays with its workspace, read-only, without an `OWNER` (preview flag `leavesWithoutOwner`) |

Then `identity` deletes the workspace memberships, the personal workspace and the profile, and publishes the durable `AccountDeleted`, whose consumer deletes the Keycloak user and the user's remaining sessions after commit. Details and the sequence diagram: [LLD §6.8](LLD.md#68-account-deletion-d-17-prv-4-the-three-cases).

---

## 6. Event catalog v0

The full catalog (v1: payload records, listeners, phases, idempotency) is in [LLD §4](LLD.md#4-event-catalog-v1); this section keeps the overview. Conventions: events are immutable Java records in the producer's public API package. They carry **IDs and minimal facts, never PII and never tokens**, because durable events are serialized as JSON into `event_publication`. Every event carries `weddingId` and `occurredAt`, except the user-scoped `AccountDeleted` (no `weddingId`; amended in Phase 3). Async consumers run in their own transaction, after the producer commits, and set the tenant context from `weddingId` before touching data.

### 6.1 Durable (async) events

| Event | Producer | Consumers | Payload outline | Guarantee | Idempotency |
|---|---|---|---|---|---|
| `RsvpSubmitted` | `invitation` | `seating` (D-15 flag; D-124 late attendees) | `weddingId, invitationId, householdId, submissionId, guestIds[]` (members whose answer changed or who were added), `newlyAttending[]` (D-124: whose answer became attending with this submission) | At-least-once via the registry. Incomplete publications are retried on restart and by a scheduled resubmission job; failures stay visible | **The consumer reconciles from the current state**: it calls `RsvpQueries.attendance(guestIds)` and sets `needs_attention = seated ∧ ¬attending`, or clears it when `attending`. It does not apply the delta in the payload. Duplicate and out-of-order deliveries converge on the same result (US-07). Interleaving with a concurrent assignment is prevented by the `FOR SHARE`/`FOR UPDATE` conflict in §5.2 |
| `EmailDispatched` | `notification` | `invitation` (`SENDING→SENT`) | `messageId, kind, contentRef (invitationId), requestId, providerMessageId` | At-least-once | State transition guarded by `requestId`: only `SENDING` for the same request moves to `SENT`, so a replay is a no-op |
| `EmailFailed` | `notification` | `invitation` (`→FAILED`) | `messageId, kind, contentRef, requestId, permanent: boolean, reasonCode` | At-least-once. Published in the **same transaction** as the status change, including the reaper's `MAX_ATTEMPTS` failures (amended in Phase 3) | Same guard as above |
| `EmailCancelled` (slice 7.4 follow-up) | `notification` (render-time cancel only) | `invitation` (`SENDING→NOT_SENT`) | `messageId, kind, contentRef, requestId` | At-least-once, same transaction as `CANCELLED` | Same guard as above (CONCURRENCY §15.3) |
| `WeddingStatusChanged` | `wedding` (lifecycle job or owner action) | `invitation` (cancel queued invitation emails when `COMPLETED`/`CANCELLED`/`ARCHIVED`) | `weddingId, from, to` | At-least-once | Setting a terminal state is idempotent. Token validity (INV-7) is **also** checked synchronously on every public request, so it never depends on this event |
| `WeddingRetentionDue` | `wedding` (retention job) | `guest`, `invitation` (anonymize own data). `seating` holds no guest PII and is not a consumer (amended in Phase 3) | `weddingId, eventDate` | At-least-once | Each consumer anonymizes `WHERE anonymized_at IS NULL`. Re-running changes nothing (US-08) |
| `MembershipChanged` (S, for NTF-3 later) | `wedding` | none in the MVP | `weddingId, userId, role, change` | — | — |
| `AccountDeleted` (added in Phase 3) | `identity` | `identity` (delete the Keycloak user, delete remaining sessions) | `userId, subject` (user-scoped, no `weddingId`) | At-least-once | Keycloak 404 counts as done; session deletion is idempotent |

### 6.2 In-transaction events (synchronous, same transaction)

| Event | Producer | Consumers | Effect |
|---|---|---|---|
| `HouseholdCreated` | `guest` | `invitation` | Create the invitation with a new token (unique on `household_id`) |
| `HouseholdDeleted` | `guest` | `invitation` | Published before `guest` locks anything. Lock the invitation at once; at the end of the transaction delete it (answers are already gone through `GuestDeleted`) and its history, and `notification.cancel(contentRef)` (amended in Phase 3, see LLD §4.2) |
| `GuestDeleted` | `guest` | `seating`, `invitation` | Delete the assignment (GST-9) and the guest's responses |
| `GuestSeatRequirementChanged` | `guest` | `seating` | Re-check capacity; throw a conflict to roll back if it would exceed it |
| `GuestErased` | `guest` | `invitation` | Scrub dietary notes and history text; keep anonymous counts (`seating` holds no PII) |
| `GuestHouseholdChanged` (D-27) | `guest` | `invitation` | GST-8 move. Lock the invitations of every source household and the target (ascending id), bump each `rsvp_version`; at the end of the transaction move the moved guests' answers to the target household (D-35, D-100). A moved `PLUS_ONE` guest becomes `MANUAL` (D-38) |
| `WeddingDeleted` (D-28) | `wedding` | `invitation`, `guest`, `seating` | Each module deletes all its rows of the wedding in the same transaction; `wedding` then calls `OutboundEmails.cancelAll(weddingId)` |

### 6.3 Why emails with links are rendered at send time

This applies to two kinds of email that carry a credential: guest invitations (`invitation`) and co-owner invites (`wedding`, IAM-6). The email body contains the link, and the link contains the plaintext token. Storing the rendered body or the token in an event or an email row would store the token at rest and break D-14. Instead:

1. `POST /weddings/{id}/invitations/send` (with an `Idempotency-Key` header) moves each selected invitation to `SENDING` and enqueues one `EmailRequest{kind=INVITATION, contentRef=invitationId, idempotencyKey="inv:{invitationId}:{requestId}"}` in the same transaction.
2. The email worker claims due rows (`FOR UPDATE SKIP LOCKED`) and calls `invitation`'s `EmailContentProvider.render(contentRef)`. This decrypts the token in memory, checks the invitation is still valid and not revoked or regenerated (if it isn't, the message is **cancelled**), and builds the message in the wedding's language with `Reply-To` set to the couple (A-09): the wedding's optional contact email (D-85, slice 7.9), read at render time; without one the email has no `Reply-To`.
   Co-owner invites follow the same path: `wedding` stores the invite token as `token_hash` + AES-GCM `token_ciphertext` (AAD = `wedding_id‖invite_id`), enqueues `kind=MEMBER_INVITE, contentRef=inviteId`, and its `EmailContentProvider` decrypts the token at render time. It cancels the message if the invite was revoked, accepted or expired. This costs two columns and keeps the rule "no plaintext token at rest" without exceptions.
3. The worker calls `EmailTransport.send` with the idempotency key passed on as the provider's idempotency header where the provider supports one. It records the attempt, then publishes `EmailDispatched` or `EmailFailed`.

**INV-4 idempotency:** a unique constraint on the idempotency key means a retried API call or a double-click never enqueues a second email for the same household and request. **Residual risk:** if the process dies after the provider accepted the message but before the attempt is recorded, a retry can send a duplicate. The provider's idempotency key closes this window where it is supported ([ADR-006](../adr/ADR-006-hosted-demo-topology.md#email-provider-q-08)); otherwise it is accepted and documented as at-least-once.

**RSVP confirmation email (D-18):** the RSVP transaction enqueues `kind=RSVP_CONFIRMATION` with `coalesceKey="rsvp-confirm:{householdId}"` and `notBefore=now+5 min`. If a pending row with the same key exists, it is updated instead of inserting a new one: `notBefore = min(now + 5 min, firstEnqueuedAt + 15 min)`. Each edit pushes the email back, but never more than 15 minutes after the first pending edit, so continuous editing can't postpone it indefinitely. The content is rendered at send time from the **current** answers, so quick edits produce one email that reflects the final state. It contains no link. Like the invitation it is written in the wedding's language with the couple's `Reply-To` when set (A-09, D-85).

### 6.4 Event infrastructure

- Spring Modulith event publication registry, JDBC-backed, in the application database.
- Completed publications are purged after 7 days by a scheduled job (or by the registry's completion mode; see [ADR-002](../adr/ADR-002-technology-stack.md)).
- Incomplete publications older than 5 minutes are resubmitted by a scheduled job. A health indicator and a metric (`events.incomplete.count`) make stuck events visible (NFR Reliability).
- **No externalization to a broker in the MVP.** Events can be externalized later without changing producers.

---

## 7. Authentication (D-09, D-16)

### 7.1 Login sequence (BFF, authorization code + PKCE)

```mermaid
sequenceDiagram
    autonumber
    participant B as Browser (SPA)
    participant P as Caddy (same origin)
    participant A as API / BFF (Spring Security)
    participant K as Keycloak
    participant DB as Postgres (spring_session)

    B->>P: GET /api/v1/users/me
    P->>A: forward
    A-->>B: 401 (Problem Details, no redirect for XHR)
    B->>P: top-level navigation /oauth2/authorization/keycloak
    P->>A: forward
    A->>DB: create pre-auth session (state, nonce, PKCE verifier)
    A-->>B: 302 to auth.<domain>/realms/weddingflow/.../auth?code_challenge=…
    B->>K: login (password + verified email, or Google broker)
    K-->>B: 302 /login/oauth2/code/keycloak?code&state
    B->>A: callback (session cookie)
    A->>K: POST /token (client secret + code_verifier), back channel
    K-->>A: id_token, access_token, refresh_token
    A->>A: validate id_token (iss, aud, nonce, signature via JWKS)
    A->>A: identity.ensureProvisioned(iss, sub), idempotent (IAM-3)
    A->>DB: rotate session id; store principal (SecurityContext)
    A-->>B: 302 /app (Set-Cookie: __Host-SESSION; HttpOnly; Secure; SameSite=Lax)
    B->>A: GET /api/v1/users/me (cookie)
    A-->>B: 200 profile + workspaces + weddings (IAM-4)
```

- **Client:** `weddingflow-bff`, a confidential client using authorization code with PKCE (S256). The client secret is in an environment secret, not in the repo.
- **Provisioning (IAM-3):** an `INSERT … ON CONFLICT (issuer, subject) DO NOTHING` followed by a read. The personal workspace is created in the same transaction under the same rule. Concurrent first requests converge (US-01). The user's identity key is `(iss, sub)`, never the email address, which can change.
- **Google (D-16):** Keycloak brokers Google. Keycloak's first-broker-login flow must **not** link a Google identity to an existing password account by email alone without re-authentication or email verification. This is a realm configuration item for Phase 4.
- **Logout (IAM-7):** `POST /logout` (CSRF-protected) invalidates the server session and redirects to Keycloak's RP-initiated logout endpoint with `id_token_hint`. **OIDC back-channel logout is a must-have (D-24)**: Keycloak's logout token deletes the matching JDBC sessions directly through Spring Session's principal index, with no in-memory registry ([LLD §9.2](LLD.md#92-back-channel-logout-with-jdbc-sessions-d-24); verified in Phase 6 spike S7). (Amended in Phase 3.)

### 7.2 Session storage

| Option | Verdict |
|---|---|
| **Spring Session JDBC (Postgres)** | **Chosen.** Survives restarts and deploys, works with more than one instance, needs no new infrastructure, and can be inspected and revoked with SQL |
| In-memory `HttpSession` | Rejected: every deploy logs everyone out, and it can't scale past one instance |
| Redis (Spring Session Redis) | Rejected for the MVP: an extra container and cost with no requirement that needs it. Reconsider at more than about 100 requests/s or with several instances |

- Session cookie `__Host-SESSION`, `HttpOnly`, `Secure`, `SameSite=Lax`, `Path=/`. Idle timeout 24 h and absolute lifetime 7 days (D-24). The session id is rotated at login.
- **The session stores the principal, not Keycloak access or refresh tokens, wherever possible.** The monolith is both the BFF and the resource server and doesn't call downstream APIs with the user's token, so it doesn't need the tokens after login, apart from the `id_token` for the logout hint. The authorized-client repository must not persist refresh tokens. This keeps bearer credentials out of `spring_session_attributes`. Phase 3 confirms this against Spring Security's defaults.
- Expired sessions are purged by Spring Session's built-in cleanup job.
- **Account-disable gap:** without stored refresh tokens and without back-channel logout, disabling a user in Keycloak doesn't end their existing app session until it expires (up to 7 days absolute). Wedding access is still re-checked on every request, so removing a membership takes effect at once. Closing the gap needs OIDC back-channel logout (Spring Security supports it; its session registry must be checked against JDBC sessions in Phase 3) or shorter lifetimes. **Decided (D-24): back-channel logout is a must-have**; Phase 3 verifies it with JDBC sessions.

### 7.3 CSRF

- Cookie-authenticated, state-changing requests (`POST/PUT/PATCH/DELETE` under `/api/v1/**` except `/api/v1/public/**`) need Spring Security's CSRF token. The SPA pattern is: a readable `__Host-XSRF-TOKEN` cookie (D-45; Secure, `Path=/`, no `Domain`), echoed by the SPA in an `X-XSRF-TOKEN` header, using the masked (BREACH-resistant) token handler ([API.md §A10](../api/API.md#a10-csrf-bff), spike S10).
- `SameSite=Lax` on the session cookie is defence in depth, not the main control.
- `/api/v1/public/**` (RSVP) has its own filter chain, which is explicitly `SessionCreationPolicy.STATELESS`, with a security-context repository that **never loads the session**. This matters because `__Host-SESSION` (`Path=/`) is still sent by a couple's browser to `/api/v1/public/**`, and it must have no effect there. It is authenticated by the invitation token sent in the `Authorization` header (§9.2), so CSRF doesn't apply: a cross-site attacker can't read or forge the token. CSRF is disabled only for that matcher.
- CORS is **off**: same origin only.

### 7.4 Same-origin requirement

The SPA, `/api`, `/oauth2` and `/login` are served from one origin (`app.<domain>`). Keycloak runs on `auth.<domain>`, which is reached only through top-level redirects and so needs no cookies shared with the app. This rules out "SPA on a different site from the API" hosting layouts, because third-party cookie blocking would break them. In local development the Vite dev server proxies `/api`, `/oauth2`, `/login` and `/logout` to the backend, which keeps a single origin.

### 7.5 Future mobile Bearer path (not built in the MVP)

```mermaid
flowchart LR
    req["Request to /api/v1/**"] --> m{"Authorization: Bearer …?"}
    m -- yes --> c1["Filter chain 1 (order 1)<br/>oauth2ResourceServer(jwt)<br/>stateless · CSRF off · no session<br/>aud = weddingflow-api"]
    m -- no --> c2["Filter chain 2 (order 2)<br/>oauth2Login + Spring Session<br/>CSRF on"]
    c1 --> u["Same CurrentUser (iss, sub)<br/>→ same WeddingAccess authorization"]
    c2 --> u
```

- A separate public Keycloak client, `weddingflow-mobile` (authorization code + PKCE, system browser), issues access tokens with audience `weddingflow-api`.
- Both chains resolve to the same `CurrentUser`, so authorization code isn't duplicated. A request that has both a cookie and a Bearer token is handled **only** by the Bearer chain, which ignores cookies.
- Chain 1 is not registered until Phase 11, so it isn't part of the MVP attack surface.

---

## 8. Multi-tenancy (D-10)

Details are in [ADR-003](../adr/ADR-003-multi-tenancy.md). In summary:

1. **Tenant resolution:** every wedding-scoped route is `/api/v1/weddings/{weddingId}/…`. `WeddingAccess.require(weddingId, minRole)` loads the caller's wedding membership. If there isn't one, it returns **404** (IAM-5). Every role, including `VIEWER`, can read. A member with a role that is too low for a write gets 403, because the wedding's existence is already known to them. The result is a `WeddingContext` bound to the request and transaction.
2. **IDs from the client are never trusted:** every child lookup is `WHERE wedding_id = :ctx AND id = :id`. A foreign id produces a 404, never another wedding's row (US-02).
3. **Database guards:** `wedding_id` on every wedding-owned table; composite unique keys `(wedding_id, id)`; composite FKs `(wedding_id, x_id) → (wedding_id, id)` so cross-wedding references are impossible (SEAT-6).
4. **RLS later (D-10):** from V1, the schema is RLS-ready. `wedding_id` is everywhere, and the application connects as a role that doesn't own the tables. The context mechanism is built in the first slice, even before policies exist:
   - The value is set with `SELECT set_config('app.wedding_id', :id, true)`, which is transaction-local and, unlike `SET LOCAL`, accepts bind parameters.
   - It is set **at the start of every transaction**, from the `WeddingContext` holder, by a transaction-begin hook (for example the transaction manager's connection-preparation step). It is not set inside `WeddingAccess.require`, which may run outside the service transaction. Because the hook runs for each new transaction, `REQUIRES_NEW` transactions and async `@ApplicationModuleListener` transactions are covered too. Async listeners first bind `WeddingContext` from the event's `weddingId`.
   - Policies read `current_setting('app.wedding_id', true)` (missing-ok), so a missing context returns no rows instead of an error.
   - Slice 7.6 enables the policies. `FORCE ROW LEVEL SECURITY` is technically redundant for a non-owner role, but it's kept so the table owner (migrations, ops sessions) is also filtered by default.
5. **Paths that run before any wedding context exists** (Phase 2 inputs):
   - **The membership lookup itself**, which `WeddingAccess` runs to *find* the context. Its tables need a policy keyed by user (`app.user_id`, set the same way) instead of by wedding.
   - **`/users/me`** lists all of a user's weddings. Same user-keyed policy.
   - **The public RSVP token lookup**: a narrow `SECURITY DEFINER` function that maps `token_hash → (wedding_id, invitation_id)`. The same applies to the co-owner invite acceptance.
   - **Background jobs that span weddings**: iterate per wedding with the context set, or use a dedicated job role.
   - **Flyway**: runs as the owner role.

---

## 9. Guest tokens and public RSVP security (D-14, RSVP-7, RSVP-8)

### 9.1 Token lifecycle

| Step | Design |
|---|---|
| Generate | **The token is the raw 32 bytes** from `SecureRandom` (256 bits, more than the ≥ 128 required by INV-2). Base64url without padding (43 characters) is only its transport encoding in the link; the server decodes it and rejects anything that isn't exactly 32 bytes without a lookup (amended in Phase 3) |
| Store | `token_hash = SHA-256(raw 32 bytes)` (unique, used for lookup); `token_ciphertext = nonce ‖ AES-256-GCM(key[kid], nonce=random 96-bit, plaintext=raw 32 bytes, AAD=wedding_id‖invitation_id) ‖ tag` (60 bytes, [DATABASE_DESIGN §4.4](../database/DATABASE_DESIGN.md#44-invitation)); `token_kid`. **The AAD binds the ciphertext to its row**, so swapping ciphertexts between rows in the DB fails decryption |
| Key | 256-bit key(s) supplied through an environment secret (`WF_TOKEN_KEYS=kid:base64,…`), never in the DB or the repo. `kid` allows rotation: new tokens use the newest key, and a re-encryption job can migrate old rows. Rotation is an operations runbook item, not MVP code |
| Look up | Hash the presented token and look it up by `token_hash` (indexed equality). Unknown, revoked and expired (INV-7: wedding not `PLANNING`) tokens all get the **same** generic 404 Problem with the same body (RSVP-7) |
| Reveal (INV-5) | `POST /weddings/{id}/invitations/{iid}/link` (POST so it is never cached or prefetched). Owner/editor only; decrypts; `audit.record(LINK_REVEALED)` in the same transaction; `Cache-Control: no-store` |
| Revoke/regenerate (INV-6) | Replace the hash and ciphertext in one update and increment `token_generation`. The old hash no longer exists, so the old link fails at once. Queued emails for the old generation are cancelled at render time |
| Never | Logged, put in events, email rows, audit entries or error messages. A Logback/`toString` guard and a log-scanning test (Phase 6) enforce this. The test sends RSVP requests with a known token in `Authorization: Invitation <token>`, then asserts that the token string appears in **no** application log, Caddy access log or HTTP-exchange record |

### 9.2 Link format and public endpoints

**Decided (D-22):** the guest link is `https://app.<domain>/rsvp#<token>`. The token sits in the **URL fragment**, which browsers never send to servers. So it can't appear in proxy or access logs, it isn't sent in `Referer`, and link-prefetching scanners that don't run JavaScript never transmit it. The SPA reads the fragment, removes it with `history.replaceState`, and sends it as **`Authorization: Invitation <token>`** on `GET /api/v1/public/rsvp` and `PUT /api/v1/public/rsvp`.

**Why `Authorization` and not a custom `X-Invitation-Token` header:** Caddy's access log records request headers but redacts `Cookie`, `Set-Cookie`, `Authorization` and `Proxy-Authorization` by default (https://caddyserver.com/docs/caddyfile/directives/log, checked 2026-12-16). A custom `X-` header would be logged in full unless every deployment remembered a `log` filter. Tooling generally treats `Authorization` as sensitive: Spring Boot's HTTP exchange recording, for example, has a separate opt-in for it. The `Invitation` scheme can't be confused with the future `Bearer` chain (§7.5), which matches only `Bearer`.

**What this does not guarantee:** the token still exists in the browser (history until `replaceState`, extensions), in app memory, and in any log that someone configures to record the `Authorization` header (debug HTTP logging, a different proxy). The log-scanning test (§9.1) and a rule against header-level debug logging in deployed environments cover the configurations we control.

This refines D-14 and RSVP-8 and is **decided as D-22**. The alternative, a token in the path (`/r/<token>`), is simpler but puts the token into every request line, so it needs log scrubbing at every hop.

| Control | Design |
|---|---|
| Rate limiting (RSVP-7) | **One layer, the app (D-41).** Caddy does no rate limiting (standard Caddy has no rate-limit directive; it would need a third-party module and a custom build). App: token buckets keyed by IP **and** by token hash, plus a separate stricter bucket for **failed lookups per IP** (US-04, returns 429 with `Retry-After`). In-memory buckets (one instance); move to a Postgres-backed store if the app is scaled out. **The limits are set** in [API.md §A8](../api/API.md#a8-rate-limits) (for example 30 requests/min per token, 10 failed lookups then 1 per min per IP). **The client IP** comes from `X-Forwarded-For` only when the request arrives from Caddy's address: the servlet container's handling, `server.request.header.forwarded.strategy=web-server` (the Spring Boot 4 property), with `server.tomcat.remoteip.internal-proxies` pinned to Caddy's fixed address (`WF_TRUSTED_PROXIES`, a `/32` on the private `edge` network; amended 2026-12-18, PR #40). Otherwise every client would share Caddy's IP, or a client could spoof the header. Caddy's `trusted_proxies` matters only if a CDN is put in front. **The login endpoints** (`/oauth2/authorization/**`, `/login/oauth2/code/**`) are also limited per IP, because each hit writes a pre-auth session row |
| Data exposure (RSVP-2) | The response DTO is built only from the resolved household. There is no endpoint that takes a guest or household id under `/public` |
| Concurrency (RSVP-6) | `PUT` carries the household's `rsvpVersion`. The invitation row is locked; a mismatch returns 409 `stale-rsvp` ("reload") |
| Deadline (RSVP-5) | Checked on the server against `rsvp_deadline` in the wedding's timezone; read-only afterwards |
| Headers | `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, a strict CSP (`default-src 'self'`; no third-party origins), `X-Robots-Tag: noindex` |
| `OPENED` state (INV-3) | Set on the first successful `GET /public/rsvp` from the SPA, not on the link request. This limits false "opened" from mail scanners |
| Abuse | Dietary notes are capped at 500 characters; plus-ones are capped by the allowance; the request body size is limited |

---

## 10. Background jobs

All jobs are Spring `@Scheduled` methods in the owning module. Cluster safety uses Postgres, not a framework, and **no advisory lock** (amended in Phase 3, [CONCURRENCY §11](../database/CONCURRENCY.md#11-retention-and-anonymization-job-prv-2-d-11-d-23-us-08)): a transaction-level advisory lock ends with its transaction, so it can't guard a per-wedding loop of short transactions. Instead every job's writes are **conditional or set-based** (`WHERE status = :from`, `WHERE retention_published_at IS NULL`, purge by age), so two overlapping runs are harmless, and the **email queue** uses `FOR UPDATE SKIP LOCKED`. This is correct with one instance and safe during a rolling deploy when two instances briefly overlap. Times are UTC instants; wedding-local dates use the wedding's IANA zone.

| Job | Module | Schedule | Behaviour | Idempotency |
|---|---|---|---|---|
| Email dispatcher | `notification` | Every 5 s, plus a wake-up after commit when something is enqueued | Claims up to N due rows, renders through the SPI, sends, records the attempt. Exponential backoff (proposal: 1 min, 5 min, 30 min, 2 h, 12 h; at most 6 attempts), then `FAILED` with `permanent=true`. Throttled to the provider's rate limit | Unique idempotency key; a row is claimed by one worker; provider idempotency key where supported |
| Wedding lifecycle (WED-3/4) | `wedding` | Hourly | `PLANNING→COMPLETED` once the event's local date has passed (00:00 on the day after the event, wedding tz; D-23). `COMPLETED→ARCHIVED` at event date + 30 days (D-11). Publishes `WeddingStatusChanged` | Conditional update `WHERE status = :from`; a repeat matches 0 rows |
| Retention / anonymization (PRV-2, D-11) | `wedding` (trigger) + each owning module (work) | Daily | For weddings with event date + 12 months passed (and `retention_published_at IS NULL`), publish `WeddingRetentionDue`. Consumers replace names, contacts and notes with placeholders, delete RSVP history free text and import batches, and keep counts. `CANCELLED` weddings: 12 months after the earlier of the cancellation date and the event date (D-23) | Consumers filter on `anonymized_at IS NULL`; registry retries |
| Email reaper | `notification` | With the dispatcher | `reap_dead_emails()` marks messages whose 6th lease expired as `FAILED` and returns them; the worker publishes `EmailFailed{permanent}` for each **in the same transaction**, so no reaped message is left without its event (amended in Phase 3) | Conditional on `status = 'SENDING'` and an expired lease |
| Audit purge (D-30) | `audit` | Daily | Delete audit entries older than 24 months through the definer function `audit.purge_expired_audit_entries()`, whose interval is fixed in its body (the app role can't delete audit rows; TENANCY §4.3) | Pure delete by age |
| Email record purge | `notification` | Daily | Delete sent or cancelled email rows (recipient addresses are PII) older than 90 days (proposal) | Pure delete by age |
| CSV import preview purge | `guest` | Hourly | Delete uncommitted import previews older than 24 h (they hold PII) | Pure delete by age |
| Event publication housekeeping | `platform` | Every 5 min / daily | Resubmit incomplete publications older than 5 min; purge completed ones older than 7 days | Registry semantics |
| Session cleanup | Spring Session | Built-in cron | Delete expired sessions | Built-in |

Not jobs: RSVP deadline and co-owner invite expiry (computed when read), and token expiry (INV-7, checked on every request).

---

## 11. Deployment topology

### 11.1 Local development (Docker Compose)

```mermaid
flowchart LR
    dev["Developer browser<br/>http://localhost:5173"] --> vite["Vite dev server (host)<br/>proxy /api /oauth2 /login /logout"]
    vite --> app["API: IDE or ./mvnw spring-boot:run<br/>(host, :8080)"]
    app --> pg[("postgres (compose)<br/>db weddingflow + db keycloak")]
    app --> mailpit["mailpit (compose)<br/>SMTP :1025, UI :8025"]
    dev -- "OIDC redirects" --> kc["keycloak (compose) start-dev<br/>--import-realm (synthetic users)"]
    app --> kc
    kc --> pg
    kc --> mailpit
```

- Compose runs only the infrastructure (Postgres, Keycloak, Mailpit). The app and the SPA run on the host for fast feedback. A `full` Compose profile also runs the app image for end-to-end tests.
- The Keycloak realm is committed as an import JSON with **synthetic** users and a dev-only client secret marked as such. Integration tests use Testcontainers (Postgres; Keycloak through a community module or a stubbed JWKS, decided in Phase 6).
- Success criterion PRD §8.1 (≤ 15 minutes to a running stack) shapes this: one `docker compose up`, one backend command, one `pnpm dev`.

### 11.2 Hosted demo

Decided in [ADR-006](../adr/ADR-006-hosted-demo-topology.md): **one 8 GB VM running Docker Compose** with Caddy, the app, Keycloak (production mode, optimized image) and Postgres. Email comes from a free-tier transactional provider. Each night, `pg_dump -Fc` of both databases plus `pg_dumpall --globals-only` is encrypted and copied to free-tier object storage. Estimated cost is about €7–13/month excl. VAT (OVH VPS-2 first, because Hetzner was out of stock on the check date). The PaaS alternatives and their costs are compared in the ADR.

```mermaid
flowchart TB
    internet((Internet)) --> caddy
    subgraph vm["VM (8 GB) — Docker Compose"]
        caddy["caddy :443<br/>app.&lt;domain&gt; → SPA static + /api → app<br/>auth.&lt;domain&gt; → keycloak"]
        app["app (JVM, ~0.75–1 GB heap cap)"]
        kc["keycloak (start --optimized, ~1–1.5 GB)"]
        pg[("postgres (volume)")]
        cron["backup cron: pg_dump | age → object storage"]
        caddy --> app
        caddy --> kc
        app --> pg
        kc --> pg
        cron --> pg
    end
    app --> mail["Email provider (free tier)"]
    kc --> mail
    cron --> store["Object storage (free tier)"]
```

---

## 12. Quality attributes

### 12.1 NFR targets mapped to design choices

| NFR (PRD §6) | Target | Design choices |
|---|---|---|
| Security | OWASP Top 10 / API Top 10 | BFF (no tokens in JS), CSRF, CSP, same origin; 404-on-non-member guard; token hashing + AES-GCM with AAD; rate limits; Problem Details without internals; threat model in Phase 4 |
| Isolation testing | No cross-wedding access on any endpoint | Single `WeddingAccess` choke point; `(wedding_id, id)` lookups; composite FKs; RLS (7.6); a generated test that runs every wedding-scoped endpoint as a member of another wedding (from the OpenAPI spec) |
| Performance | p95 ≤ 300 ms reads/writes; list ≤ 500 ms; CSV preview 2,000 rows ≤ 5 s; dashboard ≤ 500 ms | Indexes on `(wedding_id, …)`; server-side pagination; per-module SQL aggregation; streaming CSV parse; `open-in-view=false`; virtual threads for request handling (ADR-002); measured with a k6/Gatling script before the public demo |
| Concurrency | SEAT-4/5/6, RSVP-6 hold under load | DB unique constraint (one seat per guest); row lock on the table for capacity; household version + lock for RSVP; optimistic `version` on editable resources (ADR-005); multi-threaded Testcontainers tests |
| Reliability | Durable events, idempotent consumers, replay | Event publication registry; reconcile-from-state consumers; email queue with attempts; health indicator for stuck events |
| Availability | Best effort; RPO ≤ 24 h, RTO ≤ 4 h | Nightly encrypted off-site `pg_dump` (+ optional VM backups); scripted rebuild of the VM from Compose and a restore runbook; restore tested before the public demo |
| Accessibility | WCAG 2.2 AA | Phase 5. Architecture only adds that the keyboard seating alternative uses the same assignment API |
| i18n | EN/HE, RTL | Locale per wedding plus a guest toggle; times stored as `TIMESTAMPTZ`, event local date/time + IANA zone stored as such; email templates per locale |
| Observability | JSON logs, correlation IDs, no PII; health; basic metrics | Spring Boot structured logging; trace and span IDs in MDC through Micrometer; Actuator health (DB, incomplete events, email backlog) on the management port (D-65), with readiness = started + DB and liveness without the DB (pre-deploy work); metrics for HTTP, Hikari, email outcomes and incomplete events; a log redaction filter plus a test. **As built (Phase 10, [OPERATIONS §7](../database/OPERATIONS.md#7-observability-phase-10-as-built)):** ECS JSON logs in the container image, plain text locally; a generated trace id per request (no tracing bridge, API.md §A9) and the bound wedding id in the MDC; readiness = started + DB, liveness without the DB; `/actuator/metrics` on the management port with HTTP, Hikari, JVM, email outcome, RSVP, rate-limit and incomplete-event meters; instead of a redaction filter, ids-only log calls guarded by an ArchUnit rule (no request-logging filter), a configuration test (no payload-logging switches) and the token log scans. The email-backlog health and metrics wait for a `SECURITY DEFINER` count |
| Cost | ≤ $20/month | ADR-006 (about €7–13/month excl. VAT) |
| Maintainability | Boundaries, Flyway, OpenAPI in CI | Modulith `verify()`, ArchUnit, Flyway `validate`, OpenAPI drift check (ADR-005) |

### 12.2 Top architecture risks

| # | Risk | Likelihood / impact | Mitigation |
|---|---|---|---|
| R1 | Cross-module composite FKs (SEAT-6 needs `seating.assignment → guest.guest`) clash with "never use another module's tables" | High / medium | Explicit, documented exception (D-20): FKs only to another module's primary key or `(wedding_id, id)` key, with deletion done by in-transaction events. `ON DELETE RESTRICT` is checked immediately and can't be deferred, and Hibernate's flush order across repositories isn't guaranteed. **Decided (D-20):** cross-module FKs are `NO ACTION DEFERRABLE INITIALLY DEFERRED`, so they're checked at commit; `audit` has no FK to `wedding`. One exception: the household-level RSVP FK (D-32) |
| R2 | RLS retrofit: membership lookup, the public token lookup and cross-tenant jobs have no tenant context | Medium / high | `set_config('app.wedding_id', …, true)` at the start of every transaction from V1 (§8); user-keyed policies for membership; a narrow `SECURITY DEFINER` lookup function for the token hash; jobs iterate per wedding with context set, or use a dedicated role. Phase 2 |
| R3 | Keycloak memory on a small host; Keycloak upgrades | Medium / medium | 8 GB VM, Keycloak heap capped, optimized build; standard OIDC only (D-08) so it can be swapped |
| R4 | Email deliverability and free-tier daily caps (e.g. 100/day) limit a bulk send to a 180-household wedding | High for a real event, low for a demo | Queue and throttle across days; copy-link fallback (INV-5); SPF/DKIM/DMARC; Q-08 |
| R5 | Duplicate email after a crash between the provider accepting and the attempt being recorded | Low / low | Provider idempotency key where supported; documented at-least-once |
| R6 | Too many sync in-transaction events make a "distributed big ball of mud" inside one transaction | Medium / medium | Limited to the 7 events in §6.2 (`GuestHouseholdChanged` and `WeddingDeleted` added by D-27/D-28); each has one reason (atomicity required by a PRD rule). New ones need an ADR note |
| R7 | Stack is new (Boot 4 / Jackson 3 / Hibernate 7); some libraries lag | Medium / medium | Versions and compatibility checked in ADR-002; first Phase 6 spike validates springdoc, Modulith and Testcontainers together |
| R8 | Single VM = single point of failure; demo provider availability | Medium / low (demo) | Infrastructure as Compose files plus scripts; restore runbook; RPO/RTO targets are modest |
| R10 | D-15 write skew between seat assignment and RSVP decline | Medium / medium | `FOR SHARE` vs `FOR UPDATE` on the invitation row, with the global lock order of D-29 (§5.2) |
| R9 | `GuestFacetProvider` id-set filtering doesn't scale past one wedding | Low (MVP) | Bounded by the 1,000-guest ceiling; revisit with a projection if planner-wide search arrives |

---

## 13. Inputs for Phase 2 and later

**Phase 2 (database design):**
1. Schema per module: `identity`, `wedding`, `guest`, `invitation`, `seating`, `notification`, `audit`, plus framework tables (`spring_session*`, `event_publication`) in a `platform` schema. Keycloak in a separate database.
2. Table list per module and ownership; `wedding_id` on every wedding-owned table; composite keys and FKs, including the cross-module FK exception (R1, **D-20**): key-only, `NO ACTION DEFERRABLE INITIALLY DEFERRED`, with deletion by the owning module's in-transaction listeners. An explicit flush in listeners is only an implementation aid, not a substitute.
3. DB roles: migration owner, app role (not owner, no `BYPASSRLS`), job role if needed, read-only ops role. Context: `set_config('app.wedding_id' | 'app.user_id', …, true)` from a transaction-begin hook; missing-ok `current_setting`; user-keyed policies for membership tables; the `SECURITY DEFINER` token-lookup functions for invitations and co-owner invites (§8, R2). RLS policies to enable in slice 7.6.
4. Token columns for **both** invitation tokens and co-owner invite tokens (IAM-6): `token_hash` unique, `token_ciphertext` (AES-GCM, AAD bound to the row), `token_kid`, plus `token_generation` (invitations) and `expires_at`/`accepted_at`/`revoked_at` (invites).
5. Locking: seating capacity (table row lock vs counter column); one seat per guest (unique); household RSVP version + `FOR UPDATE` on the invitation row; **assignment takes `FOR SHARE` on the guest's invitation row after locking the seating table (D-15 write skew, §5.2), with that lock order fixed** (superseded by D-29: invitation and guest before the seating table); first-login upsert; email queue claim (`SKIP LOCKED`); coalescing upsert with the 15-minute cap.
6. `version` columns for optimistic concurrency on editable aggregates (ADR-005).
7. Email queue columns: idempotency key unique, coalesce key, `first_enqueued_at`, `not_before`, attempts, status, content ref (no body, no token).
7a. **API `Idempotency-Key` storage** for `POST …/invitations/send` and import commit (ADR-005): key + wedding + endpoint + request hash + stored response or status, unique per `(wedding_id, key)`, with a TTL (proposal: 24 h).
8. Retention markers: `anonymized_at` per module; import preview storage (JSONB, 24 h TTL); audit log shape (ids, action, actor, no PII payload).
9. Single Flyway history across modules, with version numbers assigned by the orchestrator (CLAUDE.md); per-module folders in `db/migration`.
10. Indexes for GST-3 filters and DSH aggregates at 1,000 guests per wedding.

11. **Carried over from the PR #2 review (2026-12-16); Phase 2 resolves these:**
    - RLS and migrations are decided by D-21: the Flyway role has `BYPASSRLS` and the app role doesn't. Specify the roles and the tests.
    - Cross-module FKs are decided by D-20: deferrable, key-only. `audit` has no FK to `wedding` (and decide the same for `notification`).
    - **Lock order:** removing a plus-one (RSVP-4/5) inside the RSVP transaction must not lock a `seating` table row while the invitation row is held. Either `GuestDeleted` deletes only the assignment row, or a removed plus-one is marked not attending instead of being deleted. Moves that touch two table rows lock them in ascending id order. Treat `40P01`/`40001` as retryable and say where.
    - ~~Doc fixes for this HLD~~: done in PR #3 (the `dashboard → audit` edge is in §5.1, and the §5.2 row is corrected). Was: the export transaction is read-write (§4.2).
12. **Decided at the Phase 1 gate:** D-22 (fragment + `Authorization: Invitation`), D-23 (lifecycle dates), D-24 (24 h / 7 d sessions; back-channel logout is a must-have), D-25 (single VM, OVH first). A-03 and A-09 confirmed.

**Phase 3 (LLD):** *Addressed by the [LLD](LLD.md) and the amendments in [§14](#14-amended-in-phase-3).* **From Phase 2 (2026-12-16):** apply D-29 (new global lock order) to §5.2 and drop §10's singleton advisory lock (CONCURRENCY §11); add `GuestHouseholdChanged` (D-27) and `WeddingDeleted` + `OutboundEmails.cancelAll` (D-28) to §6; remove `seating` as a `WeddingRetentionDue` consumer; tighten §9.1 to "token = raw 32 bytes"; spell out the three account-deletion cases (own wedding with co-owner → transfer; own wedding without → delete; other weddings → remove membership with the last-owner check) and extend test T14; make `reap_dead_emails` and `EmailFailed` atomic; optionally restrict `identity.personal_workspace_id` to co-owners of the caller. The RLS transaction-begin hook must work when `WeddingContext` is bound *inside* an active transaction (call `set_config` at bind time too); with `JpaTransactionManager`, the natural place is a custom `HibernateJpaDialect.beginTransaction`. Verify back-channel logout with Spring Session JDBC (D-24). Also: state machines (wedding, invitation, email); the account-deletion flow (D-17/PRV-4, a should-have). `identity` is at the bottom of the DAG, so the wedding transfer must be event-driven (`wedding` listens to an `identity` event such as `UserDeletionRequested`) or orchestrated from `wedding`, never as `identity` calling `wedding`; the exact Spring Security configuration (no persisted refresh token, logout); module API signatures; sequence diagrams for import, send, RSVP and seat assignment.

**Phase 4 (API/security):** amend ADR-005 §5 so `Idempotency-Key` is **required** on invitation send and import commit (D-33); add the `wedding-archived` (409) Problem type; rate-limit numbers; Keycloak realm hardening (brute force, first-broker-login linking, password policy); CSP; authorization matrix; Problem type catalog.

---

## 14. Amended in Phase 3

Proposed in the Phase 3 LLD PR (2026-12-16); they take effect when that PR is merged. Each amendment applies a Phase 2 gate decision or a Phase 2 review follow-up.

| Section | Change | Source |
|---|---|---|
| Header, intro | Links to the LLD; status notes the amendments; scope cites D-01…D-34 | D-26…D-34 |
| §5.1 | New edge `identity → audit` (`Accounts.deleteAccount` records `ACCOUNT_DELETED`); topological order updated | D-17 |
| §4.1 | `wedding`: `WeddingDeleted`, account-deletion orchestration; `guest`: `GuestHouseholdChanged`; `notification`: `cancelAll(weddingId)` | D-27, D-28 |
| §5.2 | New rows for `GuestHouseholdChanged`, `WeddingDeleted`, account deletion; the lock-order paragraph replaced by the global order | D-27, D-28, **D-29** |
| §5.3 (new) | Account deletion: the three cases (transfer, delete, remove membership with the last-owner check) | D-17, Phase 2 review |
| §6 | Pointer to LLD §4 (catalog v1); `AccountDeleted` is the one event without `weddingId`; `EmailFailed` atomic with the status change and the reaper; `seating` removed as a `WeddingRetentionDue` consumer; `AccountDeleted` added; `HouseholdDeleted` phases; `GuestErased` consumers corrected; `GuestHouseholdChanged` and `WeddingDeleted` added | D-27, D-28, CONCURRENCY §11, Phase 2 review |
| §7.1 | Back-channel logout is a must-have, with the design reference | D-24 |
| §9.1 | The token is the raw 32 bytes; base64url is transport only; ciphertext layout | DATABASE_DESIGN §4.4, Phase 2 review |
| §10 | Singleton advisory lock dropped in favour of conditional writes; reaper publishes `EmailFailed` atomically; audit purge job | CONCURRENCY §11, D-30, Phase 2 review |
| §12.2 | R6 counts 7 in-transaction events; R10 references D-29 | D-27…D-29 |
| §13 item 5 | Old lock order marked superseded | D-29 |

**Follow-up amendments after the LLD merged (owner answers of 2026-12-16 to LLD §13):**

| Section | Change | Source |
|---|---|---|
| Header | Scope cites D-01…D-40 | D-35…D-40 |
| §4.1 | `wedding`: 409 for writes to a `CANCELLED` wedding as well as an `ARCHIVED` one; deletion, PRV-3 erasure and the export stay allowed | D-37 |
| §5.3 | `identity` described as below `wedding` (no longer "at the bottom", since `identity → audit`); case A′ (own workspace, no longer a member: transfer via `co_owner_personal_workspace_id`); the last-owner blocker | D-39, D-40 |
| §10 | Audit purge job listed (`audit.purge_expired_audit_entries()`) | D-30 |
| §5.2, §6 | `GuestHouseholdChanged` rows: answers deleted in the end-of-transaction phase (since D-100, re-attached to the target household instead); a moved plus-one becomes `MANUAL` (in `guest`'s move `UPDATE`) | D-35, D-38 |

**Amended in Phase 4 (API design, PR #10; owner answers of 2026-12-16, recorded by the bookkeeping PR):**

| Section | Change | Source |
|---|---|---|
| Header | Scope cites D-01…D-47 | D-41…D-47 |
| §3 | Caddy does no rate limiting (diagram and container table); it keeps the request body limit | D-41 |
| §4.1 | `wedding`: `WeddingAccess` allows the `MEMBERSHIP` intent (role changes, leaving) on read-only weddings | D-47 |
| §5.2 | Lock order: co-owner invites (`member_invite`, CONC §0.2 level L1a) between the wedding and the invitation | PR #10 re-review |
| §5.3 | Account deletion is `POST /api/v1/users/me/deletion`; the last-owner blocker applies only to `PLANNING`/`COMPLETED` weddings, and on a read-only one the membership is removed and the wedding may end without an `OWNER`; case A′ without an `OWNER` deletes the wedding | API.md §A16 item 5, D-47 |
| §7.3 | CSRF cookie `__Host-XSRF-TOKEN` | D-45 |
| §9.2 | Rate limiting is one layer (the app), limits set in API.md §A8; Boot 4 property `server.request.header.forwarded.strategy=web-server` + `server.tomcat.remoteip.internal-proxies` pinned to the Compose subnet | D-41, API.md §A8 |
