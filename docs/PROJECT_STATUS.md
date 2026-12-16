# Project Status

_Last updated: 2026-12-16_

## Current phase
**Phase 4 — API design** (in progress). Phase 3 (low-level design) merged in PR #8 on 2026-12-16; its open questions were answered the same day (D-35…D-40). Phases 3 and 4 share one owner gate (🔒 API), which is **not approved yet**. Phase 2 closed: the owner approved the initial database schema on 2026-12-16; ADR-007…009 Accepted.

## Done
- Phase 3: low-level design ([LLD](architecture/LLD.md)) merged in PR #8 (2026-12-16). Owner answers to LLD §13 recorded as D-35…D-40 and applied to CONCURRENCY, TENANCY_AND_SECURITY, OPERATIONS, MIGRATIONS, DATABASE_DESIGN and HLD; Q-L6 (CSV parser) and Q-L7 (UUIDv7 generator) stay open for the Phase 6 dependency gate. Awaits the combined Phase 3+4 gate.
- Phase 2: database design (`docs/database/`, ADR-007…009) merged in PR #6 and approved 2026-12-16, with decisions D-26…D-34.
- **Docker installed** (owner-initiated, 2026-12-16): Docker CLI 29.10 + Colima 0.10.3 (VZ VM, 4 CPU / 8 GB / 60 GB) + Compose 5.8.1, via Homebrew. `docker run hello-world` passes. The VM image was downloaded manually (resumable `curl`, SHA-512 verified) because GitHub downloads kept resetting on this network. Start with `colima start` after a reboot. **JDK and Maven are still not installed.**
- Phase 1: HLD + ADR-001…006 accepted 2026-12-16 (PRs #1–#4), with gate decisions D-20…D-25.
- Checked the environment: this is a new project. The machine has Node 26, pnpm 9, git and Homebrew. No JDK or Maven yet (needed before Phase 6; installing requires approval).
- Product owner answered 13 discovery questions plus 6 follow-ups (decisions D-01…D-19 in [OPEN_QUESTIONS](OPEN_QUESTIONS.md#resolved)). PRD updated to match.
- Created the repo, with `CLAUDE.md`, `README.md` and `.gitignore`.
- PR workflow set up: PR template and agent definitions (`pr-reviewer`, `software-architect`) in `.claude/agents/`.
- Drafted [PRD](product/PRD.md), [ASSUMPTIONS](ASSUMPTIONS.md), [OPEN_QUESTIONS](OPEN_QUESTIONS.md) and [ROADMAP](ROADMAP.md).

## In progress
- Phase 4: API design (`docs/api/`, ADR-005 amendments such as the required `Idempotency-Key`, D-33).

## Waiting on
- Phase 3 + 4 (LLD and API design) review, then the owner's API gate 🔒 (ROADMAP: Phases 3 and 4 share one gate).
- Optional, not blocking: Q-08 (email provider, by deployment), Q-14 (Maven or Gradle, by Phase 6), Q-01 (name).
- Not blocking Phases 3–5, but blocking the Phase 6 dependency gate: Q-L6 (CSV parser) and Q-L7 (UUIDv7 generator).

## Blockers
None.

## Recent decisions
See D-01…D-40. Phase 3 (LLD answers, 2026-12-16): end-of-transaction rule for in-transaction listeners (D-35); `55P03` returns 503 and the SPA retries (D-36); `CANCELLED` weddings are read-only like `ARCHIVED` (D-37); a moved plus-one becomes `MANUAL` (D-38); account deletion blocked while the user is the last owner of someone else's wedding (D-39); DB deltas Δ1/Δ3 for V3–V5 (D-40). Phase 2 (accepted 2026-12-16, ADR-007…009): schema per module; composite `(wedding_id, id)` FKs plus one household-level RSVP FK (D-32); RLS in slice 7.6 with a BYPASSRLS migration role only; READ COMMITTED with one global lock order (D-29); required `Idempotency-Key` on send/import (D-33). Most important: couples first; international and English-first; BFF + Keycloak; RLS switched on after the first slice; code-first OpenAPI. Accepted in Phase 1 (ADR-001…006, 2026-12-16): modular monolith with workspace merged into `identity` and RSVP merged into `invitation`; tokens rendered into emails only at send time; `version` field (409) for optimistic concurrency; single-VM demo hosting.

## Database migration status
No database exists. No migrations have been written.

## Technical debt / known issues
None (no code).

## Next recommended action
Finish Phase 4 (API design), then the combined Phase 3+4 review and the owner's API gate.

## Git
GitHub: `Stava06/wedding-flow` (private). All work goes through branches and PRs, reviewed by the `pr-reviewer` agent. The orchestrator squash-merges reviewed docs-only planning PRs; the owner merges everything else (code, config, agent rules). Merged by the orchestrator so far: PR #4 (on the owner's explicit instruction), PR #7, PR #8. See `CLAUDE.md` → Git and PR workflow.
