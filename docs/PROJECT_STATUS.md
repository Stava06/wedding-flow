# Project Status

_Last updated: 2026-12-18_

## Current phase
**Phase 6 (Foundation) in progress; Phase 5 (UX) done.** The owner approved starting Phase 6 on 2026-12-16 ("yes, start Phase 6 in parallel"), answered the dependency-gate questions (D-48…D-51) and approved installing JDK Temurin 25 ("Yes, install Temurin 25 (Recommended)"). The Phase 5 UX design merged in PR #14; its open questions were answered as D-52…D-58, and the UI component approach as D-59 ("React Aria + Tailwind (Recommended)"). The PR #24 review and slice 7.1 raised D-60…D-65 (2026-12-16/17). Phases 0–4 are approved (the combined Phase 3+4 gate on 2026-12-16).

## Done
- Post-stack follow-ups (this PR, `feat/post-stack-followups`): D-80 (a guest deletion that leaves a household with erased members only anonymizes it and revokes its link, through the erasure's code path); the `edge` subnet and Caddy's address configurable (`WF_EDGE_SUBNET`, `WF_EDGE_IP_RANGE`, `WF_CADDY_IP`; `WF_TRUSTED_PROXIES` derived as `${WF_CADDY_IP}/32`); ADR-008 amendment (`migrate` command, not a profile); forwarded headers trusted only from Caddy's fixed address in API.md §A8, HLD §9.2 and TM-S6; D-80 and D-81 recorded.
- `infra/seed/create-user.sh` (local test users without the email step) merged in PR #42, with the sign-in fix in PR #43 (both owner-merged, 2026-12-18).
- Automatic Claude PR review (D-82) merged in PR #41 (owner-merged, 2026-12-18): `.github/workflows/claude-review.yml` (claude-code-action, Opus 5.5 on the owner's subscription, posts as `claude[bot]`; runs on opened/reopened/ready-for-review, re-reviews on the `claude-review` label or by hand). Needs the owner's one-time setup (README, "How this repo is built").
- Full local stack merged in PR #40 (owner-merged, 2026-12-18): Caddy serving the SPA and proxying the BFF on one origin, the separate one-shot `migrate` step (the app image's `migrate` command, ADR-008 amendment), forwarded headers trusted only from Caddy's fixed address (`WF_TRUSTED_PROXIES`), registration via Mailpit, seed data.
- Slice 7.3 backend: guests, households, tags and export (V7, V8) in PR #38 and CSV import in PR #39 (both owner-merged, 2026-12-18), with D-72…D-79.
- D-65 done: the Actuator management port, with scheduling docs, the startup token-key guard and test cleanup, in PR #37 (owner-merged).
- **Slice 7.2 complete:** wedding and membership (V6) in PR #31 and the frontend (weddings, members, co-owner invites; Playwright + axe E2E, D-70; D-71) in PR #36 (both owner-merged).
- Phase 6 scheduling switch fix merged in PR #34 (owner-merged, 2026-12-17): `weddingflow.scheduling.enabled=false` didn't stop the jobs, because `spring-modulith-moments` carries its own `@EnableScheduling`; the PR sets `spring.modulith.moments.enabled: false` and adds `SchedulingSwitchIT` (fails with Moments on). Local `clean verify` 107 unit + 134 IT.
- Session handoff status (2026-12-17) merged in PR #32 (orchestrator-merged, docs-only).
- Docs cleanup in PR #35: ROADMAP Phase 6/7 status, the HLD §9 link text, and CONCURRENCY §5 step 7 (a submission is recorded even with an empty diff, TM-I15).
- Phase 6, slice 7.2 part 2: notification email queue V4 merged in PR #30 (owner-merged, 2026-12-17; queue, worker, retries, SMTP via `spring-boot-starter-mail` (D-69), `MATERIALIZED`-CTE claim fixing the TENANCY §4.3 draft's over-claim bug). PR #30 was merged before its CHANGES REQUESTED review was addressed; the owner chose a forward-fix ("Forward-fix, new V5 (Recommended)"), merged as PR #33 (owner-merged, 2026-12-17): `EmailFailed` carries only `INVALID_RECIPIENT`/`REJECTED`/`PROVIDER_ERROR`/`MAX_ATTEMPTS`; V5 makes the daily quota count only real sends; the claim is re-checked before each send; a kind without a content provider fails at once; rejected SMTP credentials pause the worker (`weddingflow.notification.credentials-pause`, default 5 min) instead of failing mail (owner: "Pause the worker (Recommended)"); TENANCY §4.3, LLD §3.6/§7.5 and CONCURRENCY §14 corrected. Local: 107 unit + 133 IT; CI green on its final head.
- Phase 6, frontend slice 7.1 (sign-in, `/app` entry, sign-out to `/signed-out` per D-68, session-expired dialog, hardened open-redirect guard) merged in PR #29 (owner-merged, 2026-12-17). It also changed the backend's post-logout redirect and the Keycloak realm: a kept local Keycloak volume needs the realm's post-logout URI updated (see `backend/README.md`).
- Phase 6, slice 7.1 (identity and workspace) merged in PR #25 (owner-merged, 2026-12-17): V2, BFF authentication (Keycloak OIDC, JDBC sessions, back-channel and RP-initiated logout, `__Host-XSRF-TOKEN`), `getMe`, `contracts/openapi.yaml` with the OpenAPI drift check, and D-62 (plain CSRF compare for the sign-out form).
- Phase 6, frontend scaffold merged in PR #24 (owner-merged, 2026-12-17): `web/` with React 19 + Vite 8 + TypeScript, React Aria Components + Tailwind 4 on the design tokens (D-59), `react-intl` (D-60), CSP hashes for React Aria's styles (D-61), TanStack Query 5, React Router 8 (D-64), the fetch wrapper / Orval mutator, and `web.yml` CI.
- Phase 6, slice 7.2 part 1: audit log module (V3, `audit.audit_entry`, insert-only for `wf_app`, daily purge; global `SchedulingConfiguration` switch) merged in PR #26 (owner-merged, 2026-12-17). CSRF test isolation (spring-security-test's `csrf()` banned in tests; `main`'s CI deterministic again) merged in PR #27 (owner-merged). UX API gaps G-1…G-8 closed in the API docs, with D-66…D-68, in PR #28 (orchestrator-merged, docs-only, 2026-12-17); G-6 deferred with DSH-5.
- Phase 6 CI: GitHub Actions for the backend build and tests, migration immutability and the Compose file (PR #20), with the review follow-ups (PR #21, PR #22) and the CI-PR merge rule (PR #23). Bootstrap script moved out of the application jar (PR #19).
- Phase 6 so far: local Compose stack (PostgreSQL 18.7, Keycloak 26.8.3, Mailpit) and DB bootstrap (PR #15); backend scaffold with Spring Boot 4.2.0, Spring Modulith 2.2.0 on Java 25 (Temurin 25.0.5.1, installed 2026-12-16), Flyway V1 and Testcontainers, 40 tests passing (PR #18). Both owner-merged.
- Phase 5: UX design ([UX.md](ux/UX.md), [DESIGN_TOKENS](ux/DESIGN_TOKENS.md), [ACCESSIBILITY_AND_I18N](ux/ACCESSIBILITY_AND_I18N.md), wireframes) merged in PR #14 (2026-12-16). Owner answers recorded as D-52…D-58; A-11 confirmed. The UX API gaps G-1…G-8 were closed in PR #28.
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
- This PR (post-stack follow-ups) awaiting review and owner merge.

## Waiting on
- Accepted residual risk (D-47, accepted with Q-A7's option; THREAT_MODEL §9): a read-only wedding can end with no `OWNER` and stays until retention or the workspace owner's account deletion.
- Optional, not blocking: Q-08 (email provider, by deployment), Q-01 (name).
- Frontend dependency choices still open (each needs the owner's approval as a dependency): a Stylelint/logical-properties tool if the ESLint class rule isn't enough; `@formatjs/cli` if catalogs get precompiled (allowed by D-60 as a dev dependency).
- D-63: the separate `/rsvp` Vite entry (~120 kB gzipped budget) is built in the RSVP slice.
- Deferred check: Firefox's handling of the BFF's `__Host-` `Secure` cookies on `http://localhost` (the stack's smoke test checked Chromium only).

## Blockers
None for the current work. **Before any public deployment** (Phase 10), these must be done:
- a rate limit on the login start and callback (API.md §A8 L1/L2), in place and tested;
- rate limits on co-owner invite create and accept, deferred and tracked (owner, 2026-12-17: "Defer, track it (Recommended)"; recorded in PR #31 and its API.md §A8);
- a real breached/common-password blocklist in the hosted Keycloak realm (D-43, THREAT_MODEL §6);

Done since: forwarded headers trusted only from Caddy's fixed address (PR #40); the Actuator management port (D-65, PR #37).

**Open pre-deploy question for the owner:** should the readiness probe (management port, D-65) include the database?

## Recent decisions
See D-01…D-82. 2026-12-17/18: Playwright + axe E2E (D-70); the invite token kept on transient accept errors (D-71); CSV export BOM (D-72); `;` forbidden in tag names (D-73); first-wins household details on import (D-74); the import undoes the export's apostrophe guard (D-75); `DELETE` on `guest.import_batch` for `wf_app` (D-76); erasure anonymizes the household and revokes its link (D-77, D-78), and so does deletion (D-80); a committed import replays its result (D-79); self-registration sets the password after email verification (D-81); automatic Claude PR review (D-82). 2026-12-17: guest-name search as POST bodies (D-66); dietary notes hidden from `VIEWER`s in the RSVP history too (D-67); sign-out lands on `/signed-out` (D-68); `spring-boot-starter-mail` approved for SMTP to Mailpit and the provider (D-69; recorded in OPEN_QUESTIONS by PR #30). PR #24 review and slice 7.1 (2026-12-16/17): `react-intl` for i18n (D-60); React Aria's two constant styles allowed by CSP hash (D-61); plain CSRF compare for the sign-out form (D-62); a separate `/rsvp` entry with a ~120 kB budget (D-63); React Router 8 (D-64); Actuator on a separate management port (D-65). Frontend scaffold (2026-12-16): React Aria Components + Tailwind with the design tokens as CSS variables (D-59). Phase 6 dependency gate and UX answers (2026-12-16): Maven with the wrapper (D-48); FastCSV (D-49); in-house UUIDv7 (D-50); Orval (D-51); RSVP token in per-tab `sessionStorage` (D-52); no stored drafts (D-53); phone answers through the household's link (D-54); browser-local language (D-55); light and dark themes (D-56); dietary notes for `EDITOR`+ (D-57); polling, no push (D-58). Phase 4 (API design answers, 2026-12-16): no Caddy rate limiting, the app's limits only (D-41); guest-list export for `EDITOR` and `OWNER` (D-42); 15-character minimum password (D-43); response rate = households answered (D-44); CSRF cookie `__Host-XSRF-TOKEN` (D-45); seating-table names unique per plan, case-insensitive (D-46); membership changes, including the last `OWNER` leaving, allowed on read-only weddings so account deletion is never stuck (D-47). Phase 3 (LLD answers, 2026-12-16): end-of-transaction rule for in-transaction listeners (D-35); `55P03` returns 503 and the SPA retries (D-36); `CANCELLED` weddings are read-only like `ARCHIVED` (D-37); a moved plus-one becomes `MANUAL` (D-38); account deletion blocked while the user is the last owner of someone else's wedding (D-39); DB deltas Δ1/Δ3 for V3–V5 (D-40). Phase 2 (accepted 2026-12-16, ADR-007…009): schema per module; composite `(wedding_id, id)` FKs plus one household-level RSVP FK (D-32); RLS in slice 7.6 with a BYPASSRLS migration role only; READ COMMITTED with one global lock order (D-29); required `Idempotency-Key` on send/import (D-33). Most important: couples first; international and English-first; BFF + Keycloak; RLS switched on after the first slice; code-first OpenAPI. Accepted in Phase 1 (ADR-001…006, 2026-12-16): modular monolith with workspace merged into `identity` and RSVP merged into `invitation`; tokens rendered into emails only at send time; `version` field (409) for optimistic concurrency; single-VM demo hosting.

## Database migration status
V1 (`platform` baseline: schema, `ctx_*` functions, Spring Session and `event_publication` tables, `idempotency_key`, grants) merged in PR #18; V2 (identity: `app_user`, `workspace`, `workspace_member`) merged in PR #25. Not applied to any shared environment yet (local and Testcontainers only). V3 (`audit`) merged in PR #26. V4 (`notification`) merged in PR #30 and V5 (notification: quota counts only real sends) in PR #33. V6 (`wedding`) merged in PR #31; V7 and V8 (`guest`) in PR #38. Migrations V3–V5 were renumbered from the original plan (MIGRATIONS §2/§3) so that merge order equals version order.

## Technical debt / known issues
From the PR #18 review (non-blocking, tracked):
- `platform` sub-packages (`tx`, `idempotency`, `crypto`) must be exposed as named interfaces, or `platform` made an OPEN module, in the first PR that adds a `platform` type; correct LLD §11.1 then.
- ArchUnit rules use `allowEmptyShould(true)`; remove it in slice 7.1.
- `RuntimeRoleGuard` only covers tests extending `AbstractPostgresIT`; `ApplicationContextIT` hard-codes the last migration version; the closed-world check skips sequences; no test pins `logServerErrorDetail=false` yet (add before V2).
- Unused test dependency `testcontainers-junit-jupiter`.
- Docs follow-ups: TENANCY §4.3 (idempotency purge returns a count), DATABASE_DESIGN §4.6 / LLD S3 (`event_publication` DDL checked against Modulith 2.2), MIGRATIONS §2 config snippet (`WF_DB_HOST`/`WF_DB_PORT` instead of `${WF_DB_URL}`), MIGRATIONS §5.5 (Hikari timeouts in ms), CONCURRENCY §8 (`requestId` travels in `response_body`).

From the PR #25 re-review (non-blocking, tracked):
- File the Spring Security issue upstream: `LogoutTokenClaimAccessor.getEvents()` asserts instead of returning `null`, so a malformed logout token gets 500 instead of 400. Remove `BackChannelLogoutErrorFilter` once it is fixed (LLD §9.2).

Other follow-ups (non-blocking, tracked):
- PROBLEM_TYPES §6: the `PROVIDER_ERROR` row still lists authentication as a signal, which is no longer produced since PR #33 (rejected credentials pause the worker).
- From the PR #34 review: the `SchedulingSwitchIT`/`SchedulingConfiguration` Javadoc and `backend/README.md` overstate the switch. Spring Session JDBC's per-minute expired-session cleanup runs on its own scheduler and isn't stopped by `weddingflow.scheduling.enabled=false`.
- Slice 7.5's `VIEWER` history test must include a scrubbed submission.
- D-78/D-80 gap: a move takes no L3 on its source household, so a live member moved out can leave only erased members behind, un-anonymized (CONCURRENCY §7). Fix by locking the source households' L3 in `moveGuests` and running the same check.

## Next recommended action
(1) The slice 7.3 frontend (households, guests, tags, CSV import); (2) an i18n PR adding `he.json` before slice 7.5; (3) slice 7.4 (invitations). Answer the open pre-deploy question on readiness and the DB. Local test runs with Colima need `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock` and `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`.

## Git
GitHub: `Stava06/wedding-flow` (private). All work goes through branches and PRs, reviewed by the `pr-reviewer` agent. The orchestrator squash-merges reviewed docs-only planning PRs; the owner merges everything else (code, config, agent rules). Merged by the orchestrator so far: PR #4 (on the owner's explicit instruction), PR #7, PR #8, PR #9, PR #10, PR #11, PR #12, PR #14, PR #22 (CI), PR #28, PR #32. Owner-merged: everything else, including PR #13 (CLAUDE.md). See `CLAUDE.md` → Git and PR workflow.
