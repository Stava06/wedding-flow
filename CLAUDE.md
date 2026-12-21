# WeddingFlow — Instructions for Claude

WeddingFlow is a multi-tenant SaaS for planning and running weddings. It is a portfolio project built to production standards, and could become a product later. Engineering quality matters more than the number of features.

## Communication
- Reply to the user in **English**. (The original master brief said Hebrew; the user overrode it.)
- Write all code, comments, docs, commit messages, file names and schemas in English.
- Explain important decisions with their alternatives and trade-offs. The user is a senior Java/Spring/React engineer, so don't over-simplify.

## Current state
- Read `docs/PROJECT_STATUS.md` first in every session, then `docs/OPEN_QUESTIONS.md` and `docs/ASSUMPTIONS.md`.
- Planning is complete: Phases 0–4 are approved (the combined Phase 3+4 gate on 2026-12-16) and Phase 5 (UX) is done. **Phase 6 (Foundation) is in progress**: the owner approved moving to implementation on 2026-12-16. Code PRs are owner-merged; follow the dependency decisions D-48…D-51 and ask before adding any other major dependency.

## Approval gates (ask before you)
- Finalize MVP scope, an architecture decision, or the initial database design.
- Move from planning to implementation, or change the core stack.
- Add a major dependency or any paid service; provision cloud resources; deploy publicly.
- Install system tools (JDK, Docker runtime, etc.).
- Make a destructive DB change, delete Docker volumes, or touch production data.
- Merge any PR other than a docs-only planning PR (defined in the PR workflow below), push to `main`, or rewrite git history. (Committing and pushing to feature branches and opening PRs are authorized.)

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
- **Reviews (D-82, 2026-12-18).** The **Claude PR Review GitHub Action** (`.github/workflows/claude-review.yml`) runs the `pr-reviewer` instructions (`.claude/agents/pr-reviewer.md`, the single source of the review rules) on the owner's Claude subscription and posts one review as **`claude[bot]`**. The local **`pr-reviewer` agent** stays for deep checks the Action can't do (running the stack, reproducing races, docs-only PRs it skips, and PRs that change `claude-review.yml`, which the Action always skips); it posts from the owner's account. Neither approves: reviews use the COMMENT event, and the verdict is the review body's first line, `## Verdict: READY TO MERGE` or `## Verdict: CHANGES REQUESTED`.
- **Review cost policy (owner, 2026-12-18).** Subscription usage is limited, so the Action runs automatically only when a non-draft PR into `main` is **opened, reopened or marked ready for review**, not on every push, and skips PRs whose every changed path is Markdown under `docs/` or at the root (a PR that changes `CLAUDE.md` is always reviewed). A **re-review after fixes is on demand**: add the `claude-review` label to the PR (the job removes it again) or run the workflow by hand with the PR number. A review is capped at about 30 turns and 20 minutes, starts from the diff and reads only the docs it needs. The model is the `CLAUDE_MODEL` env variable in the workflow (`claude-opus-5-5`).
- The author agent fixes requested changes on the same branch, then the orchestrator asks for a re-review (the `claude-review` label, or the local agent).
- **Merging (owner decision, 2026-12-16):**
  - The **orchestrator** is the main Claude session that coordinates the agents. Author and reviewer agents are never the orchestrator.
  - A **docs-only planning PR** is one where **every** added, changed, deleted or renamed path is `README.md`, `.github/pull_request_template.md`, or a Markdown file or image (`.md`, `.png`, `.svg`) under `docs/`.
  - The orchestrator may squash-merge a docs-only planning PR (`gh pr merge <n> --squash --delete-branch`; the merged PR's own head branch is the only branch it may delete) when **all** of these hold:
    1. The most recent `pr-reviewer` **review** (not an issue comment), meaning the most recent review from either `claude[bot]` (the Action) or the local `pr-reviewer` agent, is on the PR's current head commit (`commit.oid == headRefOid`), and its first line is `## Verdict: READY TO MERGE`.
    2. The PR isn't a draft, is mergeable, and any CI checks pass.
    3. If the PR records owner decisions (new D-xx entries, confirmed assumptions, ADR or gate status changes), its body quotes the owner's answers verbatim.
    Tell the owner after every such merge, and record the PR number in `docs/PROJECT_STATUS.md`.
  - **CI PRs (owner decision, 2026-12-16: "all ci PR's can be approved by the reviewer agent").** A CI PR is one where **every** changed path is under `.github/workflows/` or `.github/scripts/`, or is a Markdown file under `docs/` or `README.md`/`backend/README.md`/`web/README.md` that documents the CI change. The orchestrator may squash-merge it under the same conditions 1–2 as a docs-only planning PR, and only when the PR also:
    1. keeps every workflow's token at `permissions: contents: read` (no write scopes, no `id-token`);
    2. adds no `pull_request_target`, `workflow_run` or self-hosted runner, and uses no `secrets.*` other than `GITHUB_TOKEN`;
    3. pins every third-party action to a full commit SHA that the reviewer verified against its tag, and adds no deploy, publish or release step;
    4. changes no other path (code, migrations, `contracts/`, `CLAUDE.md`, `.claude/**`, `.gitignore`, `CODEOWNERS` or other `.github/**` files).
    If any of these doesn't hold, the owner merges it. Tell the owner after every such merge.
    **Exception, `claude-review.yml` only (D-82):** that workflow may use `secrets.CLAUDE_CODE_OAUTH_TOKEN` and the job permissions `pull-requests: write`, `checks: read` and `id-token: write` (for the Claude GitHub App token). Conditions 1–2 apply to every other workflow. Any PR that adds or changes `claude-review.yml` is merged only by the owner.
  - **Design-only PRs (owner decision, 2026-12-22: "for design only PR's - you can merge by your own after review").** A design-only PR is one where **every** changed path is visual front-end presentation:
    - web styles, design tokens, fonts and images;
    - component and page markup and classes, and motion;
    - their web tests and snapshots;
    - the `web/src/i18n/*.json` strings for the changed UI;
    - Markdown under `docs/ux/`.
    It must not change API calls, data flow or app behaviour. The orchestrator may squash-merge it under the same conditions 1–2 as a docs-only planning PR. If it touches backend code, migrations, `contracts/`, `web/package.json` or the lockfile, CI, `infra/` (CSP or Caddy), `CLAUDE.md`, `.claude/**` or `.gitignore`, the owner merges it. Tell the owner after every such merge.
  - **Every other PR** is merged **only by the owner**. That includes code, migrations, build, infrastructure, dependencies, `contracts/`, and any change to `CLAUDE.md`, `.claude/**`, `.gitignore` or `.github/**` other than the PR template and CI PRs as defined above, because these define the agents' rules and permissions or protect secrets.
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
