# WeddingFlow — Problem Type Catalog (RFC 9457)

| | |
|---|---|
| Status | **ACCEPTED** (Phase 4, with [API.md](API.md); combined Phase 3+4 gate approved 2026-12-16) |
| Last updated | 2026-12-22 (`TIMED_OUT` before the AI call; `temporarily-unavailable` for an AI apply's backstops) |
| Inputs | [ADR-005 §3](../adr/ADR-005-api-design.md) (amended by [API.md §A16](API.md#a16-adr-005-amendments-phase-4)); [LLD §10](../architecture/LLD.md#10-error-handling-exception--problem-type) (exception mapping); [CONCURRENCY §0.3](../database/CONCURRENCY.md#03-error-mapping-and-retry); D-22, D-26, D-33, D-36, D-37, D-46, D-47 |

Every error response of `/api/**` is `application/problem+json` (RFC 9457). This catalog is closed: a response with a `type` not listed here is a bug, and a test checks that every `x-problem-types` slug in the OpenAPI spec is in this table ([API.md §C1](API.md#c1-from-this-document-to-the-code-first-contract-d-12)). The field-level codes (§5) and the invitation delivery failure codes (§6) are closed lists too.

## 1. Members

RFC 9457 rules this design relies on [src: RFC 9457, https://www.rfc-editor.org/rfc/rfc9457.html, 2026-12-16]: consumers "MUST use the "type" URI … as the problem type's primary identifier" (§3.1.1), so clients switch on `type` (or the equivalent `code`), never on `title` or `detail`; `title` "SHOULD NOT change from occurrence to occurrence … except for localization" (§3.1.3); `status` is advisory and must equal the HTTP status (§3.1.2); consumers "SHOULD NOT parse the "detail" member" (§3.1.4); clients "MUST ignore any such extensions that they don't recognize" (§3.2); problem details "are not a debugging tool for the underlying implementation" (§4).

| Member | Value in WeddingFlow |
|---|---|
| `type` | `https://<app-domain>/problems/<slug>` (absolute, as §3.1.1 recommends; it need not resolve, ADR-005 §3; the domain waits on Q-01). Never `about:blank` |
| `title` | Fixed English text per type (column below). The SPA shows its own translated text keyed by `code`; the server does not localize `title` |
| `status` | The HTTP status |
| `detail` | Safe, occurrence-specific English sentence for logs and developers. Never PII, ids of other weddings, SQL, constraint names, class names or stack traces |
| `instance` | The request path (Spring's default). For the public chain it is always `/api/v1/public/rsvp`; the token is never part of a path (D-22) |
| `code` (ext.) | UPPER_SNAKE machine code. Equal to the slug (`STALE_VERSION`) unless a row lists sub-codes (`forbidden`: `ROLE`, `CSRF`; `stale-version`: `PREVIEW_CHANGED`; `conflict`: `ALLOWANCE_BELOW_PLUS_ONES`, `ANONYMIZED`, `LINK_EXISTS`). **For `validation-failed` it is always `VALIDATION_FAILED`**; the specific reasons are in `errors[].code` (§5). Where API.md writes "400 `code = X`" (`VERSION_REQUIRED`, `CONFIRMATION_MISMATCH`, `CSV_*`, …), `X` is an `errors[].code` |
| `errors` (ext.) | `validation-failed` only, never empty: `[{ pointer, code, detail }]`, `pointer` = RFC 6901 JSON Pointer into the body (`""` = the whole body), or `#/query/<name>`, `#/header/<name>`, `#/path/<name>`; `code` from §5 |
| `traceId` (ext.) | The request's trace id (also in `X-Trace-Id`, [API.md §A9](API.md#a9-correlation-ids)), so support can find the log line |
| type-specific (ext.) | Listed per row; ids only from the caller's own wedding |

Headers on every Problem: `Content-Type: application/problem+json`, `Cache-Control: no-store`, the security headers of API.md §A12, and `Retry-After` where the row says so.

## 2. Catalog

### 2.1 Request, authentication and authorization

| Slug | Status | Title | When | Extensions | Client handling |
|---|---|---|---|---|---|
| `validation-failed` | 400 | Request is invalid | Bean Validation or domain validation failure; unreadable JSON; unknown property; bad query/sort parameter; missing `version` in a PATCH (`VERSION_REQUIRED`); **missing `Idempotency-Key` on send/import commit (`IDEMPOTENCY_KEY_REQUIRED`, D-33)**; confirmation mismatch (`CONFIRMATION_MISMATCH`); invite to a current member (`ALREADY_MEMBER`); CSV encoding/header/row-count errors (`CSV_*`); 23514 CHECK violation (logged as a bug) | `errors[]` (codes: §5) | Show field errors; programming errors (missing key/version) are logged by the SPA |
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
| `stale-version` | Changed by someone else | `version` ≠ current (CONC §10) or flush-time `OptimisticLockException`; `moveGuests` with any stale item; account-deletion preview hash changed (`PREVIEW_CHANGED`) | `currentVersion` (single resource; absent on the rare flush-time `OptimisticLockException` path, where the handler doesn't know it), `staleIds[]` (bulk) | Refetch, show "changed by someone else", let the user redo. Never auto-retried | WED-2, ADR-005 |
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
| `import-not-committable` | Import can no longer be committed | Commit or row listing of a `CANCELLED` or expired (> 24 h) batch; row listing of a `COMMITTED` batch (its preview is gone); cancel of a `COMMITTED` batch; commit of a preview whose stored rows no longer validate (rules changed since the upload) (LLD §5.5) | `importStatus`: `CANCELLED` \| `COMMITTED` \| `EXPIRED` (a `PREVIEWED` batch past `expiresAt`, not yet purged; `getImport` reports the same status) \| `OUTDATED` (re-upload the file) | Start a new import | GST-5 |
| `name-taken` | Name already in use | 23505 on the case-insensitive name indexes: meal option (active), tag. (Seating-table names were unique per plan under D-46 until V13; D-97 made them free labels) | `field` | Field error | WED-5, GST-4 |
| `table-number-taken` | Table number already in use | `createTable` or `updateTable` with a `number` another table of the plan has (D-98; checked under the plan's L5a lock, backstopped by `uq_seating_table_number`) | `number` (absent on the constraint backstop) | Field error on the number | SEAT-14 |
| `couple-table-exists` | The couple's table already exists | `createTable`/`updateTable` with `coupleTable: true` while another table has it (D-99; 23505 on `uq_seating_table_couple`) | — | Clear the flag on the other table first | SEAT-16 |
| `table-not-empty` | Table has guests | `deleteEmptyTables` when any listed table has a guest seated; nothing is deleted (D-95) | `tableIds` | Show which tables; `deleteTable` deletes one with its guests | SEAT-11 |
| `no-guests-to-seat` | No guests to seat | `createTablesFromHouseholds`/`createTablesFromTag` when none of the group's guests is attending and unseated (D-96) | `notAttending`, `alreadySeated` | Explain with the counts | SEAT-12 |
| `household-too-large` | Household is larger than any table | `createTablesFromHouseholds`/`createTablesFromTag` when one household needs more seats than the largest table (30); nothing is created (D-96) | `householdId`, `seatsNeeded`, `maxCapacity` | Explain; seat that household by hand at several tables | SEAT-12 |
| `not-enough-seats` | Not enough free seats for the household | `seatHousehold` (D-123) when the members who would move (not those already at the table) need more seats than the table has free; nothing moves. Checked under L6 on the table (CONC §4f) | `tableId`, `householdId`, `capacity`, `freeSeats`, `needed` | Inline at the table: "Table 2 has 3 free seats; the Riveras are 5." with "Enlarge Table 2 to 5" and "Move only some…" | SEAT-35 |
| `hall-table-limit-reached` | The hall holds no more tables | `createTable`, `createTables`, `createTablesFromHouseholds`, `createTablesFromTag` or `restoreSeating` when the new tables would pass the hall's table limit (`maxTables`, D-118); nothing is created (all or nothing). Counted under the plan's L5a lock (CONC §4b). A limit of 150 is a limit like any other (409, PR #110 review). Without a hall limit the plan cap of 150 still answers 400 `validation-failed` with `LIMIT_REACHED` (§5) | `maxTables`, `tables` (the plan's count now), `requested` | "The hall holds at most {maxTables} tables. Raise its table limit in the venue setup, or remove an empty table." with a link to the venue setup | SEAT-33 |
| `hall-table-limit-below-tables` | The plan has more tables than this limit | `updateSeatingPlan` with a `maxTables` below the plan's table count (D-118: refused, not clamped; nothing changes). Counted under L5a | `maxTables`, `tables` | Field error on the limit: "The plan has {tables} tables. Remove empty tables first, or set at least {tables}." | SEAT-33 |
| `seating-rule-exists` | A rule for these guests already exists | `createSeatingRule` for a pair of subjects that already has a rule (either kind; 23505 on `uq_seating_rule_pair`), or `createSeatingPin` for a subject that already has a pin (`uq_seating_pin_subject`) (D-104) | — | Show the existing rule or pin; delete it first to change it | SEAT-21 |
| `ai-suggestions-unavailable` | AI seating suggestions are off | `createSeatingSuggestion` when the deployment has no Claude API key (D-101; `aiSuggestionsAvailable: false`) | — | Hide "Suggest seating"; this is a deployment setting, not a user error | SEAT-18 |
| `suggestion-in-progress` | A seating suggestion is already running | `createSeatingSuggestion` while the wedding has a `PENDING` or `RUNNING` one (one at a time, D-103; 23505 on `uq_seating_suggestion_active`) | `suggestionId` (absent on the constraint backstop) | Show that one's progress instead | SEAT-23 |
| `suggestion-not-ready` | The suggestion can't be applied | `applySeatingSuggestion` on a suggestion that isn't `READY` (still running, failed, or already applied) | `suggestionStatus` | Refetch the suggestion | SEAT-20 |
| `suggestion-outdated` | The seating changed since the suggestion | `applySeatingSuggestion` of a `START_OVER` draft when the plan's tables or seats changed since it was generated (its `baseRevision`); nothing is changed (D-103, CONC §4d). `FILL_EMPTY` drafts never get this: they apply what still holds and report the rest | — | Offer "Suggest again" | SEAT-20 |
| `infant-without-family` | An infant sits with their family | `assignSeat` or `moveSeat` of an `INFANT` guest to a table where no non-infant member of the infant's household is seated (D-111). A household made only of infants is exempt. (Moving or unseating the last non-infant member takes the household's infants at that table along instead of failing; a move whose destination can't hold them all is `capacity-exceeded`.) Checked under L6 on the table (CONC §2a) | `guestId`, `householdId`, `tableId` | Explain with the names: "Seat Dana with their family: no one from The Cohens is at Table 4" | SEAT-24 |
| `invite-pending` | An invite is already pending | 23505 on the one-pending-invite-per-address index (a concurrent `createMemberInvite`) | — | Refetch invites | IAM-6 |
| `invitation-revoked` | Link was revoked | `revealInvitationLink` on a revoked invitation | `invitationId` | Offer "regenerate" | INV-5, INV-6 |
| `conflict` | Request conflicts with current state | Other state rules: `ALLOWANCE_BELOW_PLUS_ONES` (household allowance below its plus-ones), `ANONYMIZED` (edit of an anonymized/erased record, or `regenerateInvitationLink` on a link anonymized for good, slice 7.4), `LINK_EXISTS` (the two guests are already linked, D-116); and any **unmapped** 23505 (logged as a bug) | — | Show `detail` | — |

### 2.3 Idempotency, rate limits, server errors

| Slug | Status | Title | When | Extensions / headers | Client handling | Req |
|---|---|---|---|---|---|---|
| `idempotency-key-reused` | 422 | Idempotency key already used | Same `Idempotency-Key` within 24 h with a different body fingerprint, by another user, or on another endpoint (CONC §8, draft-ietf-httpapi-idempotency-key-header-09 §2.7) | — | Bug in the client: a new user action must use a new key | INV-4, D-33 |
| `rate-limited` | 429 | Too many requests | Any bucket of [API.md §A8](API.md#a8-rate-limits) | `Retry-After: <seconds>` | Wait, then retry once; the public page shows "try again in a minute" | RSVP-7, US-04 |
| `internal-error` | 500 | Something went wrong | Unhandled exception; an idempotency row read with status 0 (DBD §4.6) | `traceId` only | Generic error with the trace id |
| `temporarily-unavailable` | 503 | Temporarily unavailable, try again | **SQLSTATE `55P03` lock_not_available (5 s `lock_timeout`) and `57014` statement timeout — not retried on the server (D-36)**; `40P01`/`40001` after the server's 3 attempts (LLD §7.2); a seat or table changed under a move or an AI apply despite the locks (`ConcurrentMoveDetected`), also after the server's attempts (no new type: retrying was chosen over a 409, D-115 follow-up) | `Retry-After: 1` | SPA retries **once** after 1 s (D-36), then shows the error | D-36, CONC §0.3 |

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

## 5. Field error codes (G-2)

`errors[].code` in a `validation-failed` Problem and `ImportRow.errors[].code` in the CSV import preview ([API.md §B5](API.md#b5-csv-import-and-export-gst-567-us-03)) use one closed vocabulary, so the SPA can translate every one of them (ACCESSIBILITY_AND_I18N §4.1; UX gap G-2). The SPA keys its text by `code` and the field from `pointer` (or the import `column`); it takes limits such as a maximum length from its own form definition, which mirrors the DTO constraints, so the items carry no parameters. A code missing from the SPA catalog falls back to "This value isn't valid." Adding a code is additive (API.md §A15); removing or renaming one is breaking.

**Mapping rule.** Jakarta Bean Validation constraints are mapped to these codes in `ProblemDetailsAdvice` (and in the import's row validator), never exposed by annotation name. As of slice 7.1 the advice still emits the upper-cased constraint name (`NOTBLANK`, `SIZE`); the first slice with request bodies (7.2) switches to this mapping. A unit test enumerates the backend's `FieldErrorCode` enum against this table, and an MVC test per constraint type asserts the mapped code.

| Code | Meaning | Typical sources (pointer or column) | Slice |
|---|---|---|---|
| `REQUIRED` | A required value is missing, `null` or blank after trimming | `@NotNull`/`@NotBlank`/`@NotEmpty`; a missing required query parameter or header (other than `Idempotency-Key`); CSV `household`, `first_name` | 7.1 (headers), 7.2 |
| `TOO_SHORT` | A string is shorter than its minimum | `@Size(min)` on strings; `q` under 2 characters (`/q`, API.md §A3) | 7.2 |
| `TOO_LONG` | A string is longer than its maximum | `@Size(max)` on strings: names, `notes`, `invitationMessage`, `dietaryNotes` (> 500) | 7.2 |
| `TOO_FEW_ITEMS` | An array has fewer items than its minimum | `guestIds` (1..1,000), `invitationIds` (1..500), `guests` in `moveGuests` (1..100); seating v2: `rows` (1..10), `tableIds` (1..150), `householdIds` (1..100) | 7.3, seating v2 |
| `TOO_MANY_ITEMS` | An array has more items than its maximum | The same arrays; `guests` in `createHousehold` (≤ 20) | 7.3, seating v2 |
| `OUT_OF_RANGE` | A number is outside its range | `@Min`/`@Max`: `plusOneAllowance` 0–10, `capacity` 1–30, `expectedGuestCount`, `sortOrder`, `posX`/`posY`, `page`, `size` 1–100; seating v2: `number` 1–9,999, `defaultTableCapacity` and `tableCapacity` 1–30, inventory `count` 1–150, venue-item `width`/`height` 10–5,000, `rowTolerance` 0–10,000; CSV `plus_one_allowance` | 7.2 |
| `INVALID_FORMAT` | A value doesn't parse as its type or pattern | `@Pattern`; a malformed UUID, date (`YYYY-MM-DD`), time (`HH:mm`), number or boolean in a body or query parameter; a malformed `Idempotency-Key`; CSV `needs_seat` not `true`/`false` | 7.2 |
| `INVALID_EMAIL` | Not an email address by API.md §A4 (≤ 320 chars, one `@`, dotted domain) | `email`, `contactEmail`; CSV `email`, `household_email` | 7.2 (invites), 7.3 |
| `INVALID_PHONE` | Not E.164 (`^\+[1-9][0-9]{1,14}$`) | `phone`, `contactPhone`; CSV `phone`, `household_phone` | 7.3 |
| `INVALID_TIME_ZONE` | Not a region id known to `ZoneId` (fixed offsets rejected) | `timeZone` | 7.2 |
| `INVALID_CURRENCY` | Not an ISO 4217 code known to `java.util.Currency` | `currency` | 7.2 |
| `INVALID_CHARACTERS` | Contains C0/C1 control characters other than `\n` where allowed (API.md §A4), or a `;` in a tag name (D-73: `;` separates tags in the CSV) | any string field; any CSV cell; `/name` in `createTag`/`updateTag` | 7.2, 7.3 |
| `UNKNOWN_VALUE` | Not one of the allowed values | an enum (`ageGroup`, `role`, `shape`, filter values); a `sort` field outside the endpoint's whitelist (`#/query/sort`); CSV `age_group` | 7.2 |
| `UNKNOWN_PROPERTY` | The body has a property the DTO doesn't declare (API.md §A2) | pointer to that property | 7.2 |
| `MALFORMED_BODY` | The body isn't readable JSON; or the uploaded CSV can't be parsed (an unclosed quote, characters after a closing quote, a row with more than 16,384 fields) | pointer `""`; `/file` for the CSV | 7.2, 7.3 |
| `DUPLICATE_VALUE` | A list that must be distinct repeats a value, or two lists that must not overlap do | `guestIds`, `invitationIds`, seating v2 `tableIds` and `householdIds` (distinct); `addTagIds ∩ removeTagIds` (pointer to the second list) | 7.3, seating v2 |
| `DATE_IN_PAST` | The date is before today in the wedding's time zone | `eventDate` on create | 7.2 |
| `DEADLINE_AFTER_EVENT` | `rsvpDeadline` is after `eventDate` | `rsvpDeadline` | 7.2 |
| `NEEDS_SEAT_REQUIRED` | `needsSeat` is `false` for an `ADULT` or `CHILD` (D-19) | `needsSeat`; CSV `needs_seat` | 7.3 |
| `MOVE_TARGET_IS_SOURCE` | A move's target is (one of) its source(s) | `/targetHouseholdId` in `moveGuests` (target = a source household); `/tableId` in `moveSeat` (`tableId = fromTableId`) | 7.3, 7.8 |
| `LIMIT_REACHED` | A per-wedding cap would be exceeded | ≤ 20 active meal options, ≤ 200 tags (pointer `""`; CSV `tags` when the import would pass the tag cap); ≤ 150 tables and ≤ 30 venue items per seating plan (pointer `""`, D-95, D-99) | 7.2, 7.3, seating v2 |
| `TOO_MANY_PLUS_ONES` | More plus-ones than the household's allowance, or (D-106) more than a member's own allowance | `/plusOnes` in `submitPublicRsvp` | 7.5 |
| `ADULTS_ONLY` | D-106: a plus-one allowance above 0 for a child, an infant or a plus-one; only an adult who isn't a plus-one may bring one | `/plusOneAllowance` in `createGuest`, `updateGuest`, `createHousehold` (`/guests/{i}/plusOneAllowance`) | D-106 |
| `MUTUALLY_EXCLUSIVE` | D-116: a built-in `relation` and a `relationTypeId` in the same request; a guest has at most one | `/relationTypeId` in `createGuest`, `updateGuest`, `createHousehold` (`/guests/{i}/relationTypeId`), `bulkSetGuestRelations` | D-116 |
| `MEAL_NOT_ACTIVE` | The meal option is retired (and isn't that member's stored meal, sent back unchanged), or isn't one of this wedding's | `mealOptionId` in `submitPublicRsvp` | 7.5 |
| `ONLY_WHEN_ATTENDING` | `mealOptionId` or `dietaryNotes` sent with `attending: false` | those fields in `submitPublicRsvp` | 7.5 |
| `VERSION_REQUIRED` | A merge patch without `version` (API.md §A5); programming error | `/version` | 7.2 |
| `IDEMPOTENCY_KEY_REQUIRED` | `Idempotency-Key` missing on `sendInvitations` or `commitImport` (D-33); programming error | `#/header/Idempotency-Key` | 7.3 |
| `CONFIRMATION_MISMATCH` | The typed confirmation doesn't match (`confirmName`, `confirmation`) | `/confirmName`, `/confirmation` | 7.2 (wedding), account deletion's slice |
| `ALREADY_MEMBER` | The invited address belongs to a current member | `/email` in `createMemberInvite` | 7.2 |
| `CSV_ENCODING` | The file isn't valid UTF-8, or contains a NUL (U+0000) character | `/file` (the multipart part) | 7.3 |
| `CSV_HEADER` | A required column is missing, a column is unknown, or a name repeats | `/file` | 7.3 |
| `CSV_TOO_MANY_ROWS` | More than 2,000 data rows | `/file` | 7.3 |
| `CHECK_VIOLATION` | A database CHECK (23514) that validation should have caught; logged as a bug | pointer `""` | any |

`ImportRow.errors[]` uses the codes whose sources list a CSV column; its `column` is the template column name (API.md §B5). `ImportRow.warnings[].code` has its own closed list, so far one code: `HOUSEHOLD_VALUE_CONFLICT` (D-74, a household value that differs from an earlier row's; the earlier one is kept). A warning doesn't make the row an error.

## 6. Invitation delivery failure codes (G-2)

`Invitation.lastFailureCode` (API.md §B6) is set when an invitation email fails **permanently** (`EmailFailed` with `permanent = true`, LLD §3.6, §5.2), or when the renderer cancelled it because the link is unreadable (`LINK_UNREADABLE`, D-86), and is `null` otherwise. The value is the event's `reasonCode`; the `notification` transport adapters classify provider and SMTP responses into these codes and never pass a provider message through (no PII, `≤ 64` chars, DBD §4.4). Transient failures (timeouts, throttling, a provider outage) are retried with backoff (NTF-2) and never reach this field except as `MAX_ATTEMPTS`.

| Code | Meaning | Typical provider or SMTP signal | Suggested remedy in the UI (UX.md §6.9) |
|---|---|---|---|
| `INVALID_RECIPIENT` | The address doesn't exist or can't receive mail | SMTP 5.1.x (unknown user, bad domain); provider "invalid recipient" | Fix the household's email, then resend |
| `REJECTED` | The provider refused to send to this address | Provider suppression list (earlier hard bounce or spam complaint); SMTP 5.7.x policy rejection | Use another email address, or copy the link |
| `PROVIDER_ERROR` | Any other permanent provider or configuration error | A non-retryable provider reply other than the above (for example sender-domain configuration), a message the transport can't build, a content provider that rendered invalid headers (detailed code `RENDER_INVALID`), or an email kind with no content provider (`NO_CONTENT_PROVIDER`). Not rejected credentials: since PR #33 they pause the worker (`weddingflow.notification.credentials-pause`) and fail no message | Try again later; copy the link meanwhile |
| `MAX_ATTEMPTS` | Six attempts failed transiently, or the worker crashed on it six times (`reap_dead_emails`, TENANCY §4.3) | Timeouts, 429/5xx from the provider | Resend later; copy the link meanwhile |
| `LINK_UNREADABLE` | The household's stored link can't be decrypted (for example its key was retired), so the renderer cancelled the email (D-86) | None from the provider: set by `invitation` when `EmailCancelled` arrives for the request and the link doesn't decrypt (CONCURRENCY §15.3) | "Failed: link needs regenerating": Regenerate, then send or copy the new link |
| `BOUNCED` | Reserved, not emitted in the MVP: a bounce reported after the provider accepted the message. The MVP has no provider webhooks, so an accepted message stays `SENT` | Provider bounce webhook (post-MVP) | Fix the email, then resend |

A re-send moves the invitation to `SENDING` and clears `lastFailureCode` in the same update (LLD §5.2), so the field is non-`null` exactly while `deliveryStatus = 'FAILED'`. Slice 7.4 (invitation sending) emits these; the SMTP transport for Mailpit classifies too, so the codes can be exercised locally.

## 6a. AI seating suggestion failure codes (SEAT-18, D-101)

`SeatingSuggestion.errorCode` (API.md §B9a) is set when a suggestion ends `FAILED`, and is `null` otherwise. It is a closed list (V14's `ck_seating_suggestion_error_code_value`); the Claude API's own error text is never stored or shown (it can echo the request).

| Code | Meaning | Suggested remedy in the UI (UX.md §6.10a) |
|---|---|---|
| `NOTHING_TO_SEAT` | No guest is placeable: nobody attending is unseated (`FILL_EMPTY`) or attending at all (`START_OVER`) | Explain; nothing to do until more guests answer |
| `NOTHING_TO_FIX` | `FIX_WARNINGS` (SEAT-23): the plan has no table over capacity and no seat that needs attention | Explain; no retry (it would fail the same way) |
| `NO_TABLES` | The plan has no tables and no room to add one (D-115: otherwise the suggestion adds tables; with the 150-table cap this can't happen today) | "Add your tables first" with a link to the venue setup |
| `AI_REFUSED` | The model declined (`stop_reason: refusal`), after the server-side fallback | "Try again, or rephrase your instructions" |
| `AI_INCOMPLETE` | The reply was cut off (`max_tokens` or the context window) | "Try again"; a very large plan may need fewer instructions |
| `AI_INVALID_OUTPUT` | The reply wasn't the schema's JSON | "Try again" |
| `AI_UNAVAILABLE` | The Claude API failed after the SDK's retries (network, 429, 5xx, a rejected key) | "Try again later" |
| `TIMED_OUT` | The run didn't finish within `stale-after` (10 min; for example the server restarted mid-run), or it waited so long for a global permit that the AI call could no longer finish in time, so it ended without calling the AI (API.md §B9a) | "Try again" |
| `INTERNAL_ERROR` | Any other failure on our side (logged with the suggestion id) | "Try again later" |
