# WeddingFlow

> **Status:** planning is complete and Phase 6 (Foundation) has started; see [Project status](docs/PROJECT_STATUS.md). The local infrastructure stack exists; the backend and web app are being scaffolded.

WeddingFlow is a multi-tenant SaaS platform for planning and running weddings. Couples can manage their guest list, send household invitations, collect RSVPs from guests without accounts, and build a seating plan, all from one place.

It is also a portfolio project focused on engineering depth:
- strict tenant isolation, enforced in the application and in PostgreSQL;
- concurrency-safe seating;
- secure tokenized guest access;
- reliable domain events;
- later, a seating optimization engine.

## Stack (accepted in Phase 1, ADR-002)
- **Backend:** Java 25, Spring Boot, Spring Modulith (modular monolith), Spring Security, Spring Data JPA, Flyway, PostgreSQL
- **Web:** React, TypeScript, Vite, Tailwind, TanStack Query (component library chosen at the Phase 6 dependency gate; the UX design recommends React Aria Components)
- **Identity:** Keycloak (OIDC), with a BFF session for the web app
- **Tooling:** Testcontainers, ArchUnit, Playwright, Docker Compose, GitHub Actions

## Documentation
- [Product Requirements (PRD)](docs/product/PRD.md)
- [Roadmap](docs/ROADMAP.md)
- [Project status](docs/PROJECT_STATUS.md)
- [Assumptions](docs/ASSUMPTIONS.md) · [Open questions](docs/OPEN_QUESTIONS.md)

## Local development

Requirements: Docker with Compose v2 (for example Docker Desktop, or Colima on macOS; Colima shares only your home directory with its VM, so keep the checkout under `$HOME`). The backend, added in a later Phase 6 PR, will need JDK 25; it will ship the Maven wrapper, so no global Maven install is needed.

```sh
cp .env.example .env        # throwaway local-only passwords; .env is git-ignored
docker compose up -d --wait # PostgreSQL 18, Keycloak 26.8, Mailpit
```

| Service | Address | Notes |
|---|---|---|
| PostgreSQL | `127.0.0.1:5432`, database `weddingflow` | Roles `wf_owner` (Flyway, `BYPASSRLS`), `wf_app` (runtime), `wf_readonly` (tools) are created on first start by `backend/src/main/resources/db/bootstrap/` ([design](docs/database/MIGRATIONS_AND_ENVIRONMENTS.md#4-how-roles-are-created)) |
| Keycloak | http://localhost:8180 | Dev mode on its own `keycloak` database; admin credentials from `.env` |
| Mailpit | http://localhost:8025 | Catches all outgoing email (SMTP on `127.0.0.1:1025`) |

Every port binds to `127.0.0.1` only; if you already run PostgreSQL locally on 5432, stop it first. The bootstrap script runs only when the database volume is empty, so changing it doesn't affect an existing volume.
