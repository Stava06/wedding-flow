# Project Status

_Last updated: 2026-12-15_

## Current phase
**Phase 1 — High-level architecture** (started 2026-12-15). Phase 0 closed: MVP scope approved 2026-12-15.

## Done
- Checked the environment: this is a new project. The machine has Node 26, pnpm 9, git and Homebrew. **It has no JDK, no Maven and no Docker runtime**; installing them is needed before Phase 6 and requires approval.
- Product owner answered 13 discovery questions plus 6 follow-ups (decisions D-01…D-19 in [OPEN_QUESTIONS](OPEN_QUESTIONS.md#resolved)). PRD updated to match.
- Created the repo, with `CLAUDE.md`, `README.md` and `.gitignore`.
- PR workflow set up: PR template and agent definitions (`pr-reviewer`, `software-architect`) in `.claude/agents/`.
- Drafted [PRD](product/PRD.md), [ASSUMPTIONS](ASSUMPTIONS.md), [OPEN_QUESTIONS](OPEN_QUESTIONS.md) and [ROADMAP](ROADMAP.md).

## In progress
- Phase 1: HLD, ADRs, stack version check and hosting cost comparison. Done by the `software-architect` agent on a branch; delivered as a PR.

## Waiting on
- Architecture approval (gate 🔒 Phase 1), once the Phase 1 PR has been reviewed.

## Blockers
None.

## Recent decisions
See D-01…D-19. Most important: couples first; international and English-first; BFF + Keycloak; RLS switched on after the first slice; code-first OpenAPI.

## Database migration status
No database exists. No migrations have been written.

## Technical debt / known issues
None (no code).

## Next recommended action
Review the Phase 1 PR, then approve the architecture.

## Git
GitHub: `Stava06/wedding-flow` (private). All work goes through branches and PRs, reviewed by the `pr-reviewer` agent; only the owner merges. See `CLAUDE.md` → Git and PR workflow.
