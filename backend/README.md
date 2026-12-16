# WeddingFlow backend

Spring Boot 4.2 modular monolith (Spring Modulith 2.2) on Java 25, PostgreSQL 18, Flyway.
Design: [HLD §4–§5](../docs/architecture/HLD.md), [LLD §11](../docs/architecture/LLD.md),
[MIGRATIONS_AND_ENVIRONMENTS](../docs/database/MIGRATIONS_AND_ENVIRONMENTS.md),
[TENANCY_AND_SECURITY](../docs/database/TENANCY_AND_SECURITY.md), versions in
[ADR-002](../docs/adr/ADR-002-technology-stack.md).

## Prerequisites
- JDK 25 (Temurin). On macOS: `export JAVA_HOME=$(/usr/libexec/java_home -v 25)`.
- A Docker runtime for the Testcontainers tests (Docker Desktop, Colima, or a Linux Docker daemon).
- No global Maven: use the committed wrapper `./mvnw` (Maven 3.9.16, checksum-pinned in
  `.mvn/wrapper/maven-wrapper.properties`; D-48).

## Build and test
Run from `backend/`:

| Command | What runs |
|---|---|
| `./mvnw -B test` | Unit and architecture tests (`*Test`): Spring Modulith `verify()`, module/dependency declarations, ArchUnit baseline. No Docker needed |
| `./mvnw -B verify` | Everything above plus the Testcontainers tests (`*IT`, Failsafe): clean Flyway migrate, context start with `ddl-auto: validate`, runtime role `wf_app`, V1 catalog checks |
| `./mvnw -B verify -Dit.test=V1CatalogIT` | One integration test class |

The integration tests start **one** `postgres:18.7-alpine` container per JVM, run the same bootstrap
script as Compose (`db/bootstrap/01-roles-and-databases.sh`) with random
per-run passwords, let Flyway migrate as `wf_owner`, and connect the application as `wf_app`.
Testcontainers removes the container when the JVM exits.

### Colima (macOS)
Testcontainers needs the Colima socket and, for its cleanup container (Ryuk), the socket path
*inside* the VM:

```sh
export DOCKER_HOST="unix://$HOME/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
./mvnw -B verify
```

- `TESTCONTAINERS_HOST_OVERRIDE` was **not** needed with Colima 0.10 (VZ, `virtiofs`): mapped
  ports are reachable on `localhost`. If container connections time out, set it to the VM address
  (available when Colima runs with `--network-address`; see `colima status`).
- Nothing is written to `~/.testcontainers.properties`; the environment variables are enough.
- The bootstrap script is *copied* into the container, not bind-mounted, so it works whether or
  not the checkout is under a directory Colima shares.

## Continuous integration
`.github/workflows/ci.yml` runs on every pull request to `main` and every push to `main`:

| Job | What it checks |
|---|---|
| Backend build and tests | Temurin 25, `./mvnw -B verify` on `ubuntu-latest` with the runner's Docker for Testcontainers. `TESTCONTAINERS_REUSE_ENABLE=false` (no reuse in CI, MIGRATIONS §5.2). Surefire and Failsafe reports are uploaded as the `backend-test-reports` artifact when the job fails |
| Migration conventions and immutability | `.github/scripts/check-migrations.sh`. Always: every file is `db/migration/<module>/V<n>__<module>_<what>.sql`, `<module>` is one of `spring.flyway.schemas`, versions are unique, no `R__`/`U__` scripts. On PRs also: a migration that exists at the merge base with `main` may not be modified, renamed or deleted; only added files pass (MIGRATIONS §1 rule 2) |
| Compose file is valid | `docker compose config -q` with `.env.example` copied to `.env` |

Run the migration check locally before pushing (any bash, including macOS's 3.2):

```sh
git fetch origin
.github/scripts/check-migrations.sh origin/main
```

The OpenAPI drift check and the frontend job are added with the code they check.

## Run locally
Start the Compose stack from the repository root (see the root `README.md`), then:

```sh
cd backend
set -a; source ../.env; set +a      # WF_OWNER_PASSWORD, WF_APP_PASSWORD, …
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

On startup Flyway migrates as `wf_owner` (its own connection), then the application serves as
`wf_app` (Hikari pool). Optional: `WF_DB_HOST`/`WF_DB_PORT` (defaults `localhost`/`5432`).
There is no HTTP API yet.

## Layout
- `com.weddingflow.<module>`: one package per module (`identity`, `wedding`, `guest`,
  `invitation`, `seating`, `notification`, `audit`, `dashboard`), plus the shared modules `shared`
  and `platform`. Each `package-info.java` declares `@ApplicationModule(allowedDependencies = …)`
  per HLD §5.1.
- `src/main/resources/db/migration/<module>/V<n>__<module>_<what>.sql`: Flyway migrations, one
  global version sequence; numbers are assigned by the orchestrator (MIGRATIONS §1, §2).
- `db/bootstrap/` (outside `src/main/resources`, so it is not packaged into the jar): superuser bootstrap for roles and databases. Not a Flyway
  location.

## Configuration
| Variable | Used for | Required |
|---|---|---|
| `WF_APP_PASSWORD` | Runtime pool (`wf_app`) | yes |
| `WF_OWNER_PASSWORD` | Flyway (`wf_owner`) | yes, while Flyway runs at startup |
| `WF_DB_HOST`, `WF_DB_PORT` | Database host and port | no (`localhost`, `5432`) |

Values for local development are in the repository's `.env.example`. Never commit `.env`.
