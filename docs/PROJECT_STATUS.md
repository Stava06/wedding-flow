# Project Status

_Last updated: 2026-12-17_

## Current phase
**Phase 6 (Foundation) in progress; Phase 5 (UX) done.** The owner approved starting Phase 6 on 2026-12-16 ("yes, start Phase 6 in parallel"), answered the dependency-gate questions (D-48…D-51) and approved installing JDK Temurin 25 ("Yes, install Temurin 25 (Recommended)"). The Phase 5 UX design merged in PR #14; its open questions were answered as D-52…D-58, and the UI component approach as D-59 ("React Aria + Tailwind (Recommended)"). The PR #24 review and slice 7.1 raised D-60…D-65 (2026-12-16/17). Phases 0–4 are approved (the combined Phase 3+4 gate on 2026-12-16).

## Done
- Phase 6, slice 7.1 (identity and workspace) merged in PR #25 (owner-merged, 2026-12-17): V2, BFF authentication (Keycloak OIDC, JDBC sessions, back-channel and RP-initiated logout, `__Host-XSRF-TOKEN`), `getMe`, `contracts/openapi.yaml` with the OpenAPI drift check, and D-62 (plain CSRF compare for the sign-out form).
- Phase 6, frontend scaffold merged in PR #24 (owner-merged, 2026-12-17): `web/` with React 19 + Vite 8 + TypeScript, React Aria Components + Tailwind 4 on the design tokens (D-59), `react-intl` (D-60), CSP hashes for React Aria's styles (D-61), TanStack Query 5, React Router 8 (D-64), the fetch wrapper / Orval mutator, and `web.yml` CI.
- Phase 6 CI: GitHub Actions for the backend build and tests, migration immutability and the Compose file (PR #20), with the review follow-ups (PR #21, PR #22) and the CI-PR merge rule (PR #23). Bootstrap script moved out of the application jar (PR #19).
- Phase 6 so far: local Compose stack (PostgreSQL 18.7, Keycloak 26.8.3, Mailpit) and DB bootstrap (PR #15); backend scaffold with Spring Boot 4.2.0, Spring Modulith 2.2.0 on Java 25 (Temurin 25.0.5.1, installed 2026-12-16), Flyway V1 and Testcontainers, 40 tests passing (PR #18). Both owner-merged.
- Phase 5: UX design ([UX.md](ux/UX.md), [DESIGN_TOKENS](ux/DESIGN_TOKENS.md), [ACCESSIBILITY_AND_I18N](ux/ACCESSIBILITY_AND_I18N.md), wireframes) merged in PR #14 (2026-12-16). Owner answers recorded as D-52…D-58; A-11 confirmed. The UX API gaps G-1…G-8 (UX.md §13) are not yet in API.md.
- Phase 4: API design ([API.md](api/API.md), [PROBLEM_TYPES](api/PROBLEM_TYPES.md), [THREAT_MODEL](security/THREAT_MODEL.md)) merged in PR #10 (2026-12-16). Owner answers recorded as D-41…D-47 and applied to OPEN_QUESTIONS, ADR-004/005/006 (amendment notes), HLD, LLD, CONCURRENCY, DATABASE_DESIGN, MIGRATIONS and TENANCY_AND_SECURITY (API.md §C4), together with the PR #10 re-review's follow-ups. Combined Phase 3+4 gate approved 2026-12-16.
- Phase 3: low-level design ([LLD](architecture/LLD.md)) merged in PR #8 (2026-12-16). Owner answers to LLD §13 recorded as D-35…D-40 and applied to CONCURRENCY, TENANCY_AND_SECURITY, OPERATIONS, MIGRATIONS, DATABASE_DESIGN and HLD; Q-L6 (CSV parser) and Q-L7 (UUIDv7 generator) were answered at the Phase 6 dependency gate (D-49, D-50). Combined Phase 3+4 gate approved 2026-12-16.
- Phase 2: database design (`docs/database/`, ADR-007…009) merged in PR #6 and approved 2026-12-16, with decisions D-26…D-34.
- **Docker installed** (owner-initiated, 2026-12-16): Docker CLI 29.10 + Colima 0.10.3 (VZ VM, 4 CPU / 8 GB / 60 GB) + Compose 5.8.1, via Homebrew. `docker run hello-world` passes. The VM image was downloaded manually (resumable `curl`, SHA-512 verified) because GitHub downloads kept resetting on this network. Start with `colima start` after a reboot. **JDK and Maven are still not installed.**
- Phase 1: HLD + ADR-001…006 accepted 2026-12-16 (PRs #1–#4), with gate decisions D-20…D-25.
- Checked the environment: this is a new project. The machine has Node 26, pnpm 9, git and Homebrew. No JDK or Maven yet (needed before Phase 6; installing requires approval).
- Product owner answered 13 discovery questions plus 6 follow-ups (decisions D-01…D-19 in [OPEN_QUESTIONS](OPEN_QUESTIONS.md#resolved)). PRD updated to match.
- Created the repo, with `CLAUDE.md`, `README.md` and `.gitignore`.
- PR workflow set up: PR template and agent definitions (`pr-reviewer`, `software-architect`) in `.claude/agents/`.
- Drafted [PRD](product/PRD.md), [ASSUMPTIONS](ASSUMPTIONS.md), [OPEN_QUESTIONS](OPEN_QUESTIONS.md) and [ROADMAP](ROADMAP.md).

## In progress
- Phase 6: **CSRF test-isolation fix open** (PR #27, `fix/csrf-cookie-flake`, reviewed READY TO MERGE). Until it merges, `main`'s CI is order-dependent (flaky), not consistently red: it failed on `e12c9cb` and passed on `2f72fe6`; the fix makes it deterministic. `BffLoginFlowIT` failed on `main` after PR #25 whenever `MeEndpointIT` ran first in the same JVM (Failsafe's filesystem order on the CI runner): spring-security-test's `csrf()` replaces the shared context's `CsrfFilter` token repository, by reflection and for good, with a wrapper around a new session-backed repository, so later real-HTTP requests got no `__Host-XSRF-TOKEN` cookie. Test-only: production has no spring-security-test. `MeEndpointIT` now sends the real double submit (the server's cookie echoed in `X-XSRF-TOKEN` or `_csrf`), and a test-code ArchUnit rule bans `csrf()`, `SecurityMockMvcRequestBuilders` (its `formLogin()`/`logout()` use `csrf()`) and `WebTestUtils.setCsrfTokenRepository`. Also carries the PR #25 re-review's non-blocking items (filter Javadoc; "missing `iss`" and "`events` as a string" logout-token cases).
- Phase 6, slice 7.2 (wedding), split into three PRs in order: audit V3 is **PR #26 open** (reviewed READY TO MERGE); notification V4 and wedding V5 are in progress with no PR yet.
- Phase 6, API follow-up for the UX gaps G-1…G-8: **PR #28 open** (docs; records D-66…D-68).
- Phase 6, frontend slice 7.1 (sign-in, app entry and sign-out): **PR #29 open**.

## Waiting on
- Accepted residual risk (D-47, accepted with Q-A7's option; THREAT_MODEL §9): a read-only wedding can end with no `OWNER` and stays until retention or the workspace owner's account deletion.
- API follow-up: add the UX API gaps G-1…G-8 to API.md (with D-57 for dietary notes) before the slices that use them.
- Optional, not blocking: Q-08 (email provider, by deployment), Q-01 (name).
- Frontend dependency choices still open (each needs the owner's approval as a dependency): Playwright + `@axe-core/playwright` for E2E and per-route axe runs; a Stylelint/logical-properties tool if the ESLint class rule isn't enough; `@formatjs/cli` if catalogs get precompiled (allowed by D-60 as a dev dependency).
- D-63: the separate `/rsvp` Vite entry (~120 kB gzipped budget) is built in the RSVP slice. D-65: the separate Actuator management port is a later backend PR.

## Blockers
None for the current work. **Before any public deployment** (Phase 10), these must be done:
- a rate limit on the login start and callback (API.md §A8 L1/L2), in place and tested;
- a real breached/common-password blocklist in the hosted Keycloak realm (D-43, THREAT_MODEL §6);
- forwarded-headers configuration (trusted proxy, `X-Forwarded-*`) when Caddy lands, so redirects, `Secure` cookies and the rate limiter's client IP are right;
- the Actuator management port (D-65) for health checks.

## Recent decisions
See D-01…D-65. PR #24 review and slice 7.1 (2026-12-16/17): `react-intl` for i18n (D-60); React Aria's two constant styles allowed by CSP hash (D-61); plain CSRF compare for the sign-out form (D-62); a separate `/rsvp` entry with a ~120 kB budget (D-63); React Router 8 (D-64); Actuator on a separate management port (D-65). Frontend scaffold (2026-12-16): React Aria Components + Tailwind with the design tokens as CSS variables (D-59). Phase 6 dependency gate and UX answers (2026-12-16): Maven with the wrapper (D-48); FastCSV (D-49); in-house UUIDv7 (D-50); Orval (D-51); RSVP token in per-tab `sessionStorage` (D-52); no stored drafts (D-53); phone answers through the household's link (D-54); browser-local language (D-55); light and dark themes (D-56); dietary notes for `EDITOR`+ (D-57); polling, no push (D-58). Phase 4 (API design answers, 2026-12-16): no Caddy rate limiting, the app's limits only (D-41); guest-list export for `EDITOR` and `OWNER` (D-42); 15-character minimum password (D-43); response rate = households answered (D-44); CSRF cookie `__Host-XSRF-TOKEN` (D-45); seating-table names unique per plan, case-insensitive (D-46); membership changes, including the last `OWNER` leaving, allowed on read-only weddings so account deletion is never stuck (D-47). Phase 3 (LLD answers, 2026-12-16): end-of-transaction rule for in-transaction listeners (D-35); `55P03` returns 503 and the SPA retries (D-36); `CANCELLED` weddings are read-only like `ARCHIVED` (D-37); a moved plus-one becomes `MANUAL` (D-38); account deletion blocked while the user is the last owner of someone else's wedding (D-39); DB deltas Δ1/Δ3 for V3–V5 (D-40). Phase 2 (accepted 2026-12-16, ADR-007…009): schema per module; composite `(wedding_id, id)` FKs plus one household-level RSVP FK (D-32); RLS in slice 7.6 with a BYPASSRLS migration role only; READ COMMITTED with one global lock order (D-29); required `Idempotency-Key` on send/import (D-33). Most important: couples first; international and English-first; BFF + Keycloak; RLS switched on after the first slice; code-first OpenAPI. Accepted in Phase 1 (ADR-001…006, 2026-12-16): modular monolith with workspace merged into `identity` and RSVP merged into `invitation`; tokens rendered into emails only at send time; `version` field (409) for optimistic concurrency; single-VM demo hosting.

## Database migration status
V1 (`platform` baseline: schema, `ctx_*` functions, Spring Session and `event_publication` tables, `idempotency_key`, grants) merged in PR #18; V2 (identity: `app_user`, `workspace`, `workspace_member`) merged in PR #25. Not applied to any shared environment yet (local and Testcontainers only). Slice 7.2: V3 (audit) is in PR #26 (open); V4 (notification) and V5 (wedding) are in progress with no PR yet.

## Technical debt / known issues
From the PR #18 review (non-blocking, tracked):
- Flyway runs at app startup in every profile. The demo's separate `migrate` step (ADR-008, MIGRATIONS §5.3) is due before deployment, so the runtime never holds the `wf_owner` password.
- `platform` sub-packages (`tx`, `idempotency`, `crypto`) must be exposed as named interfaces, or `platform` made an OPEN module, in the first PR that adds a `platform` type; correct LLD §11.1 then.
- ArchUnit rules use `allowEmptyShould(true)`; remove it in slice 7.1.
- `RuntimeRoleGuard` only covers tests extending `AbstractPostgresIT`; `ApplicationContextIT` hard-codes the last migration version; the closed-world check skips sequences; no test pins `logServerErrorDetail=false` yet (add before V2).
- Unused test dependency `testcontainers-junit-jupiter`.
- Docs follow-ups: TENANCY §4.3 (idempotency purge returns a count), DATABASE_DESIGN §4.6 / LLD S3 (`event_publication` DDL checked against Modulith 2.2), MIGRATIONS §2 config snippet (`WF_DB_HOST`/`WF_DB_PORT` instead of `${WF_DB_URL}`), MIGRATIONS §5.5 (Hikari timeouts in ms), CONCURRENCY §8 (`requestId` travels in `response_body`).

From the PR #25 re-review (non-blocking, tracked):
- File the Spring Security issue upstream: `LogoutTokenClaimAccessor.getEvents()` asserts instead of returning `null`, so a malformed logout token gets 500 instead of 400. Remove `BackChannelLogoutErrorFilter` once it is fixed (LLD §9.2).
- D-65 follow-up: the separate Actuator management port (health for Compose, Caddy and later deploys) in its own backend PR; until then `/actuator` stays blocked on the app port.

## Next recommended action
Owner: merge PR #27 (CSRF test isolation) so `main`'s CI is deterministic, then slice 7.2's PRs in order (audit PR #26, then notification and wedding when they open); migration numbers stay with the orchestrator. PR #28 (API UX gaps, D-66…D-68) and PR #29 (frontend slice 7.1) are open alongside them.

## Git
GitHub: `Stava06/wedding-flow` (private). All work goes through branches and PRs, reviewed by the `pr-reviewer` agent. The orchestrator squash-merges reviewed docs-only planning PRs; the owner merges everything else (code, config, agent rules). Merged by the orchestrator so far: PR #4 (on the owner's explicit instruction), PR #7, PR #8, PR #9, PR #10, PR #11, PR #12, PR #14. Owner-merged: everything else, including PR #13 (CLAUDE.md). See `CLAUDE.md` → Git and PR workflow.
