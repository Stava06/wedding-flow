# ADR-002 — Technology stack and versions

| | |
|---|---|
| Status | **Accepted** (2026-12-16, Phase 1 gate approved by the owner) |
| Related | [ADR-001](ADR-001-architecture-style.md), [ADR-006](ADR-006-hosted-demo-topology.md), CLAUDE.md "Architecture rules" |

## Context
The core stack was fixed in Phase 0: Java/Spring Boot/Spring Modulith, PostgreSQL, Keycloak (D-08), React. This ADR pins **versions** on verified, currently supported releases, and records the compatibility constraints between them. Nothing is installed or added by this ADR. Phase 6 adds the dependencies after the gate.

## Problem
Choose versions that are GA, supported for the life of the MVP (about 12 months), and compatible with each other, especially Boot ↔ Modulith ↔ springdoc ↔ Hibernate, and Keycloak ↔ PostgreSQL.

## Verified versions (checked 2026-12-16)

Sources were checked on 2026-12-16 on Maven Central metadata and POMs, npm registry, GitHub releases API, Docker Hub / quay.io tag APIs, and vendor documentation. "(BOM)" means the version is managed by `spring-boot-dependencies:4.2.0`. **Spring Modulith is not** in that BOM: import `org.springframework.modulith:spring-modulith-bom:2.2.0` separately.

| Component | Version | Notes | Source (checked 2026-12-16) |
|---|---|---|---|
| Java | **25 LTS** (Temurin 25.0.5.1+2, 2026-11-18) | JDK 27 is GA but not LTS; JDK 26 is EOL. Temurin 25 is supported to 2033-09 | https://api.github.com/repos/adoptium/temurin25-binaries/releases ; https://jdk.java.net/ ; https://endoflife.date/eclipse-temurin (secondary) |
| Spring Boot | **4.2.0** (2026-11-19) | Java 17–27, Framework 7.1. OSS support to **2027-12-31**. Boot 4.0 OSS support ends **2026-12-31**; 4.1 ends 2027-07-31 | https://repo1.maven.org/maven2/org/springframework/boot/spring-boot/maven-metadata.xml ; https://docs.spring.io/spring-boot/system-requirements.html ; https://api.spring.io/projects/spring-boot/generations |
| Spring Framework | 7.1.0 (BOM) | | spring-boot-dependencies-4.2.0.pom |
| Spring Security | 7.2.0 (BOM) | | same POM |
| Spring Session JDBC | 4.2.0 (BOM) | Session store (HLD §7.2) | same POM |
| Jackson | 3.1.8 (BOM) | Boot 4 is on Jackson 3. Event serialization and Problem Details use it | same POM |
| Spring Modulith | **2.2.0** (2026-11-19), via its own `spring-modulith-bom` 2.2.0 (not managed by the Boot BOM) | Built against Boot 4.2.0. JDBC event publication registry; `@ApplicationModuleListener`; completion modes `UPDATE`/`DELETE`/`ARCHIVE`; statuses incl. `FAILED`, `ABANDONED` (new in 2.2); `FailedEventPublications`; externalization via `@Externalized` | https://repo1.maven.org/maven2/org/springframework/modulith/spring-modulith-core/maven-metadata.xml ; https://docs.spring.io/spring-modulith/reference/events.html |
| Hibernate ORM | 7.4.15.Final (BOM) | Hibernate 8 is only a CR. Don't override | spring-boot-dependencies-4.2.0.pom ; https://api.github.com/repos/hibernate/hibernate-orm/releases |
| Flyway | 12.11.0 (BOM) + `flyway-database-postgresql` | The latest Flyway release is 13.14.0 (2026-12-10). Keep the BOM version unless there's a concrete reason to override it. PostgreSQL needs the separate database module | same POM ; https://documentation.red-gate.com/fd/postgresql-database-277579325.html |
| PostgreSQL JDBC | 42.7.14 (BOM) | | same POM |
| springdoc-openapi | **3.3.0** (2026-12-12) | The 3.x line targets Boot 4 (its parent POM is Boot 4.2.0). Build-time spec generation: `springdoc-openapi-maven-plugin` 1.6 | https://repo1.maven.org/maven2/org/springdoc/springdoc-openapi/3.3.0/springdoc-openapi-3.3.0.pom ; https://springdoc.org |
| PostgreSQL | **18** (`postgres:18-alpine`, currently 18.7) | **Not 19**, even though 19.0 is GA (2026-11-19): Keycloak 26.8 lists PostgreSQL 14–18 as supported, and both databases share one server (ADR-006). PG 18 is supported to 2030-11 | https://www.postgresql.org/support/versioning/ ; https://hub.docker.com/_/postgres (tags API) ; https://www.keycloak.org/server/db |
| Keycloak | **26.8.3** (2026-12-15), `quay.io/keycloak/keycloak:26.8.3` | Sizing: about 1,250 MB RAM base per instance; heap defaults to 70% of the container limit plus about 300 MB non-heap; 1 vCPU per about 15 password logins/s | https://api.github.com/repos/keycloak/keycloak/releases ; https://www.keycloak.org/high-availability/single-cluster/concepts-memory-and-cpu-sizing |
| Node.js | **26.x Active LTS** (26.15.0) | LTS since 2026-10-28; EOL 2029-04-30. Node 24 is in maintenance | https://nodejs.org/dist/index.json ; https://endoflife.date/nodejs (schedule, secondary) |
| Package manager | pnpm (installed locally: 9) | Version pinned in `packageManager` in Phase 6 | — |
| React | **19.3.1** | | https://registry.npmjs.org/react |
| Vite | **8.4.4** | Major 8: check migration notes against older tutorials | https://registry.npmjs.org/vite |
| Tailwind CSS | **4.3.5** | | https://registry.npmjs.org/tailwindcss |
| TanStack Query | **5.108.7** (v5) | | https://registry.npmjs.org/@tanstack/react-query |
| Router | React Router **8.5.4** (proposed) or TanStack Router 1.171.0 | Final pick in Phase 6. Either works with a BFF; React Router has the larger community. **Phase 6 choice made: React Router 8** (D-64, 2026-12-17; 8.5.5 pinned in `web/`) | https://registry.npmjs.org/react-router ; https://registry.npmjs.org/@tanstack/react-router |
| JUnit | 6.1.3 (BOM) | | same POM |
| Testcontainers (Java) | 2.0.5 (BOM) | 2.x renamed its modules with a `testcontainers-` prefix: use `org.testcontainers:testcontainers-postgresql` and `testcontainers-junit-jupiter`. The 1.x names, such as `org.testcontainers:postgresql`, don't exist at 2.0.5 | same POM ; https://repo1.maven.org/maven2/org/testcontainers/testcontainers-postgresql/2.0.5/ (200) vs …/org/testcontainers/postgresql/2.0.5/ (404) |
| ArchUnit | 1.5.1 | | Maven Central |
| Playwright | 1.66.0 | E2E (PRD §8.2) | https://registry.npmjs.org/@playwright/test |
| Vitest | 5.1.2 | Frontend unit tests | https://registry.npmjs.org/vitest |
| Spring Boot Mail | `spring-boot-starter-mail` (BOM) | SMTP `EmailTransport` of `notification` (NTF-1): Mailpit locally, a provider over SMTP for the demo. **Added in Phase 6 (D-69, 2026-12-17)** | spring-boot-dependencies-4.2.0.pom |
| Mailpit | v1.35.1 | Local SMTP sink (NTF-1) | https://api.github.com/repos/axllent/mailpit/releases |
| Reverse proxy | **Caddy 2.11.9** (2026-11-05) | Redacts `Authorization`/`Cookie` in access logs by default (HLD §9.2) | https://api.github.com/repos/caddyserver/caddy/releases/latest ; https://caddyserver.com/docs/caddyfile/directives/log |
| Anthropic Java SDK | **3.25.0** (`com.anthropic:anthropic-java`, pinned in `backend/pom.xml`) | The AI seating suggestion (SEAT-18, **added 2026-12-21, D-101**: the owner's answer "AI + rule checker (Recommended)" is also the dependency and paid-service gate). Used only behind the `SeatingAdvisor` port; the feature is off without `ANTHROPIC_API_KEY`. It brings Jackson 2 (2.21.x, beside Boot's Jackson 3; separate packages, no conflict), OkHttp 4.12 and the Kotlin stdlib at runtime | https://repo1.maven.org/maven2/com/anthropic/anthropic-java/ |
| Ollama (optional local runtime) | none (not a dependency) | **Added 2026-12-21, D-113**: an optional developer runtime for the AI seating suggestion, so local runs don't spend Claude API tokens. Selected by `weddingflow.seating.ai.provider: ollama`; the backend calls Ollama's HTTP API (`POST /api/chat`) with Spring's own `RestClient` and Jackson, so **no library is added** and nothing in the build, the tests or CI needs Ollama. The developer installs and runs it themselves (default model `qwen3:8b`); the hosted demo and production use Claude or `off` | https://github.com/ollama/ollama/blob/main/docs/api.md |

## Alternatives considered
| Choice | Alternative | Why not |
|---|---|---|
| Boot 4.2 | Boot 3.5 (more tutorials, Jackson 2) | OSS support ended 2026-06-30 |
| Boot 4.2 | Boot 4.0 / 4.1 | 4.0 OSS support ends in two weeks; 4.1 ends 2027-07-31, before the MVP is likely to be finished |
| Java 25 LTS | Java 27 | Non-LTS. Six-month upgrade treadmill for no MVP benefit |
| PostgreSQL 18 | PostgreSQL 19 | Not yet listed by Keycloak 26.8. The app alone could use 19, but running two servers costs memory on the demo VM. Revisit when Keycloak lists 19 |
| Maven (wrapper) | Gradle | Either works. Maven is proposed for its declarative build and the springdoc Maven plugin for the drift check (ADR-005). Low stakes; the owner may prefer Gradle (Q-14) |
| Spring MVC + virtual threads | WebFlux | Blocking JDBC/JPA everywhere. Virtual threads (`spring.threads.virtual.enabled`) give cheap concurrency without reactive complexity. Watch for pinning in libraries that use `synchronized` |
| JPA (Hibernate) + `JdbcClient` for aggregates | jOOQ | jOOQ is excellent for the dashboard SQL but is another major dependency. Start with JPA for aggregates and `JdbcClient` for reporting queries |

## Decision
Adopt the versions in the table. Use the Spring Boot 4.2 BOM for everything it manages and don't override managed versions without an ADR note. Use Java 25 LTS and PostgreSQL 18. Re-verify patch versions at the start of Phase 6, since only majors and minors are binding here.

## Rationale
The newest generation of Boot and Modulith gives the longest free support window (to the end of 2027) and the newest Modulith event features (failure states, abandonment). LTS Java and the newest PostgreSQL that Keycloak supports minimize forced upgrades during the MVP.

## Consequences
- Jackson 3 and Boot 4 are recent. Some blog-level guidance (Boot 3 era) will be outdated, and some third-party starters may lag. Phase 6 begins with a spike that compiles Boot 4.2 + Modulith 2.2 + springdoc 3.3 + Testcontainers 2 together.
- Boot 4.2's OSS support ends 2027-12-31, so an upgrade to the next Boot generation will be needed during 2027.
- Library choices that are *not* made here (rate limiter, CSV parser, i18n library, UI component kit) are Phase 6 decisions, each needing approval as a dependency.

## Risks
- **Unverified items:** Node's schedule dates come from endoflife.date, not nodejs.org. The springdoc ↔ Boot 4 pairing is inferred from springdoc's parent POM, not from a published matrix.
- **Keycloak ↔ PG 18:** Keycloak lists 18 as supported. The demo should still pin exact image tags, never `latest`.

## Status
Accepted — Phase 1 architecture gate approved by the owner on 2026-12-16 (with decisions D-20…D-25).
