# ADR-007 — Schema organization: one PostgreSQL schema per module

| | |
|---|---|
| Status | **Accepted** (2026-12-16, Phase 2 initial-schema gate approved by the owner) |
| Deciders | Product owner (approval), database architect (proposal) |
| Related | CLAUDE.md ("a schema per module"), HLD §4–5 and §13.1, ADR-001, ADR-003, D-20; [DATABASE_DESIGN §2](../database/DATABASE_DESIGN.md#2-schema-per-module-layout) |

## Context
The backend is a Spring Modulith monolith with 8 business modules (HLD §4). Module boundaries are enforced in Java (`ApplicationModules.verify()`, ArchUnit), and the rule is that no module touches another module's tables (CLAUDE.md, HLD §5). CLAUDE.md and HLD §13.1 already state "a schema per module" as the target; this ADR records the decision with its alternatives so the Phase 2 gate approves it explicitly. D-20 allows a narrow set of cross-module FKs.

## Problem
How should the tables of one database be grouped so that module ownership is visible and enforceable, while keeping cross-module FKs (D-20), a single Flyway history, Hibernate validation and RLS simple?

## Alternatives
| Option | For | Against |
|---|---|---|
| **A. One schema per module** (`identity`, `wedding`, `guest`, `invitation`, `seating`, `notification`, `audit`) + `platform` for framework tables | Ownership visible in every query and in `\dt`; per-schema `USAGE` grants make an ArchUnit rule ("module X only names schema X") easy to check against SQL; mirrors a future extraction (a schema moves to its own database); module-scoped catalog tests | Every entity needs `@Table(schema = …)`; cross-schema FKs are still possible, so the boundary is a convention plus tests, not a wall; more `GRANT USAGE` lines |
| B. One schema (`public` or `app`) with table-name prefixes (`guest_household`) | Simplest DDL; nothing to configure | Ownership only by naming convention; no schema-level grants; prefixes are easy to get wrong; harder to extract a module later |
| C. One schema per module **and one DB role per module** (each module connects with its own credentials and can only see its schema) | A real DB-enforced wall between modules | One pool per module (8+ pools) on a 10-connection budget (MIGRATIONS §5.5); cross-module in-transaction events (GST-9, INV-1) would span connections, breaking atomicity; D-20's FK checks still cross. Over-engineering for a monolith |
| D. Separate databases per module | Strongest separation | Loses local transactions and FKs; contradicts ADR-001 |

## Decision
**Option A.** One schema per module that owns tables, plus `platform` for Flyway's history, Spring Session, the Modulith event registry, the API idempotency store and shared DB functions (`platform.ctx_*`). `dashboard` owns no schema. `public` is unused (privileges revoked). Keycloak keeps its own database. All schemas are owned by `wf_owner` and live in one Flyway history (ADR-008).

Rules that come with it:
1. A module's SQL (JPA mappings, `JdbcClient` queries, migrations in its folder) references only its own schema, plus `platform.ctx_*`. An ArchUnit/text check scans `@Table(schema=…)` and SQL strings for foreign schema names.
2. The only DB-level cross-schema references are the D-20 FKs and the FK checks PostgreSQL runs for them. Each one points down the module DAG ([DATABASE_DESIGN §2](../database/DATABASE_DESIGN.md#2-schema-per-module-layout)).
3. `notification` and `audit` have **no** FK to `wedding` (D-20 for `audit`; decided for `notification` in DATABASE_DESIGN §4.7, HLD §13.11).

## Rationale
Option A gives the visibility and tooling hooks of real separation at almost no cost, and keeps the things a monolith is for (local transactions across modules, in-transaction events, FKs where D-20 allows them). Option C's DB-enforced wall is tempting, but it breaks GST-9/INV-1 atomicity and multiplies connection pools on a small VM.

## Consequences
- `@Table(schema = "guest", name = "guest")` on every entity; Hibernate `validate` checks each schema.
- Flyway is configured with the full schema list; its history lives in `platform` (MIGRATIONS §2).
- A future service extraction moves one schema (and its D-20 FKs become references validated by events).

## Risks
- Developers may write cross-schema joins "just for a report". Mitigation: the ArchUnit/SQL check and review. Reporting goes through module query APIs (`dashboard`, HLD §4.2).
- Spring Session and Modulith table locations need configuration (`setTableName("platform.spring_session")`, `spring.modulith.events.jdbc.schema=platform`). Whether Spring Session accepts a schema-qualified name isn't documented: a Phase 6 spike item, with `search_path` as the fallback.

## Status
Accepted — Phase 2 initial-schema gate approved by the owner on 2026-12-16 (with decisions D-26…D-34).
