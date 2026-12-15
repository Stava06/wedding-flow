# ADR-001 — Architecture style: modular monolith with Spring Modulith

| | |
|---|---|
| Status | **Accepted** (2026-12-16, Phase 1 gate approved by the owner) |
| Deciders | Product owner (approval), software architect (proposal) |
| Related | [HLD §4–6](../architecture/HLD.md#4-module-map), [ADR-002](ADR-002-technology-stack.md), PRD §6 (Reliability, Maintainability) |

## Context
WeddingFlow is built by one developer working with Claude. It has to show production-grade engineering (PRD §1.3) and run on ≤ $20/month (D-02). The MVP has about 8 cohesive capabilities, and their consistency rules cross capability lines: deleting a guest removes their seat in the same transaction (GST-9); creating a household creates its invitation (INV-1); an RSVP flags a seat (D-15). The roadmap adds a seating optimizer (Phase 8), more modules (Phase 9) and a mobile client (Phase 11).

## Problem
Pick a structure that enforces clear boundaries now, supports atomic cross-capability rules cheaply, fits a single small host, and leaves a believable path to extracting services if that is ever needed.

## Alternatives
| Option | For | Against |
|---|---|---|
| **A. Modular monolith, Spring Modulith** | One deployable, one DB, local transactions for GST-9/INV-1; boundaries checked by `ApplicationModules.verify()`; transactional event publication registry (outbox) built in; module integration tests (`@ApplicationModuleTest`); generated module docs | Boundaries are enforced by tests, not by the network or the build; depends on Modulith's conventions |
| B. Plain layered monolith (controller/service/repository) | Simplest | Boundaries erode; no event outbox; contradicts CLAUDE.md |
| C. Multi-module Maven build (one Maven module per business module) | Compile-time boundaries | Much more build ceremony; cycles are still possible through a shared "api" artifact; Modulith gives most of the benefit with packages alone |
| D. Microservices | Independent deploys and scaling | Distributed transactions for GST-9/INV-1, a broker, per-service DBs, several JVMs that don't fit the budget (Keycloak alone needs about 1.25 GB; ADR-006). Nothing in the requirements needs independent scaling |

## Decision
**Option A.** One Spring Boot application with the 8 business modules in [HLD §4](../architecture/HLD.md#41-proposed-modules) (`identity`, `wedding`, `guest`, `invitation` (including RSVP), `seating`, `notification`, `audit`, `dashboard`) plus the shared modules `shared` and `platform`, all under `com.weddingflow.<module>`, with internals in `internal/`.

Interaction rules:
1. **Synchronous calls** to another module's public API when the caller needs an answer now (authorization, validation inside a transaction).
2. **In-transaction events** (plain `@EventListener`) only where a PRD rule needs atomicity across modules *and* a direct call would create a cycle. There are five of them (HLD §6.2). Adding another needs an ADR amendment.
3. **Durable async events** (`@ApplicationModuleListener` + JDBC event publication registry) for everything that can be eventually consistent. Consumers must be idempotent, preferably by reconciling from the current state.
4. No module reads or writes another module's tables. The one exception, **decided as D-20**: key-only FKs that reference another module's primary key or `(wedding_id, id)` key, `NO ACTION DEFERRABLE INITIALLY DEFERRED`.

Enforcement in CI: Modulith `verify()` (no cycles, no access to `internal`), ArchUnit rules (no entities in API packages, no cross-schema SQL, controllers never return entities), and `@ApplicationModuleTest` per module.

## Rationale
- The atomic cross-capability rules make a single transactional database the cheapest correct choice.
- Modulith's registry gives the transactional-outbox guarantee the PRD asks for ("published durably … failed events visible and can be replayed") without a broker. Modulith 2.2 adds explicit failure states (`FAILED`, `ABANDONED`) and a `FailedEventPublications` API (verified in ADR-002).
- The module boundaries are drawn so that each could become a service later. Durable events can be externalized (`@Externalized`) to Kafka, AMQP or JMS without changing producers.

## Consequences
- Every business change must respect the dependency DAG in HLD §5.1. Some reads need dependency inversion (SPIs such as `GuestFacetProvider`, `EmailContentProvider`) instead of direct calls.
- The dashboard composes per-module aggregate queries instead of one big SQL join.
- One JVM means one failure domain. That is acceptable for a demo with no SLA (PRD §6 Availability).
- The team must learn Modulith idioms (named interfaces, `@ApplicationModuleListener`, event publication completion modes).

## Risks
- **Boundary erosion through in-transaction events** turning into hidden coupling. Mitigation: a fixed list plus the ADR-amendment rule.
- **Cross-module FKs** (D-20) weaken the "own your tables" rule at the DB level. Mitigation: key-only, deferrable to commit, with deletion done by the owning module; `audit` has no FK to `wedding`.
- **Modulith and Boot release coupling:** Modulith 2.2 is built for Boot 4.2, so upgrades must move together.

## Status
Accepted — Phase 1 architecture gate approved by the owner on 2026-12-16 (with decisions D-20…D-25).
