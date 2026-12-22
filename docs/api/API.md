# WeddingFlow — API Design (MVP)

| | |
|---|---|
| Status | **ACCEPTED** (Phase 4; the owner approved the combined Phase 3 + 4 API gate on 2026-12-16) |
| Last updated | 2026-12-22 (§B9a: what an apply returns for an undo, readable notes, the run's start cutoff and wall-clock bound, lone infants on Start over, apply's spot re-pick and retry; `AttentionItem.tableNameSource`/`tableNameGroups`, D-115 follow-up) |
| Scope | Every MVP endpoint ([PRD §7](../product/PRD.md#7-mvp-scope)) plus the should-haves the LLD already designs (WED-6, GST-8, PRV-4). Standards in Part A, endpoints in Part B |
| Binding inputs | [PRD](../product/PRD.md); D-01…D-40 ([OPEN_QUESTIONS](../OPEN_QUESTIONS.md#resolved)); **D-41…D-47**, the owner's answers to this document's questions (2026-12-16, [Decisions](#decisions-raised-by-the-api-design-d-41d-47); recorded in OPEN_QUESTIONS by the Phase 4 bookkeeping PR); ADR-001…009 (esp. [ADR-004](../adr/ADR-004-authentication.md), [ADR-005](../adr/ADR-005-api-design.md)); [HLD](../architecture/HLD.md) §13 "Phase 4"; [LLD](../architecture/LLD.md) §3, §9, §10; `docs/database/*` |
| Companions | [PROBLEM_TYPES](PROBLEM_TYPES.md) (error catalog) · [THREAT_MODEL](../security/THREAT_MODEL.md) (STRIDE, authorization matrix, privacy) |

Framework behaviour was checked against official sources on 2026-12-16; citations are inline as `[src: …]`. Short names: **CONC** = [CONCURRENCY](../database/CONCURRENCY.md), **DBD** = [DATABASE_DESIGN](../database/DATABASE_DESIGN.md), **TEN** = [TENANCY_AND_SECURITY](../database/TENANCY_AND_SECURITY.md).

**For the orchestrator:** this document amends ADR-005 without editing it ([§A16](#a16-adr-005-amendments-phase-4)), changes LLD/HLD/DB-doc details through D-41…D-47 and two path deviations, and lists every follow-up edit for the bookkeeping PR in [§C4](#c4-follow-up-edits-for-the-bookkeeping-pr).

---

## Part A — Standards

### A1. Resource naming
- Base path `/api/v1`. Wedding-scoped resources: `/api/v1/weddings/{weddingId}/<collection>[/{id}]` (ADR-005 §1). Below, **`…`** abbreviates `/api/v1/weddings/{weddingId}`.
- Collections are plural kebab-case nouns (`meal-options`, `member-invites`). Path ids are UUIDs (UUIDv7, DBD §1); a malformed UUID → 404 `not-found` (not 400, so probing gets one answer).
- Non-CRUD actions are POST sub-resources named as nouns or verbs of the action: `…/invitations/send`, `…/invitations/{id}/link`, `…/imports/{id}/commit`, `…/guests/{id}/erasure`, `…/cancellation`, `…/deletion`.
- **Deletions that need a typed confirmation are POST action resources** (`…/deletion`, `/users/me/deletion`), not `DELETE` with a body: "content received in a DELETE request has no generally defined semantics … and might lead some implementations to reject the request" [src: RFC 9110 §9.3.5]. Plain `DELETE` (no body) is used everywhere else.
- Every operation has a stable `operationId` (`listGuests`, `assignSeat`, …). It becomes the generated client's function name and keys the authorization matrix ([THREAT_MODEL §5](../security/THREAT_MODEL.md#5-authorization-matrix)), so renaming one is a breaking change.
- Outside `/api/v1` the BFF owns: `GET /oauth2/authorization/keycloak` (login start, top-level navigation), `GET /login/oauth2/code/keycloak` (callback), `POST /logout` (form post with CSRF), `POST /logout/connect/back-channel/keycloak` (Keycloak back channel). They are Spring Security endpoints, documented here but excluded from the OpenAPI spec.

### A2. Representation
- JSON, camelCase, UTF-8. Instants: RFC 3339 UTC (`2027-06-01T10:15:30Z`). Wedding-local values: `LocalDate` `YYYY-MM-DD`, `LocalTime` `HH:mm`, IANA `timeZone` (ADR-005 §5). No money in the MVP (DBD §1).
- Enums are UPPER_SNAKE strings. **Adding an enum value is non-breaking**; clients must render unknown values as a neutral fallback.
- Optional response fields are present with `null`, never omitted, so generated types are stable.
- **Unknown request properties are rejected** with 400 (`FAIL_ON_UNKNOWN_PROPERTIES` explicitly enabled on the API `ObjectMapper`): no mass assignment through fields a DTO doesn't declare, and typos fail loudly. Clients must ignore unknown **response** properties.

### A3. Pagination, filtering, sorting (GST-3)
- **Offset pagination** (ADR-005 §1): `page` (0-based, default 0), `size` (1–100, default 50). Envelope: `Page<T> = { items, page, size, totalItems }`.
- Why not cursors: at ≤ 1,000 guests per wedding (A-03) an `OFFSET` scan is a few thousand index entries; the guest list needs "jump to page N" and a total count; and the facet filters are id sets from `GuestFacetProvider` (LLD §3.3) applied before `LIMIT`, which a keyset cursor over `(last_name, first_name, id)` would complicate for no gain. Offset's known weakness (rows shifting between pages under concurrent inserts) is acceptable for an admin list that re-polls (A-11).
- `sort=<field>,<asc|desc>` (one field; Spring Data syntax). Each list endpoint whitelists its fields; `id` is always appended as the tie-breaker so pages are deterministic. Unknown field → 400.
- Filters are camelCase query parameters. Repeated parameters mean **any of** (`tagId=a&tagId=b`); different parameters combine with **AND**. Query parameters carry only ids, enum values, numbers and the sort key, never free text that can be PII.
- **Name search is a POST body, not a query parameter (UX gap G-4, D-66, [§B10](#b10-ux-gap-additions-g-1g-8)).** `q` is a name search: 2–100 characters, matched as a substring of the normalized name key (DBD §4.3, GST-6 normalization; for households and invitations, of the household's display name), so "Leví" finds "Levi". It is sent as `{ "q": "…" }` to `POST …/<collection>/search` (`searchGuests`, `searchHouseholds`, `searchInvitations`), which take the **same query parameters** as the matching `GET` list (filters, `page`, `size`, `sort`) and return the same `Page<T>`. The `GET` lists have no `q`. Search operations are read-only (`READ` intent, no audit, no `Idempotency-Key`); being POSTs they need the CSRF header (§A10) like every unsafe method.

### A4. Validation
- Jakarta Bean Validation on request records (`@Valid`), plus domain checks in the application service. Both produce 400 `validation-failed` with `errors[]: { pointer, code, detail }` (RFC 6901 JSON Pointer into the body, or `#/query/<name>` / `#/header/<name>` for parameters).
- String inputs: leading/trailing whitespace trimmed (Java `String.strip()`, i.e. `Character.isWhitespace`: U+00A0 NO-BREAK SPACE and U+2007/U+202F are **not** trimmed, while U+2003, U+3000 etc. are); NFC-normalized; C0/C1 control characters rejected except `\n` in `notes`, `dietaryNotes` and `invitationMessage`. Length limits are the DBD column CHECKs (repeated per DTO below), so a 23514 can only mean a bug (LLD §10).
- Formats: email ≤ 320 chars with one `@` and a dotted domain (no full RFC 5322 parsing; deliverability is the provider's problem); phone E.164 `^\+[1-9][0-9]{1,14}$`; `timeZone` must be a region id in `ZoneId.getAvailableZoneIds()` (fixed offsets rejected, because DST matters for D-23); `currency` must be an ISO 4217 code known to `java.util.Currency`.
- Body size: JSON ≤ 256 KB (≤ 32 KB on `/api/v1/public/**`); CSV upload ≤ 1 MB (GST-5) → 413 `payload-too-large`. Enforced in the app and, coarsely, by Caddy's standard `request_body max_size` (2 MB on `/api/*`).

### A5. Optimistic concurrency: `version` + 409 (ADR-005 §4)
- Every editable representation carries `version` (JPA `@Version`, DBD §1): `Wedding`, `MealOption`, `Member`, `Household`, `Guest`, `Tag`, `SeatingTable`, `ImportBatch`.
- `PATCH` uses JSON Merge Patch (RFC 7396) with `Content-Type: application/merge-patch+json` (anything else → 415). The patch body **must** contain `version` (missing → 400, `code = VERSION_REQUIRED`); `null` clears an optional field; absent fields are unchanged.
- The service compares the request's `version` with the loaded one before any change (CONC §10 subtlety); a mismatch, or Hibernate's flush-time `OptimisticLockException`, → **409 `stale-version`** with `currentVersion` (the flush-time path, a race inside the same instant, omits `currentVersion` because the handler doesn't know it; PROBLEM_TYPES §2). Never retried automatically: the SPA refetches and shows "changed by someone else" (ADR-005 consequences).
- **Deletions carry no version**, single or bulk (`DELETE …/{id}`, `bulkDeleteGuests`): deleting a row someone just edited is the intended outcome, and every deletion of guest data is audited (PRV-5). Moves (`moveGuests`) do carry versions, because they are edits whose meaning depends on the current household (D-27).
- Not optimistic (lock-protected commands, CONC §2–§5): seat assignment/move/unassign (no version; 409 `capacity-exceeded`, `guest-already-seated`, `seat-changed`) and the public RSVP (`rsvpVersion` → 409 `stale-rsvp`).

### A6. `Idempotency-Key` (INV-4, GST-5, D-33)
| Rule | Design |
|---|---|
| Where | **Required** on `sendInvitations` (`POST …/invitations/send`), `commitImport` (`POST …/imports/{importId}/commit`) and, since D-119, `bulkCreateSoloGuests` (`POST …/guests/bulk-create`). Missing → 400 `validation-failed`, `errors[0] = { pointer: "#/header/Idempotency-Key", code: "IDEMPOTENCY_KEY_REQUIRED" }` (LLD §2.2). Ignored (not stored) on every other endpoint |
| Format | 1–255 chars `[A-Za-z0-9._:-]` (DBD §4.6). The IETF draft defines the header as a Structured Field String [src: draft-ietf-httpapi-idempotency-key-header-09 §2.1, https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/, 2026-12-16], so the quoted form `"…"` is accepted too and the quotes are stripped. The SPA sends a random UUID, one per user action, reused for every retry of that action |
| Scope | `(weddingId, key)`; the row also stores the user, the route template and a SHA-256 fingerprint of method + route + canonical body (sorted keys) (LLD §2.2) |
| Replay | Same user, same fingerprint → the **stored status and body** (202 for send, 200 for commit), without re-executing |
| Misuse | Same key with another body or by another user → **422 `idempotency-key-reused`** (matches the draft's 422) |
| Concurrent duplicate | Blocks on the unique index until the first transaction commits, then replays (CONC §8). **Deviation from the draft**, which suggests 409 for "still processing": our placeholder row is in the same transaction as the work, so there is no in-progress state to report, and the wait is bounded by `lock_timeout` (5 s → 503, A7) |
| Failures | Not stored: a failed request rolls back its key row, so a retry with the same key executes again. Only successes are replayed |
| Expiry | 24 h (DBD §4.6), hourly purge. A key reused after expiry executes as a new request (for send: a re-send of `SENT`/`FAILED` invitations, LLD §5.2). Documented in the OpenAPI description of both operations, as the draft asks |

### A7. Retries, 503 and lock timeouts
- Server-side: `40P01`/`40001` are retried inside the app (≤ 3 attempts, LLD §7.2). **`55P03` and `57014` are not** (D-36): they return **503 `temporarily-unavailable` with `Retry-After: 1`**.
- SPA mutation handler: retry **once** on 503 after `Retry-After`; obey `Retry-After` on 429; never auto-retry 409 or 422; never retry a non-idempotent POST after a network error. **Exception, the `Idempotency-Key` endpoints** (`sendInvitations`, `commitImport`, and `bulkCreateSoloGuests` since D-119): the SPA retries with the same key up to 3 times (network error, 503, honouring `Retry-After`), because a replay is harmless; a duplicate of a long `commitImport` (60 s `statement_timeout`) can otherwise wait out the 5 s `lock_timeout` twice and show an error although the first request succeeded. `PUT /public/rsvp` is safe to retry: a duplicate gets `stale-rsvp` and reloads the saved answers (CONC §5). The three `…/search` POSTs (§A3) are read-only and may be retried like a GET.

### A8. Rate limits
**The app's buckets are the only rate limiting in the MVP (D-41):** standard Caddy, no edge rate-limit module; revisit in Phase 10. In-app token buckets (LLD §9.1; ~50 lines, no Bucket4j dependency), in memory with a bounded key map per bucket (≤ 100k keys; a key expires on its own once it would be full again, and at the bound the least recently used key is evicted, never the whole map); move to Postgres if the app is scaled out (HLD §9.2). Exceeded → 429 `rate-limited` + `Retry-After` (seconds). Keys: **IP** = the client address after the trusted-proxy step below, IPv6 aggregated to its /64; **user** = `app_user.id`; **token** = the invitation token hash (never the token).

| Bucket | Applies to | Limit (capacity / refill) | Why |
|---|---|---|---|
| P1 public per IP | all `/api/v1/public/**` | 60 / 1 per s | Coarse flood control for the RSVP page (a family behind one NAT fits comfortably) |
| P2 failed lookups per IP | malformed, unknown, revoked or expired token (every cause of `invalid-invitation`) | **10 / 1 per min** (so 10 per 10 min sustained) | US-04, RSVP-7 (HLD §9.2 proposal). A 256-bit token makes guessing hopeless anyway; this bounds enumeration noise and log volume. Charged for **all** generic-404 causes, so the bucket doesn't distinguish them. While empty, every further **failed** lookup from that IP gets 429 instead of the 404 (US-04: "further requests get 429"); a **valid** link from that IP is still served, so guests behind one carrier-grade NAT address aren't locked out by somebody else's stale links (as built, pre-deploy hardening PR; was "every request" until then) |
| P3 per token | `GET`/`PUT /public/rsvp` (household or personal link, D-106: each personal link is its own key) | **30 / 1 per 2 s** (30/min) | HLD §9.2 proposal. Stops a leaked link from being hammered |
| P4 per token, writes | `PUT /public/rsvp` | 10 / 1 per 30 s | A household needs a few saves, not a stream |
| L1 login start per IP | `/oauth2/authorization/**` | 20 / 1 per 6 s | Each hit writes a pre-auth session row (ADR-004 risks) |
| L2 callback per IP | `/login/oauth2/code/**` | 20 / 1 per 6 s | Same |
| U1 per user | all authenticated `/api/v1/**` | 600 / 10 per s | Protects the DB from a runaway client; far above polling needs (A-11). The read-only `…/search` POSTs (§A3) use U1 only, like the `GET` lists: they are reads, so no write bucket applies (the SPA debounces search-as-you-type) |
| U2 invite acceptance failures | `acceptMemberInvite` failures, per user **and** per IP | 10 / 1 per 6 min | Generic `invalid-invite` (D-26) must not become an oracle |
| W1 member invites per wedding | `createMemberInvite` | 20 / day (1 per 72 min) | The platform must not become a spam relay (THREAT_MODEL TM-A5) |
| W2 sends per wedding | `sendInvitations` (household and personal sends alike, D-106) | 30 requests / h (1 per 2 min) | Provider quota (Resend 100/day, ADR-006) is the real cap; this stops click storms |
| W3 uploads per user | `createImport` | 20 / h (1 per 3 min) | CPU-heavy parse (≤ 5 s per file) |
| W4 export per user | `exportGuests` | 20 / h (1 per 3 min) | Bulk PII; also audited |
| W5 reveal per user | `revealInvitationLink`, `revealPersonalInvitationLink` (one shared bucket, D-106) | 300 / h (1 per 12 s) | "Copy link" for every household of a 180-household wedding in one sitting |
| W6 AI suggestions per wedding | `createSeatingSuggestion` | 10 / day (1 per 144 min) | Each run is a paid Claude call (D-101; THREAT_MODEL TM-D6). Charged after the access check, the feature check and the one-running check; refunded when a concurrent create wins the one-active index |
| W7 contacts per user | `bulkCreateSoloGuests` ("Add from contacts" and "Add several guests", D-119) | 30 requests / h (1 per 2 min) | Up to 200 people each, so far above a wedding's needs; stops a script from flooding a wedding with guests and invitations |

**Status (slice 7.2, owner answer 2026-12-17, "Defer, track it (Recommended)"):** *(Superseded: enforced since the pre-deploy hardening PR, see "As built" below.)* no limiter exists yet, so W1 and U2 are not in slice 7.2; like L1/L2 they must be in place and tested **before any public deployment** (Phase 10). Until then `invalid-invite` stays generic for every cause (D-26), so it is no oracle, and invite tokens are 256-bit.

**Status (slice 7.3):** *(Superseded: enforced since the pre-deploy hardening PR, see "As built" below.)* W3 (`createImport`) and W4 (`exportGuests`) are not enforced in slice 7.3 either, because no limiter exists yet. Like W1/U2 and L1/L2, they must be in place and tested **before any public deployment** (Phase 10). Until then, an EDITOR can repeat the export (bulk PII, THREAT_MODEL TM-D3) without limit, but every export is audited (`GUESTS_EXPORTED`). An upload is bounded per request (1 MB, 2,000 rows) but not per hour. The contract documents no 429 for either operation.

**Status (slice 7.4):** *(Superseded: enforced since the pre-deploy hardening PR, see "As built" below.)* W2 (`sendInvitations`) and W5 (`revealInvitationLink`) are not enforced in slice 7.4 either, because no limiter exists yet, and the contract documents no 429 for them. Like the buckets above, they must be in place and tested **before any public deployment** (Phase 10). Until then the provider's daily quota (NTF-2) still caps what actually goes out, a send can't email a household twice for one request (INV-4), and every reveal is audited (`LINK_REVEALED`).

**Status (slice 7.5):** P1–P4 are **enforced** on the public chain by an in-memory token-bucket component (`platform.ratelimit.TokenBuckets`, no dependency), the first limiter in the app; the login (L1/L2) and the other deferred buckets can now use it. AT-04 is covered by `RsvpEndpointIT`.

**As built (pre-deploy hardening, 2026-12-21; U1 and the atomic U2 in the follow-up PR): every bucket in the table is enforced.** One mechanism: `platform.ratelimit.RateLimiter` holds a `TokenBuckets` per `RateLimit` (P1–P4, L1, L2, U1, U2, W1–W6, with the capacities and refills above), in memory on the single instance (D-41), no new dependency and no migration. A refusal is 429 `rate-limited` with `Retry-After` (whole seconds until one token is back, ≥ 1), thrown as `RateLimitExceeded` in MVC or written by `ProblemResponseWriter.writeRateLimited` in filters; it is logged as `security_event=RATE_LIMITED rate_limit=<name>` (first refusal, then every 1,000th, no key). The contract documents the 429 with a required `Retry-After` header on every operation that can return it. Where each bucket is charged:
- **P1–P4:** `InvitationTokenFilter` (public chain): P1 → body cap → token → P2 on failure (404 while P2 has a token, 429 once empty) → P3 → P4 for `PUT`.
- **L1/L2:** `LoginRateLimitFilter` in the BFF chain, before Spring's authorization-request and login filters, so a refused start writes no pre-auth session.
- **U1:** `ProvisioningFilter` (BFF chain, after authentication and provisioning, before the tenant is bound): every `/api/v1/**` request of a signed-in user, keyed by `app_user.id`. The contract adds `rate-limited` to every operation that lists `unauthenticated` (the OpenAPI customizer does it, so no `@ProblemTypes` can forget it).
- **U2:** `acceptMemberInvite`: each attempt **reserves** one token from the user's and the address's buckets at once (`tryConsumeAll`, all or nothing under one lock), so concurrent attempts can't overrun the budget (the first version peeked and charged afterwards, which let a parallel burst through). Either bucket empty → 429, even for a valid token, so `invalid-invite` stays no oracle (D-26). Only an `invalid-invite` keeps the token; a success or any other outcome refunds it. The token is held while the attempt runs, so when the bucket is down to its last token a concurrent valid acceptance can get 429 until the first attempt ends: a conservative choice, the bucket counts as empty while a failure may be in flight (PR #75 review).
- **W1–W5:** in the service, after the access check (an outsider can't drain a wedding's bucket) and after the cheap validation, before any work: W1 per wedding before the invite is written; W2 per wedding inside the idempotent execution, so a replay of a stored response is free (the SPA's same-key retries, §A7); W3 per user after the 1 MB check, before the parse; W4 per user before the rows are read or audited; W5 per user before the decryption. A transient-error retry (LLD §7.2) of the same request can take a second token; accepted (rare, and at most 3).
- **W6** (AI seating suggestion, D-101): per wedding in `SeatingSuggestionService.create`, after the access check, the feature check (`ai-suggestions-unavailable`) and the one-running check (`suggestion-in-progress`); refunded when the insert loses the one-active index to a concurrent create. A run that later ends `FAILED`, whatever its `errorCode` (`AI_UNAVAILABLE`, `TIMED_OUT` and `INTERNAL_ERROR` included), is **not** refunded: it still counts toward the 10 a day, because the paid call may already have been made (a cost-safety default, PR #84 review). Tested in `SeatingSuggestionIT` (10 then 429).
- **W7** ("Add from contacts", D-119): per user in `SoloGuestBatchService`, inside the idempotent execution after the access check, the validation and the tag and relation-type checks, so a replay of a stored response, or a request refused with 404 for a foreign id, is free (as W2). The limiter isn't transactional: a later failure that rolls the request back (a 503 the web client retries with the same key) still takes a token per attempt, harmless at 30 an hour. Tested in `SoloGuestBatchIT` (a 404 takes no token, 30 then 429, the replay still answers).
- **Keys:** IP = `ClientAddress.key` (IPv4, or the IPv6 /64), user = `app_user.id`, wedding = `wedding.id`; P3/P4 = invitation id (or personal invitation id, D-106) and token generation. No token or email is ever a key.
- **Key map:** per limit, ≤ 100k keys in access order; a key untouched for capacity × refill (when it is full again, so dropping it changes nothing) expires, and at the bound the least recently used key is evicted. The PR #60 behaviour (clearing the whole map when the idle sweep didn't get it under the bound, which reset every client's limits at once) is gone.
- **Public body cap:** 32 KB on the bytes received, not only on `Content-Length`: a chunked body, or one with no length, is read up to 32 KB + 1 into memory before the token lookup; more → 413 `payload-too-large`.

Tests: `TokenBucketsTest`, `RateLimiterTest`, `ClientAddressTest` (unit); `RateLimitsIT` (W1–W5, U1, U2, L1, L2: 429, `Retry-After`, Problem type, independent keys, the free W2 replay, 30 concurrent U2 failures → exactly 10 × 404, a successful acceptance refunded); `SessionRateLimitTypesTest`; `RsvpEndpointIT` (AT-04, the CGNAT case, P4, the chunked-body cap over real HTTP).

Keycloak's own brute-force detection protects the password form ([THREAT_MODEL §6](../security/THREAT_MODEL.md#6-keycloak-realm-hardening)).

**Trusted proxies.** The client IP comes from `X-Forwarded-For` only when the TCP peer is Caddy. Caddy "will ignore [`X-Forwarded-*`] values from incoming requests, to prevent spoofing" unless `trusted_proxies` is set [src: https://caddyserver.com/docs/caddyfile/directives/reverse_proxy, 2026-12-16]; with no CDN in front we leave it unset, so the value Caddy forwards is the real peer. The app uses the servlet container's handling (`server.request.header.forwarded.strategy=web-server`, recommended over the framework filter [src: Spring Boot how-to "Running Behind a Front-end Proxy Server", https://docs.spring.io/spring-boot/how-to/webserver.html, 2026-12-16]) with `server.tomcat.remoteip.internal-proxies` pinned to Caddy's fixed address (a `/32` on the private `edge` network, set by `WF_CADDY_IP`, default `10.231.88.10/32`; amended by PR #40 and the post-stack follow-up PR, 2026-12-18) instead of the default private-range pattern. The docs warn against trusting all proxies in production [same src]. HLD §9.2 uses the same properties (updated by the bookkeeping PR, §C4). Test AT-11 sends a spoofed `X-Forwarded-For` directly to the app port and asserts it is ignored.

### A9. Correlation ids
- Every request gets a trace id (Micrometer tracing into the MDC, HLD §12; if the tracing bridge isn't approved at the Phase 6 dependency gate, a filter generates a random 128-bit id). It appears in every log line, as the `traceId` Problem extension, as the response header **`X-Trace-Id`**, and in `audit_entry.correlation_id` (DBD §4.8).
- Incoming `traceparent`/`tracestate` are **removed by Caddy** (`request_header -traceparent`, `-tracestate`): an internet client must not choose ids that land in logs and audit rows. No inbound `X-Request-Id` is honoured.

### A10. CSRF (BFF)
- On for every state-changing request on the BFF chain: `POST/PUT/PATCH/DELETE` under `/api/v1/**` (except `/api/v1/public/**`) and `POST /logout`. Missing/invalid token → 403 `forbidden`, `code = CSRF`.
- Configuration (as built, slice 7.1; D-62): `csrf(c -> c.spa().csrfTokenRepository(<__Host-XSRF-TOKEN cookie repository>).csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))`. `spa()` alone "creates a cookie-based token repository and a custom request handler to resolve the actual token value instead of the encoded token" [src: `CsrfConfigurer.spa()` Javadoc, https://docs.spring.io/spring-security/reference/api/java/org/springframework/security/config/annotation/web/configurers/CsrfConfigurer.html, 2026-12-16], but that handler reads only the header plain and a `_csrf` form field as an XOR-masked value. The plain handler compares both, in constant time, with the cookie value (ADR-004 §4 amendment). The cookie repository's defaults are cookie `XSRF-TOKEN` and header `X-XSRF-TOKEN` [src: Spring Security reference "CSRF", https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html, 2026-12-16]. The SPA echoes the cookie value in `X-XSRF-TOKEN` on every unsafe request.
- **Cookie name `__Host-XSRF-TOKEN` (D-45)** (Secure, Path=/, no Domain), so a sibling subdomain can't plant a token for the double-submit check. The header stays `X-XSRF-TOKEN`.
- The reference notes the token cookie "will be cleared upon authentication success and logout success", that tokens are loaded lazily, and that "additional work is required to return a fresh cookie" [same src]. A `CsrfCookieFilter` after `CsrfFilter` loads the deferred token on every response. **Spike S10 passed (slice 7.1, LLD §12):** (1) the repository customised to `__Host-XSRF-TOKEN` is accepted; (2) after login the rotated cookie is set by the time `GET /api/v1/users/me` has answered, and after logout the next response sets a fresh one; (3) unsafe requests and the logout form then pass CSRF without a reload.
- Logout is a **top-level form POST** (hidden form with the token in `_csrf`: the `__Host-XSRF-TOKEN` cookie value as is, compared plain, D-62), not XHR, because its 302 goes to Keycloak's end-session endpoint on another origin. Keycloak then redirects to the fixed `post_logout_redirect_uri` **`https://app.<domain>/signed-out`** (D-68: the "You're signed out" page of UX.md §2.2, with "Sign in again"), which must be in the realm client's valid post-logout redirect URIs; no redirect parameter is accepted (TM-E7). Built in PR #29. CSP `form-action` must therefore allow `https://auth.<domain>` (A12).
- Exempt: `/api/v1/public/**` (STATELESS chain, credential in `Authorization`, LLD §9.1) and the back-channel logout endpoint (server-to-server, spike S7 item 5).
- GETs never change business state, and neither do the read-only `…/search` POSTs (§A3; they still need the CSRF header). Three GETs have bounded side effects, each acceptable without CSRF: `getMe` (idempotent provisioning, IAM-3), `getPublicRsvp` (`first_opened_at`, set once), `exportGuests` (an audit row; a cross-site navigation can only download the file to the victim's own browser).

### A11. CORS
None. Same origin is mandatory (ADR-004 consequences, HLD §7.4): no `CorsConfigurationSource` bean, Spring Security `cors()` not enabled, no `Access-Control-*` headers ever sent. Keycloak client `weddingflow-bff` has empty "Web origins". Test AT-06 asserts that a cross-origin preflight gets no `Access-Control-Allow-Origin`.

### A12. Security headers and CSP
**Who sets what.** Caddy serves the SPA (couple portal **and** the RSVP page are one bundle, HLD §3) and sets the HTML headers; the app sets API headers. Spring Security's defaults include cache-control, content-type-options, HSTS and frame-options headers, but "does not add Content Security Policy by default" and "does not add Referrer Policy headers by default" [src: Spring Security reference "HTTP Headers", https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html, 2026-12-16], so both are configured explicitly. HSTS is owned by Caddy (it sees TLS); the app's HSTS writer is disabled to avoid duplicates.

| Header | SPA HTML and assets (Caddy) | `/api/**` (app) |
|---|---|---|
| `Content-Security-Policy` | `default-src 'self'; script-src 'self'; style-src 'self' 'sha256-38RhXrc7EdReTKsOm23ZPOCUgniTUUcjky8QOOrQx6o=' 'sha256-gYiS/BvZvRcK27JIXTuwhZ3hs2+VJ1X+2gUlE+farlg='; img-src 'self' data:; font-src 'self'; connect-src 'self'; manifest-src 'self'; worker-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self' https://auth.<domain>; upgrade-insecure-requests` | `default-src 'none'; frame-ancestors 'none'; base-uri 'none'` |
| `Referrer-Policy` | `no-referrer` (whole origin, RSVP-8: the token never leaves in a Referer, even before `replaceState`) | `no-referrer` |
| `Strict-Transport-Security` | `max-age=31536000; includeSubDomains` (no `preload` until the domain is final, Q-01) | (Caddy) |
| `X-Content-Type-Options` | `nosniff` | `nosniff` (Spring default) |
| `X-Frame-Options` | `DENY` (legacy browsers; CSP `frame-ancestors` is the real control) | `DENY` (Spring default) |
| `Permissions-Policy` | `camera=(), microphone=(), geolocation=(), payment=(), usb=()` | — |
| `Cross-Origin-Opener-Policy` | `same-origin` | — |
| `Cross-Origin-Resource-Policy` | `same-origin` | `same-origin` |
| `X-Robots-Tag` | `noindex, nofollow` on `/rsvp*` and `/invite*` | `noindex` |
| `Cache-Control` | A13 | A13 |

CSP notes:
- No `'unsafe-inline'`/`'unsafe-eval'`: Vite production builds emit external module scripts, and Tailwind emits a static stylesheet. React's `style` prop (seating canvas positions) is applied through the CSSOM, which `style-src` doesn't govern; a literal `style="…"` attribute in `index.html` would be blocked and must not be used.
- **Style hashes (D-61):** React Aria (react-aria 3.54) injects two constant `<style>` elements at runtime, which `style-src 'self'` alone blocks: `usePress` adds `@layer { [data-react-aria-pressable] { touch-action: pan-x pan-y pinch-zoom; } }` (`sha256-38RhXrc7EdReTKsOm23ZPOCUgniTUUcjky8QOOrQx6o=`, every pressable control; avoids the double-tap-zoom click delay), and `usePreventScroll` on iOS/iPadOS WebKit adds `@layer { * { overscroll-behavior: contain; } }` (`sha256-gYiS/BvZvRcK27JIXTuwhZ3hs2+VJ1X+2gUlE+farlg=`, every open modal; stops the page scrolling behind it). CSP3 hash sources allow exactly those texts in `<style>` elements without a nonce, so they work with Caddy's static hosting and need no `'unsafe-inline'`. The hashes live in `web/csp.ts`; `pnpm check:csp:browser` (CI) loads the build under this policy in desktop Chrome and emulated iOS WebKit and fails on any violation, so a React Aria upgrade that changes either text is caught; update the hash here and in `web/csp.ts` together.
- `form-action` doesn't fall back to `default-src`, and whether it applies to redirects after submission differs by browser (Chrome blocks, Firefox doesn't) [src: MDN "CSP: form-action", 2026-12-16]; the logout redirect to Keycloak (A10) is why `https://auth.<domain>` is listed.
- RSVP-8 "no third-party scripts" is enforced by `script-src 'self'` with no exceptions; no analytics, fonts or maps from other origins anywhere on the origin.
- The Vite dev server is exempt (CSP lives only in Caddy). Trusted Types (`require-trusted-types-for 'script'`) is a Phase 10 report-only candidate.

### A13. Caching
- All `/api/**` responses: `Cache-Control: no-store` (ADR-005 §5), including Problems, the export and `revealInvitationLink`. No `ETag`/conditional GET in the MVP (ADR-005 left it optional; polling payloads are small).
- `index.html`: `Cache-Control: no-cache` (always revalidated, so a deploy is picked up). Hashed assets `/assets/*`: `public, max-age=31536000, immutable`.

### A14. Authentication responses
- BFF chain, no or expired session on `/api/**` → **401 `unauthenticated`** (never a 302 for XHR, ADR-004 §3) with `WWW-Authenticate: Session realm="weddingflow"` (RFC 9110 §11.6.1 requires a challenge on 401; the scheme is informational, the SPA reacts to the Problem). The SPA then navigates top-level to `/oauth2/authorization/keycloak`. Post-login redirect is the fixed `/app` (no `redirect_uri`/`continue` parameter, so no open redirect); the SPA restores the intended route from `sessionStorage`.
- Public chain: every failure is the generic 404 `invalid-invitation`, never 401 (RSVP-7, LLD §9.1).

### A15. Versioning and backward compatibility
- Major version in the path (ADR-005 §1). Within `/api/v1` only **additive** changes: new endpoints, new optional request fields, new response fields, new enum values, new Problem types or extension members (RFC 9457 §3.2: clients "MUST ignore any such extensions that they don't recognize").
- **Breaking** (needs `/api/v2` for the affected resources, plus the owner's approval): removing/renaming a field, endpoint or `operationId`; making an optional request field required; narrowing validation; changing a status code, a Problem `type`, or a field's type or meaning.
- Why this matters already in the MVP: during a rolling deploy and for hours after it, open SPA tabs run the previous bundle against the new API.
- **Deploy order: API before SPA.** Unknown request properties are rejected (§A2), so a new bundle that sends a new optional field to an old API would get 400. Each release deploys the app first and swaps the SPA files in Caddy after the app is healthy; a field is used by the SPA only in a release after the one that added it to the API, or in the same release with this order.
- Deprecation: `Deprecation: @<unix-time>` (RFC 9745) and `Sunset: <HTTP-date>` (RFC 8594) on deprecated operations, plus `deprecated: true` in the spec; Sunset no earlier than 6 months after the Deprecation date once a mobile client exists (Phase 11). The breaking-change check (`oasdiff` against `main`, ADR-005 §2) is a Phase 6 dependency-gate item.

### A16. ADR-005 amendments (Phase 4)
**Done (PR #11):** ADR-005 carries "Amended by API.md §A16" notes; the amendments took effect with the combined Phase 3+4 API gate (approved 2026-12-16).

| # | ADR-005 says | Amendment | Source |
|---|---|---|---|
| 1 | §5: `Idempotency-Key` "optional and ignored elsewhere" on send and import commit | **Required** on `sendInvitations` and `commitImport` (400 `validation-failed` / `IDEMPOTENCY_KEY_REQUIRED` when missing); still ignored elsewhere. Quoted Structured-Field form accepted. Concurrent duplicates wait and replay instead of 409. Only successes are stored (§A6) | D-33, CONC §8 |
| 2 | §3: `errors[]` items are `pointer, code, message` | `pointer, code, detail`, matching the RFC 9457 §3 example's member names; plus the `traceId` extension on every Problem | RFC 9457 §3, LLD §10 |
| 3 | §3: key Problem types | Full catalog in [PROBLEM_TYPES](PROBLEM_TYPES.md). `wedding-archived` (409) also covers `CANCELLED` (D-37), keeping its slug; `temporarily-unavailable` (503 + `Retry-After: 1`) for `55P03`/`57014`/exhausted retries (D-36); the `idempotency-key-reused` slug for the 422 | D-36, D-37, LLD §10 |
| 4 | §4: "Partial updates: PATCH with JSON Merge Patch … final rules in Phase 4" | `Content-Type: application/merge-patch+json` required (415 otherwise); `version` mandatory in the patch; `null` clears; `DELETE` takes no version | §A5 |
| 5 | §1: non-CRUD actions are POST sub-resources | Applied to confirmed deletions too: `POST …/deletion` (wedding, WED-6) and `POST /api/v1/users/me/deletion` (PRV-4) replace LLD §3.2/§6.7/§6.8's `DELETE` with a body (RFC 9110 §9.3.5). `AccessIntent.DELETE` and ArchUnit R15 are unchanged | §A1 |
| 6 | §1: `page`, `size` (max 100), `sort` | `page` 0-based, default `size` 50, `sort=<field>,<dir>` with per-endpoint whitelist and `id` tie-breaker | §A3 |
| 7 | §5: conditional GET "optional optimization" | Not in the MVP: `no-store` everywhere | §A13 |
| 8 | (new) | Unknown request properties → 400; clients ignore unknown response properties and enum values; API deploys before the SPA | §A2, §A15 |
| 9 | (new) | `__Host-XSRF-TOKEN` CSRF cookie (D-45); no Caddy rate limiting, the app's limits are authoritative (D-41) | §A8, §A10 |
| 10 | §3 `wedding-archived` for writes to read-only weddings | `AccessIntent.MEMBERSHIP` (role changes, leaving) is allowed on `ARCHIVED`/`CANCELLED`, like `DELETE` (D-47); co-owner invite acceptance on a read-only wedding → 404 `invalid-invite` | §B0, §B2 |

---

## Part B — Endpoints

### B0. How to read the tables
- **Role · intent** = `WeddingAccess.require(weddingId, minRole, intent)` (LLD §3.2): `V` VIEWER, `E` EDITOR, `O` OWNER; intent `R` READ, `W` WRITE, `D` DELETE, `M` MEMBERSHIP. Non-member → 404; role too low → 403; `W` on an `ARCHIVED` or `CANCELLED` wedding → 409 `wedding-archived` (WED-4, D-37). `R`, `D` and `M` work on every status.
- **`AccessIntent.MEMBERSHIP` (D-47)** is a new intent value, used only by `updateMemberRole` and `removeMember` (ArchUnit R15 gets a matching rule: only `MembershipService` and the `WeddingAccess` implementation reference it). It is a separate value rather than more `DELETE` use cases because promoting someone is not a deletion, and R15's `DELETE` list stays exactly the privacy/lifecycle duties of D-37. On a read-only wedding it allows: an `OWNER` changing roles (incl. promoting someone to `OWNER`); any member leaving; and **the last `OWNER` leaving** (the ≥ 1 `OWNER` invariant of CONC §12 is relaxed for read-only weddings only). Such a wedding stays owned by its workspace (`wedding.workspace_id`), read-only, and is anonymized by retention (PRV-2) and deleted with the workspace owner's account (LLD §6.8 case A′/B). Demoting the last `OWNER` without leaving still returns `last-owner` on every status, so a demotion can never orphan a wedding; only leaving a read-only wedding can, deliberately (D-47). **On an ownerless read-only wedding** the remaining members can still read (every role), export the guest list (`EDITOR`, D-42), erase guests (`EDITOR`, PRV-3) and leave; nobody can promote anyone (`updateMemberRole` needs an `OWNER`) or call `deleteWedding`. The wedding stays like that until the workspace owner deletes their account (LLD §6.8 case A′, which then deletes it) or retention anonymizes it (PRV-2); THREAT_MODEL §9 lists this as a residual risk. "User" = any signed-in user, no wedding context.
- **Common errors** (not repeated per row): BFF endpoints: 400 `validation-failed`, 401 `unauthenticated`, 403 `forbidden` (role or CSRF), 404 `not-found`, 429 `rate-limited`, 503 `temporarily-unavailable`, 500 `internal-error`; plus 409 `wedding-archived` on `W`, and 409 `stale-version` on every versioned `PATCH`. Ids from another wedding in path or body → 404 (US-02).
- **Tx** = transaction and lock notes (lock levels L0–L8 plus L1a for `member_invite`, CONC §0.2). Every write is one transaction with `@RetryOnTransientDbError` (LLD §7.2) unless noted.
- Shared TypeScript-style types:
```ts
type UUID = string; type Instant = string; type LocalDate = string; type LocalTime = string;
type WeddingRole = 'OWNER' | 'EDITOR' | 'VIEWER';
type WeddingStatus = 'PLANNING' | 'COMPLETED' | 'ARCHIVED' | 'CANCELLED';
type AgeGroup = 'ADULT' | 'CHILD' | 'INFANT';
type Page<T> = { items: T[]; page: number; size: number; totalItems: number };
type TagRef = { id: UUID; name: string };
type Locale = 'en' | 'he';
```

### B1. Identity and account (`wedding` module hosts these, LLD §3.2; `identity` below it)

| operationId | Method and path | Role · intent | Success | Errors (beyond common) | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `getMe` | `GET /api/v1/users/me` | User | 200 `Me` | — | Read-only; RLS keyed by `app.user_id` (TEN §3.3). Bootstraps the CSRF cookie (A10) | IAM-3, IAM-4 |
| `getAccountDeletionPreview` | `GET /api/v1/users/me/deletion-preview` | User | 200 `DeletionPreview` | — | Read-only; classification of LLD §6.8 (cases A, A′, B, C) | PRV-4, D-17, D-39 |
| `deleteAccount` | `POST /api/v1/users/me/deletion` | User | 204; session invalidated, `Set-Cookie` clears `__Host-SESSION` | 409 `last-owner` (D-39, names the wedding; only for a `PLANNING`/`COMPLETED` wedding in another workspace, because on a read-only one the user may leave, D-47); 409 `stale-version` `code = PREVIEW_CHANGED` (hash mismatch); 400 confirmation ≠ `DELETE` | One tx, weddings in ascending id under L1 (LLD §6.8); Keycloak user deleted after commit by `AccountDeleted` | PRV-4, D-17, D-39, D-40 |
| — | `POST /logout` | Session | 302 to Keycloak end-session (`id_token_hint`, fixed `post_logout_redirect_uri`) | 403 CSRF | Form post (A10) | IAM-7 |

```ts
type Me = {
  user: { id: UUID; displayName: string | null; email: string | null; emailVerified: boolean; locale: Locale };
  workspaces: { id: UUID; name: string; kind: 'PERSONAL'; role: 'OWNER' | 'MEMBER' }[];
  weddings: { id: UUID; displayName: string; eventDate: LocalDate; status: WeddingStatus;
              role: WeddingRole; inMyWorkspace: boolean }[];          // sorted by eventDate, id
};
type DeletionPreview = {
  previewHash: string;   // base64url SHA-256 of the canonical classification (ids, case, counts)
  transfers: { weddingId: UUID; displayName: string; toMemberDisplayName: string | null }[];   // cases A, A′ (with an OWNER)
  deletions: { weddingId: UUID; displayName: string; households: number; guests: number }[]; // case B, and case A′ with no OWNER left (D-47)
  membershipsRemoved: { weddingId: UUID; displayName: string; role: WeddingRole;
                        leavesWithoutOwner: boolean }[];   // case C; true = last OWNER of a read-only wedding (D-47)
  blockers: { weddingId: UUID; displayName: string; reason: 'LAST_OWNER' }[];   // D-39: PLANNING/COMPLETED only; promote someone first
};
type DeleteAccountRequest = { confirmation: 'DELETE'; previewHash: string };
```

### B2. Wedding members and co-owner invites (IAM-5, IAM-6, D-26)

| operationId | Method and path | Role · intent | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `listMembers` | `GET …/members` | V · R | 200 `Member[]` | — | ≤ a handful of rows; names from `UserDirectory` | IAM-5 |
| `updateMemberRole` | `PATCH …/members/{userId}` | O · **M** | 200 `Member` | 409 `last-owner` (demoting the last `OWNER`, every status) | L1 `FOR NO KEY UPDATE` on the wedding, then **re-read the caller's own membership in a new statement** and re-apply the requirement (no longer a member → 404, no longer `OWNER` → 403 `ROLE`), count owners (CONC §12); audit `MEMBER_ROLE_CHANGED`. Allowed on read-only weddings (D-47) | IAM-6, D-47 |
| `removeMember` | `DELETE …/members/{userId}` | O · **M**, or **any role for `userId` = self** (leave) | 204 | 409 `last-owner` (removing or leaving as the last `OWNER` of a `PLANNING`/`COMPLETED` wedding; removing *another* last `OWNER` on every status); 404 / 403 `ROLE` when the caller's own membership changed while waiting for L1 | As above, including the re-check under L1 (`OWNER` for removing someone else, any role for leaving); audit `MEMBER_REMOVED`. Allowed on read-only weddings; there only the last `OWNER` removing **themselves** is exempt (D-47, B0, CONC §12) | IAM-6, D-47 |
| `listMemberInvites` | `GET …/member-invites` | O · R | 200 `MemberInvite[]` (pending and expired, not closed) | — | Invitee emails are visible to owners only | IAM-6 |
| `createMemberInvite` | `POST …/member-invites` | O · W | 201 `MemberInvite`, `Location` | 409 `wedding-archived` (no invites into a read-only wedding); 409 `invite-pending` (concurrent create to the same address, 23505); 429 (W1) | New invite revokes any open one for the same address in the same tx (LLD §5.4); token hash + ciphertext; enqueues `MEMBER_INVITE` (rendered at send time, HLD §6.3); audit `INVITE_CREATED`. Inviting an existing member's address → 400 `code = ALREADY_MEMBER` | IAM-6 |
| `revokeMemberInvite` | `DELETE …/member-invites/{inviteId}` | O · W | 204 (also when already closed) | — | Conditional update nulls the token; cancels the queued email; audit `INVITE_REVOKED`. On a read-only wedding nothing is left to revoke: archiving and cancelling already revoked every pending invite (B3) | IAM-6 |
| `acceptMemberInvite` | `POST /api/v1/member-invites/acceptance` | User (no wedding context) | 200 `AcceptMemberInviteResponse` | **404 `invalid-invite`** for unknown, expired, revoked, used, **email mismatch or unverified email** (identical body, D-26), **or a wedding that is `ARCHIVED` or `CANCELLED`** (D-37; a backstop for the race with the transition, CONC §15.1); 429 (U2) | Definer lookup `resolve_member_invite_token` (TEN §4.2), then the wedding status check (read inside the `wedding` module from its own table, after binding the wedding; no `WeddingQueries` call is needed because acceptance is the module's own use case), then the single-use conditional update + `wedding_member` insert + audit `INVITE_ACCEPTED` in one tx; existing member keeps the higher role (LLD §5.4); mismatch → security log `INVITE_EMAIL_MISMATCH` | IAM-6, D-26 |

**Invite link format (design choice, not an owner decision; it mirrors D-22):** `https://app.<domain>/invite#<token>` (43 base64url chars in the fragment). The token travels in the JSON **body** of `acceptMemberInvite`, never in a path, query or header, and the body is never logged (the HLD §9.1 log-scanning test extends to this endpoint, AT-14). Not the `Authorization` header: that header is the BFF chain's future Bearer selector (HLD §7.5). SPA handling:
1. On load of `/invite`, read the fragment and remove it at once with `history.replaceState` (`no-referrer` covers the instant before).
2. Store `{ token, expiresAt: now + 1 h }` in `sessionStorage` (tab-scoped, same-origin), because the fragment doesn't survive the OIDC round trip; ignore and delete an entry past `expiresAt`.
3. Sign in if needed, then post the token once.
4. **Delete the entry on every terminal outcome** (200, 404, 429, any other non-retryable 4xx) and on logout. A 5xx or network error (after the D-36 retry) is **not** terminal: the entry is kept, still bounded by `expiresAt`, so the page's "Try again" can post it again (D-71). A 401 isn't terminal either: the entry stays for the sign-in round trip (step 3).
5. A brand-new partner who verifies their email in a new tab (Keycloak's verification link) has no `sessionStorage` there: the SPA shows "open your invite link again" (the invite is still unused, so the link still works).

Exposure versus the RSVP token: the only extra place is `sessionStorage` for ≤ 1 h, reachable only by script on our origin (XSS, TM-I6), which could act as the user anyway; and the token is useless without the invited, verified email (D-26).

```ts
type Member = { userId: UUID; displayName: string | null; email: string | null; role: WeddingRole;
                joinedAt: Instant; version: number };
type UpdateMemberRoleRequest = { role: WeddingRole; version: number };      // merge patch
type MemberInvite = { id: UUID; email: string; role: 'OWNER' | 'EDITOR'; status: 'PENDING' | 'EXPIRED';
                      expiresAt: Instant; createdAt: Instant; invitedByUserId: UUID };
type CreateMemberInviteRequest = { email: string /* ≤320, stored lower-case */; role: 'OWNER' | 'EDITOR' };
type AcceptMemberInviteRequest = { token: string /* ^[A-Za-z0-9_-]{43}$ */ };
type AcceptMemberInviteResponse = { weddingId: UUID; role: WeddingRole };
```

### B3. Weddings, lifecycle, meal options (WED-1…7, D-23, D-28, D-37)

| operationId | Method and path | Role · intent | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `createWedding` | `POST /api/v1/weddings` | User | 201 `Wedding`, `Location` | — | New id bound as the RLS context before insert (DBD §1); creates the `OWNER` membership in the user's personal workspace | WED-1, WED-7 |
| `getWedding` | `GET …` | V · R | 200 `Wedding` | — | | WED-1 |
| `updateWedding` | `PATCH …` | E · W | 200 `Wedding` | 409 `stale-version` | `@Version` (CONC §10). `eventDate`/`timeZone` changes re-evaluate the RSVP window and lifecycle on the next job run | WED-2 |
| `cancelWedding` | `POST …/cancellation` | O · W | 200 `Wedding` | 409 `wedding-not-planning`; 409 `stale-version` | Conditional `UPDATE … WHERE status = 'PLANNING' AND version = :v`; irreversible (D-23); in the same tx revokes every pending co-owner invite and cancels its queued `MEMBER_INVITE` email (`OutboundEmails.cancel`; `OutboundEmails` is in `notification`, called in the allowed direction `wedding → notification`); lock order L1 → L1a (`member_invite`) → L8 (CONC §0.2); publishes `WeddingStatusChanged` (queued invitation emails cancelled); audit `WEDDING_CANCELLED`. Afterwards the wedding is read-only (D-37). The lifecycle job's `COMPLETED → ARCHIVED` transition revokes pending invites the same way | WED-3, D-23, D-37 |
| `deleteWedding` | `POST …/deletion` | O · **D** | 204 | 400 `code = CONFIRMATION_MISMATCH` | `confirmName` equals `displayName` (trimmed, case-sensitive). L1 `FOR UPDATE`, `WeddingDeleted` listeners, end phase, `cancelAll` (LLD §6.7, D-28, D-35); audit `WEDDING_DELETED` survives (D-20). Works on every status | WED-6, D-28 |
| `listMealOptions` | `GET …/meal-options?includeRetired=false` | V · R | 200 `MealOption[]` (by `sortOrder`, `name`) | — | | WED-5 |
| `createMealOption` | `POST …/meal-options` | E · W | 201 `MealOption` | 409 `name-taken`; 400 `validation-failed` with `LIMIT_REACHED` (a 21st active option); 409 `wedding-archived` also when the wedding became read-only while waiting for L1 | Unique among active options (DBD §4.2); ≤ 20 active options per wedding, counted under L1 together with the status re-check | WED-5 |
| `updateMealOption` | `PATCH …/meal-options/{mealOptionId}` | E · W | 200 `MealOption` | 409 `name-taken` | | WED-5 |
| `retireMealOption` | `DELETE …/meal-options/{mealOptionId}` | E · W | 204 | — | Retire, not delete (DBD §4.2): existing answers and DSH-2 totals keep it | WED-5 |

```ts
type Wedding = {
  id: UUID; displayName: string; partner1Name: string; partner2Name: string | null;
  eventDate: LocalDate; startTime: LocalTime | null; timeZone: string; venueName: string | null;
  venueAddress: string | null; currency: string; rsvpDeadline: LocalDate | null;
  expectedGuestCount: number | null; locale: Locale; invitationMessage: string | null;
  contactEmail: string | null;   // slice 7.9 (D-85): the couple's address, Reply-To of guest emails
  status: WeddingStatus; completedAt: Instant | null; archivedAt: Instant | null; cancelledAt: Instant | null;
  myRole: WeddingRole; version: number; createdAt: Instant; updatedAt: Instant;
};
type CreateWeddingRequest = Omit<Wedding, 'id' | 'status' | 'completedAt' | 'archivedAt' | 'cancelledAt'
                                 | 'myRole' | 'version' | 'createdAt' | 'updatedAt'>;   // nullable fields optional; locale defaults to 'en'
type UpdateWeddingRequest = Partial<CreateWeddingRequest> & { version: number };      // merge patch
type CancelWeddingRequest = { version: number };
type DeleteWeddingRequest = { confirmName: string };
type MealOption = { id: UUID; name: string; sortOrder: number; retired: boolean; version: number };
type CreateMealOptionRequest = { name: string; sortOrder?: number };
type UpdateMealOptionRequest = { name?: string; sortOrder?: number; version: number }; // merge patch
```
Validation (DBD §4.2): `displayName` 1–200; partner names ≤ 200 (`partner1Name` required); `venueName` ≤ 200; `venueAddress` ≤ 500; `invitationMessage` ≤ 2,000 (plain text, rendered escaped and never auto-linked, TM-A5); `expectedGuestCount` 0–5,000; `rsvpDeadline ≤ eventDate`; on create `eventDate ≥ today` in `timeZone`; meal `name` 1–100, `sortOrder` 0–1,000.

**Contact email (slice 7.9, A-09, D-85).** `contactEmail` is optional on create and in the merge patch (`null` or blank clears it), trimmed, case kept, and refused with `INVALID_EMAIL` unless it is one ASCII address in the HTML Standard's "valid email address" shape (the `<input type="email">` rule; no leading, trailing or doubled dot in the local part; at most 320 characters). That is stricter than §A4's general rule because it becomes a `Reply-To` header, which the SMTP transport parses strictly: a typo must fail the save, not the guests' emails. Every member reads it (it's in `Wedding`); `EDITOR`+ set it, like the other details. When set, `INVITATION` and `RSVP_CONFIRMATION` emails carry it as `Reply-To`, read at render time (so a change applies to every email not yet sent); when not set they have none. The RSVP page never shows it (UX.md §6.15), and co-owner invite emails (`MEMBER_INVITE`) don't use it.

### B4. Households, guests, tags, bulk actions, erasure (GST-1…4, GST-8/9, PRV-3, D-27, D-38)

| operationId | Method and path | Role · intent | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `listHouseholds` | `GET …/households?page&size&sort` | V · R | 200 `Page<Household>` | — | `sort`: `displayName` (default), `createdAt` | GST-1 |
| `searchHouseholds` | `POST …/households/search?page&size&sort`, body `SearchRequest` | V · R | 200 `Page<Household>` | — | As `listHouseholds`, plus the name search `q` in the body (§A3, G-4). Read-only | GST-1 |
| `createHousehold` | `POST …/households` | E · W | 201 `HouseholdDetail`, `Location` | 404 unknown `tagIds` | Household + 0–20 members + `HouseholdCreated` → invitation (INV-1) in one tx. **Add guest (D-112):** with exactly one guest, `displayName` may be absent or blank and the household is named "First Last" (a solo guest); with any other number of guests a blank name is 400 `REQUIRED` at `/displayName` | GST-1, GST-2, INV-1 |
| `getHousehold` | `GET …/households/{householdId}` | V · R | 200 `HouseholdDetail` | — | Each member carries its current RSVP answer (G-1); **dietary notes only for `EDITOR`+ (D-57)**, see §B10 | GST-1 |
| `updateHousehold` | `PATCH …/households/{householdId}` | E · W | 200 `Household` | 409 `stale-version` | L3 `FOR NO KEY UPDATE` (serializes with an in-flight RSVP, CONC §5 test e). Lowering `plusOneAllowance` below the current number of plus-ones → 409 `code = ALLOWANCE_BELOW_PLUS_ONES` (type `conflict`) | GST-1 |
| `deleteHousehold` | `DELETE …/households/{householdId}` | E · W | 204 | — | `HouseholdDeleted` first, L2 → L3 → L4 asc → `GuestDeleted` per member → end phase deletes the invitation (D-35, LLD §4.2); audit `HOUSEHOLD_DELETED` | GST-1, GST-9 |
| `listGuests` | `GET …/guests` (filters below) | V · R | 200 `Page<GuestListItem>` | — | Facet filters via `GuestFacetProvider` id sets (LLD §3.3); ≤ 500 ms (PRD §6) | GST-3 |
| `searchGuests` | `POST …/guests/search` (same filters as query parameters), body `SearchRequest` | V · R | 200 `Page<GuestListItem>` | — | As `listGuests`, plus the name search `q` in the body (§A3, G-4). Read-only | GST-3 |
| `createGuest` | `POST …/guests` | E · W | 201 `Guest`, `Location` | 404 household; 409 `conflict` `ANONYMIZED` (anonymized household, D-78) | origin `MANUAL`. L3 on the household `FOR NO KEY UPDATE` first, so it serializes with an erasure that anonymizes it (CONC §7) | GST-2, D-78 |
| `bulkCreateSoloGuests` | `POST …/guests/bulk-create` + **`Idempotency-Key`** | E · W | 200 `{ created: { guestId, householdId }[] }` (request order) | 400 missing key, `TOO_FEW_ITEMS`/`TOO_MANY_ITEMS` at `/guests`, field codes at `/guests/<i>/<field>`; 404 an unknown or foreign tag or relation type; 422 `idempotency-key-reused`; 429 (W7) | **"Add from contacts" and "Add several guests" (D-119).** 1–200 `NewGuest`s, each a **solo guest** (D-112): a household of one named "First Last" with the person's email and phone as its contact, `HouseholdCreated` → its invitation, the guest (origin `MANUAL`), its relation (D-116) and tags, all in one transaction (all or nothing). The tenant is the path's wedding, checked against membership; tags and relation types are held `FOR KEY SHARE`. A replay returns the stored ids (never names or contacts, §A6). No audit row, as `createHousehold` | GST-13, GST-14, GST-17, D-112 |
| `getGuest` | `GET …/guests/{guestId}` | V · R | 200 `Guest` | — | | GST-2 |
| `updateGuest` | `PATCH …/guests/{guestId}` | E · W | 200 `Guest` | 409 `capacity-exceeded` (an infant's `needsSeat` false→true at a full table, CONC §13) | L3 household `FOR NO KEY UPDATE`, then L4 guest (D-112: so the solo name can follow), then `GuestSeatRequirementChanged` (L6 → L7). A name change renames the household too while it has exactly one member, isn't erased, and its name still equals the guest's previous automatic name (D-112); that bumps the household's `version`. Changing `householdId` here is **not** allowed (400); use `moveGuests` | GST-2, D-19 |
| `deleteGuest` | `DELETE …/guests/{guestId}` | E · W | 204 | — | L3 → L4 `FOR UPDATE` with `… AND household_id = :h` (re-checks the household read before L3; 0 rows → the guest moved in between: `ConcurrentMoveDetected`, retried by `@RetryOnTransientDbError`, 503 `temporarily-unavailable` after 3 attempts, LLD §7.2) → `GuestDeleted` (answer L5, seat L7) (CONC §7); audit `GUEST_DELETED`. **D-80:** a household the deletion leaves with erased members and no un-erased one (some remain, or none remain because its erased members were deleted too) is anonymized and its link revoked as after an erasure; a household emptied of live members only is left as it is. Its invitation is locked first (L2, `GuestDeletionStarting`, read unlocked and re-checked under L3; a household that qualifies only under L3 → `ConcurrentMoveDetected` re-run). | GST-2, GST-9 |
| `eraseGuest` | `POST …/guests/{guestId}/erasure` | E · **D** | 200 `Guest` (anonymized) | — | `GuestErased`: placeholders, keys recomputed, dietary notes nulled, history scrubbed; the household too once no un-erased member is left, whether the guest was its only member or the last of several erased one at a time (DBD §6, D-77, D-78), and then its invitation link is revoked for good: token hash and ciphertext nulled and `anonymized_at` set, as retention does, and its queued invitation email cancelled, so the old link no longer resolves; audit `GUEST_ERASED` (ids only, replayable after a restore, D-31). Idempotent. Works on `ARCHIVED`/`CANCELLED` (D-37) | PRV-3 |
| `bulkTagGuests` | `POST …/guests/bulk-tag` | E · W | 200 `{ updatedGuests: number }` | 404 unknown tag or guest | Link rows only, no versions; all-or-nothing | GST-4, GST-8 |
| `bulkDeleteGuests` | `POST …/guests/bulk-delete` | E · W | 200 `{ deleted: number }` | 404 (any id unknown or in another wedding; nothing deleted) | No versions (§A5). Households locked L3 ascending, then guests L4 ascending, each L4 with `… AND household_id = :h` (as `deleteGuest`; 0 rows → `ConcurrentMoveDetected` re-run, CONC §7, LLD §7.2); all-or-nothing; one audit `GUEST_DELETED` per guest. D-80 as for `deleteGuest`, the invitations locked ascending | GST-8, GST-9 |
| `moveGuests` | `POST …/guests/move` | E · W | 200 `{ moved: Guest[] }` | 409 `stale-version` (guest version or current household differs from the request); 400 target = a source household; 409 `conflict` `ANONYMIZED` (anonymized target household or guest, D-78) | `GuestHouseholdChanged` first: L2 on every involved invitation ascending, `rsvp_version + 1`; L3 on the target and every source household `FOR NO KEY UPDATE`, ascending (CONC §7); L4 asc; end phase re-attaches the moved guests' answers to the target household (D-100 amends D-27; D-35, LLD §6.6): attending, meal and notes are kept, the source's history stays, the target's link shows them. **D-83:** a source household the move leaves with erased members and no un-erased one is anonymized and its link revoked, as after an erasure or a deletion (D-78, D-80); one emptied of live members only is left as it is. Moved `PLUS_ONE` → `MANUAL` (D-38). Seats kept, D-15 flags unchanged. Open RSVP forms of the affected households get `stale-rsvp`. Audit `GUESTS_MOVED` | GST-8, D-27, D-38, D-78, D-83 |
| `listTags` | `GET …/tags` | V · R | 200 `Tag[]` (by name) | — | ≤ 200 tags per wedding | GST-4 |
| `createTag` | `POST …/tags` | E · W | 201 `Tag` | 409 `name-taken` | | GST-4 |
| `updateTag` | `PATCH …/tags/{tagId}` | E · W | 200 `Tag` | 409 `name-taken` | rename | GST-4 |
| `deleteTag` | `DELETE …/tags/{tagId}` | E · W | 204 | — | Cascades `guest_tag` (intra-module) | GST-4 |

`listGuests` / `searchGuests` parameters: `householdId`; `tagId` (repeatable, any-of); `ageGroup` (repeatable); `rsvpStatus` ∈ `ATTENDING|DECLINED|NO_ANSWER` (repeatable); `seating` ∈ `SEATED|UNSEATED|NEEDS_ATTENTION` (repeatable); `origin` (repeatable); `mealOptionId` (repeatable, any-of: attending guests whose answer has that meal; G-1, slice 7.5); `sort` ∈ `lastName` (default; then `firstName`, `id`), `firstName`, `householdName`, `createdAt`; `page`, `size`. `NO_ANSWER` and `UNSEATED` use the provider's `Exclude` sets (LLD §3.3). "Seated + no answer" is `seating=SEATED&rsvpStatus=NO_ANSWER` (since D-100 a move keeps the answer, so this lists guests seated before they ever answered).

```ts
type GuestOrigin = 'MANUAL' | 'IMPORT' | 'PLUS_ONE';
type Household = { id: UUID; displayName: string; contactEmail: string | null; contactPhone: string | null;
                   plusOneAllowance: number; notes: string | null; memberCount: number /* erased members excluded, D-84 */;
                   anonymized: boolean; version: number; createdAt: Instant; updatedAt: Instant };
type HouseholdDetail = Household & { members: HouseholdMemberDetail[] };   // invitation: listInvitations?householdId=
type HouseholdMemberDetail = Guest & { rsvp: GuestRsvp | null };   // G-1; null = no answer
type GuestRsvp = { attending: boolean; mealOptionId: UUID | null; answeredAt: Instant;
                   dietaryNotes: string | null;          // always null when dietaryNotesRedacted (D-57)
                   dietaryNotesRedacted: boolean };      // true iff the caller is a VIEWER, whatever the answer holds
type PersonName = { firstName: string; lastName: string | null };   // G-8; the SPA formats it (order, <bdi>)
type SearchRequest = { q: string /* 2..100, A4 normalization */ };   // body of the …/search operations (G-4)
type NewGuest = { firstName: string; lastName?: string; ageGroup?: AgeGroup /* ADULT */; needsSeat?: boolean;
                  email?: string; phone?: string; notes?: string; tagIds?: UUID[] };
type CreateHouseholdRequest = { displayName?: string | null /* required unless exactly one guest, D-112 */; contactEmail?: string; contactPhone?: string;
                                plusOneAllowance?: number /* 0 */; notes?: string; guests?: NewGuest[] };
type UpdateHouseholdRequest = Partial<Omit<CreateHouseholdRequest, 'guests'>> & { version: number };
type Guest = { id: UUID; householdId: UUID; firstName: string; lastName: string | null; ageGroup: AgeGroup;
               needsSeat: boolean; email: string | null; phone: string | null; notes: string | null;
               origin: GuestOrigin; tags: TagRef[]; anonymized: boolean; version: number;
               createdAt: Instant; updatedAt: Instant };
type CreateGuestRequest = NewGuest & { householdId: UUID };
type BulkCreateSoloGuestsRequest = { guests: NewGuest[] /* 1..200, D-119 */ };
type BulkCreateSoloGuestsResponse = { created: { guestId: UUID; householdId: UUID }[] /* request order */ };
type UpdateGuestRequest = Partial<Omit<NewGuest, 'tagIds'>> & { tagIds?: UUID[] /* replaces */; version: number };
type GuestListItem = Omit<Guest, 'notes'> & { householdName: string;
                     householdMemberCount: number;   // D-112: members not erased; 1 = a solo guest, shown without household wording
                     rsvpStatus: 'ATTENDING' | 'DECLINED' | 'NO_ANSWER';
                     seating: 'SEATED' | 'UNSEATED' | 'NEEDS_ATTENTION';
                     mealOptionId: UUID | null;        // G-1: the attending answer's meal; never dietary notes
                     tableId: UUID | null; tableName: string | null;   // G-8: tableId set iff seating is SEATED or NEEDS_ATTENTION
                     tableNumber: number | null };   // D-98: the table's number; tableName is its custom or group name (D-97), null when it is named by its number only
type Tag = { id: UUID; name: string; guestCount: number; version: number };
type BulkTagRequest = { guestIds: UUID[] /* 1..1000 */; addTagIds?: UUID[]; removeTagIds?: UUID[] };
type VersionedRef = { id: UUID; version: number };
type BulkDeleteGuestsRequest = { guestIds: UUID[] /* 1..1000, distinct */ };
type MoveGuestsRequest = { targetHouseholdId: UUID;
                           guests: (VersionedRef & { fromHouseholdId: UUID })[] /* 1..100 */ };
```
Validation (DBD §4.3): household `displayName` 1–200, `notes` ≤ 2,000, `plusOneAllowance` 0–10; guest `firstName` 1–100, `lastName` ≤ 100, `notes` ≤ 2,000; `needsSeat` must be `true` for `ADULT`/`CHILD` (D-19; omitted → `true`, infants → `false`); tag `name` 1–50; `addTagIds ∩ removeTagIds = ∅`. Erased/anonymized guests and households are read-only except deletion (PATCH → 409 `code = ANONYMIZED`, type `conflict`).

**D-106, plus-ones per person (V15):** `Guest`, `HouseholdMemberDetail` and `GuestListItem` gain `plusOneAllowance: number` (0–10), `broughtByGuestId: UUID | null` and `broughtByName: string | null` (the bringer's full name, for "Dana +1"); `SeatingGuest` gains `broughtByGuestId` and `broughtByName`. `createGuest`, `createHousehold` (`guests[]`) and `updateGuest` accept `plusOneAllowance`; above 0 only for an `ADULT` who isn't a `PLUS_ONE` (`ADULTS_ONLY`), else `OUT_OF_RANGE`. `updateGuest` lowering it below the plus-ones the guest already brought → 409 `conflict` (`code = ALLOWANCE_BELOW_PLUS_ONES`); a change takes the household's L3 first, like `updateHousehold`. The household's `plusOneAllowance` is now the **pool** for plus-ones nobody brought (existing plus-ones keep counting there), so its `ALLOWANCE_BELOW_PLUS_ONES` counts only unattributed plus-ones. `brought_by_guest_id` is set when the plus-one is named and never changes, except: `deleteGuest`/`bulkDeleteGuests` of the bringer make their plus-ones ordinary guests (origin `MANUAL`, bringer cleared, as D-38); `moveGuests` of a bringer moves their plus-ones along (re-checked under L3; they keep the attribution); a plus-one moved alone becomes `MANUAL` (D-38); erasing the bringer keeps the attribution (`broughtByName` then shows whatever the erasure left of the name). The export gains `guest_plus_one_allowance` and `brought_by` (export-only on import).

### B4a. Relations, relation types and guest links (GST-10…12, D-116)

**D-122, plus-ones share their host's relation (GST-16):** on **creation** (the RSVP's `addPlusOne`, the only path that creates a plus-one), a plus-one with a host copies the host's `side`, `relation` / `relationTypeId` and `closeness`; a household-pool plus-one copies them only when every un-erased adult of the household who isn't a plus-one has the same four values, else none. `createGuest`, `createHousehold` and the import never create plus-ones, so they are unchanged. On **`updateGuest`**, when the host's relations change, the parts that changed (side; relation with its type; closeness; clearing included) are written to the un-erased plus-ones it brought, in the same transaction: L3 on the household, then L4 on the guest and its plus-ones together in ascending id (CONCURRENCY §7a); each changed plus-one gets a new `version`; the response is the host only. On **`bulkSetGuestRelations`**, see the row below. A plus-one can still be edited directly; the host's next change overwrites it (no override flag). No audit entry, as for any guest edit. V21 backfilled the existing plus-ones (MIGRATIONS §3).

| operationId | Method and path | Role · intent | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `listRelationTypes` | `GET …/relation-types` | V · R | 200 `RelationType[]` (by name) | — | ≤ 50 per wedding | GST-11 |
| `createRelationType` | `POST …/relation-types` | E · W | 201 `RelationType`, `Location` | 409 `name-taken` (also a built-in name: Family, Friends, Work, Other); 400 `LIMIT_REACHED` (pointer `""`) | L1 for the cap. `category` defaults to `OTHER` | GST-11 |
| `updateRelationType` | `PATCH …/relation-types/{relationTypeId}` (merge patch) | E · W | 200 `RelationType` | 409 `name-taken`; 409 `stale-version` | Rename or re-categorize; the guests follow (their effective relation is the category) | GST-11 |
| `deleteRelationType` | `DELETE …/relation-types/{relationTypeId}` | E · W | 204 | — | Its guests keep the type's category as their relation, versions bumped (L4 asc, then the type; CONCURRENCY §7a) | GST-11 |
| `bulkSetGuestRelations` | `POST …/guests/bulk-relations` | E · W | 200 `{ guests: Guest[] }` | 404 (any id unknown or in another wedding, or the relation type); 409 `conflict` `ANONYMIZED`; 409 `stale-version` (a guest moved meanwhile) | "Apply to the whole family" and "Set relation". Only the fields present are set (`null` clears); at least one. L3 asc, L4 asc; only the rows that change get a new version; all-or-nothing. D-122: the parts set also go to the plus-ones every listed guest brought (locked with them, L4 asc; erased ones skipped); they are not in the response | GST-10, GST-16 |
| `listGuestLinks` | `GET …/guest-links?guestId` | V · R | 200 `GuestLink[]` | — | Without `guestId`, the wedding's links; with it, the links of that guest on either end | GST-12 |
| `createGuestLink` | `POST …/guest-links` | E · W | 201 `GuestLink`, `Location` | 404 a guest of another wedding or unknown; 400 `DUPLICATE_VALUE` at `/guestBId` (a guest linked to themselves); 409 `conflict` `LINK_EXISTS` (the pair, in either order); 400 `LIMIT_REACHED` (2,000) | Symmetric: stored once, `a` the lower id | GST-12 |
| `updateGuestLink` | `PATCH …/guest-links/{linkId}` (merge patch) | E · W | 200 `GuestLink` | 409 `stale-version` | The label only | GST-12 |
| `deleteGuestLink` | `DELETE …/guest-links/{linkId}` | E · W | 204 | — | Also deleted with either guest, on erasure and at retention | GST-12 |

```ts
type GuestSide = 'BRIDE' | 'GROOM' | 'BOTH';
type RelationCategory = 'FAMILY' | 'FRIENDS' | 'WORK' | 'OTHER';
type Closeness = 'IMMEDIATE' | 'EXTENDED' | 'ACQUAINTANCE';
// Guest, HouseholdMemberDetail and GuestListItem gain:
//   side: GuestSide | null; relation: RelationCategory | null /* effective: built-in, or the type's category */;
//   relationTypeId: UUID | null; relationTypeName: string | null; closeness: Closeness | null
// NewGuest and UpdateGuestRequest gain side?, relation?, relationTypeId?, closeness? (null clears on update);
// relation and relationTypeId are mutually exclusive (400 MUTUALLY_EXCLUSIVE at /relationTypeId), and on update
// setting one clears the other.
type RelationType = { id: UUID; name: string /* 1..50, as tag names */; category: RelationCategory; guestCount: number; version: number };
type CreateRelationTypeRequest = { name: string; category?: RelationCategory /* OTHER */ };
type UpdateRelationTypeRequest = { name?: string; category?: RelationCategory; version: number };
type BulkSetRelationsRequest = { guestIds: UUID[] /* 1..1000 */; side?: GuestSide | null; relation?: RelationCategory | null;
                                 relationTypeId?: UUID | null; closeness?: Closeness | null };
type GuestLink = { id: UUID; a: { id: UUID; name: string }; b: { id: UUID; name: string }; label: string | null /* ≤ 50 */;
                   version: number; createdAt: Instant };
type CreateGuestLinkRequest = { guestAId: UUID; guestBId: UUID; label?: string | null };
type UpdateGuestLinkRequest = { label?: string | null; version: number };
```
`listGuests` / `searchGuests` also take `side` ∈ `BRIDE|GROOM|BOTH|NONE`, `relation` ∈ `FAMILY|FRIENDS|WORK|OTHER|NONE` (the effective relation; `NONE` = not set) and `relationTypeId` (each repeatable, any-of). The CSV (§B5) has `side`, `relation` and `closeness` after `notes`: `relation` holds a built-in code or a relation type's name (an unknown name is created as an `OTHER` type at commit, under the cap); bad codes are `UNKNOWN_VALUE` per row. The AI seating suggestion (§B9a) gets the codes, the relation type names and the links by alias, never a link's label.

### B5. CSV import and export (GST-5/6/7, US-03)

| operationId | Method and path | Role · intent | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `createImport` | `POST …/imports` (`multipart/form-data`, part `file`) | E · W | 201 `ImportBatch`, `Location` | 413 `payload-too-large` (> 1 MB); 400 `code = CSV_ENCODING` (not UTF-8, or a NUL) / `CSV_HEADER` / `CSV_TOO_MANY_ROWS` (> 2,000); 400 `MALFORMED_BODY` at `/file` (unparseable CSV, > 16,384 fields in a row) | Strict UTF-8 (BOM stripped), parsed in memory (≤ 1 MB), preview JSONB, `expires_at = now + 24 h` (LLD §6.2). ≤ 5 s for 2,000 rows (PRD §6) | GST-5, GST-6 |
| `getImport` | `GET …/imports/{importId}` | E · R | 200 `ImportBatch` | 404 after purge | `E` because the preview is raw PII | GST-5 |
| `listImportRows` | `GET …/imports/{importId}/rows?filter=ALL\|ERRORS\|DUPLICATES&page&size` | E · R | 200 `Page<ImportRow>` | 409 `import-not-committable` (preview already nulled) | Rows in `rowNo` order | GST-5, US-03 |
| `commitImport` | `POST …/imports/{importId}/commit` + **`Idempotency-Key`** | E · W | 200 `ImportResult` | 400 missing key; 422 `idempotency-key-reused`; 409 `import-not-committable` (cancelled or expired); 409 `stale-version` | L0 key → L0 batch `FOR UPDATE` → households, `HouseholdCreated` → invitations, guests, tag links; `statement_timeout` 60 s; all-or-nothing (CONC §9). `COMMITTED` batch → replays `result`. Audit `IMPORT_COMMITTED` | GST-5, D-33 |
| `cancelImport` | `DELETE …/imports/{importId}` | E · W | 204 | 409 `import-not-committable` (already committed) | Status `CANCELLED`, preview nulled | GST-5 |
| `exportGuests` | `GET …/exports/guests.csv` | E · R (EDITOR+, D-42) | 200 `text/csv; charset=utf-8`, `Content-Disposition: attachment; filename="guests-<yyyy-mm-dd>.csv"` | 429 (W4) | `dashboard` module, read-write tx: audit `GUESTS_EXPORTED` **before** streaming (HLD §4.2); cells starting with `=`, `+`, `-`, `@`, TAB, CR prefixed with `'` (LLD §3.8). Allowed on every status (D-37) | GST-7, PRV-5 |

**CSV format (import template = export columns, so a round trip works):** header row required, names case-insensitive: `household` (optional; rows with the same value form one **new** household; a row with no value becomes a **solo guest**, a one-person household named "First Last" that takes the row's `email`/`phone` as its contact when `household_email`/`household_phone` are empty, D-112), `first_name` (required), `last_name`, `age_group` (`ADULT|CHILD|INFANT`, default `ADULT`), `needs_seat` (`true|false`, infants only), `email`, `phone` (E.164), `tags` (`;`-separated, created if missing), `household_email`, `household_phone`, `plus_one_allowance` (0–10), `notes`. Comma delimiter, RFC 4180 quoting (FastCSV, D-49). Values are stored verbatim after A4 normalization; formula characters are neutralized on **export**, the only place a spreadsheet will read them (GST-7). Imports never merge into existing households; matches are duplicate **warnings** (GST-6). Export adds read-only columns `rsvp_status` (`ATTENDING`, `DECLINED` or `NO_ANSWER`), `meal` (the option's name, retired ones included), `dietary_notes`, `table` ("Table <number> · <name>", or "Table <number>" for a table named by its number only; D-98, seating v2) and `origin`; the RSVP and seating columns are filled since the pre-deploy work (LLD §3.8), the import ignores them. **Household values (D-74):** a household's `household_email`, `household_phone` and `plus_one_allowance` are the first non-empty values among its rows; a later valid row that gives a different value keeps its status `VALID` and gets a warning naming the column and the value kept (`keptValue`, `keptRowNo`). The warnings are computed over all valid rows; if the user excludes the row a value came from, the commit keeps the first non-empty value among the rows it imports. **Formula guard (D-75):** the import removes a leading `'` before `=`, `+`, `-`, `@`, TAB or CR, undoing the export's guard, so an export imports back unchanged; a value that really starts with such an apostrophe loses it. **Tag names (D-73):** each `;`-separated name follows `createTag`'s rules (≤ 50 characters, no control characters; `;` can't occur after the split).

```ts
type ImportBatch = { id: UUID; status: 'PREVIEWED' | 'COMMITTED' | 'CANCELLED' | 'EXPIRED' /* derived: PREVIEWED past expiresAt, not yet purged */; version: number;
                     rowCount: number; validCount: number; errorCount: number; duplicateCount: number;
                     expiresAt: Instant; createdAt: Instant; result: ImportResult | null };
type ImportRow = { rowNo: number /* 1-based data row */; status: 'VALID' | 'ERROR';
                   values: Record<string, string | null>;      // the template columns
                   errors: { column: string; code: string }[];   // code: PROBLEM_TYPES §5 (G-2)
                   duplicates: { on: 'NAME' | 'EMAIL' | 'PHONE'; matchedGuestId: UUID | null; matchedRowNo: number | null;
                                 matchedGuestName: PersonName | null }[];   // G-8: the existing guest's current name; null for row matches or a guest deleted since
                   warnings: { column: 'household_email' | 'household_phone' | 'plus_one_allowance';
                               code: 'HOUSEHOLD_VALUE_CONFLICT'; keptValue: string; keptRowNo: number }[] };   // D-74
type CommitImportRequest = { version: number; excludedRows: number[] /* ERROR rows are always excluded */ };
type ImportResult = { householdsCreated: number; guestsCreated: number; tagsCreated: number;
                      rowsImported: number; rowsExcluded: number };
```

### B6. Invitations (INV-1…8, J3)

| operationId | Method and path | Role · intent | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `listInvitations` | `GET …/invitations?state&householdId&page&size&sort` | V · R | 200 `Page<Invitation>` | — | `state` (repeatable) = display state (`REVOKED > RESPONDED > OPENED > delivery`, DBD §4.4); `sort` ∈ `householdName` (default), `lastSentAt`, `lastRespondedAt` | INV-3 |
| `searchInvitations` | `POST …/invitations/search?state&householdId&page&size&sort`, body `SearchRequest` | V · R | 200 `Page<Invitation>` | — | As `listInvitations`, plus the household-name search `q` in the body (§A3, G-4). Read-only | INV-3 |
| `getInvitation` | `GET …/invitations/{invitationId}` | V · R | 200 `Invitation` | — | | INV-3 |
| `listRsvpSubmissions` | `GET …/invitations/{invitationId}/submissions?page&size` | V · R | 200 `Page<RsvpSubmissionView>` (newest first) | — | History (RSVP-9); scrubbed entries show `changes: null`. For a `VIEWER`, `dietaryNotes` changes are left out (D-57, D-67, §B10) | RSVP-9 |
| `sendInvitations` | `POST …/invitations/send` + **`Idempotency-Key`** | E · W | **202** `SendInvitationsResponse` | 400 missing key; 422 `idempotency-key-reused`; 409 `wedding-not-planning` (`COMPLETED`); 429 (W2) | L0 → L2 asc `FOR UPDATE` → per invitation `SENDING` + enqueue `inv:{id}:{requestId}` (L8) (CONC §8, LLD §6.3). Skips are reported, not errors. Emails go out asynchronously within the provider's daily quota | INV-4, D-33 |
| `revealInvitationLink` | `POST …/invitations/{invitationId}/link` | E · W | 200 `InvitationLink`, `no-store` | 409 `invitation-revoked`; 409 `wedding-not-planning`; 429 (W5) | POST so it's never prefetched or cached; decrypt in memory; audit `LINK_REVEALED` in the same (read-write) tx (HLD §9.1) | INV-5 |
| `regenerateInvitationLink` | `POST …/invitations/{invitationId}/regenerate` | E · W | 200 `Invitation` | 409 `wedding-not-planning`; 409 `conflict` (`code = ANONYMIZED`: the link was removed for good by erasure, deletion, a move out or retention, D-77/D-80/D-83, PRV-2) | One `UPDATE` (new hash/ciphertext, `token_generation + 1`, clears `revoked_at`); cancels queued email, `SENDING → NOT_SENT` (LLD §3.4); waits for an in-flight RSVP on L2 (CONC §16). Audit `LINK_REGENERATED`. Reveal separately | INV-6 |
| `revokeInvitationLink` | `POST …/invitations/{invitationId}/revoke` | E · W | 200 `Invitation` (also when already revoked) | — | Token columns nulled, `revoked_at` set; same cancellation; audit `LINK_REVOKED` | INV-6 |
| `setPersonalLinks` | `PUT …/invitations/{invitationId}/personal-links`, body `{ enabled: boolean }` | E · W | 200 `Invitation` | 409 `wedding-not-planning` (turning it on); 400 `REQUIRED` | D-106. L2 on the household's invitation. On: eligible adults can get personal links (issued lazily). Off: every personal link of the household is deleted at once, and its queued invitation email and pending confirmation are cancelled; answers stay. Audit `PERSONAL_LINKS_ENABLED` / `PERSONAL_LINKS_DISABLED` | INV-10, INV-11 |
| `revealPersonalInvitationLink` | `POST …/invitations/{invitationId}/personal/{guestId}/link` | E · W | 200 `InvitationLink`, `no-store` | 409 `invitation-revoked`; 409 `wedding-not-planning`; 409 `conflict` (`PERSONAL_LINKS_OFF`, `NOT_ELIGIBLE`); 429 (W5, shared with `revealInvitationLink`) | As `revealInvitationLink`. The person's first link is issued here (L2 held). Audit `LINK_REVEALED` (target `PERSONAL_INVITATION`) | INV-12 |
| `regeneratePersonalInvitationLink` | `POST …/invitations/{invitationId}/personal/{guestId}/regenerate` | E · W | 200 `PersonalInvitation` | 409 `wedding-not-planning`; 409 `conflict` (`ANONYMIZED`, `PERSONAL_LINKS_OFF`, `NOT_ELIGIBLE`) | As `regenerateInvitationLink`, on the person's row (issues the first link when never issued). Audit `LINK_REGENERATED` | INV-12 |
| `revokePersonalInvitationLink` | `POST …/invitations/{invitationId}/personal/{guestId}/revoke` | E · W | 200 `PersonalInvitation` (also when never issued or already revoked) | — | As `revokeInvitationLink`; no eligibility needed. Audit `LINK_REVOKED` | INV-12 |

```ts
type InvitationDisplayState = 'NOT_SENT' | 'SENDING' | 'SENT' | 'FAILED' | 'OPENED' | 'RESPONDED' | 'REVOKED';
type Invitation = { id: UUID; householdId: UUID; householdName: string; hasContactEmail: boolean;
                    displayState: InvitationDisplayState; deliveryStatus: 'NOT_SENT' | 'SENDING' | 'SENT' | 'FAILED';
                    lastSentAt: Instant | null; lastFailureCode: string | null /* PROBLEM_TYPES §6 (G-2) */; firstOpenedAt: Instant | null;
                    lastRespondedAt: Instant | null; revokedAt: Instant | null; tokenGeneration: number;
                    memberCount: number; attendingCount: number;     // G-5: household members now (erased ones excluded, D-84); of them, answered attending
                    anonymized: boolean };                            // D-86: the link was removed for good (shown REVOKED; no Regenerate)
type SendInvitationsRequest = { invitationIds: UUID[] /* 1..500, distinct */ };
type SendInvitationsResponse = { requestId: UUID; queued: UUID[];
  skipped: { invitationId: UUID; reason: 'REVOKED' | 'LINK_UNREADABLE' | 'NO_CONTACT_EMAIL' | 'ALREADY_SENDING' }[] };
type InvitationLink = { url: string /* https://app.<domain>/rsvp#<43 chars> */; tokenGeneration: number };
type RsvpSubmissionView = { id: UUID; submittedAt: Instant; tokenGeneration: number;
                            changes: { guestId: UUID; field: string; from: string | null; to: string | null }[] | null };
// D-57, D-67 (G-1): for a VIEWER caller, entries with field = 'dietaryNotes' are left out of `changes`
```
No contact email or PII appears in `Invitation` beyond the household name; the token never appears except in `InvitationLink`. INV-9 reminders (should-have) will be `POST …/invitations/remind` with the same shape and `Idempotency-Key` rules as `sendInvitations`.

**D-106, personal links (V16):** `Invitation` gains `personalLinks: boolean` and `personalInvitations: PersonalInvitation[]` (empty while the switch is off; one entry per eligible member, i.e. an un-erased `ADULT` who isn't a `PLUS_ONE`, whether or not their link was issued yet). `sendInvitations` takes `invitationIds` **and/or** `guestIds` (together 1..500; at least one non-empty): each `guestIds` entry sends that person's personal link to **their own** email address, issuing it when never issued; the response gains `queuedGuests: UUID[]`, and each `skipped` entry gains `guestId` (`null` for a household entry) and the reason `NOT_ELIGIBLE` (switch off, or the person isn't eligible). The idempotency fingerprint is unchanged when `guestIds` is empty, so old keys keep replaying. The personal email is enqueued as `inv:{personalInvitationId}:{requestId}` with `contentRef` = the personal invitation id (the queue needs no change). `RsvpSubmissionView` gains `personalGuestId: UUID | null` (whose personal link saved it), and `changes` may carry the field `broughtByGuestId`.

```ts
type PersonalInvitation = { id: UUID | null /* null until first issued */; guestId: UUID; firstName: string; lastName: string | null;
  hasEmail: boolean; plusOneAllowance: number; displayState: InvitationDisplayState; deliveryStatus: 'NOT_SENT' | 'SENDING' | 'SENT' | 'FAILED';
  lastSentAt: Instant | null; lastFailureCode: string | null; firstOpenedAt: Instant | null; lastRespondedAt: Instant | null;
  revokedAt: Instant | null; tokenGeneration: number /* 0 until issued */; anonymized: boolean; attending: boolean | null };
```
D-44 is unchanged: the household counts as responded once any of its links (household or personal) saved, because a personal save also stamps the household invitation's `last_responded_at` (CONCURRENCY §5a). The dashboard queries didn't change.

**Pre-deploy work (D-86, bulk send):** `sendInvitations` skips an invitation that is `FAILED` with `lastFailureCode = LINK_UNREADABLE` and reports it with the additive skip reason `LINK_UNREADABLE` (checked after `REVOKED`, before `NO_CONTACT_EMAIL`): another email would be cancelled the same way. `regenerateInvitationLink` moves such an invitation to `NOT_SENT` and clears `lastFailureCode`, so the new link can be sent; other `FAILED` invitations keep their state.

**Built in slice 7.5:** `listRsvpSubmissions` (newest first, page size as `listInvitations`; for a `VIEWER` the `dietaryNotes` entries are filtered out in SQL); `OPENED`/`RESPONDED` written by the public RSVP; `attendingCount` = un-erased members answered attending; the additive `anonymized` field (D-86). **D-86:** an email the renderer cancels because the link can't be decrypted (`LINK_UNREADABLE`) moves its `SENDING` invitation to `FAILED` with that code instead of `NOT_SENT` (the `EmailCancelled` listener re-derives the cause, since events carry ids only, R10); other render-time cancels still move it to `NOT_SENT`.

**Built in slice 7.4:** every row above except `listRsvpSubmissions`, which needs `rsvp_submission` and arrives with the public RSVP in slice 7.5; until then `firstOpenedAt`/`lastRespondedAt` stay `null`, so `OPENED`/`RESPONDED` never show, and `attendingCount` is 0 (G-5). The list is filtered and sorted in memory over the wedding's invitations (≤ ~500, DBD §5) with the household names from `GuestQueries`, so `invitation` reads no `guest` table. An invitation anonymized for good (D-77, D-80, D-83, PRV-2) shows as `REVOKED`, with `revokedAt` = the anonymization time. `sendInvitations` reads the households' contact emails unlocked and queues in the wedding's locale. `memberCount` counts only un-erased members, like `Household.memberCount` in §B4 (D-84). `getInvitation`, `revokeInvitation` and `regenerateInvitationLink` read only their own household's summary (`GuestQueries.householdSummary`). The email's outcome reaches the invitation through the durable `EmailDispatched`/`EmailFailed` events (conditional on `send_request_id`); an email the renderer cancels (for example `LINK_UNREADABLE`, or the wedding left `PLANNING` after the send read it) publishes `EmailCancelled`, which moves that request's `SENDING` invitation back to `NOT_SENT` (CONCURRENCY §15.3); and `WeddingStatusChanged` away from `PLANNING` moves `SENDING` invitations back to `NOT_SENT` and cancels their queued emails (INV-7).

### B7. Public RSVP (RSVP-1…10, D-22) — chain `/api/v1/public/**`, `Authorization: Invitation <token>`

| operationId | Method and path | Auth | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `getPublicRsvp` | `GET /api/v1/public/rsvp` | Guest token | 200 `RsvpPage` | 404 `invalid-invitation` (generic, every cause: malformed, unknown, revoked, regenerated, wedding not `PLANNING`); 429 (P1–P3) | Definer lookup (TEN §4.1) → bind wedding → read. Sets `first_opened_at` once (INV-3 `OPENED`) | RSVP-1, RSVP-2, RSVP-10, INV-7 |
| `submitPublicRsvp` | `PUT /api/v1/public/rsvp` | Guest token | 200 `RsvpPage` (saved state, new `rsvpVersion`) | 404 `invalid-invitation`; 409 `rsvp-closed` (deadline passed, RSVP-5); 409 `stale-rsvp` (version, member set changed, D-32 FK at commit); 400 `validation-failed` (plus-ones over allowance, inactive meal, notes > 500); 429 (P1–P4) | L2 `FOR UPDATE` + generation re-check → window → version → L3 → L4 plus-ones → L5 answers + history → L8 coalesced confirmation (D-18) → `RsvpSubmitted` (CONC §5, LLD §6.4). No `Idempotency-Key`: `rsvpVersion` makes a replay harmless | RSVP-3…9, US-05 |

Data exposure (RSVP-2): the response is built only from the resolved household; it carries **no contact details** (household email/phone, guest email/phone, notes), no other household, no ids other than the household's guest ids and meal option ids. A leaked link therefore exposes first/last names and answers of one household, nothing more (THREAT_MODEL TM-I3).

```ts
type RsvpPage = {
  wedding: { displayName: string; partner1Name: string; partner2Name: string | null; eventDate: LocalDate;
             startTime: LocalTime | null; timeZone: string; venueName: string | null; venueAddress: string | null;
             locale: Locale; invitationMessage: string | null };
  closed: boolean;                 // deadline passed (read-only form)
  deadline: LocalDate | null; householdName: string; plusOneAllowance: number; rsvpVersion: number;
  members: { guestId: UUID; firstName: string; lastName: string | null; ageGroup: AgeGroup; origin: GuestOrigin;
             answer: { attending: boolean; mealOptionId: UUID | null; dietaryNotes: string | null } | null }[];
  mealOptions: { id: UUID; name: string }[];      // active options only
  confirmationEmailSent: boolean | null;          // G-7: null on GET; on PUT, true iff this save queued (or merged into) the D-18 summary email
};
type RsvpSubmission = {
  rsvpVersion: number;
  answers: { guestId: UUID; attending: boolean; mealOptionId?: UUID; dietaryNotes?: string }[]; // each non-PLUS_ONE member exactly once
  plusOnes: { existingId?: UUID; firstName: string; lastName?: string; ageGroup: AgeGroup; attending: boolean;
              mealOptionId?: UUID; dietaryNotes?: string }[];   // the full desired set (LLD §3.4)
};
```
Validation: `mealOptionId` and `dietaryNotes` only when `attending` (DB CHECKs), meal must be active (`isActiveMealOption`); `dietaryNotes` ≤ 500 (RSVP-3); `plusOnes.length ≤ plusOneAllowance`; plus-one names as guest names; a `guestId` not in the household, or a member missing → 409 `stale-rsvp` (the household changed under the form, CONC §5 step 5).

**Built in slice 7.5 (V9):** both operations, with the `invitationToken` security scheme in the contract. As built:
- The public chain lives in `invitation` (`internal.publicweb`), next to the token logic; `identity` keeps the BFF chain. One `InvitationTokenFilter` does LLD §9.3: P1, a 32 KB limit on the received body (413; `Content-Length` only until the pre-deploy hardening PR), the header and the definer lookup (a failure charges P2 and answers 404, or 429 once P2 is empty; a valid link is never refused by P2 since that PR), then P3 (and P4 for `PUT`); a 404 from the service (revoked or regenerated in between, wedding not `PLANNING`) charges P2 after the request too. The P3/P4 key is the invitation id and generation (one per live token), not the hash.
- Every invalid-link cause is byte-identical: the exception handler now writes the Problem members in the same order as the filters' writer (AT-03).
- Erased members (PRV-3) aren't on the form and aren't touched by it; an erased plus-one keeps its slot, so `plusOneAllowance` is the allowance minus erased plus-ones. A plus-one listed with `existingId` is updated (name, age group); one left out is removed (CONC §7).
- `PUT` validation codes: `REQUIRED`, `DUPLICATE_VALUE`, `ONLY_WHEN_ATTENDING`, `TOO_LONG` (notes > 500), `INVALID_CHARACTERS`, `MEAL_NOT_ACTIVE`, `TOO_MANY_PLUS_ONES`; `stale-rsvp` carries `currentRsvpVersion`, `rsvp-closed` carries `deadline`. A deferred FK failing at commit on the public path is `stale-rsvp`.
- The `RSVP_CONFIRMATION` summary (D-18) lists each member's answer and meal; it has no link and no dietary notes. It is written in the wedding's language (A-09) and, from slice 7.9, carries the couple's `contactEmail` as `Reply-To` when set (D-85).

**D-106, personal links (V16):** the token header is the same (`Authorization: Invitation <token>`); the definer lookup tries the household token, then `invitation.resolve_personal_invitation_token`. Every invalid cause stays byte-identical. The P3/P4 key is the personal invitation id and generation. On a personal link:
- `RsvpPage.scope` is `PERSONAL` (`HOUSEHOLD` on a household link); `householdName` is the person's full name; `members` holds **only the person and the plus-ones they brought**, nothing about the rest of the family (PQ-106, decided by the owner: "Only themselves (Recommended)"); `plusOneAllowance` is the person's own allowance minus their erased plus-ones. Each member carries `plusOneAllowance` and `broughtByGuestId`.
- `answers` must list exactly the person; a new plus-one is attributed to the person (`broughtByGuestId`, if sent, must be the person). Their plus-ones count against their own allowance (`TOO_MANY_PLUS_ONES`).
- `rsvpVersion` is the personal link's own version. The save locks the **household invitation** first (L2), then checks the personal version (CONCURRENCY §5a).
- The `RSVP_CONFIRMATION` email goes to the person's own email address (none → not sent), lists only them and their plus-ones, and coalesces per personal link.
- `first_opened_at` is set on the link that was used.

On the household link, `plusOnes[].broughtByGuestId` (optional, new plus-ones only) attributes a plus-one to a member, within that member's own allowance; unattributed plus-ones use the household's pool (`plusOneAllowance`, now the pool). A plus-one's bringer can't change (`UNKNOWN_VALUE`). The per-submission plus-one cap is 100.

### B8. Dashboard (DSH-1…6)

| operationId | Method and path | Role · intent | Success | Tx / notes | Req |
|---|---|---|---|---|---|
| `getDashboard` | `GET …/dashboard` | V · R | 200 `Dashboard` | Read-only tx; ~6 indexed aggregates via module query APIs (LLD §3.8); ≤ 500 ms | DSH-1…4, DSH-6 |
| `getDashboardActivity` | `GET …/dashboard/activity?page&size` | V · R | 200 `Page<ActivityItem>` (newest first; default size 20, max 100) | 400 `validation-failed` (`/query/page`, `/query/size`) | Read-only `REPEATABLE READ` tx: invitation's `RsvpQueries.recentActivity` (the `(wedding_id, submitted_at DESC, id DESC)` index, V23), names through `GuestQueries`. Counts only, for every role (D-57, D-67); polled with the dashboard (D-58) | DSH-5, RSVP-9 |

```ts
type Dashboard = {
  generatedAt: Instant;
  guests: { invited: number; attending: number; declined: number; noAnswer: number };            // DSH-1
  attendingByAgeGroup: { adult: number; child: number; infant: number };                          // DSH-1
  meals: { mealOptionId: UUID; name: string; retired: boolean; count: number }[];                 // DSH-2, attending only
  attendingWithoutMeal: number;
  households: { invited: number; responded: number }; responseRate: number /* responded/invited, 0..1, D-44 */; // DSH-3
  rsvpDeadline: LocalDate | null; daysUntilDeadline: number | null;   // wedding tz; negative after the deadline
  invitations: Record<InvitationDisplayState, number>;                                            // J3
  seating: { attendingSeated: number; attendingUnseated: number; needsAttention: number;
             seatsTaken: number; totalCapacity: number };                                         // DSH-4
};

// DSH-5 (getDashboardActivity): one accepted RSVP submission (RSVP-9) of any household.
type ActivityItem = {
  submissionId: UUID;
  invitationId: UUID;            // the household's invitation; its history (listRsvpSubmissions) has the details
  householdId: UUID;
  householdName: string | null;  // null only if the household is gone
  personalGuestId: UUID | null;  // D-106: whose personal link answered; null = the household link
  personName: string | null;     // that person's name; null for the household link or an erased person (PRV-3)
  submittedAt: Instant;
  changes: {                     // counts over the submission's diff; null once scrubbed (PRV-3)
    attending: number;           // guests whose answer became attending (a first answer included)
    declined: number;            // guests whose answer became declined
    plusOnesAdded: number; plusOnesRemoved: number;
    mealChanges: number;         // guests whose meal choice was set or changed
  } | null;
};
```
"Invited" = every guest of the wedding (each belongs to a household with an invitation, INV-1).

**As built in slice 7.7.** The `invitations` member is the schema `InvitationStateCounts`, an object with one required integer per display state (`NOT_SENT` … `REVOKED`), so the TypeScript type is the `Record` above with every key present; it is the invitation list's filter-chip count source (UX §6.9). Other notes:
- Erased guests (PRV-3) stay in `invited` and in the answer counts, because their answers stay for the aggregates; `noAnswer = invited − attending − declined`.
- `households.invited` counts every invitation (one per household), revoked and anonymized ones included. `households.responded` counts the invitations with `last_responded_at` set, so a household that answered and was later revoked still counts (D-44 "submitted at least once").
- `meals` lists every meal option in display order, retired ones included and options nobody chose with `0`.
- `daysUntilDeadline` counts from today in the wedding's zone.
- The figures come from one `REPEATABLE READ`, read-only snapshot, so they agree with each other (LLD §3.8). There is no cache (§A13 `no-store`, DSH-6): the SPA polls every 15 s (UX §6.4).
- Problems: 401, 404 (not a member, unknown wedding), 503, 500. Every role and every status may read it. Response rate = households that submitted at least once ÷ households invited (D-44), because the household is the unit that answers (D-07). DSH-5 recent activity is `getDashboardActivity` (below).

**`getDashboardActivity` (DSH-5, built 2026-12-22).** The wedding's RSVP submissions across every household, newest first (`submitted_at DESC, id DESC`), offset-paged like every list (§A3; default size 20 = PRD's "last 20 events", max 100). The SPA's "Show more" asks for a larger first page (`size` 20 → 40 … 100) rather than the next page, so a 15 s poll never shifts entries between pages as new answers arrive. Other notes:
- **Counts only, for every role.** `changes` is computed in SQL from the stored diff (`attending` / `declined`: `attending` entries whose `to` is `true` / `false`; plus-ones added / removed: `firstName` entries from or to nothing, the diff's shape for a plus-one; `mealChanges`: `mealOptionId` entries with a `to`). No note text, plus-one name or meal id is read or returned, so a `VIEWER` sees the same feed as an `OWNER` and D-57/D-67 hold without a role branch. A no-op save and a dietary-notes-only edit both read all zero (as in the history, D-67). The details are one click away in the invitation's history (`listRsvpSubmissions`), which applies the role rules.
- **Who answered** is the household (`GuestQueries.contactsOf`, one query for the page) and, for a personal link (D-106), the person (`GuestQueries.members` of those households; an erased person, or one moved to another household since, shows no name).
- A scrubbed entry (erasure, anonymization, PRV-3) stays in the feed with `changes: null`; retention (PRV-2) deletes the history and so the feed.
- Module boundaries: the invitation module's public `RsvpQueries.recentActivity` / `activityCount` (`MANDATORY`) return ids and counts; the dashboard module composes the names. No cross-module repository.
- Problems: 400 (`page` < 0, `size` outside 1–100), 401, 404 (not a member), 503, 500. Every role, every status.

### B9. Seating (SEAT-1…9, SEAT-11…17, SEAT-25…27, SEAT-33…35, D-15, D-19, D-29, D-95…D-99, D-110, D-118, D-121, D-123)

| operationId | Method and path | Role · intent | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `getSeatingPlan` | `GET …/seating` | V · R | 200 `SeatingPlan` | — | One call for the canvas (≤ 150 tables, ≤ 1,000 guests); polled every 10–15 s (A-11, SEAT-9). Tables by number; automatic names computed here (D-97). `guests`: attending or seated guests, plus the members without an answer of every household with an attending guest (D-100: shown, not placeable); unseated declined guests are left out | SEAT-1, SEAT-9 |
| `listSeatingAttention` | `GET …/seating/attention` | V · R | 200 `AttentionItem[]` | — | Flags of D-15 (seated ∧ declined, `DECLINED`) and of the D-111 amendment (an infant seated with no attending non-infant of its household at its table, `INFANT_WITHOUT_FAMILY`), oldest first; one reason per seat, `DECLINED` wins | SEAT-7, SEAT-24, DSH-4 |
| `updateSeatingPlan` | `PATCH …/seating` (merge patch) | E · W | 200 `SeatingPlanSettings` | 409 `stale-version`; 409 `hall-table-limit-below-tables` (`maxTables`, `tables`) | The default table size (D-95) and the hall's table limit `maxTables` (D-118; 1–150, `null` removes it). Creates the plan if needed (version 0). L5a on the plan, then the version check, then (for a new limit) the table count, then the versioned `UPDATE` (CONC §4b, §10). A limit below the plan's table count is refused, never clamped | SEAT-11, SEAT-33 |
| `getTableSuggestion` | `GET …/seating/suggestion?tableCapacity` | V · R | 200 `TableSuggestion` | — | Seat-taking guests (D-19) attending plus not yet answered, ÷ the table size (default: the plan's), next to the plan's seats (D-95) | SEAT-11 |
| `createTable` | `POST …/seating/tables` | E · W | 201 `SeatingTable` | 409 `table-number-taken` (D-98); 409 `couple-table-exists` (D-99); 409 `hall-table-limit-reached` (D-118) | Plan created lazily (one per wedding). L5a on the plan, then the smallest free number unless one is given (CONC §4b). No name = automatic (D-97) | SEAT-2, SEAT-14 |
| `createTables` | `POST …/seating/tables/bulk-create` | E · W | 200 `SeatingTableList` | 400 `LIMIT_REACHED` (> 150 tables); 409 `hall-table-limit-reached` (D-118) | The inventory wizard (D-95): 1–10 rows of count × capacity × shape, all or nothing; automatic names, smallest free numbers, laid out on a grid below the existing tables. L5a | SEAT-11 |
| `deleteEmptyTables` | `POST …/seating/tables/bulk-delete` | E · W | 204 | 409 `table-not-empty` (`tableIds`) | Removing tables from the inventory (D-95): L6 `FOR UPDATE` on every listed table in ascending id, then all must be empty, else nothing is deleted (CONC §4c) | SEAT-11 |
| `createTablesFromHouseholds` | `POST …/seating/tables/from-households` | E · W | 200 `GroupTablesResult` | 409 `no-guests-to-seat`; 409 `household-too-large`; 409 `guest-already-seated` (a concurrent `assignSeat` won); 409 `hall-table-limit-reached` (D-118: nothing created) | D-96: the households' attending, unseated guests at new tables of the default (or given) size, split without splitting a household. L2 asc → L4 asc → L5a → new L6 → L7, all or nothing (CONC §4a) | SEAT-12 |
| `createTablesFromTag` | `POST …/seating/tables/from-tag` | E · W | 200 `GroupTablesResult` | as above | As above for every guest with the tag; the tables are named after the tag, "School friends 1", "School friends 2"… when split (D-96, D-97) | SEAT-12 |
| `renumberTables` | `POST …/seating/tables/renumber` | E · W | 200 `TableNumberList` | — | Numbers 1…n by position: top to bottom, then `readingDirection` (`LTR`/`RTL`; the map is never mirrored). L5a → L6 on every table, asc id → one `UPDATE` (the deferrable unique constraint allows the permutation); bumps the version of every renumbered table (CONC §4b) | SEAT-14 |
| `updateTable` | `PATCH …/seating/tables/{tableId}` | E · W | 200 `SeatingTable` | 409 `capacity-below-assigned` (SEAT-8); 409 `table-number-taken`; 409 `couple-table-exists`; 409 `stale-version` | Number change: L5a first. Capacity change: L6 `FOR NO KEY UPDATE`, count, versioned update (CONC §4). Name/shape/position/couple flag: `@Version` only. `"name": null` resets to automatic (D-97) | SEAT-2, SEAT-8, SEAT-13…16 |
| `deleteTable` | `DELETE …/seating/tables/{tableId}` | E · W | 204 | — | Cascades assignments: guests become unseated (DBD §4.5) | SEAT-2 |
| `createVenueItem` | `POST …/seating/venue-items` | E · W | 201 `VenueItem` | 400 `LIMIT_REACHED` (> 30) | D-99. Plan created if needed; L5a for the cap. Width and height default per kind | SEAT-16 |
| `updateVenueItem` | `PATCH …/seating/venue-items/{itemId}` (merge patch) | E · W | 200 `VenueItem` | 409 `stale-version` | Move, resize, relabel (`"label": null` clears it); `@Version` only | SEAT-15, SEAT-16 |
| `deleteVenueItem` | `DELETE …/seating/venue-items/{itemId}` | E · W | 204 | — | | SEAT-16 |
| `assignSeat` | `POST …/seating/assignments` | E · W | 201 `Assignment` | 409 `guest-not-attending` (SEAT-7); 409 `capacity-exceeded` (SEAT-5); 409 `guest-already-seated` (SEAT-4); 409 `infant-without-family` (an infant at a table where no non-infant member of its household sits, D-111) | L2 `FOR SHARE` → L4 `FOR SHARE` → L6 → count → L7 insert (CONC §2, LLD §6.5). No version. A guest that moved household between the unlocked read and L4 re-runs the transaction (`ConcurrentMoveDetected`, LLD §7.2; after 3 attempts 503 `temporarily-unavailable`), *as built in slice 7.8* | SEAT-3…6, US-06 |
| `moveSeat` | `PUT …/seating/assignments/{guestId}` | E · W | 200 `Assignment` | 409 `seat-changed` (`fromTableId` no longer true); 409 `capacity-exceeded` (also when the infants who follow don't fit); 409 `guest-not-attending`; 409 `infant-without-family` (D-111) | As assign, with L4 on the household's infants too and L6 on the source and the destination (ascending), conditional update `WHERE table_id = :from`. When the mover is the household's last non-infant member at the source, the household's infants there move along in the same transaction (D-111, CONC §2a, §4) | SEAT-3, SEAT-5, US-06 |
| `seatHousehold` | `POST …/seating/households/{householdId}/seat` | E · W | 200 `SeatHouseholdResult` | 409 `not-enough-seats` (`tableId`, `householdId`, `capacity`, `freeSeats`, `needed`; nothing moved); 409 `seat-changed` (a listed member isn't at its `fromTableId`); 409 `guest-not-attending` (a listed member); 409 `infant-without-family` (a listed infant); 409 `no-guests-to-seat` (no member attending); 409 `guest-already-seated` (a concurrent `assignSeat` won) | D-123: dragging a guest moves their household, all or nothing, one transaction. Without `guests`: every attending member (plus-ones included; waiting and declined members stay, D-100; an attending infant whose family won't sit there stays and is counted, D-111). With `guests` ("Move only some…", the undo and redo): exactly those, each from the `fromTableId` the client saw (`null` = unseated). Members already at the table stay and don't count. The household's infants left alone at a table the movers leave follow (D-111, as `moveSeat`). Tenant from membership; a household or guest of another wedding → 404. L2 → L4 (every member, asc) → L5a → L6 on the target and every source table, asc id → count → L7 (CONC §4f). No events and no audit, as for the single seat operations | SEAT-35 |
| `unassignSeat` | `DELETE …/seating/assignments/{guestId}[?fromTableId]` | E · W | 204 (also when not seated) | 409 `seat-changed` (seated at another table than `fromTableId`) | L7 delete; resolves a D-15 flag (there is no "dismiss", LLD §3.5). The household's last non-infant member at a table takes the household's infants there along (L6 on the table first; D-111, CONC §2a)  With `fromTableId` (D-110, used by undo) only the seat at that table is removed, so a partner's move isn't undone | SEAT-3, SEAT-7, SEAT-27 |
| `resetSeating` | `POST …/seating/reset` | E · W | 200 `SeatingResetResult` | — | D-110: unseat everyone; `deleteTables: true` also deletes every table (venue items stay). L5a → L6 on every table, asc id (CONC §4e). Returns the removed seats and table definitions for undo. No plan → zeros, and no plan is created | SEAT-25 |
| `resetSeatingByTag` | `POST …/seating/reset-by-tag` | E · W | 200 `SeatingResetResult` | 404 (tag not in this wedding) | D-110: unseat the guests with the tag, and the household infants that leaves without family at their table (D-111); tables stay. L5a → L6 on every table, asc id → one delete (CONC §4e) | SEAT-26 |
| `restoreSeating` | `POST …/seating/restore` | E · W | 200 `RestoreSeatingResult` | 400 `LIMIT_REACHED` (> 150 tables); 409 `hall-table-limit-reached` (D-118: nothing restored) | D-110, the undo of a reset or a deleted table: re-creates `tables` (new ids, mapped in `tableIds`) and seats `assignments` in one transaction, L2 → L4 → L5a → L6 → L7 (CONC §4e). Seats that can't be restored are listed in `skipped`, not failed (an infant whose family isn't at the table: `INFANT_WITHOUT_FAMILY`, D-111; the family is seated first); a taken number gets the smallest free one (`renumbered`) | SEAT-27 |

```ts
type SeatingPlan = { planId: UUID | null; defaultTableCapacity: number /* 10 before the plan exists */;
                     maxTables: number | null /* D-118: the hall's table limit; null = none */;
                     planVersion: number /* 0 before the plan exists */; tables: SeatingTable[] /* by number */;
                     guests: SeatingGuest[] /* attending or seated guests; others aren't placeable */;
                     venueItems: VenueItem[] };
type SeatingTable = { id: UUID; number: number /* 1–9999, unique per plan, D-98 */;
                      name: string /* effective: custom, or automatic (D-97) */;
                      nameSource: 'CUSTOM' | 'GROUPS' | 'NUMBER'; nameGroups: string[];
                      capacity: number; shape: 'ROUND' | 'RECT'; posX: number; posY: number;
                      rotation: number /* 0–359, D-108 */; coupleTable: boolean;
                      seatsTaken: number; version: number; assignments: Assignment[] };
type Assignment = { guestId: UUID; tableId: UUID; tableNumber: number; takesSeat: boolean; needsAttention: boolean;
                    attentionReason: 'DECLINED' | 'INFANT_WITHOUT_FAMILY' | null; attentionSince: Instant | null };
type SeatingGuest = { guestId: UUID; firstName: string; lastName: string | null; householdId: UUID;
                      householdName: string; ageGroup: AgeGroup; needsSeat: boolean;
                      rsvpStatus: 'ATTENDING' | 'DECLINED' | 'NO_ANSWER'; tableId: UUID | null;
                      tableNumber: number | null; tags: TagRef[];
                      broughtByGuestId: UUID | null; broughtByName: string | null;           // D-106
                      side: 'BRIDE' | 'GROOM' | 'BOTH' | null;                               // D-116, D-121
                      relation: 'FAMILY' | 'FRIENDS' | 'WORK' | 'OTHER' | null;              // the effective one: built-in or the type's category
                      relationType: RelationTypeRef | null };                                // D-121: the couple's own type
type RelationTypeRef = { id: UUID; name: string };
type AttentionItem = { guestId: UUID; tableId: UUID; tableNumber: number; reason: 'DECLINED' | 'INFANT_WITHOUT_FAMILY'; since: Instant;
                       guestName: PersonName; tableName: string;   // G-8, D-98
                       tableNameSource: 'CUSTOM' | 'GROUPS' | 'NUMBER'; tableNameGroups: string[] };   // D-97: so the SPA labels it without parsing tableName
type SeatHouseholdRequest = { tableId: UUID;                                     // D-123
                              guests?: { guestId: UUID; fromTableId: UUID | null }[] /* 1–100; omitted: the whole household */ };
type SeatHouseholdResult = { tableId: UUID; moved: { guestId: UUID; fromTableId: UUID | null }[];
                             skippedNotAttending: number; skippedInfantsWithoutFamily: number };
type CreateTableRequest = { name?: string | null /* absent or null = automatic */; capacity: number;
                            shape?: 'ROUND' | 'RECT'; posX?: number; posY?: number;
                            number?: number /* absent = smallest free */; coupleTable?: boolean;
                            rotation?: number /* default 0 */ };
type UpdateTableRequest = { name?: string | null /* null = reset to automatic */; number?: number; capacity?: number;
                            shape?: 'ROUND' | 'RECT'; posX?: number; posY?: number; coupleTable?: boolean;
                            rotation?: number; version: number };   // merge patch
type SeatingPlanSettings = { planId: UUID; defaultTableCapacity: number; maxTables: number | null; version: number };
type UpdateSeatingPlanRequest = { defaultTableCapacity?: number;
                                  maxTables?: number | null /* D-118: 1–150; null removes the limit */;
                                  version: number };   // merge patch
type TableSuggestion = { tableCapacity: number; attendingGuests: number; awaitingGuests: number;
                         expectedGuests: number /* attending + awaiting */; suggestedTables: number;
                         suggestedTablesForAttending: number; existingTables: number; existingSeats: number;
                         seatsTaken: number; additionalTablesNeeded: number };
type CreateTablesRequest = { rows: { count: number; capacity: number; shape?: 'ROUND' | 'RECT' }[] };
type SeatingTableList = { tables: SeatingTable[] };
type DeleteEmptyTablesRequest = { tableIds: UUID[] };
type CreateTablesFromHouseholdsRequest = { householdIds: UUID[]; capacity?: number; shape?: 'ROUND' | 'RECT' };
type CreateTablesFromTagRequest = { tagId: UUID; capacity?: number; shape?: 'ROUND' | 'RECT' };
type GroupTablesResult = { tables: SeatingTable[]; seatedGuestIds: UUID[]; skippedNotAttending: number;
                           skippedAlreadySeated: number;
                           skippedInfantsWithoutFamily: number /* D-111 */ };
type RenumberTablesRequest = { readingDirection?: 'LTR' | 'RTL'; rowTolerance?: number /* default 100 */ };
type TableNumberList = { tables: { id: UUID; number: number; version: number }[] };
type ResetSeatingRequest = { deleteTables?: boolean /* default false */ };
type ResetSeatingByTagRequest = { tagId: UUID };
type SeatRef = { guestId: UUID; tableId: UUID };
type TableDefinition = { id: UUID; number: number; name: string | null /* null = automatic */; capacity: number;
                         shape: 'ROUND' | 'RECT'; posX: number; posY: number; rotation: number /* 0–359, D-108 */;
                         coupleTable: boolean; groupTagId: UUID | null; groupIndex: number | null /* 1–999, needs groupTagId */ };
type SeatingResetResult = { guestsUnseated: number; tablesDeleted: number; unseated: SeatRef[];
                            deletedTables: TableDefinition[] /* by number; empty unless deleteTables */ };
type RestoreSeatingRequest = { tables?: TableDefinition[] /* ≤ 150, distinct ids and numbers */;
                               assignments?: SeatRef[] /* ≤ 3,000, one per guest; tableId existing or a tables[].id */ };
type RestoreSeatingResult = { tables: SeatingTable[]; tableIds: { ref: UUID; id: UUID }[]; seatedGuestIds: UUID[];
                              skipped: { guestId: UUID; reason: 'GUEST_GONE' | 'NOT_ATTENDING' | 'SEATED_ELSEWHERE'
                                         | 'TABLE_GONE' | 'TABLE_FULL' | 'INFANT_WITHOUT_FAMILY' }[];
                              renumbered: { ref: UUID; requested: number; number: number }[];
                              coupleTableDropped: boolean };
type VenueItemKind = 'DANCE_FLOOR' | 'STAGE' | 'BAR' | 'ENTRANCE';
type VenueItem = { id: UUID; kind: VenueItemKind; label: string | null; posX: number; posY: number;
                   width: number; height: number; rotation: number /* 0–359, D-108 */; version: number };
type CreateVenueItemRequest = { kind: VenueItemKind; label?: string; posX?: number; posY?: number;
                                width?: number; height?: number; rotation?: number /* default 0 */ };
type UpdateVenueItemRequest = Partial<CreateVenueItemRequest> & { label?: string | null; version: number };
type AssignSeatRequest = { guestId: UUID; tableId: UUID };
type MoveSeatRequest = { tableId: UUID; fromTableId: UUID };
```
Validation (DBD §4.5): `name` 1–50 when given (names may repeat since D-97; V13 dropped D-46's index), `number` 1–9,999, `capacity` and `defaultTableCapacity` 1–30, `posX`/`posY` −100,000…100,000, venue-item `width`/`height` 10–5,000 and `label` ≤ 50, `rotation` 0–359 for tables and venue items (D-108; a whole number, never wrapped by the server: 360 or −15 is 400 `OUT_OF_RANGE`, `null` in a patch is `REQUIRED`), `rowTolerance` 0–10,000; inventory `rows` 1–10 with `count` 1–150; `tableIds` 1–150 and `householdIds` 1–100, distinct; at most 150 tables and 30 venue items per plan (400 `LIMIT_REACHED`); `maxTables` 1–150 or `null`, and with it at most that many tables (409 `hall-table-limit-reached` on every way of adding tables: `createTable`, `createTables`, `createTablesFromHouseholds`, `createTablesFromTag`, `restoreSeating`; D-118); `tableId ≠ fromTableId`. SEAT-10's CSV (should-have): `GET …/exports/seating.csv`, same escaping and audit as `exportGuests`.

**Relation colours (D-121, SEAT-34; no migration).** `SeatingGuest` carries the guest's `side`, effective `relation` (the built-in one, or the relation type's category, as on `Guest`) and `relationType` (`{id, name}` of the couple's own type, else `null`), so the SPA can group the plan's guests and colour them without another call. Seating reads them through the guest module's `GuestSeating` port (`seatingGuests` for side and relation, `relationTypeNames` for the names, both scoped to the wedding), never the guest tables. The name is read on every request, so a rename shows on the next poll; the type's `id` is the stable key the colours hang on. No new exposure: the same caller already reads these through `getGuest`/`listGuests` (VIEWER+).

**Seating v2 (D-95…D-99, V13).**
- **Numbers are visible everywhere (D-98).** Every response that returns a table carries `number`, and every seat reference carries it next to the table id: `Assignment.tableNumber`, `SeatingGuest.tableNumber`, `AttentionItem.tableNumber` and the guest list's `GuestListItem.tableNumber` (the `SEATING` facet badge's ref, §B4), so the SPA never needs an extra lookup. The guest-list export's `table` column is "Table <number> · <name>" (§B5).
- **Automatic names (D-97)** are computed on every read from the seated guests' households, and from the tag a table was created from (`group_tag_id`, with its index when the group was split): one group "Cohen", two "Cohen & Levi", more "Cohen, Levi +2"; an empty table without a group is "Table <number>" with `nameSource: 'NUMBER'`, which the SPA localizes. Nothing is written when guests move, so moves take no extra lock and no table's version changes. `nameGroups` lets the SPA re-join the labels in the user's language.
- **Group seating (D-96)** seats only guests who are attending and not seated yet; the others are counted in `skippedNotAttending`/`skippedAlreadySeated`. An infant is seated only with a non-infant member of its household who is seated with it (D-111); the others are counted in `skippedInfantsWithoutFamily`. Packing is first-fit decreasing by seats needed; a household larger than the table size but ≤ 30 gets a table of its own sized to it. A concurrent `assignSeat` of one of the guests that commits first makes the whole request fail with `guest-already-seated` (all or nothing); a retry leaves that guest out.
- **Rotation (D-108, V17).** `rotation` is whole degrees clockwise about the shape's centre; `posX`/`posY` stay the unrotated shape's top-left corner, so a turn never moves the centre and a move never changes the angle. It is stored for every shape; the SPA draws `ROUND` tables unrotated. Edited with `updateTable`/`updateVenueItem` under the same `version` check as a move (409 `stale-version`); an unchanged angle doesn't bump the version.
- **Action endpoints answer 200** (`createTables`, `createTablesFromHouseholds`, `createTablesFromTag`, `renumberTables`) like the other `POST …/<action>` operations (`moveGuests`, `bulkTagGuests`): they return a result for several resources, so there is no single `Location`.

### B9a. AI seating suggestion (SEAT-18…23, SEAT-28, SEAT-33, D-101…D-104, D-115, D-118)

The couple asks an AI for a first seating, previews it, and applies it or throws it away; the couple's **hard constraints** (keep-together / keep-apart rules and pins, D-104) are enforced by a rule checker on the server, never left to the AI. The AI sees aliases only (D-102), whichever provider runs it. The server's `weddingflow.seating.ai.provider` picks the AI: the Claude API (D-101, the production provider), a local Ollama model for development (D-113), or `off`; unset, it is Claude when `ANTHROPIC_API_KEY` is set and off otherwise. The API is the same for every provider. With no provider configured the feature is off: `aiSuggestionsAvailable: false`, and `createSeatingSuggestion` → 409 `ai-suggestions-unavailable`; rules, pins and instructions still work. A provider that is configured but unreachable (for example Ollama not running) doesn't change `aiSuggestionsAvailable`; the suggestion fails with `AI_UNAVAILABLE`.

| operationId | Method and path | Role · intent | Success | Errors | Tx / notes | Req |
|---|---|---|---|---|---|---|
| `getSeatingPreferences` | `GET …/seating/preferences` | V · R | 200 `SeatingPreferences` | — | Instructions, rules and pins with display labels (`label: null` when the subject was deleted), the plan's `version`, `aiSuggestionsAvailable` | SEAT-18, SEAT-19 |
| `updateSeatingPreferences` | `PATCH …/seating/preferences` (merge patch) | E · W | 200 `SeatingPreferences` | 409 `stale-version` | The free-text instructions (≤ 2,000, line feeds allowed, blank clears). Versioned with the plan (CONC §10); creates the plan if needed | SEAT-19 |
| `createSeatingRule` | `POST …/seating/rules` | E · W | 201 `SeatingRule` | 409 `seating-rule-exists`; 400 `LIMIT_REACHED` (> 100); 400 `DUPLICATE_VALUE` (`/b`, same subject twice) | `TOGETHER` or `APART` between two subjects (guest, household or tag); one rule per unordered pair (stored in canonical order, V14). L5a for the cap | SEAT-19 |
| `deleteSeatingRule` | `DELETE …/seating/rules/{ruleId}` | E · W | 204 | — | | SEAT-19 |
| `createSeatingPin` | `POST …/seating/pins` | E · W | 201 `SeatingPin` | 409 `seating-rule-exists` (the subject has a pin); 400 `LIMIT_REACHED` (> 100) | A subject at a table, or near a venue item (exactly one). Deleting the table or item deletes the pin (FK cascade) | SEAT-19 |
| `deleteSeatingPin` | `DELETE …/seating/pins/{pinId}` | E · W | 204 | — | | SEAT-19 |
| `createSeatingSuggestion` | `POST …/seating/suggestions` | E · W | **202** `SeatingSuggestion` + `Location` | 409 `ai-suggestions-unavailable`; 409 `suggestion-in-progress` (`suggestionId`); 429 W6 | `mode`: `FILL_EMPTY`, `START_OVER` or `FIX_WARNINGS` (SEAT-23, below). Inserts a `PENDING` row (one active per wedding, partial unique index) and starts the run after commit | SEAT-18, SEAT-21, SEAT-23 |
| `listSeatingSuggestions` | `GET …/seating/suggestions` | V · R | 200 `SeatingSuggestionList` | — | The latest 10, newest first, without drafts; `aiSuggestionsAvailable` | SEAT-21 |
| `getSeatingSuggestion` | `GET …/seating/suggestions/{suggestionId}` | V · R | 200 `SeatingSuggestion` | — | Polled every 2–3 s while `PENDING`/`RUNNING`. The draft (`assignments`, `unplaced`, `tableNotes`, and the table changes `addedTables`, `removedTableIds`, `capacityChanges`, D-115) once `READY`; `planChanged` when the tables or seats changed since | SEAT-20, SEAT-28 |
| `applySeatingSuggestion` | `POST …/seating/suggestions/{suggestionId}/apply` | E · W | 200 `AppliedSeatingSuggestion` | 409 `suggestion-not-ready` (`suggestionStatus`); 409 `suggestion-outdated` (`START_OVER` or `FIX_WARNINGS` after a change) | One transaction, CONC §4d. The checker re-validates the draft against the current plan and rules; the draft's table changes (D-115) are written in the same transaction and returned; `FIX_WARNINGS` also moves seated guests and unseats declined ones | SEAT-22, SEAT-23, SEAT-28 |
| `discardSeatingSuggestion` | `DELETE …/seating/suggestions/{suggestionId}` | E · W | 204 | — | Deletes it; a running one's call is not aborted, its result is dropped (W6 and the global concurrency cap bound the cost, THREAT_MODEL TM-D6) | SEAT-21 |

```ts
type SubjectType = 'GUEST' | 'HOUSEHOLD' | 'TAG';
type SeatingSubject = { type: SubjectType; id: UUID; label: string | null /* null: subject deleted */ };
type SeatingRule = { id: UUID; kind: 'TOGETHER' | 'APART'; a: SeatingSubject; b: SeatingSubject; createdAt: Instant };
type SeatingPin = { id: UUID; subject: SeatingSubject; tableId: UUID | null; tableNumber: number | null;
                    venueItemId: UUID | null; venueItemKind: VenueItemKind | null; venueItemLabel: string | null;
                    createdAt: Instant };
type SeatingPreferences = { instructions: string | null; version: number /* the plan's */;
                            rules: SeatingRule[]; pins: SeatingPin[]; aiSuggestionsAvailable: boolean };
type UpdateSeatingPreferencesRequest = { instructions?: string | null; version: number };   // merge patch
type CreateSeatingRuleRequest = { kind: 'TOGETHER' | 'APART'; a: { type: SubjectType; id: UUID };
                                  b: { type: SubjectType; id: UUID } };
type CreateSeatingPinRequest = { subject: { type: SubjectType; id: UUID }; tableId?: UUID; venueItemId?: UUID };
type SuggestionMode = 'FILL_EMPTY' | 'START_OVER' | 'FIX_WARNINGS';   // FIX_WARNINGS: SEAT-23
type CreateSeatingSuggestionRequest = { mode: SuggestionMode };
type UnplacedReason = 'NO_ROOM' | 'RULE_CONFLICT' | 'NOT_PLACEABLE' | 'TABLE_GONE'
                    | 'HALL_FULL' /* D-118: NO_ROOM with the hall's table limit reached */;
type SeatingSuggestion = { id: UUID; status: 'PENDING' | 'RUNNING' | 'READY' | 'FAILED' | 'APPLIED';
                           mode: SuggestionMode; errorCode: string | null /* PROBLEM_TYPES §6a */;
                           summary: string | null; planChanged: boolean;
                           assignments: { guestId: UUID; tableId: UUID; tableNumber: number | null;
                                          currentTableId: UUID | null }[];
                           unplaced: { guestId: UUID; reason: UnplacedReason; note: string | null }[];
                           tableNotes: { tableId: UUID; tableNumber: number | null; note: string }[];
                           repaired: number;
                           addedTables: { tableId: UUID /* becomes the real table's id on apply */; number: number;
                                          name: string /* automatic, D-97 */; nameSource: 'GROUPS' | 'NUMBER';
                                          nameGroups: string[]; capacity: number /* final size, D-120 */;
                                          shape: 'ROUND' | 'RECT'; posX: number; posY: number }[];   // D-115
                           removedTableIds: UUID[];                                                   // D-115
                           capacityChanges: { tableId: UUID /* a plan table or an added one */; tableNumber: number | null;
                                              from: number; to: number;
                                              reason: 'FRIENDS_TABLE' | 'HOUSEHOLD_TOGETHER'
                                                    | 'OVER_CAPACITY' /* FIX_WARNINGS */ }[];          // D-115
                           tableNames: { tableId: UUID; name: string; nameSource: 'CUSTOM' | 'GROUPS' | 'NUMBER';
                                         nameGroups: string[] }[];   // D-120: each table's name after the apply
                           moves: { guestId: UUID; fromTableId: UUID; fromTableNumber: number | null;
                                    toTableId: UUID | null /* null: unseated */; toTableNumber: number | null;
                                    reason: 'OVER_CAPACITY' | 'WITH_FAMILY' | 'DECLINED';
                                    note: string | null /* the AI's, ≤ 300 */ }[];     // SEAT-23, FIX_WARNINGS only
                           warnings: { kind: 'OVER_CAPACITY' | 'DECLINED' | 'INFANT_WITHOUT_FAMILY';
                                       tableId: UUID; tableNumber: number | null; guestId: UUID | null;
                                       seats: number; capacity: number /* then */; fixed: boolean }[];   // SEAT-23
                           createdAt: Instant; finishedAt: Instant | null; appliedAt: Instant | null };
type SeatingSuggestionList = { aiSuggestionsAvailable: boolean;
                               items: Omit<SeatingSuggestion, 'summary' | 'planChanged' | 'assignments' | 'unplaced' |
                                           'tableNotes' | 'repaired' | 'addedTables' | 'removedTableIds' |
                                           'capacityChanges' | 'tableNames' | 'moves' | 'warnings'>[] };
type AppliedSeatingSuggestion = { suggestionId: UUID; seated: number /* FIX_WARNINGS: guests moved */;
                                  unseated: number /* START_OVER: seats removed; FIX_WARNINGS: declined guests unseated */;
                                  skipped: { guestId: UUID; reason: UnplacedReason }[]; planChanged: boolean;
                                  addedTables: { tableId: UUID; number: number; capacity: number;
                                                 shape: 'ROUND' | 'RECT'; posX: number; posY: number }[];     // D-115
                                  removedTables: { id: UUID; number: number; capacity: number; shape: 'ROUND' | 'RECT';
                                                   posX: number; posY: number; rotation: number;
                                                   groupTagId: UUID | null; groupIndex: number | null }[];   // as they were
                                  capacityChanges: { tableId: UUID; from: number; to: number;
                                                     version: number | null /* the table's after the raise */ }[];
                                  seatChanges: { guestId: UUID; fromTableId: UUID | null;
                                                 toTableId: UUID | null }[] };   // every seat the apply changed, for an undo
```

- **Life cycle.** `PENDING` (created) → `RUNNING` (the run read the plan) → `READY` (a checked draft) or `FAILED` (`errorCode`: `NO_TABLES`, `NOTHING_TO_SEAT`, `NOTHING_TO_FIX` (SEAT-23), `AI_REFUSED`, `AI_INCOMPLETE`, `AI_INVALID_OUTPUT`, `AI_UNAVAILABLE`, `TIMED_OUT`, `INTERNAL_ERROR`; since D-115 `NO_TABLES` only when the plan has no table and no room to add one, and a plan with no tables gets new ones; `AI_REFUSED` comes from Claude only, since Ollama has no refusal signal); `READY` → `APPLIED`. A run older than 10 minutes reads as `FAILED`/`TIMED_OUT` (lazily: no cross-tenant job) and its late result is dropped. A run never starts an AI call that couldn't finish in time: one that waited for a global permit (the concurrency cap) until less than the provider's whole call time (Claude: the request timeout × its attempts; Ollama: its timeout) is left before `stale-after` ends `TIMED_OUT` without calling the AI, so a paid answer is never thrown away. The Claude call is also bounded by that wall-clock time as a whole (a stream that keeps sending pings can't hold it open), and ends `AI_UNAVAILABLE` past it. Finished suggestions are deleted 30 days after creation, at the wedding's next create.
- **What the AI gets (D-102).** Aliases created for the request (G1…, H1…, T1…, N1…, K1…, V1…; never real ids), households, tag names, age groups, takes-a-seat, tables (number, capacity, free seats, shape, position, couple table, `removable`, `fromTag`), the tables it may add (D-115: `newTables` with alias, number, shape and position, `newTableCapacity`, `maxCapacity`), venue items, the seated guests (`FILL_EMPTY`), the rules, the pins (with the tables near a venue item), and the instructions. Never names, emails, phones, notes, dietary notes, meals or RSVP data.
- **The checker (SEAT-20).** Unknown or repeated aliases are dropped (`droppedAliases`, logged). Then, in order: households together (at the table of a member already seated, else where most of them are; a household larger than every table may split), pins, `TOGETHER`, `APART`, capacity; violators are removed as whole household units and a greedy pass re-seats the unplaced (most constrained first, tag affinity, then the lowest number). Every hard rule holds on the result; a table already over capacity (D-107) is never given anyone. `repaired` counts the guests the checker changed.
- **Table changes (D-115).** The AI's reply also lists `newTables` (N aliases it opens), `removeTables` and `capacityChanges` (`{table, capacity}`); the strict schema is the same for Claude and Ollama, and a reply without these fields proposes no change. The checker keeps only what the owner's rules allow: **add** tables (each sized to fit and shaped as below, D-120) with automatic names (D-97), the smallest free numbers (D-98) and free grid cells of the floor map that miss every table and venue item, up to the venue's table limit (the hall's `maxTables` when set, D-118, else the plan cap of 150; a guest left without room once the plan has reached the hall's limit is reported `HALL_FULL`, not `NO_ROOM`); the greedy pass adds one when a household fits no existing table, and a new table nobody sits at is not added. **Remove** only tables the reply asks to remove that the draft leaves empty and the couple doesn't keep (a name they typed, a pin, the couple's table); `FILL_EMPTY` keeps every seat, so a table that had guests is never removed. **Raise** a capacity (never lower, ≤ 30, and only to the seats the draft uses there) at a **friends table**, a table created from a tag (D-96) or one whose guests come from two or more households that share a tag, or when the raise keeps a **whole household together with another household** (`HOUSEHOLD_TOGETHER`: the table seats two or more households and one of them sits there whole and needs at least the extra seats); otherwise the size stays and the guests who don't fit are removed (`NO_ROOM`) and re-seated elsewhere. Pins near a venue item count a new table as near only within the usual distance. The greedy pass never raises a capacity.
- **Size and shape of an added table (D-120, amends D-115).** Once the draft is settled, each added table's `capacity` is the smallest multiple of 5 that holds the seats used there (at least 5), never above the plan's default size; a table that may be raised (a friends table, `HOUSEHOLD_TOGETHER`) is rounded up the same way past it, at most 30, and keeps its `capacityChanges` entry from the default size to the final size. The plan's own tables keep their size. Each `newTables` entry of the reply is `{table, shape}` (`shape` ∈ `ROUND`/`RECT`; the strict schema is the same for Claude and Ollama, and the D-115 form, a plain alias, still parses as round); the prompt tells the AI that a new table is round unless the couple's instructions ask for rectangular tables, that new tables are sized after its plan, and that a note never claims a shape, size or seat its answer doesn't set. A table note that calls a round table rectangular is left out. The size and shape are final in the draft: apply creates the table with them (the size kept within 1–30). A table is drawn no larger than one floor-map cell at any size or shape, so the D-99 free-cell search is unchanged.
- **Names after the apply (D-120).** `tableNames` lists every table the draft keeps or adds (by number) with the name it will have after the apply: an automatic name (D-97) computed by the server from the seats the draft leaves (`FILL_EMPTY`: every current seat plus the draft's; `START_OVER`: the seats that need attention or belong to guests not attending, plus the draft's), the same rule as a table read; a name the couple typed as is. The review shows these, never a table's current automatic name.
- **Modes.** `FILL_EMPTY`: unseated attending guests around the current seats, which stay. `START_OVER`: every attending guest; the seats flagged needs-attention (D-15) and those of guests not attending stay where they are, except an infant flagged `INFANT_WITHOUT_FAMILY` (D-111) whose household has an attending non-infant: it is placed again, so the draft can seat it with its family; if the draft doesn't place it, its flagged seat stays.
- **Notes the couple reads.** The AI writes table notes, per-guest notes and a summary with aliases (D-102). The server stores them with references (never names) and, when it answers the couple, replaces each with the guest's name, the household's name or "Table N" (`tableNotes`, `unplaced[].note`, `summary`); a tag or venue alias becomes its name before storing, and a reference to something deleted since reads "a guest", "a household" or "a table". The prompt and what is sent to the provider are unchanged.
- **Apply with table changes (D-115).** In the same transaction, under the plan lock and every table's lock (CONC §4d): the removed tables are deleted (they are empty), the added tables are created with the draft's ids (each keeps its number unless a table took it meanwhile, then the smallest free one; no more than the hall's table limit, or else the 150-table cap, allows under the plan lock (D-118); the rest are left out and their guests skipped as `TABLE_GONE`), the raised capacities are written (each table's version is bumped), then the seats. The checker re-runs on the current plan first, so a raise that is no longer needed (the table is already large enough) or allowed is dropped, and a removal of a table that has guests now is skipped. An added table whose cell a table or venue item took meanwhile is moved to the next free cell (`addedTables[].posX/posY` say where). The audit entry counts `tablesAdded`, `tablesRemoved` and `capacitiesRaised`; the result lists them, the removed tables as they were, each raised table's new `version`, and `seatChanges` (every seat written or removed, with the table before and after), so the SPA can undo an apply as one step of its D-110 history (UX.md §6.10a). If a seat or table changes under the apply despite the locks (the two backstops that check a seat's table and a table's room at write time), the apply is retried like a deadlock (`ConcurrentMoveDetected`, LLD §7.2) and, after the retries, answers 503 `temporarily-unavailable`, not 500.
- **Apply when the plan changed (D-103).** `FILL_EMPTY` applies every draft seat that still holds under the current plan and rules and returns the rest in `skipped` (with `planChanged: true`); the couple saw exactly those seats and nothing is removed. `START_OVER` would also remove seats, possibly ones made after the preview, so it returns 409 `suggestion-outdated` and changes nothing; the SPA offers to suggest again. "Changed" is a fingerprint of the tables (id, capacity) and the seats (guest, table, takes-a-seat, flag), not the plan's `version`.
- **`FIX_WARNINGS` (SEAT-23, D-103; as built).** A third mode for a plan with warnings. It proposes the fewest moves that fix them, as a draft the couple reviews and applies like the others. Author choices, for the owner to confirm, are marked *(choice)*.
  - **Warnings.** `warnings` lists them as the run saw them: `OVER_CAPACITY`, a table whose seats (declined seats counted, D-107) exceed its capacity; `DECLINED`, a seat flagged needs-attention because its guest declined (D-15); `INFANT_WITHOUT_FAMILY`, an infant flagged under D-111. `fixed` says whether the draft fixes each one. A plan with none fails `NOTHING_TO_FIX` before any AI call (no retry offered).
  - **Fixes.** A declined guest's seat is freed (`moves[]` with `toTableId: null`, reason `DECLINED`) without the AI *(choice: the server does it; a run with only declined seats calls no AI)*. Then the AI gets the movable guests (the attending guests at tables still over capacity once declined seats are freed, and lone infants) with their `currentTable`, the other seats as fixed, and the `warnings`; it lists only the guests it moves (an unlisted guest stays) and may add one-line `moveNotes`. The checker is the authority: it keeps a move only when a whole household leaves a table together for one target *(choice)*; a table with a warning only loses guests, never gains a newcomer; it then releases the fewest seats (then the fewest households) needed to bring each over-full table down, never a guest pinned there; a guest it can't fit elsewhere goes back to their own seat with their household. The only capacity raise in this mode is `OVER_CAPACITY` *(choice)*: a table over capacity may be raised up to the seats it already held (≤ 30), so nobody has to move; the checker raises it itself when the guests it couldn't move elsewhere would leave it over capacity. A table above 30 seats held stays unfixed. No attending guest is ever unseated, no table is removed, and no table is added unless the greedy pass needs one for a household (D-115 rules). Each moved guest's reason is `OVER_CAPACITY` (off an over-full table) or `WITH_FAMILY` (to a household member's table, e.g. an infant).
  - **What the AI gets** is the D-102 prompt with, for this mode, `currentTable` per guest, `overCapacity` per table and the `warnings` (aliases and counts only); never names, emails, dietary notes or meals. `moveNotes` is a new optional field of the strict reply schema, shared by Claude and Ollama.
  - **Apply.** Under the D-103 lock order (L2 attendance and L4 seat requirements of the guests involved, L5a, L5b, L6 every table, L7): 409 `suggestion-outdated` after any change to the tables or seats *(choice: like `START_OVER`, because it moves seats the couple may have changed)*. The checker re-validates the moves on the current plan; a move that no longer holds is skipped (`skipped`, the guest keeps their seat); a declined guest is unseated only while still flagged `DECLINED`. Then: unseat, table writes (D-115), the moved seats, and the D-111 flags at the tables involved. `seatChanges` has every seat changed, so an undo moves the guests back; `restoreSeating` puts nobody back over capacity and seats no declined guest (`TABLE_FULL`, `NOT_ATTENDING`), so an undo never re-creates a warning.

### B10. UX gap additions (G-1…G-8)
The UX design ([UX.md §13](../ux/UX.md#13-api-gaps-found-by-the-ux-design)) found eight places where the screens need more than this API returned. They are closed here, before the slices that use them, by the types and rows marked "G-n" in §B4–§B9. Every change is additive under §A15 (new fields, new operations, new filter values), with one exception: the `q` parameter is removed from three `GET` lists before any of them exists in `contracts/openapi.yaml` (G-4), so no deployed client is affected. None needs a migration.

| Gap | Resolution | Where | Slice |
|---|---|---|---|
| G-1 RSVP answer details for the couple | `HouseholdDetail.members[].rsvp: GuestRsvp \| null`; `GuestListItem.mealOptionId`; `mealOptionId` filter on `listGuests`/`searchGuests`. Dietary notes only for `EDITOR`+ (D-57), see below | §B4; LLD §3.3–§3.4 | 7.5 (needs `rsvp_response`, V8); the SPI hook may land in 7.3 |
| G-2 Field error codes | Closed lists: `errors[].code` and `ImportRow.errors[].code` in [PROBLEM_TYPES §5](PROBLEM_TYPES.md#5-field-error-codes-g-2), `Invitation.lastFailureCode` in [§6](PROBLEM_TYPES.md#6-invitation-delivery-failure-codes-g-2) | §B4–§B6 | Each code from the slice that first emits it: 7.2 (wedding fields), 7.3 (guests, import), 7.4 (`lastFailureCode`), 7.5 (RSVP) |
| G-3 Portal language | No API change in the MVP: a browser-local preference overrides `Me.user.locale` (D-55). `PATCH /api/v1/users/me { locale }` comes with NTF-3 (post-MVP) | — | SPA shell (any slice) |
| G-4 Guest names in request URIs | **D-66:** name search moves to a POST body: `searchGuests`, `searchHouseholds`, `searchInvitations`; the `GET` lists keep every other filter and lose `q` (§A3). Reasoning below | §A3, §B4, §B6; THREAT_MODEL TM-I14 | 7.3 (guests, households), 7.4 (invitations) |
| G-5 Invitation member and answer counts | `Invitation.memberCount`, `Invitation.attendingCount` | §B6; LLD §3.3–§3.4 | 7.4 (`attendingCount` is 0 until 7.5 stores answers) |
| G-6 DSH-5 activity shape | **Resolved (2026-12-22).** `ActivityItem` grew from UX's proposal (`invitationId`, `householdName`, `submittedAt`, attending and declined counts) by the person of a personal link (D-106) and plus-one and meal counts; it stays within what a `VIEWER` may read (counts only, no dietary notes, D-57/D-67). Index `(wedding_id, submitted_at DESC, id DESC)` in V23 (DBD §4.4) | §B8 | DSH-5 PR |
| G-7 Confirmation email flag | `RsvpPage.confirmationEmailSent: boolean \| null` | §B7; LLD §3.4 | 7.5 |
| G-8 Names returned as ids only | `PersonName`; `GuestListItem.tableId`/`tableName`; `AttentionItem.guestName`/`tableName`; `ImportRow.duplicates[].matchedGuestName` | §B4, §B5, §B9; LLD §3.3, §3.5 | 7.3 (`matchedGuestName`), 7.8 (table and attention names; `tableId`/`tableName` stay `null` until seating exists) |

**G-1 with D-57: how dietary notes are withheld from `VIEWER`s.** The owner's decision: "EDITOR and OWNER (Recommended)". Dietary notes are shown to `EDITOR`+ only; `VIEWER`s see meal choices and counts (D-57, [OPEN_QUESTIONS](../OPEN_QUESTIONS.md#resolved)).
- **Decided on the server from the caller's role, never by the client.** `getHousehold` runs under `WeddingAccess.require(w, VIEWER, READ)`; the guest service reads `WeddingContext.role()` and asks the `invitation` module's `GuestAnswerProvider` for answers **with or without** notes (LLD §3.3). For a `VIEWER` the notes are not selected from the database at all, so they can't leak through a serializer, a log line or a later refactoring of the response mapping.
- **Shape for a `VIEWER`:** every `GuestRsvp` has `dietaryNotes: null` and `dietaryNotesRedacted: true`, on every answer whatever it holds (also for declines, which can't have notes). The flag depends only on the role, so it doesn't reveal **whether** a guest wrote a note; `null` alone would be ambiguous with "no notes" (§A2 keeps optional fields present). For `EDITOR`/`OWNER`: the stored notes (or `null`) and `dietaryNotesRedacted: false`.
- **Everywhere else notes could reach a `VIEWER`:** `GuestListItem` carries `mealOptionId` only, never notes (any role); `listRsvpSubmissions` leaves out (**D-67**: "Yes, hide in history too (Recommended)") the `changes` entries whose `field` is `dietaryNotes` (the diff's field name for the notes, of members and plus-ones alike) for a `VIEWER`, **filtered in SQL** (`jsonb_path_query_array`, LLD §3.4) so the text is never selected. A `VIEWER` therefore sees `changes: []` for a submission that only edited notes; every accepted `PUT` records a submission even when nothing changed (CONC §5 step 7), so that empty diff is indistinguishable from a save without changes (the history diff was the other place they leaked, UX.md §13 G-1); `exportGuests` is already `EDITOR`+ (D-42); `getDashboard` and the planned DSH-5 feed carry none. Meal choices (`mealOptionId`, the meal filter, the DSH-2 counts) stay visible to every role, as D-57 says.
- Tests: THREAT_MODEL AT-18.

**G-4: why a POST body and not log redaction (D-66).** UX.md proposed either stripping the query string of `/api/**` from Caddy's access log and the app's request logging, or moving the search to a POST body, and recommended redaction. The owner chose "POST search body (Recommended)" over "Keep GET ?q=, redact logs" (D-66, 2026-12-17), for these reasons:
- **THREAT_MODEL §8.5 is a rule about URLs, not about logs:** "PII never in URLs (ids only; tokens in the fragment; invite tokens in the body)". Redaction would keep guest names in URLs and add an exception to that rule; the body keeps the rule true without one.
- **It follows the project's own precedent.** The co-owner invite token goes in a JSON body "never in a path, query or header" (§B2), and the RSVP token in `Authorization` rather than a custom header, because "a custom `X-` header would be logged in full unless every deployment remembered a `log` filter" (HLD §9.2). Query-string redaction is exactly that kind of filter: it has to be configured, and kept, in every layer that can record a URI (Caddy's `log` directive, any Tomcat access log, tracing spans or HTTP-exchange recording if they are enabled later, error logs that print a URL, a future CDN or load balancer). PII payloads are never logged by rule (CLAUDE.md, THREAT_MODEL TM-I10), so a body needs no per-layer filter.
- **Cost is small and contained.** Three extra operations that reuse the list's parameter binding and query service; the `GET` lists keep every filter that isn't free text, so id-only URLs stay the norm and nothing is lost to caching (every API response is `no-store` anyway, §A13). A POST read needs the CSRF header (the SPA sends it on every unsafe request anyway) and isn't retried by default (§A7 now lists it as safe). An HTTP `QUERY` method (a safe method with a body, IETF httpbis work) would fit even better, but our toolchain (springdoc, Orval, the fetch client) can't be assumed to support it; POST works everywhere.
- **Not done:** redacting the query string as well. With no free text in any query string, there is nothing to redact; the log-scanning test (THREAT_MODEL AT-14) now also searches for a known guest name, so a regression is caught instead of filtered.

**G-7 semantics.** `confirmationEmailSent` is `true` in the `submitPublicRsvp` response when that save enqueued or merged into the household's coalesced confirmation email (`OutboundEmails.enqueue` returned `ENQUEUED` or `COALESCED`, D-18, CONC §14); `false` when no email was queued (no contact email on the household); `null` on `getPublicRsvp`. The email goes out within the coalescing window (5 min, 15 min cap) and can still fail, so the page says "We'll email you a summary", not "We've emailed you". It reveals no address; a link holder learns only whether the couple has an email for the household, which the confirmation email itself would show the household anyway (THREAT_MODEL TM-I3).

**G-8 conventions.** Names are `PersonName` objects, not preformatted strings, like `Guest` and `SeatingGuest`: the SPA formats every name in one place (order, `<bdi>` for RTL, ACCESSIBILITY_AND_I18N §3.4). Names are read when the response is built: `matchedGuestName` is not stored in the import preview, so it shows the guest's current name and is `null` if the guest was deleted since the upload. No new exposure: each name is already readable by the same caller through another operation of the same wedding (`getGuest`, `getSeatingPlan`), and the import preview stays `EDITOR`+.

---

## Part C — Contract workflow

### C1. From this document to the code-first contract (D-12)
- **Source of truth after Phase 6 is the code**; this document is the design input and the review baseline. Each endpoint row maps to one controller method in the owning module's `internal.web` (`internal.publicweb` for B7, ArchUnit R5) with `@Operation(operationId = …)`, `@Tag(name = <module>)`, request/response **records** named as above (`…Request`, plain names for responses), Jakarta validation annotations (springdoc turns them into schema constraints), and `@ApiResponse` entries for each listed Problem using one shared `Problem` schema (`application/problem+json`).
- An `OperationCustomizer` adds the vendor extension `x-problem-types: [<slug>…]` from a `@ProblemTypes({…})` annotation on each method, so the spec lists exactly the catalog entries of [PROBLEM_TYPES](PROBLEM_TYPES.md) per operation; a test fails if a slug isn't in the catalog.
- Security schemes: `bffSession` (`apiKey`, `in: cookie`, name `__Host-SESSION`) plus the `X-XSRF-TOKEN` header parameter on unsafe operations; `invitationToken` (`http`, scheme `Invitation`) on B7 only. `Idempotency-Key` is `@RequestHeader(required = true)` on the two operations, so it is a required parameter in the spec. Merge-patch operations declare `application/merge-patch+json`.
- springdoc 3.x emits OpenAPI 3.1 by default (`springdoc.api-docs.version`, default `openapi_3_1`) [src: https://springdoc.org, 2026-12-16]. `springdoc.paths-to-match=/api/v1/**`; the BFF endpoints of A1 aren't controllers and stay out. In the `prod` profile `springdoc.api-docs.enabled=false` (same src) and no Swagger UI dependency is added.

### C2. Drift check (CI)
`springdoc-openapi-maven-plugin` goal `generate` runs while `spring-boot-maven-plugin` `start`/`stop` bracket the integration-test phase (Testcontainers Postgres), with `failOnError=true` (the default only logs) [src: https://springdoc.org, "Maven plugin", 2026-12-16]; the output is normalized (YAML, sorted keys) and compared to the committed `contracts/openapi.yaml` with `git diff --exit-code` (ADR-005 §2). `contracts/` changes are owner-merged (CLAUDE.md). The breaking-change check (`oasdiff`) stays a Phase 6 dependency-gate proposal. The generated isolation suite (TEN T1) and the authorization-matrix test (THREAT_MODEL AT-08) iterate over the spec's `operationId`s, so an endpoint missing from the matrix fails CI.

**As implemented (slice 7.1), instead of the Maven plugin:** `OpenApiContractIT` (Failsafe, in the same Testcontainers context as the other ITs) fetches `/v3/api-docs.yaml` through MockMvc, writes it to `backend/target/openapi/openapi.yaml` and fails when it differs from `contracts/openapi.yaml`; the CI step after the build runs `git diff --no-index --exit-code` on the two files so the log shows the change. This needs no `spring-boot-maven-plugin` `start`/`stop` around a second app process and no new plugin. Keys are sorted (`springdoc.writer-with-order-by-keys`); the document is served only where a profile enables it (`local`, `test`), never by default. Regenerate with `./mvnw verify -Dit.test=OpenApiContractIT -Dopenapi.update=true`. The same IT checks that every `operationId` has a THREAT_MODEL §5 row (AT-08's precondition).

### C3. TypeScript client (Phase 6 dependency gate; nothing added now)
Generated from the committed spec into `web/src/api/generated/` (not committed; regenerated in CI before `tsc`, so drift breaks the frontend build too). Candidates, checked on npm 2026-12-16:

| Candidate | Version · licence | Fit | Caveat |
|---|---|---|---|
| **Orval** (chosen, D-51) | 8.53.0 · MIT | Generates a fetch client and TanStack Query hooks (the SPA's data layer, ADR-002) [src: https://orval.dev, 2026-12-16]; custom fetch mutator for CSRF header, Problem parsing and the D-36 retry | OpenAPI 3.1 support not stated on its home page: checked in the first Phase 6 PR that uses it (D-51); fallback springdoc 3.0 |
| `@hey-api/openapi-ts` | 0.99.0 · MIT | Fetch client and plugins | Pre-1.0; its docs ask to "pin an exact version" [src: https://heyapi.dev/openapi-ts/get-started, 2026-12-16] |
| `openapi-typescript` + `openapi-fetch` | 7.13.0 / 0.17.0 · MIT | Types only, tiny runtime; supports OAS 3.0 and 3.1 | Its docs say it "is in maintenance mode" [src: https://openapi-ts.dev/introduction, 2026-12-16] |

If the chosen generator lacks 3.1 support, `springdoc.api-docs.version=openapi_3_0` is the fallback (the MVP uses no 3.1-only feature). The public RSVP page uses the same generated client with a second mutator that sends `Authorization: Invitation` instead of the CSRF header.

---

### C4. Follow-up edits for the bookkeeping PR
This PR edits only `docs/api/` and `docs/security/`. After merge, these accepted documents need the following edits so they match D-41…D-47 and the deviations above (none is a redesign). **Applied by the Phase 4 bookkeeping PR #11, together with the PR #10 re-review's follow-ups in the last rows.**

| Document | Section | Edit | Source |
|---|---|---|---|
| OPEN_QUESTIONS | Resolved | Add D-41…D-47 with the owner's verbatim answers ([Decisions](#decisions-raised-by-the-api-design-d-41d-47)); "Where they live": D-41…D-47 → API.md / THREAT_MODEL | D-41…D-47 |
| PROJECT_STATUS, ROADMAP | Phase 4 | Phase 4 deliverables merged (PR #10); API gate still open | — |
| ADR-005 | Header / Status | Note "Amended by API.md §A16 (Phase 4)", items 1–10 | §A16 |
| ADR-006 | Caddy service | No edge rate limiting; standard Caddy image; `request_body max_size` only | D-41 |
| ADR-004 | §4 CSRF | Cookie `__Host-XSRF-TOKEN`, header `X-XSRF-TOKEN`, via `csrf.spa()` (S10) | D-45 |
| HLD | §3 diagram ("edge rate limit") and container table ("coarse per-IP limits") | Remove the Caddy rate limit | D-41 |
| HLD | §9.2 rate-limiting row | One layer (the app); the limits are set (API.md §A8); property `server.forward-headers-strategy` → `server.request.header.forwarded.strategy=web-server` (Boot 4) + `server.tomcat.remoteip.internal-proxies` pinned to the Compose subnet | D-41, §A8 |
| HLD | §5.3 | `DELETE /users/me` → `POST /api/v1/users/me/deletion`; case "Other weddings": the last-owner block applies only to `PLANNING`/`COMPLETED` weddings; on a read-only one the membership is removed and the wedding may end without an `OWNER` | §A16 item 5, D-47 |
| HLD | §4.1 `wedding` row | `WeddingAccess`: `MEMBERSHIP` intent allowed on read-only weddings | D-47 |
| LLD | §2.1 `shared` | `AccessIntent { READ, WRITE, DELETE, MEMBERSHIP }` | D-47 |
| LLD | §3.2 domain table and rules | `WeddingMember` invariant: ≥ 1 `OWNER` **while the wedding is `PLANNING`/`COMPLETED`**; `WeddingAccess` rules: `MEMBERSHIP` passes on every status; `MemberInvite`: not acceptable on `ARCHIVED`/`CANCELLED`, revoked by cancellation and archiving | D-47, review |
| LLD | §3.2 `AccessIntent.DELETE` table | Paths: wedding deletion `POST /api/v1/weddings/{id}/deletion`; account deletion `POST /api/v1/users/me/deletion` | §A16 item 5 |
| LLD | §5.1 wedding state machine notes | `MEMBERSHIP` allowed like `DELETE`; cancellation and the `→ ARCHIVED` transition revoke pending member invites and cancel their `MEMBER_INVITE` emails in the same transaction | D-47, review |
| LLD | §5.4 co-owner invite | New `PENDING → REVOKED` trigger "wedding cancelled or archived"; acceptance on a read-only wedding → `invalid-invite` | review |
| LLD | §6.7 diagram | `DELETE /weddings/w, body confirmName` → `POST /weddings/w/deletion, body confirmName` | §A16 item 5 |
| LLD | §6.8 text and diagram | `DELETE /users/me` → `POST /users/me/deletion`; case C on a read-only wedding: remove the membership even when last `OWNER` (no 409); case A′ when no other `OWNER` exists (possible after D-47): delete as in case B instead of transferring; preview field `leavesWithoutOwner` | D-47, §B1 |
| LLD | §9.1 | CSRF cookie name; S10 assertions | D-45, §A10 |
| LLD | §10 | Add `MethodArgumentTypeMismatchException` (path variables) and `NoResourceFoundException` → 404 `not-found`; `wedding-not-planning`, `invitation-revoked`, `conflict` types | PROBLEM_TYPES §4 |
| LLD | §11.2 R15 | Add: `AccessIntent.MEMBERSHIP` referenced only by `MembershipService` and the `WeddingAccess` implementation | D-47 |
| LLD | §12 S10 | Pass criteria: `spa()` accepts a `__Host-XSRF-TOKEN` repository; the cookie is set on `GET /api/v1/users/me` after login and after logout; mutations then succeed | D-45, §A10 |
| CONCURRENCY | §12 | Invariant "≥ 1 `OWNER`" holds for `PLANNING`/`COMPLETED`; on `ARCHIVED`/`CANCELLED` the last `OWNER` may leave (same L1 protocol); test: last owner leaves a cancelled wedding → 204 | D-47 |
| DATABASE_DESIGN | §4.2 `wedding_member` | Same invariant wording | D-47 |
| DATABASE_DESIGN | §4.5 `seating_table` | Unique index `(wedding_id, plan_id, lower(name))` | D-46 |
| MIGRATIONS | V10 (the seating migration, as assigned in slice 7.8) | Add that index | D-46 |
| TENANCY_AND_SECURITY | §4.2 | Acceptance checks the wedding status after binding (`ARCHIVED`/`CANCELLED` → generic `invalid-invite`); §7 T14 adds "last `OWNER` of a cancelled wedding in another workspace → deletion succeeds, membership removed" | D-47, review |
| LLD, TENANCY_AND_SECURITY | §3.2, §6.8; §7 T14 | Case A′ without an `OWNER`: the "binding without `require`" exception covers the deletion too; the preview lists it under `deletions`; T14 scenario (removed from an own-workspace wedding, cancelled, last `OWNER` left → account deletion deletes it, deferred FKs pass) | D-47, re-review |
| CONCURRENCY, HLD, OPEN_QUESTIONS | CONC §0.2, §15.1; HLD §5.2; D-29 row | `wedding.member_invite` placed as level L1a between L1 and L2; the create-versus-cancel race noted | re-review |
| LLD | §3.2 | The `MEMBER_INVITE` renderer cancels on a read-only wedding or a non-pending invite | re-review |
| CONCURRENCY, LLD | CONC §7; LLD §7.2, §10 | Guest deletion (single and bulk) locks L4 with `… AND household_id = :h`; 0 rows → `ConcurrentMoveDetected`, retried, 503 after 3 attempts | re-review, PR #11 review |

## Decisions raised by the API design (D-41…D-47)

The owner answered every question on 2026-12-16, each with the recommended option; Q-A7 came from the PR #10 review. The bookkeeping PR adds them to OPEN_QUESTIONS as D-41…D-47. The design text above already applies them.

### Q-A1 — Edge rate limiting in Caddy needs a non-standard build — **Decided (D-41)**
**Decision:** "App limits only (Recommended)". No Caddy rate limiting in the MVP; standard Caddy; the app's buckets (§A8) are authoritative; revisit in Phase 10.
*Context:* HLD §3/§9.2 and ADR-006 put a coarse per-IP limit in Caddy, but standard Caddy has no rate-limit directive: `rate_limit` comes from the third-party `mholt/caddy-ratelimit` module, which needs a custom `xcaddy build`, and a stock binary fails with "unrecognized directive: rate_limit" [src: https://github.com/mholt/caddy-ratelimit; https://caddy.community/t/unrecognized-directive-rate-limit/30359, 2026-12-16]. Caddy keeps the standard `request_body max_size`.

### Q-A2 — Who may export the guest list (GST-7)? — **Decided (D-42)**
**Decision:** "EDITOR and OWNER (Recommended)". `exportGuests` is `EDITOR`+; a `VIEWER` gets 403.

### Q-A3 — Password policy length (Keycloak realm) — **Decided (D-43)**
**Decision:** "15 characters (Recommended)". Minimum 15, maximum ≥ 64, a breached/common-password blocklist, no composition rules (NIST SP 800-63B-4 §3.1.1.2 for single-factor passwords; [THREAT_MODEL §6](../security/THREAT_MODEL.md#6-keycloak-realm-hardening)). Google sign-in (D-16) is unaffected.

### Q-A4 — Response rate definition (DSH-3) — **Decided (D-44)**
**Decision:** "Households answered (Recommended)". Response rate = households that submitted ÷ households invited (§B8).

### Q-A5 — `__Host-` prefix for the CSRF cookie — **Decided (D-45)**
**Decision:** "__Host-XSRF-TOKEN (Recommended)". The CSRF cookie is `__Host-XSRF-TOKEN`, header `X-XSRF-TOKEN`; spike S10 confirms that `spa()` can be configured with it and that the cookie is issued (§A10).

### Q-A6 — Unique table names per plan — **Decided (D-46)**
**Decision:** "Unique, case-insensitive (Recommended)". Unique index `(wedding_id, plan_id, lower(name))` on `seating.seating_table` in the seating migration (V10); a duplicate returns 409 `name-taken`.

### Q-A7 — Account deletion vs read-only weddings (D-37 × D-39) — **Decided (D-47)**
**Decision:** "Allow membership changes (Recommended)". On `ARCHIVED`/`CANCELLED` weddings membership changes stay allowed: an `OWNER` may change roles (promote someone), any member may leave, and the last `OWNER` may leave; the wedding stays with its workspace and retention anonymizes it. Implemented as `AccessIntent.MEMBERSHIP` (§B0, §B2), so account deletion is never stuck.
*Context (PR #10 review):* D-39 blocks account deletion while the user is the last `OWNER` of a wedding in another workspace, "so the user can promote someone first"; but promoting and leaving were `WRITE` intents, which D-37 rejects on read-only weddings, so the only exit was deleting someone else's wedding. Account erasure is the account holder's GDPR right (THREAT_MODEL §8.3).
