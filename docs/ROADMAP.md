# Roadmap

Each phase ends with an **approval gate** (🔒). No phase starts before the previous gate is approved, unless the phases are marked as overlapping.

| Phase | Name | Key deliverables | Gate | Status |
|---|---|---|---|---|
| 0 | Discovery | PRD, assumptions, open questions, roadmap, CLAUDE.md | 🔒 MVP scope | ✅ Approved 2026-12-15 |
| 1 | High-level architecture | [`architecture/HLD.md`](architecture/HLD.md) (C4 diagrams, module map, dependency graph, event catalog v0); ADR-001 style · 002 stack · 003 tenancy · 004 auth · 005 API · 006 hosting/cost | 🔒 Architecture | ✅ Approved 2026-12-16 (ADR-001…006 Accepted; D-20…D-25) |
| 2 | Database design | `database/` docs; ERD for the MVP; independent security review | 🔒 Initial schema | ✅ Approved 2026-12-16 (ADR-007…009 Accepted; D-26…D-34) |
| 3 | Low-level design | `architecture/LLD.md`: domain models, module APIs, state machines, sequence diagrams for critical flows | — | Done (PR #8; gate approved 2026-12-16) |
| 4 | API design | `api/API.md`, authorization matrix, Problem Details catalog, draft OpenAPI | 🔒 API (combined with 3) | Done (PR #10; gate approved 2026-12-16) |
| 5 | UX | Information architecture, wireframes (couple portal, RSVP page, seating), design tokens, RTL rules | — | Done (PR #14) |
| 6 | Foundation | Monorepo, Spring Boot 4.2 + Modulith 2.2 on Java 25 (ADR-002), React app, Docker Compose (Postgres 18, Keycloak, Mailpit), Flyway V1, Testcontainers, CI incl. Modulith verify + OpenAPI drift check | 🔒 Tool installs; move to implementation | In progress (started 2026-12-16 on the owner's instruction). Done: Compose stack (PR #15), backend scaffold (PR #18, #19), CI (PR #20–#23), web scaffold (PR #24). Remaining Phase 6 items include the D-65 management port |
| 7 | MVP slices | 7.1 identity and workspace → 7.2 wedding → 7.3 guests and households + CSV → 7.4 invitations → 7.5 public RSVP → 7.6 RLS switched on → 7.7 dashboard → 7.8 manual seating → 7.9 email notifications | Demo per slice | In progress. 7.1 done (PR #25 backend, PR #29 web). 7.2 underway: audit V3 (PR #26), notification V4 (PR #30) and its V5 follow-up (PR #33) merged; wedding V6 in PR #31; the 7.2 frontend is next |
| 8 | Seating engine | Constraints, greedy baseline, CP-SAT, async jobs, plan versions, benchmarks | 🔒 Solver dependency | Partly pulled forward (2026-12-21, D-101…D-104): the AI seating suggestion delivers the first part with an LLM (Claude) instead of CP-SAT: hard constraints (keep together/apart, pins), a rule checker with a greedy repair pass, and an async suggestion job. Soft-constraint scoring, CP-SAT, plan versions and benchmarks remain |
| 9 | More modules | Vendors, budget, tasks and timeline, documents, planner workspaces | Per module | Not started |
| 10 | Production readiness | Security hardening, performance, backups and restore test, hosting, observability | 🔒 Public deploy | Not started |
| 11 | Mobile | Expo app reusing the API client | 🔒 | Not started |

Phases 3, 4 and 5 may overlap once Phase 2 is approved.

## Planned document set (consolidated, decision D-13)
```
docs/
  PROJECT_STATUS.md  ROADMAP.md  ASSUMPTIONS.md  OPEN_QUESTIONS.md
  product/PRD.md
  architecture/HLD.md  architecture/LLD.md
  database/DATABASE_DESIGN.md        # architecture, ERD, schema, table ownership, indexes
  database/TENANCY_AND_SECURITY.md   # isolation, composite FKs, RLS, roles
  database/CONCURRENCY.md            # transactions, locking, idempotency
  database/MIGRATIONS_AND_ENVIRONMENTS.md
  database/OPERATIONS.md             # backups, retention, seed data, hosting
  api/API.md
  security/THREAT_MODEL.md           # including the authorization matrix and privacy
  testing/TEST_STRATEGY.md
  deployment/LOCAL_DEVELOPMENT.md
  adr/ADR-NNN-*.md
```

## Definition of Done (each feature)
Requirements and acceptance criteria met · module boundaries respected · migrations versioned · DB constraints in place · authorization enforced · tenant isolation tested · concurrency risks addressed · tests run and passing · OpenAPI contract updated · docs and status updated · limitations documented.
