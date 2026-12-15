# WeddingFlow

> **Status: Phase 0, Discovery.** This repository has planning documents only. There is no application code yet.

WeddingFlow is a multi-tenant SaaS platform for planning and running weddings. Couples can manage their guest list, send household invitations, collect RSVPs from guests without accounts, and build a seating plan, all from one place.

It is also a portfolio project focused on engineering depth:
- strict tenant isolation, enforced in the application and in PostgreSQL;
- concurrency-safe seating;
- secure tokenized guest access;
- reliable domain events;
- later, a seating optimization engine.

## Planned stack (pending Phase 1 approval)
- **Backend:** Java 25, Spring Boot, Spring Modulith (modular monolith), Spring Security, Spring Data JPA, Flyway, PostgreSQL
- **Web:** React, TypeScript, Vite, Tailwind, shadcn/ui, TanStack Query
- **Identity:** Keycloak (OIDC), with a BFF session for the web app
- **Tooling:** Testcontainers, ArchUnit, Playwright, Docker Compose, GitHub Actions

## Documentation
- [Product Requirements (PRD)](docs/product/PRD.md)
- [Roadmap](docs/ROADMAP.md)
- [Project status](docs/PROJECT_STATUS.md)
- [Assumptions](docs/ASSUMPTIONS.md) · [Open questions](docs/OPEN_QUESTIONS.md)

Setup instructions will be added in Phase 6, once the project foundation exists.
