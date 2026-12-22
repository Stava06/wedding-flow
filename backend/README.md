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
| `./mvnw -B verify` | Everything above plus the Testcontainers tests (`*IT`, Failsafe): clean Flyway migrate, context start with `ddl-auto: validate`, runtime role `wf_app`, catalog and grant checks, provisioning, the BFF login/logout flow, the OpenAPI drift check |
| `./mvnw -B verify -Dit.test=CatalogIT` | One integration test class |
| `./mvnw -B verify -Dit.test=OpenApiContractIT -Dopenapi.update=true` | Regenerates `contracts/openapi.yaml` from the code (review the diff, then commit) |

The integration tests start **one** `postgres:18.7-alpine` container per JVM, run the same bootstrap
script as Compose (`db/bootstrap/01-roles-and-databases.sh`) with random
per-run passwords, let Flyway migrate as `wf_owner`, and connect the application as `wf_app`.
Testcontainers removes the container when the JVM exits.

The ITs share one application context on a random port. Its OIDC client points at
`FakeOidcProvider` (test code: an in-JVM HTTP server with Keycloak's endpoint paths that signs ID
and logout tokens and checks the client secret and the PKCE verifier), so the real
authorization-code flow runs without Keycloak. `MeEndpointIT` uses `oidcLogin()` instead.

Because the context is shared, a test must never change its beans' state in a way that later tests
can see. In particular, don't use spring-security-test's `csrf()` (or
`SecurityMockMvcRequestBuilders.formLogin()`/`logout()`, which call it): it replaces the
`CsrfFilter`'s token repository for every later test, which then gets no `__Host-XSRF-TOKEN`
cookie. Send the real double submit instead (the server's cookie echoed in
`X-XSRF-TOKEN` or `_csrf`, as `MeEndpointIT` does). `TestCodeArchitectureTest` enforces this.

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
`.github/workflows/ci.yml` runs on every pull request to `main` and every push to `main`. The
`Detect changes` job (`.github/scripts/ci-changes.sh`) skips job groups a pull request doesn't need;
any path it can't classify runs everything, and pushes to `main` always run everything. The gate job
**CI passed** fails if any job failed or was cancelled, and is the one required status check.

| Job | What it checks |
|---|---|
| Dependency review | Pull requests only: `actions/dependency-review-action` fails when the PR adds or updates a dependency with a known vulnerability of high or critical severity |
| Workflow and script lint | actionlint (checksum-verified release binary) on every workflow, with shellcheck on each workflow `run:` script (not the composite action in `.github/actions/`); shellcheck on `.github/scripts/*.sh` and `infra/backup/*.sh` |
| Backend build and tests | Temurin 25, `./mvnw -B verify` on `ubuntu-latest` with the runner's Docker for Testcontainers. `TESTCONTAINERS_REUSE_ENABLE=false` (no reuse in CI, MIGRATIONS §5.2). Then the OpenAPI drift check: `contracts/openapi.yaml` must equal the springdoc output that `OpenApiContractIT` wrote to `target/openapi/openapi.yaml` (D-12; the IT fails on drift, the step prints the diff). Surefire, Failsafe and OpenAPI outputs are uploaded as the `backend-test-reports` artifact when the job fails |
| Migration conventions and immutability | `.github/scripts/check-migrations.sh`. Always: every file is `db/migration/<module>/V<n>__<module>_<what>.sql`, `<module>` is one of `spring.flyway.schemas`, versions are unique, no `R__`/`U__` scripts. On PRs also: a migration that exists at the merge base with `main` may not be modified, renamed or deleted; only added files pass (MIGRATIONS §1 rule 2) |
| Compose file is valid | `docker compose config -q` with `.env.example` copied to `.env` |
| Stack images build | Builds the `app` and `web` images of the full stack (never pushed), validates the Caddyfile, then runs the backup and restore drill `infra/backup/drill.sh` with the new app image: a throwaway Compose project is migrated, seeded, backed up and restored into a new database that must match the backup exactly ([OPERATIONS §2.4](../docs/database/OPERATIONS.md#24-backups-and-restore-runbook-as-built-phase-10-part-1)) |

Run the migration check locally before pushing (any bash, including macOS's 3.2):

```sh
git fetch origin
.github/scripts/check-migrations.sh origin/main
```

The web jobs are described in [web/README.md](../web/README.md).

## Run locally
To run everything in containers instead (the app image, a separate Flyway `migrate` step, Caddy and
the SPA on http://localhost:8088), see the root README's
[Run the full stack](../README.md#run-the-full-stack). The image is built by `backend/Dockerfile`;
`java … migrate` (the image's command `migrate`) runs only the Flyway migration as `wf_owner` and
exits (`MigrationCommand`, MIGRATIONS §5.3).

For development, start the Compose dependencies from the repository root (see the root `README.md`), then:

```sh
cd backend
set -a; source ../.env; set +a      # WF_OWNER_PASSWORD, WF_APP_PASSWORD, …
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

On startup Flyway migrates as `wf_owner` (its own connection), then the application serves as
`wf_app` (Hikari pool). Optional: `WF_DB_HOST`/`WF_DB_PORT` (defaults `localhost`/`5432`).

Sign in: open `http://localhost:8080/oauth2/authorization/keycloak`. Compose imports the synthetic
realm `weddingflow` (`infra/keycloak/import/`, no users) on Keycloak's first start; register a
user on the login page (verification mail lands in Mailpit, `http://localhost:8025`) or create
one in the admin console (`http://localhost:8180`). After login the app redirects to `/app` (the
SPA route, served by the Vite dev server or Caddy, not by this app); `GET /api/v1/users/me`
returns the profile. Session cookies are `__Host-` cookies with `Secure`, which browsers accept
on `http://localhost`. The OpenAPI document is at `http://localhost:8080/v3/api-docs.yaml` in the
`local` profile only.

Health (D-65): Actuator runs on a separate management port, `http://127.0.0.1:8081/actuator/health`
(bound to `127.0.0.1` in the `local` profile), with the probe groups `/actuator/health/liveness`
and `/actuator/health/readiness`. Responses carry the status only (no details or components).
`health` and (read-only, `GET`) `metrics` are the only endpoints; everything else on the management
port is 403, and `/actuator/**` on the application port stays blocked (401, the BFF chain).
`ManagementPortIT` pins this. Metrics: `http://127.0.0.1:8081/actuator/metrics` (the application's
meters, their tags and `curl`/`jq` examples are in
[OPERATIONS §7](../docs/database/OPERATIONS.md#7-observability-phase-10-as-built)).
Readiness includes the database (`readinessState,db`): when the database can't be reached it is
`DOWN` (503), so Compose's `app` healthcheck (which asks `/readiness`) fails and nothing waiting on
it starts. Liveness is `livenessState` only, so a database outage never gets the app restarted.
Flyway, when it runs in the app, finishes before the context is ready, so readiness implies it.
`ReadinessProbeIT` pins this. Caddy proxies only the application port and never `/actuator`.
Two consequences to keep in mind when choosing probe timeouts and periods for a deploy (PR #73
review): the `db` check borrows a connection from the application's Hikari pool, so a database that
doesn't answer holds a probe for up to Hikari's `connectionTimeout` (30 s by default) before it
reports `DOWN`, and a pool that is merely exhausted under load also reads as not ready. Neither
matters at the demo's scale (A-03); if it does, give the probe a short timeout or move the health
check to a small pool of its own.

Logs: plain text locally, each line with `[<traceId> <weddingId>]` from the MDC; the container
image logs ECS JSON (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`). Log ids, codes and counts only,
never names, emails, tokens or payloads (OPERATIONS §7.2; `LoggingConfigurationTest` and the
`no_request_logging_filters` ArchUnit rule guard the configuration).

Email: the `local` profile sends through Mailpit's SMTP port (`spring.mail.host: localhost`,
`spring.mail.port: 1025`; D-69). The email worker polls every 5 s and is also woken after each
commit that queues an email; messages appear at `http://localhost:8025`. Without
`spring.mail.host` (any other profile that doesn't set it) there is no transport: the app logs a
warning at startup and queued emails stay `PENDING`.

### Updating the realm on an existing Keycloak volume
Keycloak imports `infra/keycloak/import/weddingflow-realm.json` **only on its first start**: an
existing realm is never overwritten, so a kept volume keeps the old client settings. When the realm
file changes (for example D-68: the post-logout target is now `/signed-out`), update the running
realm in place instead of deleting the volume:

- **Admin console** (`http://localhost:8180`, admin user from `.env`): realm `weddingflow` →
  Clients → `weddingflow-bff` → Settings → *Valid post logout redirect URIs*: set
  `http://localhost:8080/signed-out` and `http://localhost:5173/signed-out` (remove the old `/`
  entries) → Save.
- **Missing clients** (for example `weddingflow-bff-stack`, the full stack's client):
  `infra/keycloak/sync-realm-clients.sh` adds every client of the realm file that the running realm
  lacks (partial import with `SKIP`: existing clients, realm settings and users stay as they are).
- **`kcadm`** (scriptable; `--no-config` keeps no credentials file in the container):

  ```sh
  docker compose exec -T keycloak bash -c '
    K=/opt/keycloak/bin/kcadm.sh
    A="--no-config --server http://localhost:8180 --realm master --user $KC_BOOTSTRAP_ADMIN_USERNAME --password $KC_BOOTSTRAP_ADMIN_PASSWORD"
    ID=$($K get clients $A --target-realm weddingflow -q clientId=weddingflow-bff --fields id --format csv --noquotes)
    $K update "clients/$ID" $A --target-realm weddingflow \
      -s "attributes.\"post.logout.redirect.uris\"=http://localhost:8080/signed-out##http://localhost:5173/signed-out"'
  ```

  `update` changes only the attributes it sets; the client's other settings stay. Without the
  update, sign-out ends at Keycloak's "Invalid redirect uri" page.

Re-importing the whole file means dropping the realm in the admin console and restarting Keycloak
(users in the realm are lost); deleting the volume also drops the application database, so don't.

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
| `WF_OWNER_PASSWORD` | Flyway (`wf_owner`) | yes where Flyway runs: at startup (local, tests) or in the `migrate` command; never in the full stack's `app` container (`SPRING_FLYWAY_ENABLED=false`) |
| `WF_DB_HOST`, `WF_DB_PORT` | Database host and port | no (`localhost`, `5432`) |
| `WF_OIDC_CLIENT_SECRET` | Secret of the Keycloak client `weddingflow-bff` (also substituted into the local realm import) | yes |
| `WF_OIDC_ISSUER_URI` | Realm issuer; endpoints are Keycloak's fixed paths below it, no discovery at startup | no (`http://localhost:8180/realms/weddingflow`) |
| `WF_OIDC_BACKCHANNEL_URI` | Base of the endpoints the app calls itself (token, JWKS) when it reaches Keycloak by another address than the browser; the browser-facing ones (authorization, end session) and the expected `iss` stay on the issuer. The full stack sets `http://keycloak:8180/realms/weddingflow` (Keycloak keeps the issuer fixed with `KC_HOSTNAME`) | no (the issuer) |
| `WF_OIDC_CLIENT_ID` | Keycloak client of the BFF | no (`weddingflow-bff`; the full stack uses `weddingflow-bff-stack`) |
| `WF_TRUSTED_PROXIES` | Comma-separated CIDRs of the reverse proxies whose `X-Forwarded-For/-Proto/-Host/-Port` the app honours (`server.request.header.forwarded.strategy=web-server`, Tomcat's `internal-proxies`; HLD §9.2, TM-S6). Each entry needs a CIDR prefix, such as `/32` for one address: Tomcat reads a value without `/` as a regular expression, not as an address. The full stack sets Caddy's fixed address, `${WF_CADDY_IP}/32` (default `10.231.88.10/32`). Empty trusts nobody, so the headers sent straight to the app port change nothing (`ForwardedHeadersIT`) | no (empty) |
| `WF_PROBLEM_TYPE_BASE_URI` | Base of Problem `type` URIs (PROBLEM_TYPES §1; the domain waits on Q-01) | no (`https://weddingflow.invalid/problems/`) |
| `WF_MAIL_FROM` | Sender address of the email worker (`notification`) | no (`WeddingFlow <no-reply@weddingflow.invalid>`) |
| `WF_MAIL_DAILY_QUOTA` | Emails the worker sends per UTC day; the rest stays queued (ADR-006: Resend's free tier allows 100) | no (`100`) |
| `WF_TOKEN_KEYS` | AES-256 keys for invite tokens at rest (D-14, HLD §9.1): `kid:base64key[,kid:base64key…]`, 32-byte keys, the **first** encrypts new tokens and every listed key still decrypts (rotation: put the new key first, keep the old ones). Never in the repository or the database. The app refuses to start with `.env.example`'s throwaway key unless every active profile is `local` or `test` (not with no profile, nor with `demo,local`) | yes |
| `WF_MANAGEMENT_PORT` | Port of the Actuator management server (health only, D-65). Bound to `127.0.0.1` in the `local` profile; all interfaces otherwise, for container health checks | no (`8081`) |
| `WF_APP_BASE_URL` | Public origin of the SPA, for emailed links such as `<base>/invite#<token>` (API.md §B2; the token stays in the fragment) | no (`http://localhost:5173`) |
| `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`, `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD` | SMTP server of the email worker (Boot's `spring.mail.*`); set by the `local` profile to Mailpit, by the environment for the demo's provider (Q-08) | for sending (no host = no transport) |
| `ANTHROPIC_API_KEY` | Claude API key for the AI seating suggestion (D-101; `weddingflow.seating.ai.api-key`). Paid; environment only, never committed or logged. With no `WF_SEATING_AI_PROVIDER`, set = Claude and unset = the feature is off (`aiSuggestionsAvailable: false`). Tests never call the API (a fake advisor). The model, effort, max tokens, timeout, concurrency and stale-after are `weddingflow.seating.ai.*` in `application.yml`. A local model instead: see [AI seating suggestion with a local model](#ai-seating-suggestion-with-a-local-model-ollama-d-113) | no (empty: off) |
| `WF_SEATING_AI_PROVIDER` | Who proposes the AI seating (`weddingflow.seating.ai.provider`, D-113): `off`, `claude` or `ollama`. Unset = `claude` when `ANTHROPIC_API_KEY` is set, otherwise `off`, so a deployment with only the key behaves as before. `off` wins over a key; `claude` without a key is off (with a warning) | no (unset) |
| `WF_OLLAMA_BASE_URL` | The Ollama server when the provider is `ollama` (`weddingflow.seating.ai.ollama.base-url`). Keep it on this machine: the plan goes wherever it points | no (`http://localhost:11434`; the Compose stack: `http://host.docker.internal:11434`) |
| `WF_OLLAMA_MODEL` | The Ollama model; it must already be pulled (`ollama pull qwen3:8b`) | no (`qwen3:8b`) |

Scheduled jobs (LLD §4.5) run in every instance; `weddingflow.scheduling.enabled=false` turns off
every `@Scheduled`/`SchedulingConfigurer` task (all of the jobs below). It does not cover Spring
Session JDBC's per-minute expired-session cleanup, which runs on the session repository's own
scheduler; set `spring.session.jdbc.cleanup-cron=-` if that ever has to stop too.
The daily audit purge (D-30) runs at `weddingflow.audit.purge-cron` (default
`0 17 3 * * *`, UTC); the 24-month cutoff itself is fixed in `audit.purge_expired_audit_entries()`.
The email dispatcher runs every `weddingflow.notification.poll-interval` (5 s), and the email purge
daily at 03:27 UTC (90 days, fixed in `notification.purge_finished_emails()`). The `wedding` jobs
(`weddingflow.wedding.jobs.*`, UTC): the lifecycle transitions hourly at minute 7, the retention
trigger daily at 02:37, the closed-invite purge daily at 03:47; lifecycle and retention also run
once at start-up (`run-on-startup`, LLD §6.9). A cron of `"-"` disables one job. Tests run with
scheduling off and call the services directly; `ScheduledJobsIT` checks the registrations.

Values for local development are in the repository's `.env.example`. Never commit `.env`.

### AI seating suggestion with a local model (Ollama, D-113)

To try the AI seating suggestion without spending Claude API tokens, run a model locally with
[Ollama](https://ollama.com). It is an optional developer runtime, not a dependency: the backend
calls Ollama's HTTP API (`POST /api/chat`) with Spring's `RestClient`, and nothing in the build,
the tests or CI needs it. The request is the same aliased plan the Claude provider sends (D-102:
no names, contacts, notes, meals or real ids), and the same rule checker repairs whatever the model
returns, so the couple's hard rules always hold.

```bash
ollama pull qwen3:8b                         # once, about 5 GB
WF_SEATING_AI_PROVIDER=ollama ./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

In the Compose stack, set `WF_SEATING_AI_PROVIDER=ollama` in `.env`; the app container reaches
the host's Ollama at `http://host.docker.internal:11434` (`WF_OLLAMA_BASE_URL`).

- **Colima and Docker Desktop (macOS)** forward `host.docker.internal` to the Mac's own
  `localhost`, so Ollama's default bind (`127.0.0.1:11434`) works as is. Checked on Colima with
  user-mode networking: `host.docker.internal` and `host.lima.internal` both resolve to
  `192.168.5.2` and reach the host's Ollama.
- **Docker Engine on Linux** maps `host.docker.internal` to the bridge gateway (Compose's
  `extra_hosts: host-gateway`), which Ollama's default bind doesn't listen on: start Ollama with
  `OLLAMA_HOST=0.0.0.0` (and keep port 11434 firewalled from other machines), or point
  `WF_OLLAMA_BASE_URL` at an address it does listen on. The same applies to a Colima VM whose
  network setup doesn't forward the host's loopback.

The app starts whether or not Ollama is running; it never contacts it at startup.
`aiSuggestionsAvailable` is true as soon as the provider is `ollama`, and a suggestion fails with
`AI_UNAVAILABLE` when Ollama is down, the model isn't pulled or the call takes longer than
`ollama.timeout` (8 minutes, one attempt, checked at startup to be shorter than `stale-after`).
A reply cut at `ollama.max-tokens` (`num_predict`, 8,192) fails with `AI_INCOMPLETE`. The W6 daily
limit (10 per wedding) and `max-concurrent` (2) are the same as with Claude. Two suggestions at
once share the laptop's GPU and each takes longer; Ollama may also queue the second, so keep
`max-concurrent` at 2 or lower it rather than raise it.

Settings (`weddingflow.seating.ai.ollama.*` in `application.yml`): `base-url`, `model`, `timeout`
(8m), `think` (false), `temperature` (0.2), `num-ctx` (16,384: Ollama cuts a longer prompt
silently, and a plan takes about 60 tokens per guest plus a 1,000-token system prompt) and
`max-tokens` (8,192).

**One real run** (`OllamaLocalRunTest`, synthetic data only; never in CI). 62 guests in 35
households, 8 round tables of 10, two guests already seated, a keep-apart rule between two
households, a pin of one tag to a table and a pin of another tag near the dance floor, and a line
of instructions. `qwen3:8b` on Ollama 0.40, Apple M4 Pro, 48 GB:

| `think` | Runs | Latency | Output tokens | Schema JSON first time | Rule breaks in the model's own proposal | Placements the checker changed | Placed / unplaced after the checker |
|---|---|---|---|---|---|---|---|
| off (the default: `max-tokens` 8,192, `num-ctx` 16,384) | 2 | 46.0 s, 31.6 s | 1,138, 1,126 | yes, yes | 11, 11 (tables over capacity, broken pins) | 42, 42 of 60 | 58 / 2, 58 / 2 |
| on, the same limits | 2 | failed after 281 s, 277 s | 8,192 (the cap) | no reply: `AI_INCOMPLETE` (thinking used all of `num_predict`) | n/a | n/a | n/a |
| on, `max-tokens` 24,000, `num-ctx` 32,768, a 20-minute timeout | 1 | 562 s | 15,371 | yes | 0 | 0 | 60 / 0 |

Input was 3,737 tokens (3,768 with thinking). "Changed" counts every guest the checker moved,
removed or added compared with the model's proposal.

Thinking is **off** by default (`think: false`): with thinking, `qwen3:8b` kept every rule (the checker changed nothing) but needed about 15,000
output tokens and over 9 minutes: past the 8-minute timeout, close to the 10-minute `stale-after`,
and the default 8,192-token cap fails it outright. Without thinking the model breaks rules (mostly
pins and capacity) and the checker repairs them, so the couple still gets a valid draft in under a
minute, with weaker grouping. To try thinking anyway, set `think: true`, `max-tokens: 24000`,
`num-ctx: 32768`, `timeout: 15m` and `stale-after: 20m` (the startup check requires `timeout` to be
shorter than `stale-after`).

```bash
./mvnw -B test -Dtest=OllamaLocalRunTest -Dweddingflow.local-llm=true \
    [-Dweddingflow.local-llm.think=true] [-Dweddingflow.local-llm.runs=2]
```
