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
- Phase 1 deliverables ([HLD](architecture/HLD.md), ADR-001…006) are merged: PR #1, then PR #2 with the review fixes (reviewer verdict: READY TO MERGE). PR #1 was merged before its fixes were made. Merging was not the gate approval.
- The owner answered every Phase 1 gate question on 2026-12-16 (D-20…D-25), and A-03/A-09 are confirmed. These are recorded on branch `docs/phase-1-gate-decisions`.

## Waiting on
- **Phase 1 gate 🔒:** the owner approved the architecture on 2026-12-16. Once this PR merges, a follow-up PR flips ADR-001…006 to `Accepted`, and Phase 2 starts.
- Optional, not blocking: Q-08 (email provider, decided by deployment), Q-14 (Maven or Gradle, decided by Phase 6), Q-01 (name).

## Blockers
None.

## Recent decisions
See D-01…D-25. Most important: couples first; international and English-first; BFF + Keycloak; RLS switched on after the first slice; code-first OpenAPI. Proposed (not yet approved) in Phase 1: modular monolith with workspace merged into `identity` and RSVP merged into `invitation`; tokens rendered into emails only at send time; `version` field (409) for optimistic concurrency; single-VM demo hosting.

## Database migration status
No database exists. No migrations have been written.

## Technical debt / known issues
None (no code).

## Next recommended action
Approve the Phase 1 architecture gate. Next: Phase 2 (database design), using HLD §13 as its inputs. Q-13 is now decided (D-20/D-21).

## Git
GitHub: `Stava06/wedding-flow` (private). All work goes through branches and PRs, reviewed by the `pr-reviewer` agent; only the owner merges. See `CLAUDE.md` → Git and PR workflow.
