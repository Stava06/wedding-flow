# Project Status

_Last updated: 2026-12-16_

## Current phase
**Phase 1 — High-level architecture** (started 2026-12-15). Phase 0 closed: MVP scope approved 2026-12-15.

## Done
- Checked the environment: this is a new project. The machine has Node 26, pnpm 9, git and Homebrew. **It has no JDK, no Maven and no Docker runtime**; installing them is needed before Phase 6 and requires approval.
- Product owner answered 13 discovery questions plus 6 follow-ups (decisions D-01…D-19 in [OPEN_QUESTIONS](OPEN_QUESTIONS.md#resolved)). PRD updated to match.
- Created the repo, with `CLAUDE.md`, `README.md` and `.gitignore`.
- PR workflow set up: PR template and agent definitions (`pr-reviewer`, `software-architect`) in `.claude/agents/`.
- Drafted [PRD](product/PRD.md), [ASSUMPTIONS](ASSUMPTIONS.md), [OPEN_QUESTIONS](OPEN_QUESTIONS.md) and [ROADMAP](ROADMAP.md).

## In progress
- Phase 1 deliverables ([HLD](architecture/HLD.md), ADR-001…006) were merged into `main` through **PR #1 before its review fixes were made**. Merging was not an approval: **the ADRs stay `Proposed` and the Phase 1 gate 🔒 is still open.**
- The fixes for the PR #1 review (three blocking items, plus the non-blocking ones) are on branch `docs/phase-1-review-fixes`, in a follow-up PR:
  - co-owner invite tokens stored as hash + encrypted copy;
  - the D-15 write-skew lock;
  - the guest token sent in `Authorization: Invitation`;
  - RLS context mechanics;
  - ADR-006 re-ranked with OVH first.
- Stack (verified 2026-12-16): Java 25 LTS, Spring Boot 4.2.0, Modulith 2.2.0 (with its own BOM), PostgreSQL 18, Keycloak 26.8.3, Caddy 2.11.9, Node 26 LTS, React 19.3, Vite 8.4.

## Waiting on
- Owner review of the follow-up PR, then the architecture gate 🔒.
- Owner answers: Q-07 (OVH as the primary host), Q-10, Q-11, Q-12 (incl. back-channel logout), and Q-13, which blocks Phase 2. Optionally Q-08 and Q-14.
- A-03 and A-09 are carried forward for confirmation at the gate.

## Blockers
None.

## Recent decisions
See D-01…D-19. Most important: couples first; international and English-first; BFF + Keycloak; RLS switched on after the first slice; code-first OpenAPI. Proposed (not yet approved) in Phase 1: modular monolith with workspace merged into `identity` and RSVP merged into `invitation`; tokens rendered into emails only at send time; `version` field (409) for optimistic concurrency; single-VM demo hosting.

## Database migration status
No database exists. No migrations have been written.

## Technical debt / known issues
None (no code).

## Next recommended action
Review the Phase 1 PR, answer Q-10…Q-13, then approve the architecture gate. Next: Phase 2 (database design), using HLD §13 as its inputs.

## Git
GitHub: `Stava06/wedding-flow` (private). All work goes through branches and PRs, reviewed by the `pr-reviewer` agent; only the owner merges. See `CLAUDE.md` → Git and PR workflow.
