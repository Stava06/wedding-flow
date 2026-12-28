# Project Status

_Last updated: 2026-12-28_

## Current phase
**Phase 6 (Foundation) in progress; Phase 5 (UX) done.** The owner approved starting Phase 6 on 2026-12-16 ("yes, start Phase 6 in parallel"), answered the dependency-gate questions (D-48…D-51) and approved installing JDK Temurin 25 ("Yes, install Temurin 25 (Recommended)"). The Phase 5 UX design merged in PR #14; its open questions were answered as D-52…D-58, and the UI component approach as D-59 ("React Aria + Tailwind (Recommended)"). The PR #24 review and slice 7.1 raised D-60…D-65 (2026-12-16/17). Phases 0–4 are approved (the combined Phase 3+4 gate on 2026-12-16).

**State on 2026-12-22 (evening).** All MVP feature slices 7.1–7.9 are merged (PR #75), with the owner-requested features on top (PRs #77–#131). Everything opened on 2026-12-22 has merged; no PR is open. That includes the overnight PRs (AI follow-up UI, guest relations V19, the hall's table limit V20, the demo seed, backups, observability and security hardening) and the day's owner requests: a readable unseated panel, invitation-grouped guest list, guests from contacts and typed lists (D-119), right-sized AI tables (D-120), relation colours and a two-level legend (D-121), plus-ones inheriting their host's relation (V21, D-122), and dragging a whole household (D-123). The visual redesign (D-117) is complete: the app (parts A and B) and the public site (#132).

## In progress
- **Late attendees (SEAT-36, D-124)**, branch `feat/seating-late-attendees`: the owner's D-107 answer "Seat if room, else list (Recommended)" (2026-12-28). A guest who says yes after their family was seated joins the family's table when it has a free seat (a plus-one: the bringer's), else waits under "Waiting for a seat" on the seating page and is counted on the dashboard. `RsvpSubmitted.newlyAttending`, `DashboardSeatingTotals.waitingForSeat` (contract change), no migration. Author choices for the owner are listed in the D-124 row. Owner-merged (backend, contract).
- **Fix warnings (SEAT-23, D-103, V22)**, branch `feat/seating-fix-warnings`: the AI seating assistant's third mode, end to end (checker, run, draft, apply, review, undo, docs), plus PR #110's non-blocking review notes (a hall limit of 150 answers 409; `HALL_FULL` in the LLD; `TABLE_GONE` after a lowered limit in UX §6.10a). Author choices for the owner are listed in the D-103 row. Owner-merged (backend, migration, contract).

## Done
- Merged 2026-12-22 (day), PRs #104, #106, #109–#111, #113, #114 and #116–#132:
  - PR #104: **AI follow-up UI** (D-115 UI, D-114 follow-ups): the draft's table changes in the review, undo of an AI apply, readable notes, the redesigned rule dialog.
  - PR #106: **guest relations** (D-116, V19): relation types and links, and seating by them.
  - PR #109: one-command demo wedding through the public API. PR #111: backups, a checked restore and a restore drill (Phase 10 part 1). PR #113: observability (Phase 10 part 2). PR #114: security hardening (Phase 10 part 3). PRs #109, #111, #113, #114 and #110 were merged by the orchestrator on the owner's "all PR's are approved, merge them all. fix conflicts if needed".
  - PR #110: **the hall's table limit** (D-118, V20, SEAT-33).
  - PR #115: project status after the overnight run (docs-only, orchestrator-merged).
  - PR #116: a readable unseated panel: household cards, guest rows, a selection bar (design-only, orchestrator-merged).
  - PR #117: **the AI draft right-sizes and shapes the tables it adds**, and names tables as the draft leaves them (D-120).
  - PRs #118, #119: the guest list groups rows by invitation, sorted by household by default (orchestrator-merged).
  - PR #120: **add guests from contacts or as a typed list**, with the "Add them to…" preset (D-119, GST-13…15, GST-17).
  - PR #121: **relation colours on the seating page** (D-121, SEAT-34); PR #130: the legend by relation first, then side.
  - PR #122: **plus-ones inherit their host's relation**, and a household Relation section (D-122, GST-16, V21).
  - PRs #123, #124: CI security baseline (dependency review, Dependabot, CODEOWNERS, SECURITY.md) and a label-step fix; PRs #127–#129: Dependabot bumps.
  - PRs #125, #126: **design part B**: app shell, guest screens, seating and the AI assistant (D-117; design-only, orchestrator-merged).
  - PR #131: **dragging a guest moves their whole household** (D-123, SEAT-35; a new `seatHousehold` endpoint and the `not-enough-seats` problem type).
  - PR #132: **the public website redesign**: the landing page as a product site, with a vendored motion kit under `web/public/kit/` (D-117).
- Merged 2026-12-22 (overnight), PRs #100–#108 and #112:
  - PR #100: **the AI suggestion adds, removes and enlarges tables** (D-115; backend, contract and docs, no migration).
  - PR #101: project status after PRs #76–#99; D-111 owner confirmation.
  - PR #102: the non-blocking review notes of merged PRs #73…#98, and two flaky tests. The owner confirmed the six reviewer questions on it ("confirm akk").
  - PR #103: the orchestrator may merge **design-only** PRs after a READY TO MERGE review on the head and green checks (owner decision, CLAUDE.md; owner-merged).
  - PR #105: the README rewritten as a portfolio front door (docs-only, orchestrator-merged).
  - PR #107: **design foundation** (D-117): the "linen and mulberry" palette with AA contrast tests, self-hosted Rubik and Frank Ruhl Libre (OFL), motion tokens (transform and opacity only, reduced-motion fades), shared components and shell (design-only, orchestrator-merged).
  - PR #108: D-117 recorded, the design direction and the two-PR plan (docs-only, orchestrator-merged).
  - PR #112: **page polish part A**: dashboard, invitations, the public RSVP page, settings and members, the landing page; a toast exit test and a motion-on E2E spec (design-only, orchestrator-merged).
- Merged 2026-12-21 (night), PRs #76–#99:
  - PR #76: project status after PRs #69–#75 (docs-only, orchestrator-merged).
  - PR #77: **seating v2 backend and docs**: venue inventory, group tables, automatic names, table numbers, floor map (V13, D-95…D-99).
  - PR #78: **seating v2 UI**: venue setup, group tables, automatic names, table numbers, floor map, print (SEAT-11…17).
  - PR #79: a guest moved to another household keeps the RSVP answer; seating shows household members waiting for an RSVP (D-100, amends D-27).
  - PR #80: floor-map tables sized by capacity in steps of 5 seats.
  - PR #81: table sizes fit the floor-map grid; the canvas view lists tables by number (D-109).
  - PR #82: delete a table from the floor map.
  - PR #83: a readability pass on the app screens (phones and RTL).
  - PR #84: **AI seating suggestion backend**: rules, pins, free-text instructions, a Claude draft checked by a rule checker (V14, D-101…D-104; SEAT-18…22, SEAT-23 designed only).
  - PR #85: web CI runs checks and sharded E2E in parallel jobs.
  - PR #86: an infant sits with its family (D-111); seat-count regression tests.
  - PR #87: **personal RSVP links per adult and plus-ones per person, backend** (V15, V16, D-106).
  - PR #88: CI as one pipeline with change detection, workflow lint and a single required gate.
  - PR #89: solo guests, one person added without a household (D-112; no migration).
  - PR #90: quick floor-map moves no longer lose a step when an earlier save returns (the cause of the flaky seatingV2 quick-moves test).
  - PR #91: **AI seating assistant web**: preferences, suggest, review and apply (SEAT-18…22).
  - PR #92: a local Ollama provider for the AI seating suggestion (D-113).
  - PR #93: CI runs the backend job for `.env.example` and counts both paths of a moved file.
  - PR #94: rotate tables and venue items on the floor map (V17, D-108).
  - PR #95: seating resets and undo/redo (D-110; SEAT-25…27).
  - PR #96: an infant seated without family is flagged "needs attention" instead of blocked (D-111 amendment, V18).
  - PR #97: rotation added to the AI seating test fixtures (fixed `main`'s typecheck).
  - PR #98: **personal RSVP links and plus-ones per person, web** (D-106).
  - PR #99: the AI seating assistant as a guided three-step flow (D-114).
- Merged 2026-12-21 (evening): **slice 7.7 dashboard web** (PR #69, D-92…D-94); the seating web follow-ups, canvas/list views and the dashboard refresh announcement (PR #70); the PR #67 RLS follow-ups (PR #71); **slice 7.9 email notifications** (PR #72: V12 `wedding.contact_email`, the couple's `Reply-To` on invitation and confirmation emails, D-85; NTF-1/2/5 done); readiness with the database, the D-86 bulk-send skip and the export's RSVP columns (PR #73); rate limits W1–W5, U2, L1, L2 and the three PR #60 hardening items (PR #74); U1 enforced and U2 made atomic (PR #75). **All MVP feature slices 7.1–7.9 are merged.**
- Merged 2026-12-21 (later): the Claude review workflow fix that allows the review-body write by absolute path (PR #64); **the slice 7.7 dashboard API** with invitation's `RsvpQueries`, which seating now reads instead of the test-only stand-in (PR #65); the RSVP web follow-ups (PR #66: a replayed submission no longer duplicates a plus-one; D-90, the RSVP token kept in page memory only; D-91, the meal optional when attending); **slice 7.6, row-level security** (PR #67, owner-merged: V11 enables and forces RLS with the TENANCY §3 policies on every tenant table, `TenantContext.callAs` applies the wedding at once inside an open transaction, and `RowLevelSecurityIT` checks every tenant table read from the catalog, T2/T5/T8/T9); **the slice 7.8 seating web page** (PR #68).
- Merged 2026-12-21: the portfolio README (PR #59); **the slice 7.5 backend** (PR #60: the public RSVP API, V9 `invitation.rsvp_response`/`rsvp_submission`, the P1–P4 rate limits, `RSVP_CONFIRMATION`, D-86); the web fixture fix for `Invitation.anonymized` (PR #61); **the slice 7.8 seating backend** (PR #62: V10 `seating.seating_plan`/`seating_table`/`seat_assignment`, manual seating, the `RsvpSubmitted` consumer); **the slice 7.5 frontend** (PR #63: the public `/rsvp#<token>` page and the submission history).
- Merged 2026-12-20/21: the slice 7.4 backend follow-ups (PR #54, owner-merged: `EmailCancelled` for render-time cancels, single-household reads, D-84, D-85); the slice 7.4 frontend (PR #55: invitations list, send, copy link as a modal dialog, revoke, regenerate); PR #56 (“Check again” never re-sends under a new key, D-33; D-87); the i18n PR adding `he.json` with the `pnpm check:i18n` check (PR #57, D-88, D-89); PR #58 (invitations send follow-ups: expired check, retry key age, skipped names).
- **Slice 7.4 backend done.** Invitations (the §B6 endpoints except `listRsvpSubmissions`; send through the email queue with a required `Idempotency-Key`, copy link, revoke, regenerate, delivery outcome, INV-7 expiry, the `INVITATION` renderer) merged in PR #52 (owner-merged, 2026-12-20). Its review follow-ups are in `fix/invitations-7-4-followups`: a render-time email cancel publishes `EmailCancelled`, so an invitation no longer stays `SENDING` (CONCURRENCY §15.3); single-household reads for get, revoke and regenerate; `memberCount` without erased members (D-84); the CONCURRENCY §8 (d) and (e) tests; D-85 (Reply-To deferred to slice 7.9).
- Slice 7.3 frontend review follow-ups (import key, inline tag retry, export download) merged in PR #50; Claude review CI fixes merged in PR #51 (diagnostics and permission denials in the log) and PR #53 (skip, not fail, when the PR's copy of the review workflow is behind `main`) (2026-12-20).
- **Slice 7.3 complete:** the frontend (guests, households, tags, CSV import and export) merged in PR #48 (2026-12-20).
- D-83 (a move that leaves a source household with erased members only anonymizes it and revokes its link; the move locks the sources' L3) merged in PR #46 (owner-merged, 2026-12-20).
- Post-stack follow-ups merged in PR #44: D-80 (a guest deletion that leaves a household with erased members only anonymizes it and revokes its link, through the erasure's code path); the `edge` subnet and Caddy's address configurable (`WF_EDGE_SUBNET`, `WF_EDGE_IP_RANGE`, `WF_CADDY_IP`; `WF_TRUSTED_PROXIES` derived as `${WF_CADDY_IP}/32`); ADR-008 amendment (`migrate` command, not a profile); forwarded headers trusted only from Caddy's fixed address in API.md §A8, HLD §9.2 and TM-S6; D-80 and D-81 recorded.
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
- **Review-notes cleanup PR (`chore/review-notes-cleanup-2`, owner merge):** the non-blocking review notes of #109, #111, #113, #114, #120, #121/#122, #131 and #132 (W7 spent after the tag and type checks, `requireAll` for the bulk add's relations, the household Relation section reads the household again before saving and treats a 404 as "members changed", the household-move undo keeps unknown source tables, Enlarge from an over-capacity table, ASSUMPTIONS A-13 (household undo isn't atomic), a vCard 2.1 soft-break edge case, the phone menu's Escape focus and `inert` page, the seed script's bounded 429 retries, restore `--force` through `<target>_incoming` and a rename swap, PII-safe `toString`, a catalog Problem on `/error`, multipart and error settings in `application.yml`, THREAT_MODEL status marks and TM-I18). Left for others: the #110 notes (AI seating, another agent) and, from #132, the static share tags (need the domain) and code-splitting the landing page.
- No open PRs. Owner confirmations still pending on merged work: the author choices listed in D-119, D-120, D-122 and D-123 (for D-123: dropping on Unseated moves one guest; Enlarge then move is two undo steps; "the Riveras are 1"); the D-117 design direction; and, for PR #132, whether to keep the vendored motion kit and whether its licence allows it in a public repo.
- Visual design is done for the app and the public site. The Keycloak sign-in theme (`infra/`) and a language switch on the public site are follow-ups. The Hebrew proofread stays deferred ("the hebrew isnt good enough, but I rather focus on english and do it later"); Hebrew stays visible.

## Waiting on
- Accepted residual risk (D-47, accepted with Q-A7's option; THREAT_MODEL §9): a read-only wedding can end with no `OWNER` and stays until retention or the workspace owner's account deletion.
- Optional, not blocking: Q-08 (email provider, by deployment), Q-01 (name).
- Frontend dependency choices still open (each needs the owner's approval as a dependency): a Stylelint/logical-properties tool if the ESLint class rule isn't enough; `@formatjs/cli` if catalogs get precompiled (allowed by D-60 as a dev dependency).
- D-63: the separate `/rsvp` Vite entry (~120 kB gzipped budget) is built in the RSVP slice.
- Deferred check: Firefox's handling of the BFF's `__Host-` `Secure` cookies on `http://localhost` (the stack's smoke test checked Chromium only).

## Blockers
- None blocking work. The next tasks (the cleanup PR, D-107 late attendees, the AI `FIX_WARNINGS` mode) can start.

**Before any public deployment** (Phase 10), these must be done:
- a real breached/common-password blocklist in the hosted Keycloak realm (D-43, THREAT_MODEL §6);
- a check of `ClientAddress` behind the real reverse proxy (`X-Forwarded-For`, RemoteIpValve) on the deployed stack (PR #74 review);
- a native-speaker proofread of `he.json` (deferred by the owner; Hebrew stays visible meanwhile);
- the deploy gate itself: a public deployment needs the owner's explicit approval (CLAUDE.md): hosting, email provider (Q-08) and domain.

Done since: forwarded headers trusted only from Caddy's fixed address (PR #40); the Actuator management port (D-65, PR #37); readiness includes the database while liveness doesn't (PR #73, the orchestrator's call on the open readiness question); the bulk-send `LINK_UNREADABLE` skip and the export's RSVP columns (PR #73); rate limits W1–W5, U1, U2, L1, L2 and the PR #60 hardening (PR #74, PR #75; P2 serves valid links from a throttled address, AT-04 amended).

## Recent decisions
See D-01…D-124 in [OPEN_QUESTIONS](OPEN_QUESTIONS.md#resolved); D-95…D-99 are decided and merged (PR #77). Index of D-100…D-123 (2026-12-21/22; details in the OPEN_QUESTIONS rows):
- D-100: a guest moved to another household keeps the RSVP answer (amends D-27; PR #79).
- D-101…D-104: the AI seating suggestion: AI + rule checker (D-101), IDs only, no names (D-102), a draft the couple applies (D-103), together/apart rules, pins and free-text instructions (D-104) (PR #84).
- D-105 has no row. D-107 (late attendees) was answered on 2026-12-28 and is recorded as D-124.
- D-106: personal RSVP links per adult and plus-ones per person (PRs #87, #98).
- D-108: rotating tables and venue items (PR #94).
- D-109: what the seating canvas view shows (PR #81).
- D-110: seating resets and undo/redo (PR #95).
- D-111: an infant sits with its family (PR #86); amended by PR #96: other ways an infant ends up alone are flagged `INFANT_WITHOUT_FAMILY`, not blocked. The owner also answered "yes" to keep flagging households made only of infants ([comment on PR #96](https://github.com/Stava06/wedding-flow/pull/96#issuecomment-7924858834)).
- D-112: solo guests without a household (PR #89).
- D-113: a local Ollama model for the AI seating suggestion (PR #92).
- D-114: the AI seating page as a guided three-step flow (PR #99).
- D-115: the AI suggestion adds, removes and enlarges tables (PR #100).
- D-116: guest relations (PR #106).
- D-117: the design direction: palette, fonts and motion (PRs #107, #108, #112). Owner confirmation of the direction is pending.
- D-118: a hall's table limit (PR #110).
- D-119: add guests from the phone's contacts or a `.vcf` file, or several typed by hand, each their own invitation, straight into a group (side, relation, tags) (PR #120).
- D-120: the AI draft right-sizes and shapes the tables it adds, and names tables as the draft leaves them (amends D-115; PR #117).
- D-121: colours for relation groups on the seating page (PR #121), with the legend by relation then side (PR #130).
- D-122: plus-ones inherit their host's relation; a household Relation section (PR #122).
- D-123: dragging a guest moves their whole household; Alt/Option or "Move only…" moves one (PR #131).

Earlier, 2026-12-21: the AI seating page as a guided three-step flow after the owner's usability feedback (D-114); dashboard totals keep erased guests (D-92) and count revoked or anonymized households as invited and responded (D-93), read in one REPEATABLE READ snapshot (D-94); a regenerate moves a `LINK_UNREADABLE` invitation back to `NOT_SENT` (PR #73); the RSVP token kept in the page's memory only (D-90); the meal optional when attending (D-91); an email cancelled for an unreadable link fails the invitation with `LINK_UNREADABLE` and an additive `anonymized` field (D-86); the blocked-send dialog kept (D-87); Hebrew stays live before its proofread (D-88); `@formatjs/icu-messageformat-parser` as a dev-only tool for the i18n check (D-89). 2026-12-20: `memberCount` leaves out erased members (D-84); the couple's `Reply-To` on invitation emails waits for slice 7.9's couple contact email (D-85). 2026-12-17/18: Playwright + axe E2E (D-70); the invite token kept on transient accept errors (D-71); CSV export BOM (D-72); `;` forbidden in tag names (D-73); first-wins household details on import (D-74); the import undoes the export's apostrophe guard (D-75); `DELETE` on `guest.import_batch` for `wf_app` (D-76); erasure anonymizes the household and revokes its link (D-77, D-78), and so do deletion (D-80) and a move out (D-83, 2026-12-20); a committed import replays its result (D-79); self-registration sets the password after email verification (D-81); automatic Claude PR review (D-82). 2026-12-17: guest-name search as POST bodies (D-66); dietary notes hidden from `VIEWER`s in the RSVP history too (D-67); sign-out lands on `/signed-out` (D-68); `spring-boot-starter-mail` approved for SMTP to Mailpit and the provider (D-69; recorded in OPEN_QUESTIONS by PR #30). PR #24 review and slice 7.1 (2026-12-16/17): `react-intl` for i18n (D-60); React Aria's two constant styles allowed by CSP hash (D-61); plain CSRF compare for the sign-out form (D-62); a separate `/rsvp` entry with a ~120 kB budget (D-63); React Router 8 (D-64); Actuator on a separate management port (D-65). Frontend scaffold (2026-12-16): React Aria Components + Tailwind with the design tokens as CSS variables (D-59). Phase 6 dependency gate and UX answers (2026-12-16): Maven with the wrapper (D-48); FastCSV (D-49); in-house UUIDv7 (D-50); Orval (D-51); RSVP token in per-tab `sessionStorage` (D-52); no stored drafts (D-53); phone answers through the household's link (D-54); browser-local language (D-55); light and dark themes (D-56); dietary notes for `EDITOR`+ (D-57); polling, no push (D-58). Phase 4 (API design answers, 2026-12-16): no Caddy rate limiting, the app's limits only (D-41); guest-list export for `EDITOR` and `OWNER` (D-42); 15-character minimum password (D-43); response rate = households answered (D-44); CSRF cookie `__Host-XSRF-TOKEN` (D-45); seating-table names unique per plan, case-insensitive (D-46); membership changes, including the last `OWNER` leaving, allowed on read-only weddings so account deletion is never stuck (D-47). Phase 3 (LLD answers, 2026-12-16): end-of-transaction rule for in-transaction listeners (D-35); `55P03` returns 503 and the SPA retries (D-36); `CANCELLED` weddings are read-only like `ARCHIVED` (D-37); a moved plus-one becomes `MANUAL` (D-38); account deletion blocked while the user is the last owner of someone else's wedding (D-39); DB deltas Δ1/Δ3 for V3–V5 (D-40). Phase 2 (accepted 2026-12-16, ADR-007…009): schema per module; composite `(wedding_id, id)` FKs plus one household-level RSVP FK (D-32); RLS in slice 7.6 with a BYPASSRLS migration role only; READ COMMITTED with one global lock order (D-29); required `Idempotency-Key` on send/import (D-33). Most important: couples first; international and English-first; BFF + Keycloak; RLS switched on after the first slice; code-first OpenAPI. Accepted in Phase 1 (ADR-001…006, 2026-12-16): modular monolith with workspace merged into `identity` and RSVP merged into `invitation`; tokens rendered into emails only at send time; `version` field (409) for optimistic concurrency; single-VM demo hosting.

## Database migration status
V1 (`platform` baseline: schema, `ctx_*` functions, Spring Session and `event_publication` tables, `idempotency_key`, grants) merged in PR #18; V2 (identity: `app_user`, `workspace`, `workspace_member`) merged in PR #25. Not applied to any shared environment yet (local and Testcontainers only). V3 (`audit`) merged in PR #26. V4 (`notification`) merged in PR #30 and V5 (notification: quota counts only real sends) in PR #33. V6 (`wedding`) merged in PR #31; V7 and V8 (`guest`) in PR #38. V9 (`invitation` RSVP: `rsvp_response`, `rsvp_submission`) in PR #60; V10 (`seating`) in PR #62. V11 (row-level security on every tenant table) in PR #67. V12 (`wedding.contact_email`) in PR #72. V13 (seating v2: numbers, names, venue items) in PR #77; V14 (seating: AI suggestions, rules, pins) in PR #84; V15 (guest: plus-one per person) and V16 (invitation: personal links) in PR #87; V17 (seating: rotation) in PR #94; V18 (seating: the `INFANT_WITHOUT_FAMILY` attention reason) in PR #96. V19 (guest relations) merged in PR #106, V20 (the hall's table limit) in PR #110 and V21 (plus-ones inherit their host's relation, data only) in PR #122. V22 (the AI suggestion's `FIX_WARNINGS` mode and `NOTHING_TO_FIX`, SEAT-23) is in the open Fix-warnings PR. **Next free number: V23.** Every later migration must ship its tables' RLS policies; `RowLevelSecurityIT`'s catalog check fails the build otherwise. Migrations V3–V5 were renumbered from the original plan (MIGRATIONS §2/§3) so that merge order equals version order.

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
- The CSV export's `table` column shows the table name only, until seating v2 adds numbers.
- From the PR #73 review: document that readiness can wait ~30 s on a connection timeout; align one SQL condition with its Java check.
- From the PR #75 review: assert distinct keys in the atomic limiter call; run expiry in `refund`.
- Noted by the orchestrator (not from a review): a login 429 on a top-level navigation shows raw Problem JSON (a friendly page comes with the design pass).
- Flaky web tests seen in CI: `rsvp.test.tsx` › "strips the token from the URL at once, and sends it only in the Authorization header", and `seatingV2.test.tsx` › "saves quick moves one after another…", which PR #90 should have fixed.

## Next recommended action
(1) Owner confirmations: D-117's direction, the open author choices in D-119…D-123, and PR #132's vendored kit and its licence; choose a repo licence before going public; (2) the owner's merge of the review-notes cleanup PR (see In progress); the #110 notes (the 150-table cap handled two ways, HALL_FULL in the LLD, UX §6.10a TABLE_GONE) with the AI seating work; from #132, static share tags with a full URL once there is a domain, and code-splitting the landing page; (3) D-107 late attendees join automatically; (4) the AI `FIX_WARNINGS` mode, after D-107; (5) a wedding switcher (needs a data-flow change); (6) the deploy gate (owner): hosting, email provider (Q-08) and domain; (7) the Hebrew proofread (deferred by the owner). Local test runs with Colima need `DOCKER_HOST=unix://$HOME/.colima/default/docker.sock` and `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`.

## Git
GitHub: `Stava06/wedding-flow` (private). All work goes through branches and PRs, reviewed by the `pr-reviewer` agent. The orchestrator squash-merges reviewed docs-only planning PRs; the owner merges everything else (code, config, agent rules). Merged by the orchestrator so far: PR #4 (on the owner's explicit instruction), PR #7, PR #8, PR #9, PR #10, PR #11, PR #12, PR #14, PR #22 (CI), PR #28, PR #32, PR #76, PR #105, PR #107 and PR #112 (design-only), PR #108, PR #115, PRs #116, #118, #119, #125, #126 (design-only), and PRs #109, #110, #111, #113, #114 on the owner's explicit "merge them all". Owner-merged: everything else, including PR #13 (CLAUDE.md). See `CLAUDE.md` → Git and PR workflow.
