# WeddingFlow — Instructions for Claude

WeddingFlow is a multi-tenant SaaS for planning and running weddings. It is a portfolio project built to production standards, and could become a product later. Engineering quality matters more than the number of features.

## Communication
- Reply to the user in **English**. (The original master brief said Hebrew; the user overrode it.)
- Write all code, comments, docs, commit messages, file names and schemas in English.
- Explain important decisions with their alternatives and trade-offs. The user is a senior Java/Spring/React engineer, so don't over-simplify.

## Current state
- Read `docs/PROJECT_STATUS.md` first in every session, then `docs/OPEN_QUESTIONS.md` and `docs/ASSUMPTIONS.md`.
- Phases 0–1 are approved; Phase 2 (database design) is in progress. **No application code exists yet**, and none may be written until the planning gates in `docs/ROADMAP.md` are approved.

## Approval gates (ask before you)
- Finalize MVP scope, an architecture decision, or the initial database design.
- Move from planning to implementation, or change the core stack.
- Add a major dependency or any paid service; provision cloud resources; deploy publicly.
- Install system tools (JDK, Docker runtime, etc.).
- Make a destructive DB change, delete Docker volumes, or touch production data.
- Merge a **code** PR, push to `main`, or rewrite git history. (Committing and pushing to feature branches, opening PRs, and merging docs-only planning PRs after a READY TO MERGE review are authorized; see the PR workflow below.)

## Architecture rules (target; details in docs once written)
- A Spring Boot **modular monolith** (Spring Modulith). Packages are organized by feature: `com.weddingflow.<module>`. Internals go under `internal/`.
- Modules talk to each other only through public interfaces (sync) or domain events (async). Never use another module's repositories or tables directly. No cycles. Enforce this with Modulith verification and ArchUnit tests.
- One PostgreSQL database per environment, with a schema per module and shared-table multi-tenancy.
- The tenant key on wedding-owned tables is `wedding_id`. Use composite FKs `(wedding_id, id)` to block cross-wedding references. Always derive tenant context from authenticated membership; never trust IDs sent by the client.
- **Flyway is the only way the schema changes.** Hibernate uses `ddl-auto: validate`; `open-in-view: false`. Never edit an applied migration. Never run `flyway clean` against shared environments.
- JPA entities never appear in API responses. Money is `NUMERIC` + `BigDecimal` + a currency code. Timestamps are `TIMESTAMPTZ`. Enums are stored as strings.
- The API is REST under `/api/v1`, code-first via springdoc. `contracts/openapi.yaml` is committed, and CI fails on drift. Errors use RFC 9457 Problem Details.
- Web auth: Keycloak (OIDC) + a BFF session cookie (HttpOnly). Bearer JWT is reserved for the future mobile app.

## Security and data
- Never commit secrets, `.env`, DB dumps or real personal data. Use synthetic data only.
- Never log tokens, credentials or PII payloads. Hash invitation tokens at rest.
- Authorization is always enforced on the backend.

## Git and PR workflow (decided 2026-12-15)
- GitHub repo: `Stava06/wedding-flow` (private for now, public before portfolio use).
- **Nobody commits to `main` directly.** Every task runs on its own branch, `<type>/<short-topic>` (for example, `docs/phase-1-hld` or `feat/guest-import`), and ends as a pull request into `main`.
- One agent works on one task, in its own git worktree, on its own branch. Agents never edit files owned by another open PR. Flyway version numbers are assigned by the orchestrator.
- Commits use Conventional Commits (`docs:`, `feat:`, `fix:`, `test:`, `chore:`, `refactor:`), are small and logical, and end with the Co-Authored-By line from the session.
- Fill in `.github/pull_request_template.md` for every PR.
- After a PR is opened, the **`pr-reviewer` agent** (`.claude/agents/pr-reviewer.md`) reviews it and posts a review. It can't approve, because the PRs come from the owner's own account. Its verdict is in the review body: `READY TO MERGE` or `CHANGES REQUESTED`.
- The author agent fixes requested changes on the same branch, and the reviewer re-reviews.
- **Merging (owner decision, 2026-12-16):**
  - **Docs-only planning PRs** (no code, no migrations, no config or CI changes; only `docs/`, `README.md`, `CLAUDE.md`, `.claude/agents/`, `.github/pull_request_template.md`, `.gitignore`) may be merged by the orchestrator once the `pr-reviewer` verdict on the **latest commit** is `READY TO MERGE`. Always use **squash merge** (`gh pr merge <n> --squash --delete-branch`). Tell the owner afterwards.
  - **All other PRs** (code, migrations, build, CI, infrastructure, dependencies) are merged **only by the owner**.
  - **Merging is not gate approval.** Phase gates (MVP scope, architecture, initial DB schema, moving to implementation, tool installs, paid services, deployment) still require the owner's explicit answer, even when the PR that records them has merged.
  - Author and reviewer agents never merge. Nobody force-pushes or rewrites `main`.

## Process
- Work in vertical slices: migration → domain → API → UI → tests → docs.
- A feature isn't done until its acceptance criteria pass and the tests actually ran (see `docs/product/PRD.md` §9 and the Definition of Done in `docs/ROADMAP.md`).
- Don't claim something works, or that tests ran, unless it was verified.
- Update `docs/PROJECT_STATUS.md` at the end of every meaningful session.

## Key documents
- Product: `docs/product/PRD.md`
- Plan and status: `docs/ROADMAP.md`, `docs/PROJECT_STATUS.md`
- Decisions not yet validated: `docs/ASSUMPTIONS.md`; unresolved items: `docs/OPEN_QUESTIONS.md`
- Architecture/DB/API/security docs and ADRs: created in Phases 1–4 under `docs/` (planned file list in `docs/ROADMAP.md`).
