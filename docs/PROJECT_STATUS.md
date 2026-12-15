# Project Status

_Last updated: 2026-12-16_

## Current phase
**Phase 2 — Database design** (started 2026-12-16). Phase 1 closed: the architecture was approved by the owner on 2026-12-16, and ADR-001…006 are Accepted.

## Done
- Phase 1: HLD + ADR-001…006 accepted 2026-12-16 (PRs #1–#4), with gate decisions D-20…D-25.
- Checked the environment: this is a new project. The machine has Node 26, pnpm 9, git and Homebrew. **It has no JDK, no Maven and no Docker runtime**; installing them is needed before Phase 6 and requires approval.
- Product owner answered 13 discovery questions plus 6 follow-ups (decisions D-01…D-19 in [OPEN_QUESTIONS](OPEN_QUESTIONS.md#resolved)). PRD updated to match.
- Created the repo, with `CLAUDE.md`, `README.md` and `.gitignore`.
- PR workflow set up: PR template and agent definitions (`pr-reviewer`, `software-architect`) in `.claude/agents/`.
- Drafted [PRD](product/PRD.md), [ASSUMPTIONS](ASSUMPTIONS.md), [OPEN_QUESTIONS](OPEN_QUESTIONS.md) and [ROADMAP](ROADMAP.md).

## In progress
- Phase 2: database design for the MVP scope, done by a database-architect agent on its own branch and delivered as a PR. Inputs: HLD §13, D-20/D-21.

## Waiting on
- Phase 2 PR review, then the owner's approval of the initial schema (gate 🔒).
- Optional, not blocking: Q-08 (email provider, by deployment), Q-14 (Maven or Gradle, by Phase 6), Q-01 (name).

## Blockers
None.

## Recent decisions
See D-01…D-25. Most important: couples first; international and English-first; BFF + Keycloak; RLS switched on after the first slice; code-first OpenAPI. Accepted in Phase 1 (ADR-001…006, 2026-12-16): modular monolith with workspace merged into `identity` and RSVP merged into `invitation`; tokens rendered into emails only at send time; `version` field (409) for optimistic concurrency; single-VM demo hosting.

## Database migration status
No database exists. No migrations have been written.

## Technical debt / known issues
None (no code).

## Next recommended action
Review the Phase 2 database design PR when it's ready.

## Git
GitHub: `Stava06/wedding-flow` (private). All work goes through branches and PRs, reviewed by the `pr-reviewer` agent. The orchestrator squash-merges reviewed docs-only planning PRs; the owner merges everything else (code, config, agent rules). Merged by the orchestrator so far: PR #4 (on the owner's explicit instruction). See `CLAUDE.md` → Git and PR workflow.
