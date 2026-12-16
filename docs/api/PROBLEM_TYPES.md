# WeddingFlow — Problem Type Catalog (RFC 9457)

| | |
|---|---|
| Status | **ACCEPTED** (Phase 4, with [API.md](API.md); combined Phase 3+4 gate approved 2026-12-16) |
| Last updated | 2026-12-16 |
| Inputs | [ADR-005 §3](../adr/ADR-005-api-design.md) (amended by [API.md §A16](API.md#a16-adr-005-amendments-phase-4)); [LLD §10](../architecture/LLD.md#10-error-handling-exception--problem-type) (exception mapping); [CONCURRENCY §0.3](../database/CONCURRENCY.md#03-error-mapping-and-retry); D-22, D-26, D-33, D-36, D-37, D-46, D-47 |

Every error response of `/api/**` is `application/problem+json` (RFC 9457). This catalog is closed: a response with a `type` not listed here is a bug, and a test checks that every `x-problem-types` slug in the OpenAPI spec is in this table ([API.md §C1](API.md#c1-from-this-document-to-the-code-first-contract-d-12)).

## 1. Members

RFC 9457 rules this design relies on [src: RFC 9457, https://www.rfc-editor.org/rfc/rfc9457.html, 2026-12-16]: consumers "MUST use the "type" URI … as the problem type's primary identifier" (§3.1.1), so clients switch on `type` (or the equivalent `code`), never on `title` or `detail`; `title` "SHOULD NOT change from occurrence to occurrence … except for localization" (§3.1.3); `status` is advisory and must equal the HTTP status (§3.1.2); consumers "SHOULD NOT parse the "detail" member" (§3.1.4); clients "MUST ignore any such extensions that they don't recognize" (§3.2); problem details "are not a debugging tool for the underlying implementation" (§4).

| Member | Value in WeddingFlow |
|---|---|
| `type` | `https://<app-domain>/problems/<slug>` (absolute, as §3.1.1 recommends; it need not resolve, ADR-005 §3; the domain waits on Q-01). Never `about:blank` |
| `title` | Fixed English text per type (column below). The SPA shows its own translated text keyed by `code`; the server does not localize `title` |
| `status` | The HTTP status |
| `detail` | Safe, occurrence-specific English sentence for logs and developers. Never PII, ids of other weddings, SQL, constraint names, class names or stack traces |
| `instance` | The request path (Spring's default). For the public chain it is always `/api/v1/public/rsvp`; the token is never part of a path (D-22) |
| `code` (ext.) | UPPER_SNAKE machine code. Equal to the slug (`STALE_VERSION`) unless a row lists sub-codes (`forbidden`: `ROLE`, `CSRF`) |
| `errors` (ext.) | `validation-failed` only: `[{ pointer, code, detail }]`, `pointer` = RFC 6901 JSON Pointer into the body, or `#/query/<name>`, `#/header/<name>`, `#/path/<name>` |
| `traceId` (ext.) | The request's trace id (also in `X-Trace-Id`, [API.md §A9](API.md#a9-correlation-ids)), so support can find the log line |
| type-specific (ext.) | Listed per row; ids only from the caller's own wedding |

Headers on every Problem: `Content-Type: application/problem+json`, `Cache-Control: no-store`, the security headers of API.md §A12, and `Retry-After` where the row says so.

## 2. Catalog

### 2.1 Request, authentication and authorization

| Slug | Status | Title | When | Extensions | Client handling |
|---|---|---|---|---|---|
| `validation-failed` | 400 | Request is invalid | Bean Validation or domain validation failure; unreadable JSON; unknown property; bad query/sort parameter; missing `version` in a PATCH (`VERSION_REQUIRED`); **missing `Idempotency-Key` on send/import commit (`IDEMPOTENCY_KEY_REQUIRED`, D-33)**; confirmation mismatch (`CONFIRMATION_MISMATCH`); invite to a current member (`ALREADY_MEMBER`); CSV encoding/header/row-count errors (`CSV_*`); 23514 CHECK violation (logged as a bug) | `errors[]` | Show field errors; programming errors (missing key/version) are logged by the SPA |
| `unauthenticated` | 401 | Sign-in required | No session, expired idle (24 h) or absolute (7 d) session, back-channel logout (D-24). Header `WWW-Authenticate: Session realm="weddingflow"` | — | Top-level navigation to `/oauth2/authorization/keycloak` |
| `forbidden` | 403 | Not allowed | Member with too low a role (`ROLE`); CSRF token missing or wrong (`CSRF`) | `requiredRole` (for `ROLE`) | `ROLE`: hide the action. `CSRF`: refetch `/users/me` once, then retry once |
| `not-found` | 404 | Not found | Unknown resource; **wedding the caller isn't a member of (IAM-5)**; id from another wedding (US-02); malformed path UUID (`MethodArgumentTypeMismatchException` on a path variable) and unknown route (`NoResourceFoundException`), so probing gets one answer; 23503 at commit (referenced row deleted meanwhile); 42501 RLS violation (security log event) | — | Refresh the list |
| `invalid-invitation` | 404 | This link is not valid | Public chain only. Malformed token, unknown hash, revoked, regenerated (generation changed under L2), wedding not `PLANNING` (INV-7), token anonymized. **One identical response for every cause** (RSVP-7, §3) | — | Generic "ask the couple for a new link" page |
| `invalid-invite` | 404 | This invite is not valid | `acceptMemberInvite`: unknown, expired, revoked, already accepted, **signed-in email doesn't match or isn't verified** (D-26), **wedding `ARCHIVED` or `CANCELLED`** (D-37, D-47). Identical body for every cause | — | "Ask the owner to invite this email address" |
| `method-not-allowed` | 405 | Method not allowed | Spring `HttpRequestMethodNotSupportedException`; `Allow` header kept | — | Bug |
| `not-acceptable` | 406 | Not acceptable | `Accept` excludes JSON / CSV | — | Bug |
| `payload-too-large` | 413 | Request is too large | CSV > 1 MB (GST-5), JSON > 256 KB (32 KB public) | `maxBytes` | Show the limit |
| `unsupported-media-type` | 415 | Unsupported media type | PATCH without `application/merge-patch+json`; upload not multipart | — | Bug |

### 2.2 Conflicts (409)

| Slug | Title | When | Extensions | Client handling | Req |
|---|---|---|---|---|---|
| `stale-version` | Changed by someone else | `version` ≠ current (CONC §10) or flush-time `OptimisticLockException`; `moveGuests` with any stale item; seat assignment whose guest moved household twice during the protocol (LLD §6.5); account-deletion preview hash changed (`PREVIEW_CHANGED`) | `currentVersion` (single resource), `staleIds[]` (bulk) | Refetch, show "changed by someone else", let the user redo. Never auto-retried | WED-2, ADR-005 |
| `wedding-archived` | Wedding is read-only | Any `WRITE`-intent request on an **`ARCHIVED`** wedding (WED-4) **or a `CANCELLED` one (D-37)**. Not raised for `READ` (incl. export), `MEMBERSHIP` (role changes and leaving, D-47) or `DELETE` intent (wedding deletion, PRV-3 erasure, account deletion internals), LLD §3.2. Slug kept (HLD/ADR references) although it covers both states | `weddingStatus` (`ARCHIVED`\|`CANCELLED`) | Switch the UI to read-only | WED-4, D-37 |
| `wedding-not-planning` | Wedding is no longer in planning | `cancelWedding` on a non-`PLANNING` wedding; `sendInvitations`, `revealInvitationLink`, `regenerateInvitationLink` on a `COMPLETED` wedding (tokens are dead, INV-7; `ARCHIVED`/`CANCELLED` already get `wedding-archived`) | `weddingStatus` | Refetch wedding | WED-3, INV-7 |
| `stale-rsvp` | Answers changed, please reload | Public `PUT`: `rsvpVersion` ≠ current (RSVP-6); a `guestId` not in the household or a member missing (household changed, incl. a GST-8 move bumping the version, D-27); deferred D-32 FK failure at commit (23503 on the public path) | `currentRsvpVersion` | Reload the form, keep the guest's unsaved input visible for re-entry | RSVP-6, US-05 |
| `rsvp-closed` | Answers can no longer be changed | Public `PUT` after the deadline in the wedding's zone (RSVP-5). (A non-`PLANNING` wedding is `invalid-invitation`, not this) | `deadline` (LocalDate) | Read-only form | RSVP-5 |
| `capacity-exceeded` | Table is full | Assign/move to a table whose seat-taking count would exceed capacity (SEAT-5, CONC §2); an infant's `needsSeat` false→true at a full table (CONC §13) | `tableId`, `capacity`, `seatsTaken` | Refetch plan, show the table as full | SEAT-5, US-06 |
| `capacity-below-assigned` | Capacity is below the guests seated | `updateTable` lowering capacity below the seat-taking count (SEAT-8) | `tableId`, `seatsTaken` | Show the count | SEAT-8 |
| `guest-already-seated` | Guest is already seated | Assign of a guest who has a seat (SEAT-4, 23505 on `(plan_id, guest_id)`) | `guestId` | Refetch plan | SEAT-4, US-06 |
| `guest-not-attending` | Guest is not attending | Assign or move of a guest without an "attending" answer (SEAT-7, D-15) | `guestId` | Refetch plan | SEAT-7 |
| `seat-changed` | Seat was changed by someone else | Move whose `fromTableId` no longer holds the guest (CONC §4) | `guestId` | Refetch plan | US-06 |
| `last-owner` | A wedding needs an owner | Demoting the last `OWNER` (every status); removing/leaving as the last `OWNER` of a `PLANNING`/`COMPLETED` wedding (CONC §12); account deletion while the user is the last `OWNER` of a `PLANNING`/`COMPLETED` wedding in another workspace (D-39). On `ARCHIVED`/`CANCELLED` weddings the last `OWNER` may leave (D-47) | `weddingId`, `weddingName` (the caller's own wedding) | Explain; link to members page | IAM-6, D-39 |
| `import-not-committable` | Import can no longer be committed | Commit or row listing of a `CANCELLED` or expired (> 24 h) batch; cancel of a `COMMITTED` batch (LLD §5.5) | `importStatus` | Start a new import | GST-5 |
| `name-taken` | Name already in use | 23505 on the case-insensitive name indexes: meal option (active), tag, seating table per plan (D-46, V10) | `field` | Field error | WED-5, GST-4, SEAT-2 |
| `invite-pending` | An invite is already pending | 23505 on the one-pending-invite-per-address index (a concurrent `createMemberInvite`) | — | Refetch invites | IAM-6 |
| `invitation-revoked` | Link was revoked | `revealInvitationLink` on a revoked invitation | `invitationId` | Offer "regenerate" | INV-5, INV-6 |
| `conflict` | Request conflicts with current state | Other state rules: `ALLOWANCE_BELOW_PLUS_ONES` (household allowance below its plus-ones), `ANONYMIZED` (edit of an anonymized/erased record); and any **unmapped** 23505 (logged as a bug) | — | Show `detail` | — |

### 2.3 Idempotency, rate limits, server errors

| Slug | Status | Title | When | Extensions / headers | Client handling | Req |
|---|---|---|---|---|---|---|
| `idempotency-key-reused` | 422 | Idempotency key already used | Same `Idempotency-Key` within 24 h with a different body fingerprint, by another user, or on another endpoint (CONC §8, draft-ietf-httpapi-idempotency-key-header-09 §2.7) | — | Bug in the client: a new user action must use a new key | INV-4, D-33 |
| `rate-limited` | 429 | Too many requests | Any bucket of [API.md §A8](API.md#a8-rate-limits) | `Retry-After: <seconds>` | Wait, then retry once; the public page shows "try again in a minute" | RSVP-7, US-04 |
| `internal-error` | 500 | Something went wrong | Unhandled exception; an idempotency row read with status 0 (DBD §4.6) | `traceId` only | Generic error with the trace id |
| `temporarily-unavailable` | 503 | Temporarily unavailable, try again | **SQLSTATE `55P03` lock_not_available (5 s `lock_timeout`) and `57014` statement timeout — not retried on the server (D-36)**; `40P01`/`40001` after the server's 3 attempts (LLD §7.2) | `Retry-After: 1` | SPA retries **once** after 1 s (D-36), then shows the error | D-36, CONC §0.3 |

## 3. The generic invalid-link response (RSVP-7, US-04)

Every cause of an unusable guest link yields this response, byte-identical except `traceId` and the `X-Trace-Id` header:

```http
HTTP/1.1 404 Not Found
Content-Type: application/problem+json
Cache-Control: no-store
Referrer-Policy: no-referrer
X-Content-Type-Options: nosniff

{"type":"https://<app-domain>/problems/invalid-invitation","title":"This link is not valid","status":404,
 "detail":"This invitation link is not valid. Please ask the couple for a new link.",
 "instance":"/api/v1/public/rsvp","code":"INVALID_INVITATION","traceId":"<id>"}
```
- Causes: header missing or not `Invitation <43 base64url chars>`; not 32 bytes after decoding (no DB lookup); unknown hash; revoked (hash nulled, so it is "unknown"); regenerated between lookup and lock (CONC §16); wedding `COMPLETED`/`ARCHIVED`/`CANCELLED` (INV-7); anonymized (token nulled).
- Never 401/403/410, never a `WWW-Authenticate`, so status codes can't distinguish causes. All causes charge the failed-lookup bucket P2 (API.md §A8).
- Residual timing difference: a malformed token skips the DB (the sender already knows it's malformed); a valid-but-expired token costs one extra status read. Accepted, bounded by P2 (THREAT_MODEL TM-I4).
- Test AT-03 (THREAT_MODEL §7) asserts byte equality (minus `traceId`) across all seven causes. `invalid-invite` follows the same rules for co-owner invites (D-26).

## 4. Mapping sources (summary of LLD §10)
`DomainProblem(ProblemType, safeDetail, extensions)` → its row. Spring MVC exceptions (`MethodArgumentNotValidException`, `HandlerMethodValidationException`, `HttpMessageNotReadableException`, `MissingRequestHeaderException`, `MethodArgumentTypeMismatchException` (query parameters), `MaxUploadSizeExceededException`, `HttpMediaTypeNotSupportedException`, `HttpRequestMethodNotSupportedException`) → §2.1, except `MethodArgumentTypeMismatchException` on a **path variable** and `NoResourceFoundException`, which map to `not-found` (404) instead of Spring's default 400/404 body. SQLSTATEs via `SqlStates.sqlState` on the cause chain: `23505` by constraint name (per-module `ConstraintProblemMap`, unknown → `conflict` + bug log), `23503` → `not-found` (public path: `stale-rsvp`), `23514` → `validation-failed` + bug log, `42501` → `not-found` + security event, `40P01`/`40001` (after retries), `55P03`, `57014` → `temporarily-unavailable`. Security entry points: `unauthenticated` (BFF), `invalid-invitation` (public), `forbidden`/`CSRF`. Anything else → `internal-error`.
