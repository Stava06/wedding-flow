# WeddingFlow — Low-Level Design (LLD)

| | |
|---|---|
| Status | **ACCEPTED** (Phase 3; the owner approved the combined Phase 3+4 gate on 2026-12-16) |
| Last updated | 2026-12-21 (§3.5 the AI seating suggestion, D-101…D-104; earlier: UX gaps G-1, G-2, G-5, G-7, G-8: §3.3–§3.6, §5.2; API.md §B10) |
| Scope | The MVP in [PRD §7](../product/PRD.md#7-mvp-scope). Class-level design, module APIs, events, state machines, critical flows, transactions, RLS hook, security configuration, error mapping, package rules |
| Binding inputs | [HLD](HLD.md) (amended in this PR, see HLD §14); ADR-001…009; [DATABASE_DESIGN](../database/DATABASE_DESIGN.md), [CONCURRENCY](../database/CONCURRENCY.md), [TENANCY_AND_SECURITY](../database/TENANCY_AND_SECURITY.md), [MIGRATIONS](../database/MIGRATIONS_AND_ENVIRONMENTS.md), [OPERATIONS](../database/OPERATIONS.md); decisions D-01…D-34 ([OPEN_QUESTIONS](../OPEN_QUESTIONS.md#resolved); D-26…D-34 from the Phase 2 gate, PR #7), and **D-35…D-40** (owner's answers to this LLD's questions, 2026-12-16, §13; recorded in OPEN_QUESTIONS); **D-41…D-47** (owner's answers to the [API design](../api/API.md)'s questions, 2026-12-16; applied here by the Phase 4 bookkeeping PR, API.md §C4) |

Short names used below: **CONC** = CONCURRENCY, **TEN** = TENANCY_AND_SECURITY, **DBD** = DATABASE_DESIGN. Lock levels `L0…L8` (plus `L1a`, co-owner invites, added in Phase 4) are CONC §0.2 (D-29). Framework behaviour was checked against the official reference docs on 2026-12-16; sources are cited inline as `[src: …]`. Anything not settled by a source is a **Phase 6 spike item** (§12).

This document is not code. The Java below is signature-level: it fixes names, types and contracts, not implementations.

---

## 1. Conventions that apply to every module

### 1.1 Layers inside a module

| Layer | Package | Contains | May use |
|---|---|---|---|
| API | `com.weddingflow.<module>` | Public interfaces, records (DTO/VO), events, SPIs, exceptions | `shared` |
| Web | `…<module>.internal.web` | `@RestController`s, request/response records, mapping | App layer of the same module |
| App | `…<module>.internal.app` | Application services: one public method = one use case = one transaction | Domain, persistence, other modules' API |
| Domain | `…<module>.internal.domain` | Entities, value objects, policies, domain exceptions | `shared` only |
| Persistence | `…<module>.internal.persistence` | Spring Data JPA repositories, `JdbcClient` lock/aggregate queries | Domain |
| Jobs | `…<module>.internal.jobs` | `@Scheduled` triggers that call app services | App |

### 1.2 Persistence style (one rule, two tools)

- **JPA entities with `@Version`** for aggregates the couple edits through `PUT/PATCH` (CONC §10): `Wedding`, `MealOption`, `WeddingMember`, `Household`, `Guest`, `Tag`, `SeatingPlan`, `SeatingTable`, `ImportBatch`.
- **`JdbcClient` with hand-written SQL** for every lock-protocol statement and every set-based write: all `SELECT … FOR SHARE/UPDATE/NO KEY UPDATE` of CONC, `seat_assignment`, `rsvp_response`, `rsvp_submission`, `invitation` state transitions, `email_message`, `idempotency_key`, retention updates and every dashboard aggregate.
- **Why native SQL for locks:** the protocols in CONC need exact lock strengths (`FOR SHARE` vs `FOR NO KEY UPDATE`). What Hibernate 7.4 emits for `PESSIMISTIC_READ/WRITE` on PostgreSQL is not pinned by its docs (spike S5). Writing the lock SQL by hand makes the protocol reviewable line by line against CONC.
- **Mixing rule:** a lock statement runs **before** any entity change in the same transaction (the protocols lock first anyway). `JdbcClient` doesn't trigger Hibernate's auto-flush, so a service that must read its own pending entity changes with SQL calls `EntityManager.flush()` first. The end-of-transaction phase (§7.4) flushes before it runs.
- Entities hold `UUID` ids. Typed ids (`WeddingId`, …) are used at module API boundaries and in events.

### 1.3 Time and ids
- `java.time.Clock` bean, injected everywhere; tests use a fixed clock. Instants are `Instant`; wedding-local values are `LocalDate`/`LocalTime` + `ZoneId`.
- Ids are UUIDv7, generated in Java before insert (DBD §1). `shared.Ids.newId()` wraps the generator, an in-house RFC 9562 §5.7 generator (JDK 25 has no UUIDv7 factory; decided as D-50, answer to Q-L7).

---

## 2. Shared kernel (`shared`) and `platform`

### 2.1 `com.weddingflow.shared` (declared a shared module)

```java
// typed ids: one record per aggregate id, all the same shape
public record WeddingId(UUID value) { }      // also UserId, WorkspaceId, HouseholdId, GuestId,
                                              // InvitationId, TableId, MealOptionId, TagId,
                                              // ImportBatchId, MemberInviteId, EmailMessageId

public enum WeddingRole { VIEWER, EDITOR, OWNER;  public boolean atLeast(WeddingRole r) { … } }
public enum AccessIntent { READ, WRITE, DELETE, MEMBERSHIP }   // DELETE: only the endpoints listed in §3.2;
                                                             // MEMBERSHIP (D-47): role changes and leaving, §3.2
public enum WeddingStatus { PLANNING, COMPLETED, ARCHIVED, CANCELLED }

/** Result of WeddingAccess.require; immutable; bound to the current thread by TenantContext. */
public record WeddingContext(WeddingId weddingId, UserId userId, WeddingRole role,
                             WeddingStatus status, ZoneId zone) { }

/** Tenant binding; implementation in platform (§8). */
public interface TenantContext {
    Optional<UserId> user();
    Optional<WeddingId> wedding();
    void bindUser(UserId user);            // request filter, provisioning
    void bindWedding(WeddingId wedding);   // WeddingAccess, public token resolution, async listeners
    <T> T callAs(WeddingId wedding, Supplier<T> work);   // bind, run, restore; in an open tx also set_config now and back (§8.2); return ids/DTOs, not entities
    void clear();                          // slice 7.1: the request filter's finally block (no thread-local leak)
}

public enum ProblemType { … }              // §10; slug + HTTP status + title key
public class DomainProblem extends RuntimeException {      // the only exception type mapped to 4xx
    public DomainProblem(ProblemType type, String safeDetail, Map<String, Object> extensions) { … }
}
public record PageRequest(int page, int size, String sort) { }   // size ≤ 100 (ADR-005)
public record Page<T>(List<T> items, int page, int size, long totalItems) { }
```

`shared` holds no Spring beans and no JPA types.

### 2.2 `com.weddingflow.platform` (declared a shared module)

| Component | Contract |
|---|---|
| `TenantAwareJpaDialect` | RLS context at transaction begin (§8) |
| `DefaultTenantContext` | `TenantContext` implementation (§8) |
| `@RetryOnTransientDbError` | Composed `@Retryable` (§7.2) |
| `ConcurrentMoveDetected` | Retryable signal for a re-checked row lock that matched 0 rows because a concurrent move committed (§7.2; Phase 4) |
| `SqlStates` | `Optional<String> sqlState(Throwable)` walking the cause chain; used by retry and error mapping |
| `EndOfTransaction` | `void run(int order, Runnable action)`: end-of-transaction phase for in-transaction listeners (§7.4) |
| `IdempotentExecutor` | Idempotency-Key protocol (CONC §8 step 1 and 4) |
| `ProblemDetailsAdvice` | Global exception → Problem mapping (§10) |
| `EventPublicationHousekeeping` | Resubmit and purge jobs for the Modulith registry (§4.4) |
| `SecurityLogEvents` | Structured, PII-free security log events (`AUTHZ_DENIED`, `RATE_LIMITED`, `INVITE_EMAIL_MISMATCH`, …) |

```java
public interface IdempotentExecutor {
    /** Must be the first DB statement of the caller's transaction (L0). */
    <R> IdempotentOutcome<R> execute(WeddingId wedding, IdempotencyKey key, String endpoint,
                                     RequestFingerprint fingerprint, Class<R> responseType,
                                     Function<UUID /* requestId */, StoredResponse<R>> work);
}
public record IdempotencyKey(String value) { }   // 1..255, [A-Za-z0-9._:-]+, else 400
public record RequestFingerprint(byte[] sha256) {
    public static RequestFingerprint of(String method, String routeTemplate, Object canonicalBody) { … }
}
public record StoredResponse<R>(int status, R body) { }
public sealed interface IdempotentOutcome<R> {
    record Executed<R>(StoredResponse<R> response) implements IdempotentOutcome<R> { }
    record Replayed<R>(StoredResponse<R> response) implements IdempotentOutcome<R> { }
}
```
- A key reused by another user or with another fingerprint → `DomainProblem(IDEMPOTENCY_KEY_REUSED)` (422). A committed row with status `0` → 500 (DBD §4.6).
- **D-33:** the two controllers that use it declare `@RequestHeader("Idempotency-Key") String` as required; a missing header → 400 `validation-failed` with `errors[0].code = IDEMPOTENCY_KEY_REQUIRED`. Phase 4 may give it its own Problem type.
- The canonical body is the parsed request record serialized with sorted keys, so whitespace and key order don't change the fingerprint.

---

## 3. Modules: domain model and public API

Each subsection lists aggregates, entities, value objects and invariants (with **where** each invariant is enforced: DB constraint, lock protocol, or app rule), then the public API as signatures. The REST surface is summarized only where it fixes a design point; the endpoint catalog is Phase 4.

### 3.1 `identity`

**Domain**
| Type | Kind | Notes / invariants |
|---|---|---|
| `AppUser` | Aggregate root (`identity.app_user`) | Identity key `(issuer, subject)`, unique (DB). Email and `emailVerified` are profile copies, refreshed at each login, never a key |
| `Workspace` | Aggregate root | `PERSONAL` only in the MVP; exactly one per user (`personal_for_user_id` unique, DB) |
| `WorkspaceMember` | Entity of `Workspace` | `OWNER` of their personal workspace |
| `OidcIdentity` | VO | `issuer`, `subject`, `email`, `emailVerified`, `displayName`, `locale` from the validated ID token |

**Public API**
```java
public interface CurrentUser {
    UserId id();
    OidcSubject subject();                        // (issuer, subject)
    Optional<String> verifiedEmail();             // lower-cased, only if the ID token says email_verified
    Optional<String> displayName();               // slice 7.1: Optional, the claim may be absent (Me.user.displayName is nullable)
    Locale locale();
}
public interface CurrentUserProvider { CurrentUser current(); }   // 401 Problem if no authenticated user

public interface UserDirectory {
    Map<UserId, UserSummary> summaries(Set<UserId> ids);          // member lists (display name, email)
}
public record UserSummary(UserId id, String displayName, Optional<String> email) { }

public interface Workspaces {
    WorkspaceId personalWorkspaceOf(UserId self);                 // only the caller's own (RLS-visible)
    List<WorkspaceSummary> workspacesOf(UserId self);             // GET /users/me
}

// slice 7.1: the caller's own profile for GET /users/me (hosted in wedding, §3.2), which
// UserDirectory's member-list summaries don't cover (emailVerified, locale)
public interface UserProfiles { UserProfile profileOf(UserId self); }
public record UserProfile(UserId id, Optional<String> displayName, Optional<String> email,
                          boolean emailVerified, String locale) { }

public interface Accounts {
    /** Deletes workspace memberships, the personal workspace and the profile, in the caller's
     *  transaction. Precondition: no wedding references the workspace any more (deferred XFK
     *  fails the commit otherwise). Records audit ACCOUNT_DELETED (the identity → audit edge,
     *  HLD §5.1) and publishes AccountDeleted (durable). Called only by wedding's
     *  AccountDeletionService (§6.8). */
    void deleteAccount(UserId self);
}

/** Durable event; the identity module itself consumes it (Keycloak user + session cleanup). */
public record AccountDeleted(UserId userId, OidcSubject subject, Instant occurredAt) { }
```
Internal: `UserProvisioning.ensureProvisioned(OidcIdentity) → UserId` (CONC §1, plus a profile refresh `UPDATE` when called from the login success handler), the Spring Security configuration (§9), `KeycloakAdminClient.deleteUser(subject)` (back channel, client-credentials grant; spike S9).

`AccountDeleted` is the one durable event without `weddingId`: it's user-scoped. It carries `subject` (a pseudonymous Keycloak id, not contact data); the registry row is purged 7 days after completion (§4.4).

### 3.2 `wedding`

**Domain**
| Type | Kind | Invariants and enforcement |
|---|---|---|
| `Wedding` | Aggregate root | Lifecycle transitions only as in §5.1 (conditional `UPDATE … WHERE status = :from`); `rsvp_deadline ≤ event_date` (DB CHECK); status/timestamp consistency (DB CHECKs); `time_zone` is a valid `ZoneId` and `currency` a valid ISO 4217 code (app, on write) |
| `MealOption` | Entity, own table | Active names unique per wedding (DB partial unique); "delete" = retire (app rule, DBD §4.2) |
| `WeddingMember` | Entity | ≥ 1 `OWNER` per wedding **while the wedding is `PLANNING`/`COMPLETED`** (L1 lock protocol, CONC §12). On `ARCHIVED`/`CANCELLED` the last `OWNER` may leave (D-47); demoting the last `OWNER` without leaving is refused on every status |
| `MemberInvite` | Aggregate root | Single use, 7-day expiry, revocable (DB checks + conditional update); one pending invite per address (DB partial unique); **accepted only by the invited verified email (D-26, app rule)**; **not acceptable on an `ARCHIVED`/`CANCELLED` wedding** (status checked after binding, generic `invalid-invite`); pending invites are **revoked by cancellation and by the `→ ARCHIVED` transition** in the same transaction (§5.1, §5.4) |
| `InviteToken` | VO | 32 random bytes; `TokenCodec` (shared with `invitation`, lives in `platform.crypto`) does base64url ⇄ bytes, SHA-256, AES-256-GCM with AAD = `wedding_id‖id` (DBD §4.4) |
| `RsvpWindow` | VO | `status`, `deadline`, `zone`; `isOpen(Clock)` = `PLANNING` ∧ today-in-zone ≤ deadline |

`WeddingAccess` rules: not a member → 404 `not-found`; role below `minRole` → 403 `forbidden`; `intent = WRITE` on `ARCHIVED` (WED-4) **or `CANCELLED` (D-37)** → 409 `wedding-archived` (Phase 4 kept the slug for both statuses, API.md §A16 item 3); `READ` (including the GST-7 export), `DELETE` and **`MEMBERSHIP` (D-47)** are allowed on every status. On success it calls `TenantContext.bindWedding` (§8) and returns the `WeddingContext`. It is called as the **first statement inside** the application service's transaction (§7.1), so the membership read and the work share a transaction.

**One binding without `require`:** account-deletion case A′ (§6.8) calls `TenantContext.bindWedding` for a wedding the user is no longer a member of, so the usual membership check is skipped. This covers both A′ outcomes: the **transfer**, and (Phase 4, D-47) the **deletion** of an A′ wedding left without any `OWNER`, which calls the WED-6 deletion internals directly instead of `require(OWNER, DELETE)` (the user isn't a member, so `require` would return 404). That is safe only because the wedding id comes from `wedding.weddings_in_my_personal_workspace()`, a definer function keyed on the caller's own `app.user_id`; it is never taken from the request. The wedding belongs to the user's own workspace, so deleting it is D-17's "delete the other weddings after a warning", and the preview lists it under `deletions`.

**`AccessIntent.MEMBERSHIP` (D-47)** is used only by `updateMemberRole` and `removeMember` (including leaving), in `MembershipService` (API.md §B2). It passes on every status, so on a read-only wedding an `OWNER` can still promote someone and any member, including the last `OWNER`, can leave. It is a separate value rather than more `DELETE` use cases because promoting someone is not a deletion, and the `DELETE` list below stays exactly D-37's privacy and lifecycle duties. ArchUnit R15 pins it too.

**`AccessIntent.DELETE` is used by exactly these use cases**, because each is a privacy or lifecycle duty that must stay possible on a read-only wedding:

| Use case | Endpoint | Min role | Why not `WRITE` |
|---|---|---|---|
| Wedding deletion (WED-6, D-28) | `POST /api/v1/weddings/{id}/deletion` (API.md §A16 item 5) | `OWNER` | An archived or cancelled wedding must still be deletable |
| Single-guest erasure (PRV-3, `GuestErased`) | `POST /api/v1/weddings/{id}/guests/{guestId}/erasure` | `EDITOR` | A right-to-erasure request must be honoured between archiving (event + 30 days) and retention (event + 12 months), and on a `CANCELLED` wedding (D-37) |
| Account deletion internals (D-17, §6.8) | `POST /api/v1/users/me/deletion` (API.md §A16 item 5; per wedding, inside the service; case B, and case A′ without an `OWNER`, call the WED-6 deletion internals directly, never `require(OWNER, …)`) | the user's own role (none in case A′) | Leaving or deleting must work on every status |

Every other change on an `ARCHIVED` or `CANCELLED` wedding, **including ordinary guest and household deletion** (`DELETE …/guests/{id}`, `DELETE …/households/{id}`, GST-1/2/8), uses `WRITE` and gets 409. An ArchUnit rule (R15) pins the list: only `WeddingDeletionService`, `GuestErasureService` and `AccountDeletionService` may pass `AccessIntent.DELETE`. This list is exactly what D-37 keeps allowed on a cancelled wedding (deletion and PRV-3 erasure), together with `READ` for the export.

**Public API**
```java
public interface WeddingAccess {
    WeddingContext require(WeddingId wedding, WeddingRole minRole, AccessIntent intent);
}

public interface WeddingQueries {
    WeddingSummary summary(WeddingId id);                          // context wedding only (RLS)
    Optional<PublicWeddingDetails> publicDetails(WeddingId id);    // RSVP page, invitation email (built in 7.4; empty if deleted)
    Optional<String> guestReplyTo(WeddingId id);                   // the couple's contact email, Reply-To of guest emails (7.9, A-09, D-85)
    RsvpWindow rsvpWindow(WeddingId id);
    List<MealOptionView> mealOptions(WeddingId id, boolean includeRetired);
    boolean isActiveMealOption(WeddingId id, MealOptionId option);
}
public record PublicWeddingDetails(String displayName, String partner1, Optional<String> partner2,
        LocalDate eventDate, Optional<LocalTime> startTime, ZoneId zone,
        Optional<String> venueName, Optional<String> venueAddress, Locale locale,
        Optional<String> invitationMessage, WeddingStatus status) { }   // status added in 7.4: INV-7 checks
// The couple's contact email isn't in PublicWeddingDetails on purpose: the RSVP page never shows it
// (UX.md §6.15). Only the two guest-email renderers read it, through guestReplyTo, at render time,
// so a change applies to every email not yet sent (slice 7.9).

// Events published by wedding (records in com.weddingflow.wedding)
public record WeddingStatusChanged(WeddingId weddingId, WeddingStatus from, WeddingStatus to,
                                   Instant occurredAt) { }                         // durable
public record WeddingRetentionDue(WeddingId weddingId, LocalDate anchorDate,
                                  Instant occurredAt) { }                          // durable
public record WeddingDeleted(WeddingId weddingId, Optional<UserId> deletedBy,
                             Instant occurredAt) { }                               // in-transaction (D-28)
public record MembershipChanged(WeddingId weddingId, UserId userId, Optional<WeddingRole> role,
                                Change change, Instant occurredAt) { }             // durable, no MVP consumer
```
`wedding` also implements `notification.EmailContentProvider` for `MEMBER_INVITE`. **Render check (Phase 4, PR #10 review):** it returns `Cancel` (reason codes `WEDDING_READ_ONLY`, `INVITE_NOT_PENDING`) when the wedding is `ARCHIVED`/`CANCELLED` or the invite is no longer pending (revoked, accepted or expired), so an invite created in the race with cancellation (CONC §15.1) never mails a dead link. `wedding` also hosts `GET /api/v1/users/me` (IAM-4) and the account-deletion endpoints (§6.8), because both need wedding data and `identity` sits below `wedding`.

### 3.3 `guest`

**Domain**
| Type | Kind | Invariants and enforcement |
|---|---|---|
| `Household` | Aggregate root | `plus_one_allowance ∈ [0,10]`, E.164 phone (DB CHECK) |
| `Guest` | Aggregate root (own lifecycle: GST-2, GST-8, GST-9) | `needs_seat` true unless `INFANT` (DB CHECK, D-19); belongs to one household of the same wedding (composite FK); `origin` ∈ `MANUAL/IMPORT/PLUS_ONE` |
| `Guest` (D-106, V15) | — | own `plus_one_allowance ∈ [0,10]`, above 0 only for an `ADULT` who isn't a `PLUS_ONE` (DB CHECK + `ADULTS_ONLY`); a `PLUS_ONE` may name its bringer `broughtByGuestId`, a member of the same household (DB FK), fixed once set (`updatable = false`) |
| `Tag`, `GuestTag` | Aggregate + link | Names unique per wedding (DB) |
| `ImportBatch` | Aggregate root | States §5.5; ≤ 2,000 rows (DB CHECK); preview life ≤ 24 h (DB CHECK) |
| `NormalizedKeys` | VO | `nameKey`, `emailKey`, `phoneKey` (NFKD, diacritics stripped, whitespace collapsed, lower-case; phone digits) |
| `DuplicateWarning` | VO | `rowNo`, `matchedGuestId` or `matchedRowNo`, `on ∈ {NAME, EMAIL, PHONE}` |

**Public API**
```java
public interface GuestQueries {
    List<HouseholdMember> membersOf(WeddingId w, HouseholdId h);
    Optional<HouseholdId> householdOf(WeddingId w, GuestId g);             // unlocked (CONC §2 step 2)
    Map<HouseholdId, HouseholdContact> contactsOf(WeddingId w, Collection<HouseholdId> hs); // name, email (7.4; locale is the wedding's)
    List<HouseholdSummary> householdSummaries(WeddingId w, Optional<String> nameQuery);   // 7.4 invitation list: name, hasContactEmail, memberCount; q as searchHouseholds
    Map<GuestId, AgeGroup> ageGroups(WeddingId w, Set<GuestId> ids);       // DSH-1
    long guestCount(WeddingId w);
    List<GuestExportRow> exportRows(WeddingId w);     // GST-7; a List as built in slice 7.3 (§3.8)
    Map<GuestId, PersonName> names(WeddingId w, Set<GuestId> ids);              // G-8: seating's attention list
    // G-5 member counts: carried by householdSummaries (7.4) instead of a separate memberCounts
}
public record PersonName(String firstName, Optional<String> lastName) { }
public record HouseholdMember(GuestId id, String firstName, Optional<String> lastName,
                              AgeGroup ageGroup, GuestOrigin origin) { }

/** The guest side of the lock protocols. Every method documents its level. */
public interface GuestLocks {
    /** L3 FOR NO KEY UPDATE on the household, then members read in a new statement (CONC §5 step 5). */
    HouseholdForRsvp lockHouseholdForRsvp(WeddingId w, HouseholdId h);
    /** L4 FOR SHARE on the guest (CONC §2 step 3). Empty if the guest is gone. */
    Optional<SeatRequirement> lockSeatRequirement(WeddingId w, GuestId g);
}
public record HouseholdForRsvp(HouseholdId id, int plusOneAllowance, List<HouseholdMember> members) { }
public record SeatRequirement(GuestId guest, HouseholdId household, boolean needsSeat) { }

/** Writes other modules may trigger. Only invitation calls these, inside the RSVP transaction. */
public interface GuestCommands {
    GuestId addPlusOne(WeddingId w, HouseholdId h, PlusOneDraft draft);         // L4 new row
    void removePlusOne(WeddingId w, HouseholdId h, GuestId plusOne);           // L4 FOR UPDATE → GuestDeleted
}
public record PlusOneDraft(String firstName, Optional<String> lastName, AgeGroup ageGroup) { }

/** SPI (dependency inversion 1, HLD §5.1). Implemented by invitation and seating. */
public interface GuestFacetProvider {
    Facet facet();                                                    // RSVP_STATUS, MEAL or SEATING
    FacetMatch match(WeddingId w, String value);                      // e.g. "DECLINED", "UNSEATED", a meal option id
    Map<GuestId, FacetBadge> badges(WeddingId w, Set<GuestId> pageIds);  // facet value per listed guest
}
/** value: the facet value; ref: the referenced object, if any (G-1, G-8):
 *  RSVP_STATUS → ref = the answer's meal option (id only); SEATING → ref = the table (id and name). */
public record FacetBadge(String value, Optional<UUID> refId, Optional<String> refName,
                         Optional<Integer> refNumber) { }   // refNumber: the table number (seating v2, D-98)

/** SPI (dependency inversion 1, extended for G-1). Implemented by invitation. Called by getHousehold. */
public interface GuestAnswerProvider {
    /** includeDietaryNotes = false for a VIEWER caller (D-57): the notes are then not selected at all. */
    Map<GuestId, GuestAnswer> answers(WeddingId w, Set<GuestId> guests, boolean includeDietaryNotes);
}
public record GuestAnswer(boolean attending, Optional<UUID> mealOptionId, Optional<String> dietaryNotes,
                          Instant answeredAt) { }
public sealed interface FacetMatch {
    record Include(Set<GuestId> ids) implements FacetMatch { }        // ATTENDING, DECLINED, SEATED, NEEDS_ATTENTION
    record Exclude(Set<GuestId> ids) implements FacetMatch { }        // NO_ANSWER = exclude answered; UNSEATED = exclude seated
}
```
`Exclude` is what makes "no answer" and "unseated" filterable without the provider knowing every guest id: the guest list query adds `id <> ALL(:ids)` instead of `id = ANY(:ids)`.

**UX gap additions (API.md §B10).** `invitation` registers a second provider bean for the `MEAL` facet (G-1: `match` = `Include` of the attending guests whose answer has that meal option; slice 7.5). Only its `match` is used: its `badges()` returns an empty map and the guest list doesn't call it, because `mealOptionId` already comes with the `RSVP_STATUS` badge, so the answers are read once per page. `GuestListItem.mealOptionId`, `tableId` and `tableName` come from `FacetBadge.ref*` of the `RSVP_STATUS` and `SEATING` providers; with no provider registered (before slices 7.5 and 7.8) they are `null`. `getHousehold` reads `WeddingContext.role()` and calls `GuestAnswerProvider.answers(…, role ≥ EDITOR)` (D-57); the controller maps a missing note to `dietaryNotes: null` and sets `dietaryNotesRedacted = (role == VIEWER)`. The import preview resolves `matchedGuestName` from the guest table at read time (`listImportRows`), not from the stored preview. The name search (`q`) arrives in the body of the `…/search` operations (G-4); both the `GET` and the `POST` controller methods build the same `GuestListQuery`.

**In-transaction events** (records in `com.weddingflow.guest`; §4.2 has the listeners):
```java
public record HouseholdCreated(WeddingId weddingId, HouseholdId householdId, Instant occurredAt) { }
public record HouseholdDeleted(WeddingId weddingId, HouseholdId householdId, Instant occurredAt) { }
public record GuestDeleted(WeddingId weddingId, HouseholdId householdId, GuestId guestId,
                           Reason reason, Instant occurredAt) { }      // reason: COUPLE, PLUS_ONE_REMOVED, HOUSEHOLD_DELETED
public record GuestSeatRequirementChanged(WeddingId weddingId, HouseholdId householdId, GuestId guestId,
                                          boolean needsSeat, boolean infant, Instant occurredAt) { }
                                          // also on an age-group change to or from INFANT (D-111 amendment)
public record GuestErased(WeddingId weddingId, HouseholdId householdId, GuestId guestId,
                          boolean householdAnonymized, Instant occurredAt) { }
public record GuestErasureStarting(WeddingId weddingId, HouseholdId householdId, GuestId guestId,
                                   Instant occurredAt) { }                  // D-77
public record GuestDeletionStarting(WeddingId weddingId, List<HouseholdId> householdIds,
                                    Instant occurredAt) { }                 // D-80
public record HouseholdAnonymized(WeddingId weddingId, HouseholdId householdId, Instant occurredAt) { }  // D-78, D-80
public record GuestHouseholdChanged(WeddingId weddingId, HouseholdId targetHouseholdId,
                                    List<Move> moves, Instant occurredAt) {     // D-27
    public record Move(GuestId guestId, HouseholdId fromHouseholdId) { }
}
```
`GuestHouseholdChanged` carries **all** moves of one bulk request, so the listener can lock every involved invitation in one ascending pass (§6.6). One event per guest would let two events lock invitations out of order.

### 3.4 `invitation` (including RSVP)

Internal packages `token`, `delivery`, `response` (HLD §4.2).

**Domain**
| Type | Kind | Invariants and enforcement |
|---|---|---|
| `Invitation` | Aggregate root (`JdbcClient`, not JPA: every write is a lock-protocol or conditional transition) | One per household (DB unique); token material present iff not revoked and not anonymized (DB CHECK); `SENDING ⇒ send_request_id` (DB CHECK); delivery transitions §5.2 (conditional updates) |
| `InvitationToken` | VO | raw 32 bytes; never in `toString`, logs, events or exceptions (log-scanning test, HLD §9.1) |
| `RsvpResponse` | Entity | One per guest (PK); meal and notes only when attending (DB CHECK); notes ≤ 500 (DB CHECK); the guest belongs to the invitation's household (**D-32 FK**, deferrable) |
| `RsvpSubmission` | Entity (history, RSVP-9) | Append-only except scrubbing (PRV-3) and retention delete |
| `HouseholdRsvp` | Domain service | RSVP-4/5/6 rules: version check, membership check, allowance check, deadline; builds the `changes` diff |
| `DisplayState` | VO | Derived: `REVOKED > RESPONDED > OPENED > delivery_status` (DBD §4.4) |

**Public API**
```java
public interface InvitationQueries {
    InvitationCounts counts(WeddingId w);      // by display state (J3, DSH-3)
}
public interface RsvpQueries {
    Map<GuestId, Attendance> attendance(WeddingId w, Set<GuestId> guests);   // ATTENDING, DECLINED, NO_ANSWER
    /** L2 FOR SHARE on the household's invitation, then the answer read in a new statement
     *  (CONC §2 step 2, §6). Used by seating's assign/move and by the RsvpSubmitted consumer. */
    Attendance lockAttendanceForSeating(WeddingId w, HouseholdId h, GuestId g);
    /** Bulk form for "tables from a group" (seating v2, CONC §4a): L2 FOR SHARE on the households'
     *  invitations in ascending id, then one answer read. MANDATORY. */
    Map<GuestId, Attendance> lockAttendanceForSeating(WeddingId w, Set<HouseholdId> hs, Set<GuestId> gs);
    RsvpTotals totals(WeddingId w);                                          // DSH-1/2/3 aggregates
    Set<GuestId> attendingGuestIds(WeddingId w);
    Map<GuestId, RsvpExportAnswer> answersForExport(WeddingId w);           // GST-7
    Map<HouseholdId, Integer> attendingCounts(WeddingId w, Set<HouseholdId> hs);   // G-5 (index (wedding_id, household_id))
}

// durable event
public record RsvpSubmitted(WeddingId weddingId, InvitationId invitationId, HouseholdId householdId,
                            UUID submissionId, Set<GuestId> guestIds, Instant occurredAt) { }
```
**As built in slice 7.7:** `InvitationQueries.counts` returns `InvitationCounts`, with one count per display state plus `householdsResponded`, the invitations ever answered (D-44). `RsvpQueries` has four methods so far:
- `attendance(w, Collection<GuestId>)`;
- `lockAttendanceForSeating` (L2 `FOR SHARE`, then a new statement; `MANDATORY`);
- `attendingGuestIds`;
- `totals`, returning `RsvpTotals(attending, declined, attendingByMeal, attendingWithoutMeal)`.

`attendingCounts` arrives with its consumer. **`answersForExport` (pre-deploy work, GST-7):** `Map<GuestId, RsvpExportAnswer> answersForExport(w)`, one statement over the wedding's `rsvp_response` rows; `RsvpExportAnswer(attendance, Optional<UUID> mealOptionId, Optional<String> dietaryNotes)` (its `toString` leaves out the notes). Guests without an answer are absent. Notes are included, so only an `EDITOR`+ caller may use it (the export is `EDITOR`+, D-42, D-57); an erased guest's notes are already `NULL` (PRV-3). `Attendance` is an enum nested in `RsvpQueries`. One internal service, `InvitationReadQueries`, implements both interfaces.
It implements `GuestFacetProvider` (`RSVP_STATUS`, and `MEAL` for G-1), `GuestAnswerProvider` (G-1, D-57) and `EmailContentProvider` (`INVITATION`, `RSVP_CONFIRMATION`). Both renderers write in the wedding's language (A-09) and set `Reply-To` to `WeddingQueries.guestReplyTo` when the wedding has a contact email (D-85, slice 7.9); without one the email has no `Reply-To`. Every user value in the HTML part is escaped and wrapped in `<bdi>`. **RSVP history for a `VIEWER` (D-57, D-67).** The diff builder (`HouseholdRsvp`) writes one `changes` entry per changed field, plus-ones included (a plus-one added or removed is a set of per-field entries), so dietary text only ever appears in entries with `field = 'dietaryNotes'`. For a `VIEWER` caller `listRsvpSubmissions` selects `jsonb_path_query_array(changes, '$[*] ? (@.field != "dietaryNotes")') AS changes` instead of `changes`, so the note text is never read from the database (a scrubbed `NULL` stays `NULL`, the function being strict); `EDITOR`+ select the column. Every accepted `PUT` inserts exactly one `rsvp_submission`, also when nothing changed (CONC §5 step 7), so a `VIEWER`'s empty `changes: []` looks the same for a notes-only edit and for a save without changes. The invitation list fills `memberCount` from `GuestQueries.householdSummaries` (one query for the wedding, which also gives the names to filter and sort by in memory, slice 7.4) and `attendingCount` from `attendingCounts` (slice 7.5; 0 until then) (G-5).

**Public RSVP surface** (`/api/v1/public/rsvp`, `Authorization: Invitation <token>`, §9.3):
```java
record RsvpPageView(PublicWeddingDetails wedding, boolean closed, LocalDate deadline,
                    String householdName, int plusOneAllowance, long rsvpVersion,
                    List<MemberAnswerView> members, List<MealOptionView> mealOptions,
                    Optional<Boolean> confirmationEmailSent) { }   // G-7: empty on GET; on PUT, enqueue result ∈ {ENQUEUED, COALESCED}
record RsvpSubmissionRequest(long rsvpVersion,
                             List<AnswerInput> answers,          // one per existing member
                             List<PlusOneInput> plusOnes) { }    // full desired set of PLUS_ONE members
record AnswerInput(GuestId guestId, boolean attending, Optional<MealOptionId> meal, Optional<String> dietaryNotes) { }
record PlusOneInput(Optional<GuestId> existingId, String firstName, Optional<String> lastName,
                    AgeGroup ageGroup, boolean attending, Optional<MealOptionId> meal,
                    Optional<String> dietaryNotes) { }
```
`plusOnes` is declarative: existing `PLUS_ONE` members absent from the list are removed (CONC §7), new entries are created, entries with `existingId` are updated. That makes the request idempotent at the HTTP level together with `rsvpVersion` (CONC §5 "Retry").

**D-106, personal links (V16):** a `PersonalInvitation` (table `personal_invitation`, `JdbcClient`) is a second, narrower way into a household: one per eligible adult, same token rules as `Invitation`, its own `rsvp_version`. `PersonalInvitationService` (reveal, regenerate, revoke; issues lazily under the household's L2), `PersonalLinkReads` (the list's `personalInvitations`), and `InvitationService.setPersonalLinks`/`send(…, guestIds)` are the couple's side; `RsvpService` resolves either token kind into `InvitationPrincipal` (with `personalInvitationId` and `guestId` for a personal link) and narrows page and save to the person (§6.10). Both `EmailContentProvider`s look the `contentRef` up in both tables. The guest-module ports grew: `GuestQueries.members/member` (eligibility and email, `Member.toString` redacts the email), `GuestRsvp.contactOf`, `addPlusOne(…, broughtBy)`, and `RsvpMember.plusOneAllowance/broughtBy`.

**Delivery commands** (couple side, internal app service, listed because they fix the state machine):
- `send(ctx, key, Set<InvitationId>)` (§6.3).
- `revealLink(ctx, InvitationId) → URI` (INV-5: decrypt, audit `LINK_REVEALED`, `no-store`).
- `revoke(ctx, InvitationId)` / `regenerate(ctx, InvitationId)` (INV-6). **Both also call `OutboundEmails.cancel(w, INVITATION, invitationId)` and move `SENDING → NOT_SENT` in the same transaction.** Without this, an invitation whose queued email is later cancelled at render time would stay `SENDING` forever, and `send` skips `SENDING` invitations (CONC §8 step 3). With it, the render-time check (HLD §6.3) is only a backstop for a message already claimed by the worker; its later `EmailDispatched` doesn't match `send_request_id`, so it is a no-op.

### 3.5 `seating`

**Domain**
| Type | Kind | Invariants and enforcement |
|---|---|---|
| `SeatingPlan` | Aggregate root | One per wedding (DB unique); created lazily on the first table; `default_table_capacity ∈ [1,30]` (V13, D-95); its row is the L5a lock for numbering and caps (CONC §4a–§4c) |
| `SeatingTable` | Aggregate root (JPA, `@Version` for name/number/shape/position/rotation) | `capacity ∈ [1,30]` (DB); `rotation ∈ [0,359]` (DB and `TableFields`, V17, D-108); capacity ≥ seat-taking assignments (SEAT-8, L6 protocol); `number` unique per plan (DB, D-98); `name` NULL = automatic (D-97); at most one `couple_table` per plan (DB) |
| `VenueItem` | Aggregate root (JPA, `@Version`), V13 | `kind ∈ {DANCE_FLOOR, STAGE, BAR, ENTRANCE}`, size and position ranges (DB); ≤ 30 per plan (service, under L5a) (D-99); `rotation ∈ [0,359]` (V17, D-108) |
| `FamilySeating` | Pure domain functions (D-111) | an infant sits only where a non-infant member of its household sits; infants-only households are exempt; the infants who leave a table with its last family member. Used through `FamilyRule` by assign, move, unassign and group tables (CONC §2a). D-111 amendment: `infantsWithoutFamily`, the seated infants with no attending non-infant member of their household at their table (infants-only households included), for the `INFANT_WITHOUT_FAMILY` flag |
| `InfantAttention` | App component (D-111 amendment) | reconciles the `INFANT_WITHOUT_FAMILY` flag of every infant at a set of tables from current state, under L6 on those tables: seats from `seating`, household and age group from `GuestSeating.memberships`, answers from `SeatingAttendance.statuses`; never replaces `DECLINED`. Called after every seating write on the tables it touched (`FamilyRule.flagInfantsAt`: assign, move, unassign, group tables, AI apply), by the `RsvpSubmitted` consumer, and by the guest listeners once per transaction in the end phase (order 2) (CONC §2a) |
| `TableNames`, `GroupPacking`, `TableOrdering` | Pure domain functions (seating v2) | automatic names "Cohen & Levi", "School friends 2", "Cohen, Levi +2", fallback "Table N" (D-97); first-fit-decreasing packing that never splits a household (D-96); renumber order top-to-bottom then reading direction (D-98) |
| `SeatAssignment` | Entity (`JdbcClient`) | One per guest per plan (DB unique, SEAT-4); same wedding as table and guest (composite FKs, SEAT-6); Σ `takes_seat` ≤ capacity (L6 protocol, SEAT-5); `takes_seat = guest.needs_seat` (D-19, `GuestSeatRequirementChanged`); `needs_attention = seated ∧ declined` after the consumer has run (D-15), or (`INFANT_WITHOUT_FAMILY`, D-111 amendment) a seated infant with no attending non-infant of its household at its table; one reason per seat, `DECLINED` wins |

Resolving a D-15 flag means unassigning the guest (`DELETE …/assignments/{guestId}`) or the guest confirming again. Resolving an `INFANT_WITHOUT_FAMILY` flag means seating a family member who is coming at that table, moving the infant to its family, unseating it, or recording it as a child or adult. There's no "dismiss" action: dismissing would contradict the flag's definition.

**Public API**
```java
public interface SeatingQueries {
    SeatingProgress progress(WeddingId w, Set<GuestId> attendingGuests);   // DSH-4
    Set<GuestId> seatedGuestIds(WeddingId w);
}
public record SeatingProgress(int attendingSeated, int attendingUnseated, int needsAttention,
                              int seatsTaken, int totalCapacity) { }
```
Implements `GuestFacetProvider` (`SEATING`: `SEATED`, `UNSEATED`, `NEEDS_ATTENTION`; the badge's ref is the guest's table, G-8). `listSeatingAttention` adds `guestName` from `GuestQueries.names` and `tableName` from its own table rows (G-8, slice 7.8). Publishes no events.

**As built in slice 7.8 (backend, V10).**
- **Guest side.** Seating reads guests through a dedicated `guest` API, `GuestSeating`, instead of growing `GuestQueries`/`GuestLocks` (as 7.5 did with `GuestRsvp`). It has `householdOf` (unlocked), `lockSeatRequirement` (L4 `FOR SHARE`, `MANDATORY`) and `seatingGuests` (name, household, age group, `needsSeat`, tags; it also gives the attention list's `guestName`). Its SQL lives in `GuestSeatingSql`, and only `guest.*` is read.
- **RSVP side.** The answers are read through a seating port, `SeatingAttendance` (`lockForSeating` = `RsvpQueries.lockAttendanceForSeating`, `statuses`, `attendingGuestIds`). The production bean is `RsvpAttendance`, the adapter onto `invitation`'s `RsvpQueries` (slice 7.7; it replaced the 7.8 placeholder `NoAnswersYet`). `lockForSeating` is `lockAttendanceForSeating`, so L2 stays the first lock (D-29). The durable `RsvpSubmitted` consumer (`SeatingRsvpListener`) is wired: it calls `AttentionReconciler.reconcile` (CONC §6). The ITs can script answers with a test double over the real adapter: scripted answers override stored ones, unscripted guests fall through, and the real L2 `FOR SHARE` is always taken. `SeatingRsvpIT` covers the unscripted path end to end: public RSVP, then seat, then decline, then the D-15 flag.
- **A household change between the unlocked read and L4** throws `ConcurrentMoveDetected`, so the whole transaction re-runs (LLD §7.2: 3 attempts, then 503). The §6.5 restart inside the transaction would take L2 again after L4 and invert the D-29 order.
- **Listeners** (`SeatingGuestListeners`): `GuestDeleted` (`@Order(2)`, L7 delete), `GuestSeatRequirementChanged` (CONC §13) and `WeddingDeleted` (`@Order(3)`, which deletes the plan in end-phase order 2, cascading tables and assignments). `HouseholdAnonymized` needs nothing (seating holds no PII). `GuestErased` and `GuestHouseholdChanged` keep the seat (the guest row stays; a moved guest keeps the seat and its answer, §6.6, D-100). D-111 amendment: `GuestDeleted` (unless `HOUSEHOLD_DELETED`), `GuestErased`, `GuestHouseholdChanged` and `GuestSeatRequirementChanged` note the table of each guest concerned, and `InfantAttention` re-checks those tables' infant flags once per transaction, in the end phase (order 2, after `invitation`'s order 1), taking their L6 in one ascending pass (D-35).
- **Guest-list facet.** `SEATED` = seated and not flagged, `NEEDS_ATTENTION` = flagged, `UNSEATED` = `Exclude(seated)`. The badge's ref is the table (id and name).
- `SeatingQueries` (`progress`, `seatedGuestIds`) ships now for slice 7.7. **Pre-deploy work (GST-7):** `tableNames(w)` → `Map<GuestId, String>`, each seated guest's table for the export's `table` column. **Seating v2 (D-97, D-98):** the label is "Table <number> · <effective name>" (`TableNames.chartLabel`; "Table <number>" alone for a table named by its number only), built from the tables, the assignments and the seated guests' households in three reads, because automatic names are computed, not stored.

**Seating v2 (V13, D-95…D-99).**
- **Services.** `TableService` gains the inventory (`createTables`, one row per size and shape, numbered from the smallest free number), `deleteEmptyTables` (CONC §4c), `renumberTables` (CONC §4b) and number/couple-table edits; caps 150 tables and 30 venue items per plan, both checked under L5a. `TableSuggestionService` divides the seat-taking guests (attending + no answer, so it settles to attending once everyone answers) by the requested or default size and compares with the seats already set up (read-only). `GroupSeatingService` runs `createTablesFromHouseholds` / `createTablesFromTag` in the CONC §4a order. `VenueItemService` is plain CRUD with optimistic versions. `SeatingPlanService.updateSettings` edits the default table size.
- **Names are computed, not stored.** `TableNaming` turns tables, the seated guests' households (`GuestSeating.seatingGuests`) and, for "from tag" tables, the tag's name (`GuestSeating.tagNames`) into a `TableNames.Name(display, source, groups)`; source is `CUSTOM`, `GROUPS` or `NUMBER`. It is used by `getSeatingPlan`, the attention list, the `SEATING` facet badge (`refName` = effective name, `refNumber` = number) and `SeatingQueries.tableNames` (export).
- **Guest side additions.** `GuestSeating` gains `householdMembers(w, households)`, `taggedGuests(w, tag)`, `lockSeatRequirements(w, guests)` (L4 `FOR SHARE`, ascending id, `MANDATORY`), `tagNames(w, tags)` and `seatTakingGuestIds(w)` (suggestion). Anonymized guests are never candidates. `SeatingAttendance` gains the bulk `lockForSeating`, backed by the new `RsvpQueries.lockAttendanceForSeating(w, households, guests)`.
- **Problems.** `table-number-taken`, `couple-table-exists`, `table-not-empty`, `no-guests-to-seat`, `household-too-large` (all 409), and 400 `validation-failed` with `LIMIT_REACHED` for the caps (PROBLEM_TYPES §2.2). `uq_seating_table_number` and `uq_seating_table_couple` are mapped by `SeatingConstraintProblems`, so a lost race returns the same 409 as the service check.

**Floor-map rotation (V17, D-108).** `TableFields` and `VenueItemFields` carry `rotation` (0–359, `TableFields.checkRotation`, 400 `OUT_OF_RANGE`/`REQUIRED` under `/rotation`); the JPA entities map it, `SeatingSql` reads it into `TableRow`/`VenueItemRow`, and the existing merge-patch updates apply it under the same `@Version` check (no lock beyond what a position edit takes). Tables created by the inventory or from a group start at 0. The server never normalizes an angle and doesn't care about shape: drawing round tables unrotated is the SPA's choice.

**AI seating suggestion (V14, D-101…D-104; SEAT-18…22).**
- **Domain** (`internal/domain/suggest`, pure): `SeatingModel` (guests with household, tags, age group, takes-a-seat; tables with number, capacity, shape, position, couple flag; venue items as areas; fixed seats; movable guests; rules; pins), `Proximity` (a pin "near" a venue item = the tables within 400 units of its rectangle, else the closest), `PlanRevision` (a SHA-256 fingerprint of tables and seats: "did the plan change since the draft"), and `SeatingChecker`: `repair` (the run: drop unknown guests and tables, then households together → pins → `TOGETHER` → `APART` → capacity, each removing whole household units, then a deterministic greedy pass that re-seats the unplaced), `validate` (apply: the same removals, no greedy pass, reasons `NO_ROOM`, `RULE_CONFLICT`, `NOT_PLACEABLE`, `TABLE_GONE`, and `HALL_FULL`, a `NO_ROOM` once the plan has as many tables as the hall's limit, D-118) and an independent `violations` used by the tests. A table already over capacity (D-107) is never given anyone, so a run never makes a plan worse.
- **The AI port** (`internal/ai`): `SeatingAdvisor` (`available()`, `propose(AdvisorRequest)`), with `ClaudeSeatingAdvisor` (Anthropic Java SDK 3.25.0, D-101: beta Messages API, streamed with `BetaMessageAccumulator`; `claude-opus-5-5`, `output_config.effort` from config, a strict `output_config.format` JSON schema, `fallbacks: "default"` with the `server-side-fallback-2026-07-01` beta, the system prompt with `cache_control`; `stop_reason` `refusal` → `AI_REFUSED`, `max_tokens`/context exceeded → `AI_INCOMPLETE`, unparsable → `AI_INVALID_OUTPUT`, API errors → `AI_UNAVAILABLE`), `OllamaSeatingAdvisor` (D-113, a local development runtime: one non-streamed `POST /api/chat` through `RestClient`, the same prompt and schema as `format`, `think` and `temperature` from config; connection, timeout and HTTP errors → `AI_UNAVAILABLE`, `done_reason: length` → `AI_INCOMPLETE`, non-schema output → `AI_INVALID_OUTPUT`) and `DisabledSeatingAdvisor`. `SeatingAdvisorConfiguration` picks one from `weddingflow.seating.ai.provider` (`off`, `claude`, `ollama`; unset = `claude` when `ANTHROPIC_API_KEY` is set, else off); both real advisors parse the reply with `ReplyJson`. `SuggestionPrompt` builds the aliases (G/H/T/K/V, D-102) and the user JSON, and maps the reply back: unknown or repeated aliases are dropped, the AI's text has aliases replaced ("Table 4", the tag's name, "a guest"), control characters removed and is capped (300 per note, 1,000 for the summary). Tests use `FakeSeatingAdvisor` (`TestBeans`), never the API.
- **Services.** `SeatingPreferencesService` (instructions on `seating_plan`, versioned with the plan; rules and pins with L5a for the 100 caps; labels resolved through `GuestSeating.seatingGuests`, `householdNames` and `tagNames`). `SeatingSuggestionService`: `create` (EDITOR, feature check, lazy stale-run failure and 30-day purge, one active per wedding, W6, audit `SEATING_SUGGESTION_REQUESTED`, then `SuggestionRunner.startAfterCommit`), `get`/`list` (VIEWER), `discard` and `apply` (CONC §4d; audit `SEATING_SUGGESTION_APPLIED` with counts). `SuggestionRunner` runs on a virtual thread after commit, bounded by a semaphore (`max-concurrent`, 2): transaction 1 marks `RUNNING` and reads the model under `TenantContext.callAs` (RLS); the AI call runs **outside any transaction**; `SeatingChecker.repair`; transaction 2 stores the draft (`READY`, ids only) unless it was discarded or went stale meanwhile. Token usage is logged with the suggestion id and counts only.
- **Listeners.** `GuestDeleted` also deletes the guest's rules and pins. A deleted table or venue item deletes its pins (FK cascade); a rule or pin whose household or tag is gone stays, shows `label: null` and is ignored.
- **Table changes (D-115, SEAT-28).** `SeatingModel` gains `slots`: the tables a suggestion may add, built by `SuggestionModels.slots` (fresh ids, the smallest free numbers, the plan's default size, round, positions from `FloorSpots`: the first free grid cells, top to bottom then left to right, missing every table and venue item, a turned item by its bounding box), as many as the run could need (one per household to seat plus the tables the seats fill) and the 150-table cap allows. `Table` gains `groupTag` and `named`. `SeatingChecker` takes a `Proposal` (seats, slots opened, capacities, removals) and returns an `Outcome` with `added`, `raised` (`CapacityChange` with a `RaiseReason`) and `removed`: proposed slots open, the greedy pass opens the next slot when a unit fits no usable table, a raise is kept after the capacity step only if `friendsTable` or `householdTogether` holds (trimmed to the seats used; otherwise undone and the overflow removed), removals keep only empty tables the couple doesn't keep (`SeatingModel.keeps`: named, pinned, the couple's). `friendsTable` is the single definition of a friends table: created from a tag, or households that all share a tag. A slot counts as near a venue item only within `Proximity.NEAR_DISTANCE` (the closest-table fallback looks at the plan's tables), so a pin never moves because a table was added. `SuggestionPrompt` sends the slots as N1… (only as many as the seats would fill plus two), `removable` and `fromTag` per table, `newTableCapacity` and `maxCapacity`, and maps `newTables`, `removeTables` and `capacityChanges` back (unknown aliases dropped and counted). `SuggestionDraft` stores `addedTables` (the slot as created), `removedTableIds` and `capacityChanges`; a draft stored before reads them as empty. Apply rebuilds the slots from the draft (a taken number gets the smallest free one; beyond the cap they are left out), re-validates, settles the outcome again after D-111's infant check (`Outcome.without`), then deletes the removed tables (`SuggestionSql.deleteEmptyTables`, guarded by `NOT EXISTS`), creates the added ones (JPA, the draft's ids), raises capacities (`raiseCapacity`, versioned) and writes the seats, all under the locks it already holds (CONCURRENCY §4d). The view computes the added tables' automatic names with `TableNaming`, never stores them. No migration: the draft is the V14 `result` JSON.
- **`FIX_WARNINGS` (SEAT-23, V22).** `SeatingModel` gains `current` (movable guest → their table now); `fixing()` is true when it is set, `startLoad()` counts the fixed and current seats, `overfull()` lists the plan tables over capacity, `staying(guests)` turns movable guests into fixed ones. In fixing mode `SeatingChecker` treats a guest placed at their own table as fixed, never seats a newcomer at a table with a warning (an over-full table or one whose guests may move), accepts only the `OVER_CAPACITY` raise (≤ the seats the table held, ≤ 30), and after the greedy pass puts each unplaced guest back at their own seat with the household members it had moved back (`putBack`), then raises an over-full table to its load when the guests who stay still overflow it (`raiseOverfull`); its `violations` follow the same rules. `WarningFix.proposal(model, ai)` turns the AI's reply into a proposal (only moves of whole household groups from one table to one target, never into a table with a warning; at an over-full table the guests it keeps are listed first and the smallest set of seats, then households, that covers the remaining overflow last, a 0/1 knapsack, so the checker releases exactly those), and `WarningFix.moves(model, outcome)` lists the seats that changed with a `MoveReason` (`OVER_CAPACITY`, `WITH_FAMILY`). `app/WarningSeats` reads the warnings from the plan (over-full tables, declined seats, D-111 lone infants), builds the movable and fixed sets, and later marks each warning `fixed`. `SuggestionRunner` frees the declined seats, skips the AI call when no guest is movable, stores `moves` (with the AI's `moveNotes`) and `warnings` in the `SuggestionDraft`; `NOTHING_TO_FIX` when the plan has no warning. `SeatingSuggestionService.applyFix` takes the D-103 locks, refuses a changed plan (`suggestion-outdated`), unseats the declined guests still flagged, re-validates the moves with the stayers at warned tables as movable (proposed at their own seat, so a raise-only fix survives), writes the table changes through the shared `writeTables`, the moved seats and the D-111 flags, and audits like the other modes. V22 widens the `mode` and `error_code` checks; the draft stays in the V14 `result` JSON.

**Resets and undo (D-110, SEAT-25…27).** No migration.
- **Service.** `SeatingResetService`: `reset(w, deleteTables)`, `resetByTag(w, tag)` (the tag's guests through `GuestSeating.taggedGuests`) and `restore(w, tables, seats)`, under the locks in CONC §4e. Resets return what they removed (`DELETE … RETURNING`); `restore` re-creates tables with new ids (`TableNumbers.keepOrFree` keeps each requested number that is still free), validates them with `TableFields.of(…, prefix, errors)` so every error carries its `/tables/i` pointer, and reports skipped seats instead of failing. D-111: `resetByTag` adds the infants it would leave alone (`FamilySeating.leftAlone`, under L6 on every table), and `restore` seats the family before the infants and skips an infant without family at the table (`INFANT_WITHOUT_FAMILY`). Each of them calls `FamilyRule.flagInfantsAt` on the tables it rewrote (the D-111 amendment's attention flag). `AssignmentService.unassign` takes an optional `fromTableId` (`seat-changed` when the guest sits elsewhere). Publishes no events.
- **Web: undo and redo are client-side.** `pages/seating/history.ts` keeps a per-page stack of commands (`SeatingCommand {label, undo, redo}`) over the existing operations; the toolbar is `HistoryToolbar.tsx`. Each command records versions from this page's own writes only (`VersionMap`, never from polling), so a partner's change produces `stale-version` instead of being overwritten; the conflict codes (`infant-without-family` included, with its own message) drop the step and reload, while other errors keep it. Unseating a parent whose infants leave with them (D-111) is recorded as one composite step, the infants first, so its undo seats the parent before them. Re-created tables get new ids, and an `IdMap` alias lets older steps follow them. Undoing a reset or a deleted table calls `restoreSeating`. A rotation (D-108) is the same floor-map command as a move, carrying only the fields that changed (`Placement`), labelled "rotate …" when only the angle changed; a re-created table keeps its rotation.

### 3.6 `notification`

**Domain**
| Type | Kind | Invariants and enforcement |
|---|---|---|
| `EmailMessage` | Aggregate root (`JdbcClient`) | States §5.3; ≤ 6 attempts (DB CHECK + claim filter); unique idempotency key (DB); ≤ 1 `PENDING` row per coalesce key (DB partial unique); no body, subject or token columns |
| `EmailAttempt` | Entity | One row per attempt (`UNIQUE (message_id, attempt_no)`) |
| `RenderedEmail` | VO, in memory only | Subject, text, HTML, `Reply-To`; never persisted or logged |

**Public API**
```java
public interface OutboundEmails {
    EnqueueResult enqueue(EmailRequest request);                         // L8, caller's transaction
    int cancel(WeddingId w, EmailKind kind, UUID contentRef);            // PENDING → CANCELLED
    int cancelAll(WeddingId w);                                          // D-28: cancel and delete every row of the wedding
}
public enum EmailKind { INVITATION, MEMBER_INVITE, RSVP_CONFIRMATION }
public sealed interface EmailRequest {
    WeddingId weddingId(); EmailKind kind(); UUID contentRef(); String recipient(); Locale locale();
    /** INV-4 / IAM-6: ON CONFLICT (idempotency_key) DO NOTHING. */
    record Keyed(WeddingId weddingId, EmailKind kind, UUID contentRef, String recipient, Locale locale,
                 String idempotencyKey, OptionalLong contentVersion, Optional<UUID> requestRef)
            implements EmailRequest { }
    /** D-18: coalescing upsert, 5 min delay, 15 min cap (CONC §14). */
    record Coalesced(WeddingId weddingId, EmailKind kind, UUID contentRef, String recipient, Locale locale,
                     String coalesceKey) implements EmailRequest { }
}
public enum EnqueueResult { ENQUEUED, ALREADY_ENQUEUED, COALESCED }

/** SPI (dependency inversion 2). Called by the worker in a transaction bound to the message's wedding. */
public interface EmailContentProvider {
    Set<EmailKind> kinds();
    RenderOutcome render(RenderRequest request);
}
public record RenderRequest(WeddingId weddingId, EmailKind kind, UUID contentRef,
                            OptionalLong contentVersion, Locale locale) { }
public sealed interface RenderOutcome {
    record Render(String subject, String text, String html, Optional<String> replyTo) implements RenderOutcome { }
    record Cancel(String reasonCode) implements RenderOutcome { }      // reason codes, no PII
}

// durable events
public record EmailDispatched(WeddingId weddingId, EmailMessageId messageId, EmailKind kind, UUID contentRef,
                              Optional<UUID> requestRef, String providerMessageId, Instant occurredAt) { }
public record EmailFailed(WeddingId weddingId, EmailMessageId messageId, EmailKind kind, UUID contentRef,
                          Optional<UUID> requestRef, boolean permanent,
                          Optional<EmailFailureCode> reasonCode, Instant occurredAt) { }  // present iff permanent
public record EmailCancelled(WeddingId weddingId, EmailMessageId messageId, EmailKind kind, UUID contentRef,
                             Optional<UUID> requestRef, Instant occurredAt) { }   // render-time Cancel only (CONC §15.3)
public enum EmailFailureCode { INVALID_RECIPIENT, REJECTED, PROVIDER_ERROR, MAX_ATTEMPTS }  // PROBLEM_TYPES §6
```
Internal: `EmailTransport` (`SmtpTransport` for Mailpit, a provider HTTP adapter later, Q-08), `EmailDispatcher` (§7.5), `DailyQuota` (`sent_count_today()`).

**`EmailFailed.reasonCode` (G-2).** Each transport classifies a provider or SMTP response as transient or permanent. Permanent failures carry one of the closed codes of [PROBLEM_TYPES §6](../api/PROBLEM_TYPES.md#6-invitation-delivery-failure-codes-g-2) (`INVALID_RECIPIENT`, `REJECTED`, `PROVIDER_ERROR`; `MAX_ATTEMPTS` when the 6th attempt fails transiently or the reaper fails the message), never a provider message. The set is closed by construction: `reasonCode` is an `Optional<EmailFailureCode>`, present exactly when `permanent` (the record's constructor enforces it). Detailed codes (for example `SMTP_550_5.1.1`, `SMTP_TIMEOUT`, `RENDER_ERROR`) stay in `email_message.last_error_code` and `email_attempt.error_code` and never leave the module; `invitation` ignores `permanent = false` events (§5.3). A message whose kind has no registered `EmailContentProvider` fails as `PROVIDER_ERROR` (#30 review follow-up). **Rejected credentials pause the worker** (owner decision on the #33 review): a 5xx AUTH reply (535, 534, 538, 530, also `530 5.7.0` at `MAIL FROM`) or an AUTH failure without a reply is not the message's fault, so the transport returns `CredentialsRejected`, no message fails or uses up an attempt, and the worker pauses (§7.5). A 4xx AUTH reply (`454 4.7.0`) and a network error during AUTH are transient like any other. `PROVIDER_ERROR` stays for real permanent provider errors. When a transient failure uses up the 6th attempt, `last_error_code` is `MAX_ATTEMPTS`, like the reaper's, and the attempt row keeps the transient code.

`cancelAll` runs under `app.wedding_id`, so the RLS policy scopes the `DELETE`. It deletes rather than cancels, because the rows hold recipient addresses (PII) of a wedding that no longer exists. A row the worker has already claimed is deleted too; the worker's "record outcome" step then finds no row and stops without publishing (§7.5).

### 3.7 `audit`

```java
public interface AuditLog {
    void record(AuditEntry entry);       // INSERT only, in the caller's transaction (HLD §4.2)
}
public record AuditEntry(Optional<WeddingId> weddingId, Actor actor, AuditAction action,
                         Optional<TargetRef> target, AuditDetails details) { }
public sealed interface Actor {
    record User(UserId id) implements Actor { }
    record GuestLink(InvitationId invitation) implements Actor { }
    record System(String job) implements Actor { }
}
public enum AuditAction { MEMBER_ADDED, MEMBER_ROLE_CHANGED, MEMBER_REMOVED, INVITE_CREATED, INVITE_REVOKED,
    INVITE_ACCEPTED, LINK_REVEALED, LINK_REVOKED, LINK_REGENERATED, GUESTS_EXPORTED, GUEST_DELETED,
    GUEST_ERASED, GUESTS_MOVED, HOUSEHOLD_DELETED, WEDDING_CANCELLED, WEDDING_DELETED, WEDDING_TRANSFERRED,
    IMPORT_COMMITTED, ACCOUNT_DELETED,
    SEATING_SUGGESTION_REQUESTED, SEATING_SUGGESTION_APPLIED }   // the AI seating suggestion (D-101, V14)
public record TargetRef(String type, UUID id) { }
/** Only ids and counts: the type makes free text (and so PII) impossible to put in an entry. */
public record AuditDetails(Map<String, UUID> ids, Map<String, Integer> counts) {
    public static AuditDetails none() { … }
}
```
Retention (D-30): the daily `audit.purge_expired_audit_entries()` definer function, as already specified in TEN §4.3 and MIGRATIONS V3 (fixed `interval '24 months'`; `wf_app` has no `DELETE`), §4.5.

Storage (V3, slice 7.2): `Actor.User` fills `actor_user_id`; a `GuestLink`'s invitation id and a `System` job name have no column, so they go into `details` as `{"actor":{"invitationId":…}}` or `{"actor":{"job":…}}`, next to `"ids"` and `"counts"` (each member only when non-empty; `NULL` when all are empty). The records validate their free-form parts: detail keys are camelCase identifiers, `TargetRef.type` is an upper-case identifier, `System.job` is kebab-case, counts are ≥ 0. `correlation_id` is the request's trace id (`platform::web` `TraceIds`, so `audit` declares that named interface). `occurred_at` is the column default (`now()`, the transaction start), the same clock the purge compares against. The implementation is `MANDATORY` (§7.1).

### 3.8 `dashboard`

No tables, no events, no public API. Two internal read services:
- `DashboardService.dashboard(ctx)`: read-only transaction; calls `RsvpQueries.totals`, `RsvpQueries.attendingGuestIds`, `GuestQueries.ageGroups(attending)`, `SeatingQueries.progress(attending)`, `InvitationQueries.counts`, `WeddingQueries.rsvpWindow`. About six indexed queries at ≤ 1,000 guests (HLD §4.2 budget).
- **As built in slice 7.7:** `DashboardService.dashboard(weddingId)` runs `WeddingAccess.require(VIEWER, READ)` and then eight statements, each one aggregate or indexed scan with no per-row query:
  - `RsvpQueries.totals`: `GROUP BY attending, meal_option_id` on `rsvp_response`.
  - `RsvpQueries.attendingGuestIds`.
  - `GuestQueries.guestCounts(attending)`: one scan of the wedding's guests with `count(*) FILTER (… id = ANY(:attending) AND age_group = …)`, which replaces the planned `ageGroups` map.
  - `SeatingQueries.progress(attending)`: one aggregate over `seat_assignment` plus the capacity sum, which replaces the 7.8 version that loaded every row.
  - `InvitationQueries.counts`: `GROUP BY` the display state, derived in SQL as `DisplayState.of` does, plus the ever-responded count (D-44).
  - `WeddingQueries.mealOptions`.
  - `WeddingQueries.publicDetails` for the deadline (no separate `rsvpWindow`).

  The transaction is **`REPEATABLE READ` and read-only**, the one exception to CONCURRENCY §1's READ COMMITTED. The statements then share one snapshot, so `attending + declined ≤ invited` and the chip counts match the list even while RSVPs arrive. CONCURRENCY's reasons against REPEATABLE READ (a lock wait followed by a stale snapshot, serialization failures on write) don't apply to a transaction that takes no lock and writes nothing. At about 1,000 guests the attending-id array is about 16 KB per bind. The IT checks correctness at 500 households and 1,000 guests.
- `GuestExportService.export(ctx, OutputStream)`: read-write transaction (audit `GUESTS_EXPORTED` first, HLD §4.2), streams `GuestQueries.exportRows` joined in memory with `answersForExport`, and escapes every cell that starts with `=`, `+`, `-`, `@`, TAB or CR by prefixing `'` (GST-7).

**As built in slice 7.3:** `GuestQueries.exportRows` returns a `List` (not a `Stream`), and `GuestExportService.export(weddingId)` builds the whole file in memory and returns it, instead of writing to an `OutputStream`. At ≤ 1,000 guests (A-03) the file is well under 1 MB, and the transaction (with the audit entry) has committed before the first byte is sent, so a failure can't leave a half-written download or an export without its audit entry. The file is UTF-8 **with a byte-order mark** (D-72) so spreadsheet programs read Hebrew correctly (the import strips it, API.md §B5). `needs_seat` is written only for infants (the import accepts it only for them), and `rsvp_status`/`meal`/`dietary_notes`/`table` were `NO_ANSWER` and empty until the pre-deploy work filled them (below). The W4 rate limit (API.md §A8) is not enforced yet: no limiter exists in the app so far. The in-memory bound is soft: a typical row is under 300 B, but the worst case (2,000-character notes plus 200 tags of 50 characters) is about 13 KB, and no per-wedding guest cap is enforced (imports are 2,000 rows per file, any number of files), so peak heap grows linearly with the guest count rather than being bounded by A-03. Acceptable for the MVP; revisit with W4, or stream the body once the audit-before-body ordering has another guarantee.

**As built in the pre-deploy work (GST-7 RSVP columns):** besides `GuestQueries.exportRows`, the export makes three more reads, each one statement for the whole wedding, joined in memory by guest id (no per-row query): `RsvpQueries.answersForExport`, `WeddingQueries.mealOptions` (retired options included, so an old answer keeps its meal's name) and `SeatingQueries.tableNames`. `rsvp_status` is `ATTENDING`, `DECLINED` or `NO_ANSWER`; `meal` is the option's name; `dietary_notes` the notes (the export is `EDITOR`+, who see notes, D-57); `table` the table's name. Meal, notes and table go through the same formula guard as every other free-text cell. An erased guest keeps attendance and meal (aggregates, PRV-2) and has no notes. Tests: `GuestExportIT` (attending, declined and unanswered guests, a retired meal, formula guards, an erased guest, a second wedding's answers and seats never shown).

---

## 4. Event catalog v1

Conventions (HLD §6): records in the producer's API package; ids and minimal facts only, never PII or tokens; `weddingId` and `occurredAt` on every event except `AccountDeleted`.

### 4.1 Durable events (`@ApplicationModuleListener`, event publication registry)

`@ApplicationModuleListener` is Modulith's shortcut for `@Async` + `@Transactional(propagation = REQUIRES_NEW)` + `@TransactionalEventListener`, and the registry records publications for listeners (meta-)annotated with `@TransactionalEventListener` [src: Spring Modulith reference, "Events", https://docs.spring.io/spring-modulith/reference/events.html, 2026-12-16]. So each consumer runs after the producer commits, on another thread, in its own transaction. **First statement of every consumer: `tenant.bindWedding(event.weddingId())`**, which also runs `set_config` because the transaction is already open (§8.2).

| Event | Producer (when) | Consumer → effect | Idempotency |
|---|---|---|---|
| `RsvpSubmitted` | `invitation`, RSVP transaction | `seating.AttentionReconciler`: for each guest id, `lockAttendanceForSeating` (L2 `FOR SHARE`); then L6 on the listed guests' tables (ascending); then the `DECLINED` flags (L7, guarded) and the D-111 infant flags at those tables (`InfantAttention`, L7) (CONC §6) | Reconciles from current state; duplicates and reordering converge (US-07) |
| `EmailDispatched` | `notification`, record-outcome transaction | `invitation` (kind `INVITATION`): `SENDING → SENT` `WHERE delivery_status = 'SENDING' AND send_request_id = :requestRef`; `wedding` (kind `MEMBER_INVITE`): nothing in the MVP | Conditional update; a replay matches 0 rows |
| `EmailFailed` | `notification`, record-outcome transaction **or the reaper transaction** (§7.5) | `invitation`: `SENDING → FAILED` (only when `permanent`), same guard; stores `last_failure_code` | Same guard |
| `EmailCancelled` (slice 7.4 follow-up) | `notification`, render transaction, with the render-time `CANCELLED` (not `OutboundEmails.cancel`/`cancelAll`) | `invitation` (kind `INVITATION`): `SENDING → NOT_SENT` (and `send_request_id` nulled) `WHERE delivery_status = 'SENDING' AND send_request_id = :requestRef` (CONC §15.3) | Same guard |
| `WeddingStatusChanged` | `wedding`, lifecycle job or cancel | `invitation`: on `to ∈ {COMPLETED, CANCELLED, ARCHIVED}`, `OutboundEmails.cancel` for every `PENDING` invitation email and `SENDING → NOT_SENT` | Cancel and conditional update are idempotent. Token validity never depends on this (INV-7 is checked per request) |
| `WeddingRetentionDue` | `wedding`, retention job | `guest` (anonymize households and guests, delete import batches), `invitation` (null notes, delete submissions, null tokens). **Not `seating`** (no guest PII; CONC §11) | `WHERE anonymized_at IS NULL`; re-run changes 0 rows (US-08) |
| `MembershipChanged` | `wedding` | none in the MVP (NTF-3 later) | — |
| `AccountDeleted` | `identity.Accounts.deleteAccount` | `identity.AccountCleanup`: delete the user in Keycloak (admin API; 404 = done) and delete the user's Spring sessions (`findByPrincipalName(sub)` → `deleteById`) | Both steps are idempotent |

**Listener failures:** an exception marks the publication failed; the housekeeping job resubmits (§4.4). Listeners never catch and swallow, except "row not found" for a wedding deleted after publication, which is success (the work is moot).

### 4.2 In-transaction events (plain `@EventListener`, same thread, same transaction)

A plain `@EventListener` is invoked synchronously by `ApplicationEventPublisher.publishEvent`, so its exception propagates to the publisher and rolls back the transaction (standard Spring event multicasting). These events are not in the registry (only `@TransactionalEventListener`s are [src: Modulith "Events"]). They are callbacks that keep the dependency direction acyclic; their order matters, so each row gives the protocol.

**Phases.** A listener runs either **immediately** (at publish time) or in the **end-of-transaction phase** (`EndOfTransaction.run`, §7.4), which runs after the producer has finished and before commit. The end phase exists because of a lock-order defect found while designing GST-8 (§13, Q-L1, **decided as D-35**): CONC §7's household deletion deletes the invitation, and with it every answer (L5), *before* the guest module locks the household (L3). A concurrent couple-initiated guest deletion holds L3 → L4 and then waits for that guest's answer row at L5, while the household deletion waits for L3: a deadlock. The fix is the rule:

> **Rule (D-35): a listener that locks a level above the producer's rows takes only those locks immediately (the producer publishes first, CONC §7). Its writes to levels below the producer's run in the end phase.**

| Event | Published | Listener (order) | Immediately | End phase | Lock trace |
|---|---|---|---|---|---|
| `HouseholdCreated` | after the household insert | `invitation` | insert invitation with a new token (INV-1) | — | new rows only |
| `HouseholdDeleted` | **first**, before guest locks anything | `invitation` | `SELECT … FOR UPDATE` on the invitation (L2) | `DELETE invitation` (cascades submissions; answers are already gone through `GuestDeleted`), then `OutboundEmails.cancel(INVITATION)` and `cancel(RSVP_CONFIRMATION)` | L2 → [guest: L3 → L4 asc → `GuestDeleted` per member → L5, L7] → L2 row delete, L5 cascade, L8 |
| `GuestDeleted` | after L3 (couple) or under L2 (RSVP plus-one removal) and after L4 `FOR UPDATE` | `invitation` (1), `seating` (2) | `DELETE rsvp_response` (L5); `DELETE seat_assignment` (L7, no L6, CONC §7) | — | L3/L2 → L4 → L5 → L7 |
| `GuestSeatRequirementChanged` | after L4 `FOR NO KEY UPDATE` | `seating` | read assignment; L6; capacity check or throw `capacity-exceeded`; update `takes_seat` (L7) | D-111 amendment (order 2): L6 on the guest's table, re-check the infant flags there (L7) | L4 → L6 → L7 (CONC §13) |
| `GuestErasureStarting` (D-77) | **first**, before guest locks anything | `invitation` | `SELECT … FOR NO KEY UPDATE` on the household's invitation (L2) | — | L2 → [guest: L3 → L4] |
| `GuestErased` | after L3 → L4, and after `HouseholdAnonymized` when no un-erased member is left (D-78) | `invitation` | from 7.5: `dietary_notes = NULL` (L5); scrub `rsvp_submission.changes` of the household (L5). (The link revocation runs on `HouseholdAnonymized`.) | — | L2 → L3 → L4 → L5. `seating` has nothing to erase. Adds and moves into the household take the same L3 first and refuse an anonymized one, so they serialize with the member count (CONCURRENCY §7) |
| `GuestDeletionStarting` (D-80) | **first** in `deleteGuest`/`bulkDeleteGuests`, before guest locks anything, only for the households the deletion may leave with erased members and no un-erased one (read unlocked) | `invitation` | `SELECT … ORDER BY id FOR NO KEY UPDATE` on those households' invitations (L2 asc) | — | L2 asc → [guest: L3 asc → L4 asc, re-check under L3; a household that qualifies only now → `ConcurrentMoveDetected` re-run] |
| `HouseholdAnonymized` (D-77, D-78, D-80, D-83) | under L3, when `HouseholdAnonymization` anonymizes a household with no un-erased member left: after an erasure (before `GuestErased`), after a deletion's `DELETE` or after a move out | `invitation` | revoke the link for good, token columns nulled and `anonymized_at` set as retention does (L2 row already held, through `GuestErasureStarting`, `GuestDeletionStarting` or `GuestHouseholdChanged`) | `OutboundEmails.cancel(INVITATION)` (L8, order 1, as for `HouseholdDeleted`) | L2 → L3 → L4 → L8 |
| `GuestHouseholdChanged` (D-27, D-83) | **first**, before guest locks anything | `invitation` | `SELECT … FOR UPDATE` on the invitations of every source household and the target, ascending id (L2); `rsvp_version = rsvp_version + 1` on each. These are also the pre-locks for D-83: a source household the move leaves with erased members only is anonymized (`HouseholdAnonymized`) | D-100: `UPDATE rsvp_response SET household_id = :target WHERE guest_id IN (:moved)` (L5) | L2 asc → [guest: L3 asc on the target and every source, L4 asc `FOR UPDATE`, update `household_id`, D-83 re-check under L3] → L5 |
| `WeddingDeleted` (D-28) | after `wedding` locks the wedding row (L1 `FOR UPDATE`) | `invitation` (1), `guest` (2), `seating` (3) | `invitation`: `SELECT id FROM invitation … ORDER BY id FOR UPDATE` (L2). `guest`: lock households, then guests, by id (L3, L4), and delete all its rows | `invitation` (order 1): delete answers, history, invitations (L5, L2 rows). `seating` (order 2): delete the plan, cascading tables and assignments (L6, L7) | L1 → L2 → L3 → L4 → L5 → L6 → L7 → L8; `wedding`'s own end-phase action (order 3) calls `OutboundEmails.cancelAll` (L8) and deletes its own rows |

**D-106:** the `invitation` listeners above also keep the personal links in step (§6.10): `GuestDeleted` deletes the person's link, `GuestErased` and `HouseholdAnonymized` anonymize, `GuestHouseholdChanged` bumps the personal versions and moves or deletes the moved people's links in the immediate phase (rows under the L2 it already holds; the guest FK is deferred), `HouseholdDeleted` deletes them in its end phase, and every cancelled link's emails are cancelled in the end phase (L8). The lock traces don't change: `personal_invitation` rows are written only under their household's L2.

Notes:
- **`notification` never listens** to `WeddingDeleted`: it sits below `wedding` (HLD §5.1), so `wedding` calls `OutboundEmails.cancelAll(weddingId)` itself, in its own end-phase action after the listeners'.
- **`WeddingDeleted` ordering** is still exposed to CONC §15.2's accepted race (a concurrent writer's deferred FK check at commit). The `ORDER BY id FOR UPDATE` pre-locks keep the deletion itself in hierarchy order; the D-20 deferred FKs make the listener order irrelevant for correctness.
- **Listener order** within one event is fixed with `@Order` on the listener methods, so the lock trace above is deterministic. As built in slice 7.3: `invitation`'s listeners of `HouseholdDeleted`, `GuestHouseholdChanged`, `GuestErasureStarting`, `GuestDeletionStarting`, `HouseholdAnonymized` and `WeddingDeleted` are `@Order(1)` (D-80 moved the revocation from `GuestErased` to `HouseholdAnonymized`, 2026-12-18); `guest`'s `WeddingDeleted` listener is `@Order(2)` and takes L3 then L4 (`ORDER BY id FOR UPDATE`) and deletes its rows immediately, not in the end phase, so `invitation`'s end-phase deletes (L5 from 7.5) come after them. `GuestConcurrencyIT` checks that the deletion holds L2 and L3 while it waits for L4 and hasn't deleted any invitation yet, that a guest deletion whose household qualifies for D-80 only under L3 re-runs once (`concurrent-move`) without `40P01`, and that a move out queued behind a deletion of the same household anonymizes it (D-83).
- **The guest move takes L3 on the target and every source household** (ascending, `FOR NO KEY UPDATE`): on the target since D-78 (an add must serialize with an erasure that may anonymize it), on the sources since D-83 (the move may leave a source with erased members only, which it then anonymizes, and it must serialize with a deletion's D-80 re-check). Serialization against RSVPs and seat assignments still happens at L2 (§6.6).

### 4.3 Event publication from the producer side
- Producers publish through `ApplicationEventPublisher` from the application service, never from entities. (Spring Data's `@DomainEvents` would publish at `save()`, which doesn't fit the "publish first" protocol.)
- A durable event is published inside the producer's transaction; Modulith writes the registry row in that transaction.

### 4.4 Registry configuration
| Setting | Value | Why |
|---|---|---|
| `spring.modulith.events.jdbc.schema` | `platform` | DBD §4.6 |
| `spring.modulith.events.jdbc.schema-initialization.enabled` | `false` | Flyway owns DDL |
| `spring.modulith.events.completion-mode` | `update` (default) | DBD §4.6 |
| `spring.modulith.events.republish-outstanding-events-on-restart` | `false` | The scheduled resubmission covers restarts and doesn't race a rolling deploy |
| Resubmission | every 5 min: `IncompleteEventPublications.resubmitIncompletePublications(ResubmissionOptions.defaults().withMinAge(Duration.ofMinutes(5)))`; failed ones through `FailedEventPublications.resubmit(…)` | HLD §6.4 |
| Purge | daily: `CompletedEventPublications.deletePublicationsOlderThan(Duration.ofDays(7))` | HLD §6.4 |
| `spring.modulith.events.resubmission.abandon-after-attempts` | `10` (proposal) | An event that fails 10 times is marked `ABANDONED` instead of retrying forever; the health indicator alerts on any abandoned or stale publication |
| Staleness monitor (`spring.modulith.events.staleness.*`) | `processing: 10m` | Marks a publication stuck in `PROCESSING` (crash mid-listener) as `FAILED` so it is resubmitted |

APIs, statuses (`PUBLISHED, PROCESSING, COMPLETED, FAILED, RESUBMITTED, ABANDONED`) and properties are from [src: Modulith "Events"]. Exact sub-property names of `staleness` and the `ResubmissionOptions` methods are confirmed in spike S3.

### 4.5 Scheduled jobs (complements HLD §10)

All are `@Scheduled` methods with **no advisory lock** (CONC §11, applied to HLD §10 in this PR). Each is safe to run twice concurrently because its writes are conditional or set-based.

| Job | Module | Cadence | Transaction shape |
|---|---|---|---|
| Lifecycle | `wedding` | hourly | `lifecycle_due()` → per wedding: `callAs(w, …)` → conditional update → `WeddingStatusChanged` |
| Retention trigger | `wedding` | daily | `retention_due()` → per wedding: `UPDATE … SET retention_published_at = now() WHERE … IS NULL` → `WeddingRetentionDue` iff 1 row |
| Email dispatcher | `notification` | 5 s + wake-up | §7.5 |
| Email purge | `notification` | daily | `purge_finished_emails()` |
| Import purge | `guest` | hourly | `purge_expired_import_batches()` |
| Idempotency purge | `platform` | hourly | `purge_expired_idempotency_keys()` |
| Invite purge | `wedding` | daily | `purge_closed_member_invites()` |
| **Audit purge (D-30)** | `audit` | daily | `audit.purge_expired_audit_entries()` (TEN §4.3, MIGRATIONS V3): fixed `interval '24 months'`, returns the count |
| Registry housekeeping | `platform` | 5 min / daily | §4.4 |

---

## 5. State machines

### 5.1 Wedding (WED-3/4, D-23)

```mermaid
stateDiagram-v2
    [*] --> PLANNING: create (owner)
    PLANNING --> COMPLETED: lifecycle job, midnight after the event day (wedding tz)
    COMPLETED --> ARCHIVED: lifecycle job, event date + 30 days
    PLANNING --> CANCELLED: owner cancels (irreversible, D-23)
    PLANNING --> Deleted: owner deletes (typed confirmation, WED-6)
    COMPLETED --> Deleted: owner deletes
    ARCHIVED --> Deleted: owner deletes
    CANCELLED --> Deleted: owner deletes
    Deleted --> [*]
```
- Every transition is `UPDATE wedding SET status = :to, <ts> = now() WHERE id = :w AND status = :from`; 0 rows → the transition already happened (job) or 409 `stale-version` (user action). Deletion is a hard delete (§6.7), not a state.
- Orthogonal flag: `retention_published_at` (set once; §4.5). Writes (`intent = WRITE`) are rejected for `ARCHIVED` (WED-4) and `CANCELLED` (D-37); deletion, PRV-3 erasure (`DELETE`), membership changes (`MEMBERSHIP`, D-47: role changes and leaving, including the last `OWNER` leaving) and reads, including the export, stay allowed (§3.2).
- **Invite revocation (Phase 4, PR #10 review):** `PLANNING → CANCELLED` and `COMPLETED → ARCHIVED` revoke every pending co-owner invite (§5.4) and cancel its queued `MEMBER_INVITE` email (`OutboundEmails.cancel`, in `notification`; the call direction `wedding → notification` is allowed) in the same transaction. Lock order L1 → L1a → L8 (CONC §0.2).

### 5.2 Invitation: delivery facts and RSVP facts

The display state is derived from independent facts (DBD §4.4). Only `delivery_status` is a state machine; the other facts are monotonic timestamps or a token generation.

```mermaid
stateDiagram-v2
    direction LR
    [*] --> NOT_SENT: HouseholdCreated
    NOT_SENT --> SENDING: send(request r)
    SENT --> SENDING: re-send(request r2)
    FAILED --> SENDING: re-send(request r2)
    SENDING --> SENT: EmailDispatched(r) [send_request_id = r]
    SENDING --> FAILED: EmailFailed(r, permanent) [send_request_id = r]
    SENDING --> NOT_SENT: revoke or regenerate, wedding left PLANNING, or EmailCancelled(r) [send_request_id = r]
    SENDING --> FAILED: EmailCancelled(r) and the link can't be decrypted (D-86, LINK_UNREADABLE)
    FAILED --> NOT_SENT: regenerate, when last_failure_code = LINK_UNREADABLE (D-86)
```
**D-86 and the bulk send (pre-deploy work):** `send` skips an invitation that is `FAILED` with `LINK_UNREADABLE` (skip reason `LINK_UNREADABLE`): another email would be cancelled the same way. `regenerate` therefore also moves such a row to `NOT_SENT` and clears `last_failure_code` in its one `UPDATE`, so the new link can be sent; any other `FAILED` row keeps its state and code.

| Fact | Written by | Rule |
|---|---|---|
| `first_opened_at` | first successful `GET /public/rsvp` | `SET … WHERE first_opened_at IS NULL` (never reset) |
| `last_responded_at`, `rsvp_version` | RSVP `PUT`; `rsvp_version` also by `GuestHouseholdChanged` | `rsvp_version` +1 per change, under L2 |
| `revoked_at` + token columns | revoke (set, token nulled) / regenerate (cleared, new token, `token_generation + 1`) | one `UPDATE` each (CONC §16) |
| `anonymized_at` | `WeddingRetentionDue` | token nulled for good |
| `last_failure_code` | `EmailFailed(permanent)` sets it (`SENDING → FAILED`), and so does `EmailCancelled` for an unreadable link (D-86); the re-send that moves the invitation to `SENDING` clears it in the same `UPDATE`, and `regenerate` clears `LINK_UNREADABLE` (with `FAILED → NOT_SENT`) | non-`null` exactly while `FAILED` (G-2, PROBLEM_TYPES §6) |

RSVP window (public side), evaluated per request, never stored:
```mermaid
stateDiagram-v2
    direction LR
    [*] --> Open: wedding PLANNING and today ≤ deadline (wedding tz)
    Open --> ReadOnly: deadline passed (RSVP-5)
    Open --> Invalid: wedding not PLANNING (INV-7), token revoked or regenerated
    ReadOnly --> Invalid: wedding not PLANNING
```
`ReadOnly` → `GET` works, `PUT` → 409 `rsvp-closed`. `Invalid` → the generic 404 `invalid-invitation` for both.

### 5.3 Email message (NTF-1/2, CONC §14, TEN §4.3)

```mermaid
stateDiagram-v2
    [*] --> PENDING: enqueue / coalescing upsert
    PENDING --> PENDING: coalesced edit (not_before moved, 15 min cap)
    PENDING --> SENDING: claim (attempts + 1, lease)
    SENDING --> SENT: provider accepted
    SENDING --> PENDING: transient failure, fewer than 6 attempts (backoff)
    SENDING --> FAILED: permanent failure, or 6th attempt failed
    SENDING --> SENDING: lease expired, re-claimed (attempts + 1)
    SENDING --> FAILED: reaper, lease expired and attempts = 6 (MAX_ATTEMPTS)
    SENDING --> CANCELLED: render returned Cancel
    PENDING --> CANCELLED: OutboundEmails.cancel
    SENT --> [*]: purged after 90 days
    FAILED --> [*]: purged after 90 days
    CANCELLED --> [*]: purged after 90 days
```
`cancelAll` (D-28) deletes rows in any state. `EmailDispatched` is published with `SENT`, `EmailCancelled` with a render-time `CANCELLED`, `EmailFailed` with `FAILED` (and for transient failures with `permanent = false`, which `invitation` ignores), each in the same transaction as the status change (§7.5).

### 5.4 Co-owner invite (IAM-6, D-26)

```mermaid
stateDiagram-v2
    [*] --> PENDING: owner invites (token hash + ciphertext, email enqueued)
    PENDING --> ACCEPTED: accept by the signed-in user whose verified email matches (D-26)
    PENDING --> REVOKED: owner revokes, or a new invite to the same address
    PENDING --> REVOKED: wedding cancelled or archived (same transaction, §5.1)
    PENDING --> EXPIRED: 7 days passed (computed, not stored)
    EXPIRED --> REVOKED: a new invite to the same address revokes it
    ACCEPTED --> [*]: purged 30 days after closing
    REVOKED --> [*]: purged 30 days after closing
    EXPIRED --> [*]: purged 30 days after expiry
```
Accept and revoke null the token columns in the same `UPDATE`. Every failed acceptance (unknown, expired, revoked, already used, **email mismatch or unverified email**, **or a wedding that is `ARCHIVED`/`CANCELLED`**, checked after binding as a backstop for the race of CONC §15.1) returns the same 404 `invalid-invite`. A mismatch also emits the security log event `INVITE_EMAIL_MISMATCH` (invite id only). If the user is already a member, acceptance consumes the invite and keeps the higher of the two roles.

### 5.5 Import batch (GST-5, CONC §9)

```mermaid
stateDiagram-v2
    [*] --> PREVIEWED: upload parsed and validated (preview JSONB stored)
    PREVIEWED --> COMMITTED: commit (Idempotency-Key, version), preview nulled
    PREVIEWED --> CANCELLED: user cancels, preview nulled
    PREVIEWED --> [*]: purged when expires_at passes (24 h)
    COMMITTED --> [*]: deleted by retention (WeddingRetentionDue)
    CANCELLED --> [*]: deleted by retention
```
Commit of `COMMITTED` replays the stored `result` (200); commit of `CANCELLED` or expired → 409 `import-not-committable`.

---

## 6. Critical flows (sequence diagrams)

Participants: `B` browser/SPA, `C` controller, `S` application service, `DB` PostgreSQL. Lock levels in brackets.

### 6.1 First login (US-01, IAM-3)

```mermaid
sequenceDiagram
    autonumber
    participant B as Browser
    participant SEC as Spring Security (BFF chain)
    participant K as Keycloak
    participant H as LoginSuccessHandler (identity)
    participant P as UserProvisioning
    participant DB as PostgreSQL
    B->>SEC: GET /oauth2/authorization/keycloak
    SEC->>DB: save pre-auth session (state, nonce, PKCE)
    SEC-->>B: 302 to Keycloak
    B->>K: login (password or Google broker)
    K-->>B: 302 /login/oauth2/code/keycloak
    B->>SEC: callback with code
    SEC->>K: token request (secret + code_verifier)
    K-->>SEC: id_token, access_token, refresh_token
    SEC->>SEC: validate id_token, build OidcUser, NoOp authorized-client repository drops tokens
    SEC->>SEC: changeSessionId (fixation protection)
    SEC->>H: onAuthenticationSuccess(OidcUser)
    H->>P: ensureProvisioned(iss, sub, email, verified, name)
    P->>DB: BEGIN, hook sets app.user_id empty
    P->>DB: INSERT app_user ON CONFLICT (issuer, subject) DO NOTHING, then SELECT id
    P->>DB: set_config app.user_id (bind inside tx)
    P->>DB: INSERT workspace ON CONFLICT (personal_for_user_id) DO NOTHING, SELECT, INSERT workspace_member ON CONFLICT DO NOTHING
    P->>DB: UPDATE app_user SET email, email_verified, display_name, last_login_at
    P->>DB: COMMIT
    H->>DB: session attributes WF_USER_ID, WF_AUTH_TIME
    H-->>B: 302 /app
    B->>SEC: GET /api/v1/users/me (cookie)
    SEC-->>B: 200 profile, workspaces, weddings
```
Concurrent first requests converge on the unique indexes (CONC §1). A session that lacks `WF_USER_ID` (provisioning failed after login) is provisioned by `ProvisioningFilter` on its next request (ADR-004 §5).

### 6.2 CSV import: preview and commit (GST-5/6, US-03)

```mermaid
sequenceDiagram
    autonumber
    participant B as SPA
    participant C as ImportController
    participant S as ImportService (guest)
    participant I as invitation listener
    participant DB as PostgreSQL
    B->>C: POST /weddings/w/imports (multipart, at most 1 MB)
    C->>S: preview(w, stream)
    S->>DB: BEGIN, require(w, EDITOR, WRITE)
    S->>S: strict UTF-8 decode (BOM stripped, NUL refused), parse in memory (at most 1 MB), at most 2000 rows
    S->>DB: SELECT name_key, email_key, phone_key of the wedding (one read)
    S->>S: validate rows, duplicate warnings (DB and intra-file)
    S->>DB: INSERT import_batch (PREVIEWED, preview JSONB, expires_at = now + 24h)
    S->>DB: COMMIT
    C-->>B: 201 batch id, version, counts, rows with errors and warnings
    B->>C: POST /weddings/w/imports/b/commit, Idempotency-Key k, body version and excludedRows
    C->>S: commit(w, b, k, request)
    S->>DB: BEGIN, SET LOCAL statement_timeout 60s, require(w, EDITOR, WRITE)
    S->>DB: [L0] INSERT idempotency_key placeholder ON CONFLICT DO NOTHING
    alt key exists
        S-->>C: replay stored response (or 422 on another fingerprint)
    end
    S->>DB: [L0] SELECT import_batch FOR UPDATE, check PREVIEWED, not expired, version
    loop households in JDBC batches of 100
        S->>DB: INSERT household
        S->>I: HouseholdCreated (in-transaction)
        I->>DB: INSERT invitation (token hash + AES-GCM ciphertext)
    end
    S->>DB: INSERT guests and guest_tag rows (batched)
    S->>DB: UPDATE import_batch COMMITTED, preview NULL, result counts
    S->>DB: INSERT audit IMPORT_COMMITTED, complete idempotency row (200)
    S->>DB: COMMIT
    C-->>B: 200 result counts
```
Any failure rolls back everything (all-or-nothing, CONC §9). The CSV parser is FastCSV (D-49, answer to Q-L6).

**As built in slice 7.3 (import):**
- **Order in `commitImport`.** The steps run in this order:
  1. `excludedRows` is validated (1–2,000; `/excludedRows/<i>` `OUT_OF_RANGE`).
  2. `SET LOCAL statement_timeout = '60s'`.
  3. `require(EDITOR, WRITE)`.
  4. The `Idempotency-Key` placeholder (`platform.idempotency`, a named interface).
  5. The batch `FOR UPDATE`.
  6. The wedding row (L1 via `requireUnderWeddingLock`), taken only when the committed rows carry tags, so the 200-tag cap is counted under the same lock as `createTag`.

  The fingerprint covers the import id, `version` and the sorted, de-duplicated `excludedRows`.
- **Committed and expired batches.** A batch that is already `COMMITTED` returns its stored `result` under any key, without checking `version` or `excludedRows`. Expiry is decided by the database clock (`expires_at <= now()`), like the purge function. The `import-not-committable` Problem's `importStatus` is `CANCELLED`, `COMMITTED` or `EXPIRED`.
- **Households.** Rows with the same normalized `household` value form one new household, in first-appearance order. Its `household_email`, `household_phone` and `plus_one_allowance` are the first non-empty values among its included rows. Later rows that give a different value get a `HOUSEHOLD_VALUE_CONFLICT` warning with the value kept (D-74, owner answer 2026-12-18).
- **Duplicate warnings.** They are computed for valid rows only, against the wedding's non-anonymized guests and the earlier valid rows. A row can list both kinds of match for the same key (`matchedGuestId`, then `matchedRowNo`).
- **Tag cap.** In the preview, rows whose new tags would pass 200 tags are errors (`tags`, `LIMIT_REACHED`). At commit, the cap is checked again; passing it there is a 400 with `LIMIT_REACHED` at pointer `""`, and everything rolls back.
- **Header.** The header may contain the export's read-only columns, which are ignored. A trailing empty header cell is ignored too.
- **Formula guard.** A leading `'` before `= + - @ TAB CR` is removed, which undoes the export's guard. An exported file therefore imports back unchanged, including E.164 phone numbers. A value that really starts with such an apostrophe loses it; accepted by the owner as D-75 (2026-12-18).
- **Malformed CSV.** A file FastCSV can't parse (an unclosed quote, characters after a closing quote, or a row with more than FastCSV's default 16,384 fields) is 400 with `MALFORMED_BODY` at `/file`. A NUL (U+0000) anywhere in the file is 400 `CSV_ENCODING`: PostgreSQL can't store it, and TM-T9 rejects control characters (the others are reported per cell as `INVALID_CHARACTERS`).
- **Outdated preview.** If a stored `VALID` row no longer validates at commit (the rules changed since the upload), the commit is 409 `import-not-committable` with `importStatus: OUTDATED`; `getImport` reports `EXPIRED` for a `PREVIEWED` batch past `expires_at` that the purge hasn't deleted yet.
- **Purge jobs.** Previews are purged hourly at minute 23 (`weddingflow.guest.import-purge-cron`) and idempotency keys hourly at minute 13 (`weddingflow.idempotency.purge-cron`).
- **Rate limit.** W3 is not enforced yet.

### 6.3 Invitation send with a required Idempotency-Key (INV-4, D-33)

```mermaid
sequenceDiagram
    autonumber
    participant B as SPA
    participant C as InvitationController
    participant S as DeliveryService (invitation)
    participant N as OutboundEmails
    participant W as EmailDispatcher (notification)
    participant R as InvitationRenderer (SPI)
    participant DB as PostgreSQL
    B->>C: POST /weddings/w/invitations/send, Idempotency-Key k, invitationIds
    alt header missing
        C-->>B: 400 validation-failed IDEMPOTENCY_KEY_REQUIRED
    end
    C->>S: send(w, k, ids) with retry advice outside the transaction
    S->>DB: BEGIN, require(w, EDITOR, WRITE)
    S->>DB: [L0] idempotency placeholder, replay if the key exists
    S->>DB: [L2] SELECT invitations WHERE id = ANY(ids) ORDER BY id FOR UPDATE
    loop each invitation not revoked, with a contact email, not SENDING
        S->>DB: UPDATE delivery_status SENDING, send_request_id = r
        S->>N: enqueue Keyed(kind INVITATION, contentRef id, contentVersion generation, requestRef r, key inv:id:r)
        N->>DB: [L8] INSERT email_message ON CONFLICT (idempotency_key) DO NOTHING
    end
    S->>DB: complete idempotency row (202, summary), COMMIT
    C-->>B: 202 requestId, queued ids, skipped ids with reasons
    W->>DB: claim_due_emails (SKIP LOCKED, attempts + 1, lease)
    W->>DB: BEGIN bound to w
    W->>R: render(contentRef, contentVersion)
    R->>DB: read invitation, decrypt token in memory, check generation and PLANNING
    R-->>W: Render(subject, body with link) or Cancel
    W->>DB: COMMIT (render transaction holds no lock during the send)
    W->>W: EmailTransport.send with provider idempotency key (outside any transaction)
    W->>DB: BEGIN bound to w, INSERT email_attempt, status SENT, publish EmailDispatched, COMMIT
    Note over W,DB: invitation consumer later moves SENDING to SENT where send_request_id = r
```

### 6.4 Public RSVP submit (RSVP-4/5/6/9, D-22, D-32)

```mermaid
sequenceDiagram
    autonumber
    participant B as SPA (rsvp page)
    participant F as InvitationTokenFilter (public chain)
    participant S as RsvpService (invitation)
    participant G as GuestLocks and GuestCommands
    participant ST as seating listeners
    participant N as OutboundEmails
    participant DB as PostgreSQL
    B->>F: PUT /api/v1/public/rsvp, Authorization Invitation token
    F->>F: rate limit (IP), decode base64url to 32 bytes, SHA-256
    F->>DB: resolve_invitation_token(hash) (definer, no context needed)
    alt no row or malformed
        F-->>B: 404 invalid-invitation (generic), failed-lookup bucket charged
    end
    F->>F: token bucket by hash, InvitationAuthentication(w, i, h, generation)
    F->>S: submit(principal, request)
    S->>DB: BEGIN, bindWedding(w) runs set_config inside the tx
    S->>DB: [L2] SELECT invitation FOR UPDATE, check not revoked and same generation
    S->>DB: rsvpWindow(w): PLANNING and not past deadline, else 409 rsvp-closed or 404
    S->>S: rsvp_version equals request, else 409 stale-rsvp
    S->>G: [L3] lockHouseholdForRsvp(h), members re-read
    S->>S: every guestId is a member, plus-ones at most allowance
    loop removed plus-ones, ascending id
        S->>G: [L4] removePlusOne, publishes GuestDeleted
        G->>DB: [L5] DELETE rsvp_response of that guest (invitation listener, order 1)
        G->>ST: [L7] DELETE seat_assignment of that guest (order 2)
    end
    S->>G: [L4] addPlusOne for new entries
    S->>DB: [L5] upsert rsvp_response rows, INSERT rsvp_submission (diff)
    S->>DB: UPDATE invitation rsvp_version + 1, last_responded_at
    S->>N: [L8] enqueue Coalesced RSVP_CONFIRMATION (if contact email, D-18)
    S->>DB: publish RsvpSubmitted (registry row), COMMIT
    Note over DB: deferred FKs checked at commit, including D-32 household FK
    S-->>B: 200 saved answers and new rsvpVersion
```

**The couple records an answer (D-125, V24).** `PUT /api/v1/weddings/{w}/invitations/{i}/rsvp` (`recordRsvp`) runs through the BFF chain, not the token filter: `WeddingAccess.require(w, EDITOR, WRITE)` binds the tenant from the membership and the wedding must be `PLANNING`; the invitation id is only looked up inside that wedding (another wedding's id is 404). `RsvpService.record` then builds a household principal from the invitation row and runs the same private save as `submit`: steps L2 → version → L3 → L4 → L5 → `rsvp_version + 1` → `RsvpSubmitted` are identical. Three steps differ: no deadline check (`rsvp-closed` never applies), no link-state check (a revoked or regenerated link doesn't matter; an anonymized household is 409 `conflict` `ANONYMIZED`), and no L8 confirmation email. The invitation's `last_responded_at` is set but `first_opened_at` isn't (nobody opened the link), and `rsvp_submission.recorded_by_user_id` holds the member. It always answers for the whole household: with personal links on, the changed adults' personal versions are bumped (CONCURRENCY §5a), as after a household-link save. `getRecordedRsvp` (EDITOR, READ) returns the same `RsvpPage` for the dialog. The history resolves `recordedBy` names through `wedding`'s `MemberNames` (current members only), so `invitation` reads no `identity` table.

### 6.5 Seat assignment (SEAT-4/5/7, D-15, D-29)

```mermaid
sequenceDiagram
    autonumber
    participant B as SPA
    participant S as AssignmentService (seating)
    participant GQ as GuestQueries and GuestLocks
    participant RQ as RsvpQueries
    participant DB as PostgreSQL
    B->>S: POST /weddings/w/seating/assignments (guestId g, tableId t)
    S->>DB: BEGIN, require(w, EDITOR, WRITE)
    S->>GQ: householdOf(g), unlocked read gives h
    S->>RQ: [L2] lockAttendanceForSeating(h, g): invitation FOR SHARE, then answer read
    alt not attending or no answer
        S-->>B: 409 guest-not-attending
    end
    S->>GQ: [L4] lockSeatRequirement(g): guest FOR SHARE
    alt household changed meanwhile
        S->>S: ConcurrentMoveDetected: the transaction re-runs (LLD §7.2; 3 attempts, then 503)
    end
    S->>DB: [L6] SELECT seating_table FOR NO KEY UPDATE
    opt the guest is an infant (D-111)
        S->>DB: seats of the household's non-infant members; none at t gives 409 infant-without-family
    end
    S->>DB: count takes_seat at t, reject if needs_seat and count + 1 > capacity (409 capacity-exceeded)
    S->>DB: [L7] INSERT seat_assignment (takes_seat = needs_seat)
    alt 23505 on (plan_id, guest_id)
        S-->>B: 409 guest-already-seated
    end
    S->>DB: COMMIT (deferred SEAT-6 FK checked here)
    S-->>B: 201
```
A move (`PUT …/assignments/{g}` with `tableId`, `fromTableId`) is the same up to L6 on the **destination**, then the conditional `UPDATE … WHERE table_id = :from` (0 rows → 409 `seat-changed`, CONC §4).

### 6.6 Guest move to another household (GST-8, D-27)

```mermaid
sequenceDiagram
    autonumber
    participant B as SPA
    participant S as GuestMoveService (guest)
    participant I as invitation listener
    participant E as EndOfTransaction
    participant DB as PostgreSQL
    B->>S: POST /weddings/w/guests/move (targetHouseholdId T, guests with id and version)
    S->>DB: BEGIN, require(w, EDITOR, WRITE)
    S->>DB: unlocked read of each guest's current household
    S->>I: publish GuestHouseholdChanged(T, moves) before any guest lock
    I->>DB: [L2] SELECT invitations of all source households and T ORDER BY id FOR UPDATE
    I->>DB: UPDATE each of them rsvp_version + 1
    I->>E: register end phase: move the moved guests' answers to T (D-100)
    S->>DB: [L3] SELECT T and every source household ORDER BY id FOR NO KEY UPDATE (T anonymized → 409)
    S->>DB: [L4] SELECT guests ORDER BY id FOR UPDATE
    S->>S: version and household match the request, else 409 stale-version
    S->>DB: D-83: which sources the move leaves with erased members only (under L3)
    S->>DB: UPDATE guest SET household_id = T, origin PLUS_ONE becomes MANUAL (JPA, version + 1)
    S->>I: HouseholdAnonymized per such source: revoke its link (L2 held), end phase cancels its email (L8)
    S->>DB: INSERT audit GUESTS_MOVED (ids, counts)
    E->>DB: flush, then [L5] UPDATE rsvp_response SET household_id = T WHERE guest_id IN moved
    S->>DB: COMMIT (D-32 FK satisfied: every answer row points at the guest's new household)
```
- Bumping both versions makes every open RSVP form of the affected households fail with `stale-rsvp` and reload.
- **D-100 (amends D-27, 2026-12-21): the answer moves with the guest.** The moved guests' `rsvp_response` rows are re-attached to the target household (and so to its invitation, the intra-module FK) in the end phase, after the move's L3/L4, instead of being deleted: attendance, meal, notes, `answered_at` and `submission_id` stay. No schema change: `submission_id` has no FK, so the source household's history (`rsvp_submission`) stays as is, and the target's link now shows the guest's answer on the public RSVP page. The lock order (L2 on every source and the target ascending, then L3, L4, end-phase L5) is the one D-27 already had. A guest without an answer still has none. The invitation's display state (`RESPONDED`) is the link's own activity and is not changed by a move.
- A seated guest keeps the seat, and with the answer kept nothing is flagged or unflagged (D-15 flags declines; a seated guest who had declined stays flagged). The guest list filter "seated + no answer" now shows only guests who never answered.
- **Seating page (D-100):** `getSeatingPlan` also returns the members without an answer of every household with an attending guest, so the unseated panel can show the household whole; they aren't placeable (SEAT-7).
- **D-83:** a source household the move leaves with erased members and no un-erased one is anonymized and its link revoked, as after an erasure or a deletion; one emptied of live members only stays usable.
- **A moved `PLUS_ONE` guest becomes `MANUAL` (D-38)** in the same `UPDATE`: the couple now manages it, so it never counts against the target household's allowance and can't be removed by that household's next RSVP.

### 6.7 Wedding deletion (WED-6, D-28)

```mermaid
sequenceDiagram
    autonumber
    participant B as SPA
    participant S as WeddingDeletionService (wedding)
    participant INV as invitation listener
    participant G as guest listener
    participant ST as seating listener
    participant N as OutboundEmails
    participant A as AuditLog
    participant DB as PostgreSQL
    B->>S: POST /weddings/w/deletion, body confirmName
    S->>DB: BEGIN, require(w, OWNER, DELETE intent bypasses archived check)
    S->>S: confirmName equals display name (case-sensitive, trimmed), else 400
    S->>DB: [L1] SELECT wedding FOR UPDATE
    S->>INV: WeddingDeleted (in-transaction), order 1
    INV->>DB: [L2] lock invitations by id, register end-phase deletion
    S->>G: order 2
    G->>DB: [L3, L4] lock households and guests by id, delete guest_tag, guests, households, tags, import batches
    S->>ST: order 3, registers end-phase deletion only
    S->>A: record WEDDING_DELETED (audit row has no FK and survives, D-20)
    Note over S,DB: end phase, before commit
    INV->>DB: [L5] delete answers and history, then invitations (order 1)
    ST->>DB: [L6, L7] delete plan, cascading tables and assignments (order 2)
    S->>N: [L8] cancelAll(w), delete the wedding's email rows (order 3)
    S->>DB: DELETE wedding, cascading meal options, members, member invites (order 3)
    S->>DB: COMMIT, every deferred FK satisfied
    S-->>B: 204
```
`AccessIntent.DELETE` (scope in §3.2) skips the archived-is-read-only rule, so an `ARCHIVED` or `CANCELLED` wedding can still be deleted (WED-6). Durable events still in flight for `w` find no rows and complete as no-ops (§4.1).

### 6.8 Account deletion (D-17, PRV-4): the three cases

`identity` is below `wedding`, so `wedding` orchestrates (HLD §5.3, added in this PR) and calls `identity.Accounts.deleteAccount` at the end. The endpoints live in `wedding`: `GET /api/v1/users/me/deletion-preview` and `POST /api/v1/users/me/deletion` (API.md §B1, §A16 item 5; body: the typed confirmation `DELETE`, plus the preview's `previewHash` so the user confirms exactly what they saw).

Classification, computed under the locks in step 3:

| Case | Condition | Action |
|---|---|---|
| **A. Own wedding with a co-owner** | `wedding.workspace_id` = the user's personal workspace, and another `OWNER` exists | **Transfer**: `workspace_id` := the personal workspace of the other owner with the earliest membership (`created_at`, then `user_id`); remove the user's membership; audit `WEDDING_TRANSFERRED` |
| **A′. Own workspace, not a member** | `wedding.workspace_id` = the user's personal workspace, but the user is no longer a member (a co-owner removed them). A `PLANNING`/`COMPLETED` wedding keeps ≥ 1 `OWNER` (CONC §12); an `ARCHIVED`/`CANCELLED` one may have none left (D-47) | **Transfer** as in A (no membership to remove); audit `WEDDING_TRANSFERRED`. **If no `OWNER` exists** (`co_owner_personal_workspace_id` returns NULL; only possible on a read-only wedding, so `DELETE` intent would pass anyway): **delete** as in case B, listed under the preview's `deletions` (D-17's warning), binding without `require` (§3.2). Found through `weddings_in_my_personal_workspace()`, since RLS hides the wedding from a non-member |
| **B. Own wedding without a co-owner** | in the user's workspace, the user is a member, no other `OWNER` | **Delete** through §6.7's deletion internals (`WeddingDeleted`), listed in the preview as lost. The account-deletion service calls them with the user's own role, **not** through `require(OWNER, DELETE)`: since D-47 the user can be a non-`OWNER` member of their own ownerless read-only wedding (demoted to `EDITOR`, then the last `OWNER` left), and `require(OWNER, …)` would return 403. The wedding is in the user's own workspace, so D-17 applies |
| **C. Other weddings** | the user is a member of a wedding in another workspace | **Remove the membership** with the last-owner check (CONC §12). If the user is the last `OWNER` of a `PLANNING`/`COMPLETED` wedding, the whole deletion is refused (**D-39**) with 409 `last-owner` naming the wedding; the preview shows it as a blocker so the user can promote someone first. **On an `ARCHIVED`/`CANCELLED` wedding (D-47)** the membership is removed even when the user is the last `OWNER` (no 409); the preview marks it `leavesWithoutOwner = true`, and the wedding stays with its workspace, read-only, until retention or the workspace owner's account deletion (case A′) |

```mermaid
sequenceDiagram
    autonumber
    participant B as SPA
    participant S as AccountDeletionService (wedding)
    participant WD as WeddingDeletionService
    participant ID as identity.Accounts
    participant DB as PostgreSQL
    participant K as Keycloak (after commit)
    B->>S: POST /users/me/deletion (confirmation, previewHash)
    S->>DB: BEGIN, app.user_id bound by the hook
    S->>DB: weddings_in_my_personal_workspace() and own memberships (ids only)
    S->>S: recompute preview, hash must equal previewHash, else 409 stale-version
    loop weddings ascending id
        S->>DB: bindWedding(x) runs set_config again, [L1] SELECT wedding FOR UPDATE
        alt case A or A-prime with an OWNER
            S->>DB: co_owner_personal_workspace_id(x, other owner) then UPDATE wedding workspace_id
            S->>DB: DELETE own wedding_member row if any, audit WEDDING_TRANSFERRED
        else case B, or A-prime without any OWNER (D-47)
            S->>WD: delete(x) (WeddingDeleted, cancelAll, audit WEDDING_DELETED)
        else case C
            S->>DB: count owners, last owner of a PLANNING or COMPLETED wedding means 409 last-owner (whole tx rolls back)
            S->>DB: DELETE own wedding_member row (also as last OWNER of a read-only wedding, D-47), audit MEMBER_REMOVED
        end
    end
    S->>ID: deleteAccount(user)
    ID->>DB: DELETE workspace_member, workspace, app_user, publish AccountDeleted, audit ACCOUNT_DELETED
    S->>DB: COMMIT (deferred XFKs on wedding.workspace_id and wedding_member.user_id pass)
    S->>S: invalidate the current session
    S-->>B: 204
    Note over ID,K: AccountDeleted consumer deletes the Keycloak user and any other sessions of the subject
```
- If the Keycloak deletion fails, the consumer is retried by the registry. Until then a fresh login would provision a new, empty profile (a new `app_user` row): accepted, and visible in the health metric for failed publications.
- Two DB functions are needed beyond TEN §4.3 (DB delta Δ3, §13). Both are `SECURITY DEFINER` functions in the `wedding` schema that **read `identity.workspace`**: a cross-module read inside a definer function, in the allowed DAG direction (`wedding → identity`), returning ids only. TEN §4.3 should say so when Δ3 is folded in.
  - `wedding.weddings_in_my_personal_workspace() RETURNS SETOF uuid`: ids of the weddings whose `workspace_id` is the personal workspace of `ctx_user_id()` (case A′ needs it, because RLS hides a wedding from a non-member).
  - `wedding.co_owner_personal_workspace_id(p_wedding_id uuid, p_user_id uuid) RETURNS uuid` replaces `identity.personal_workspace_id`. It returns `p_user_id`'s personal workspace id only when **`p_user_id` is an `OWNER` of `p_wedding_id`**, and **either** `ctx_user_id()` is a member of `p_wedding_id` **or** the wedding's `workspace_id` is `ctx_user_id()`'s personal workspace (case A′). Otherwise it returns NULL. That is the "restrict to co-owners of the caller" follow-up from the Phase 2 review.
  - The caller is identified only through `app.user_id`, so neither function can be pointed at another user's data.
- **Case A′ binds without `WeddingAccess.require`** (§3.2): the user isn't a member, so `bindWedding(x)` is called for a wedding id that passed no membership check. This is safe only because `x` comes from the caller-keyed definer function `weddings_in_my_personal_workspace()`, never from the request.
- **TEN test T14, extended** (folded into TEN §7 with Δ3, D-40), one account deletion per scenario:
  1. a shared own wedding → transferred to the co-owner's personal workspace (case A);
  2. an own-workspace wedding the user is no longer a member of → transferred (case A′);
  3. **two own weddings without a co-owner, deleted in the same account deletion** → both fully gone, the commit passes every deferred FK (exercises the per-wedding rebinding of the end phase, §7.4);
  4. a membership in another workspace → removed (case C);
  5. the user is the last `OWNER` of a `PLANNING`/`COMPLETED` wedding in another workspace → 409 `last-owner`, nothing changed;
  5a. **D-47:** the user is the last `OWNER` of a **cancelled** wedding in another workspace → the deletion succeeds and the membership is removed; the wedding stays, without an `OWNER`;
  5b. **D-47, case A′ without an `OWNER`:** the user was removed from a wedding in their own workspace, which was then cancelled and whose last `OWNER` left → the preview lists it under `deletions`, the account deletion deletes the wedding, and every deferred FK passes;
  5c. **D-47, case B with a non-`OWNER` user:** the workspace owner was demoted to `EDITOR` of their own wedding, which was then cancelled and whose last `OWNER` left → the preview lists it under `deletions`, the account deletion deletes it (no 403), and every deferred FK passes;
  6. afterwards the co-owner sees only their own data, and the user's workspace, memberships and profile are gone.
- **What the user is told** (preview and the 204 confirmation, PRV-4): "Your account and data are deleted. Your sign-in is removed shortly after; if you sign in again before that, you'll start with a new, empty account." This covers the window before the `AccountDeleted` consumer has deleted the Keycloak user.

### 6.9 Retention job (PRV-2, D-11/D-23, US-08)

```mermaid
sequenceDiagram
    autonumber
    participant J as RetentionJob (wedding, daily)
    participant DB as PostgreSQL
    participant R as Modulith registry
    participant G as guest consumer
    participant I as invitation consumer
    J->>DB: SELECT wedding.retention_due() (definer, fixed 12-month cutoff)
    loop each wedding id
        J->>DB: BEGIN bound to w
        J->>DB: UPDATE wedding SET retention_published_at = now() WHERE id = w AND retention_published_at IS NULL
        alt 1 row updated
            J->>R: publish WeddingRetentionDue(w)
        end
        J->>DB: COMMIT
    end
    R->>G: async, own transaction, bindWedding(w)
    G->>DB: anonymize households and guests WHERE anonymized_at IS NULL, delete import batches
    R->>I: async, own transaction, bindWedding(w)
    I->>DB: null dietary notes, delete submissions, null tokens WHERE anonymized_at IS NULL
    Note over G,I: a failure leaves the publication incomplete, resubmitted after 5 min (§4.4)
```
**After a restore (D-31):** the lifecycle and retention jobs also run once at application start (`ApplicationReadyEvent`), so starting the app in the restore runbook re-runs retention without a manual step. Replaying `GUEST_ERASED` entries from a readable old database stays a runbook step (OPERATIONS §2.3).

---

### 6.10 Personal RSVP links and per-person plus-ones (D-106, INV-10…13, RSVP-11…13)

**Switch.** `setPersonalLinks(w, invitationId, enabled)`: EDITOR+, planning (when turning on), L2 on the household's invitation; on → `personal_links = true`, nothing else (links are issued lazily); off → `DELETE … RETURNING id` of the household's personal links and, for each, `OutboundEmails.cancel` of its queued `INVITATION` email and its pending coalesced `RSVP_CONFIRMATION` (L8), as the move and deletion listeners do. Audited.

**Issue.** On the first reveal, send or regenerate of an eligible member, under the household's L2: a new 32-byte token, hashed and sealed with AAD = `wedding_id‖personal_id`, inserted with generation 1. Eligibility (switch on; the member is an un-erased `ADULT`, not a `PLUS_ONE`, of that household) comes from `GuestQueries.member` and is re-checked at every use.

**Send.** `send(w, key, invitationIds, guestIds)`: one idempotent execution (W2, L0). It resolves each person's household, locks the union of household invitations in ascending id (L2), then handles households as before and people as: move detected since the read → `ConcurrentMoveDetected` (retried); not eligible → skip `NOT_ELIGIBLE`; issue if needed; `lockForSend`; skip `REVOKED`/`LINK_UNREADABLE`/`NO_CONTACT_EMAIL` (the person's email)/`ALREADY_SENDING`; else `SENDING` and enqueue `inv:{personalId}:{requestId}` to the person's email (L8).

**Public page and save.** `resolve` tries the household hash, then the personal hash. A personal principal reads the household's invitation (L2 on save), then its personal row (live, same generation, switch on), then the person (eligible, still in the household; re-checked under L3 on save). The page and the save are scoped to `Members.of(household, self)`: the person plus the plus-ones whose `broughtBy` is the person. New plus-ones are attributed to the person; on the household link, a new plus-one may name a bringer (`broughtByGuestId`). Allowance: each bringer within their own allowance, the rest within the household pool. After the writes: personal save → `personal.rsvp_version + 1` and `invitation.recordMemberResponse` (`rsvp_version + 1`, `last_responded_at`); household save → as before plus `personal.bumpVersions(scopesChanged)` (CONCURRENCY §5a). `rsvp_submission.personal_guest_id` records the personal link. The confirmation goes to the person's own email, coalesced per personal link.

**Delivery outcome.** `EmailDispatched`/`EmailFailed`/`EmailCancelled` run their conditional update on both tables (at most one matches); `WeddingStatusChanged` away from `PLANNING` stops personal sends too (INV-7).

**Life with the guest** (`InvitationGuestListeners`, all under the producer's L2):

| Event | Personal link |
|---|---|
| `GuestDeleted` | deleted; its emails cancelled in the end phase |
| `GuestErased` | anonymized (token nulled, `anonymized_at`); emails cancelled |
| `GuestHouseholdChanged` | every personal version of the households involved + 1; the moved people's links move to the target if its switch is on, else are deleted (emails cancelled). Done in the immediate phase, so a source household anonymized by the move doesn't take the moved person's link with it |
| `HouseholdAnonymized` | all of the household's links anonymized; emails cancelled |
| `HouseholdDeleted` | deleted in the end phase before the invitation (cascade anyway); emails cancelled |
| `WeddingRetentionDue` | all anonymized (PRV-2) |

**Plus-ones and their bringer** (`guest`): deleting a bringer first runs `detachPlusOnes` (origin `MANUAL`, bringer cleared; as D-38); moving a bringer adds their plus-ones to the move as followers (locked and re-checked under L3, version-checked only when listed, `ConcurrentMoveDetected` on a mismatch) and they keep the attribution; a plus-one moved without its bringer becomes `MANUAL` (D-38); erasing a bringer keeps the attribution. `updateGuest` with a new `plusOneAllowance` takes L3 first and refuses to go below the plus-ones the guest brought (`ALLOWANCE_BELOW_PLUS_ONES`).

### 6.11 Guest relations and seating by them (D-116, GST-10…12, SEAT-29…32)

**Data** (`guest`, V19). Each guest has `side` (BRIDE, GROOM, BOTH), either a built-in `relation` (FAMILY, FRIENDS, WORK, OTHER) or a `relation_type_id` (the couple's own type, which carries a category from the same four), never both (`ck_guest_relation_one`, `MUTUALLY_EXCLUSIVE`), and `closeness` (IMMEDIATE, EXTENDED, ACQUAINTANCE). All are optional and independent of the household. `guest_link` is a symmetric pair stored once (`guest_a_id < guest_b_id`, `uq_guest_link_pair`), with an optional label; composite FKs keep both ends in the wedding and cascade on guest delete; erasure deletes the guest's links.

**Writes.** `RelationService` (EDITOR+): creating a relation type takes L1 (the wedding) for the 50-type cap; renaming is optimistic on the type's `version`; deleting a type locks its guests (L4, ascending) and gives them the type's category as their built-in relation in the same statement sequence as the delete (CONCURRENCY §7a). A guest's fields change with `updateGuest` (merge patch, L3/L4 as before). `bulkSetGuestRelations` locks the households of the listed guests in ascending id (L3), then the guests (L4), checks every version and erased state, and writes all or nothing. Links take L1 (for the 2,000-a-wedding cap), then `FOR KEY SHARE` on both guests in ascending id (L4 order) so neither is deleted before the insert.

**Seating reads** go through `GuestSeating`: each attending guest carries side, its relation category and type id, closeness, and the wedding's links. `SeatingModel.group()` is the key side+relation (a type groups by itself; BOTH is its own side).

**Rules in the helpers and the AI checker:**
- (a) **Grouping.** Affinity between two households = `LINK_WEIGHT` (100) per linked pair + `FAMILY_WEIGHT` (3) when both are family of the same side + `GROUP_WEIGHT` (2) when they share a group. `GroupPacking` (first-fit decreasing plus the merge step) and the checker's greedy pass both use it, so a link outweighs any group affinity but never a rule, capacity or household-together.
- (b) **Family near the couple.** `FamilyTables` ranks tables by the closest family seated there (immediate < extended < acquaintance < none); new tables from a group are placed with `FloorSpots.nearest` to the couple's table in rank order. Tables the couple placed keep their positions.
- (c) **Friends table.** `SeatingChecker.friendsTable`: a table created from a tag is one; otherwise a table of two or more households is a friends table when relations are set there and every household has a guest whose relation (or type category) is FRIENDS. Only when no guest at the table has a relation does the old shared-tag rule decide. A table of one household is never a friends table.
- (d) **Links** are soft: they change only the order of choices, never feasibility.

**AI prompt** (`SuggestionPrompt`): per guest the side/relation/closeness codes, relation types as `R1…` aliases with the couple's name as written, and links as pairs of guest aliases. Labels, names and ids never go out (`SuggestionPromptTest`).

## 7. Transactions and retries

### 7.1 Boundaries
- **One application-service method = one use case = one transaction.** `@Transactional` sits on internal app services and on durable listeners (through `@ApplicationModuleListener`). Controllers carry none. In-transaction listeners and module API implementations join the caller's transaction; the lock and write APIs (`GuestLocks`, `GuestCommands`, `RsvpQueries.lockAttendanceForSeating`, `OutboundEmails`, `AuditLog`, `IdempotentExecutor`) declare `Propagation.MANDATORY`, so a missing transaction is a loud error instead of an autocommit statement whose locks vanish at once.
- Read-only use cases use `@Transactional(readOnly = true)`, except the two audited reads (GST-7 export, INV-5 reveal), which are read-write (HLD §4.2).
- No `REQUIRES_NEW` in business code. The email worker's phases are separate top-level transactions (§7.5).
- Isolation: READ COMMITTED everywhere (CONC §0.1), except the read-only `REPEATABLE READ` dashboard read (§3.8, D-94).

### 7.2 Retry (CONC §0.3)

Spring Framework 7 has built-in `@Retryable` (`org.springframework.resilience.annotation`), enabled with `@EnableResilientMethods`; **"retry advice is always applied outside `@Transactional`"**, so each attempt is a fresh transaction [src: Spring Framework reference, "Resilience Features", https://docs.spring.io/spring-framework/reference/core/resilience.html, 2026-12-16]. No `spring-retry` dependency is needed.

```java
@Target(METHOD) @Retention(RUNTIME)
@Retryable(predicate = TransientDbErrorPredicate.class, maxRetries = 2, delay = 10, multiplier = 5,
           jitter = 5, maxDelay = 200)                       // ≈ 10 ms, 50 ms: 3 attempts in total
public @interface RetryOnTransientDbError { }

/** MethodRetryPredicate: walks the cause chain for an SQLException's SQLSTATE, or a ConcurrentMoveDetected in the chain. */
final class TransientDbErrorPredicate implements MethodRetryPredicate {
    // retry: 40P01 deadlock_detected, 40001 serialization_failure, ConcurrentMoveDetected
    // never: 55P03 lock_not_available, 57014 query_canceled, 23xxx, 42501, DomainProblem
}

/** platform.tx. Thrown by a service whose re-checked row lock (e.g. guest L4 with
 *  `household_id = :h`, CONC §7) matched 0 rows although the row still exists, because a
 *  concurrent move committed in between. Not a DomainProblem: it never reaches the client
 *  while attempts remain. Unchecked, carries no ids or PII. */
public final class ConcurrentMoveDetected extends RuntimeException { }
```
- Applied to every write use case of CONC §1–§16 and §6 here. Not applied to durable listeners (the registry retries) or to the email worker (its own backoff).
- **`55P03` is not retried on the server (D-36, amends CONC §0.3).** It already means a 5-second lock wait; a server-side retry would turn a 5 s failure into 10 s+ for a user-facing request whose budget is 300 ms. It maps to 503 `temporarily-unavailable` with `Retry-After: 1`, and the SPA's mutation handler retries once. `40P01` and `40001` are still retried on the server.
- Safe because nothing leaves the process before commit (emails are queued, events and audit are in the transaction).
- **`ConcurrentMoveDetected` (Phase 4, PR #11 review)** is the one non-SQLSTATE retry signal. Guest deletion (single and bulk, CONC §7) throws it when its `… AND household_id = :h FOR UPDATE` matches 0 rows but the guest still exists in another household: the attempt rolls back and the next one re-reads `household_id` and locks again in order. Re-locking inside the same transaction is not allowed, because it would take a second L3 after L4. When the 3 attempts are used up, it maps to 503 `temporarily-unavailable` (§10), like an exhausted `40P01`. It doesn't change D-36: `55P03`/`57014` are still never retried on the server.
- A `RetryListener` counts retries per SQLSTATE (`db.retries{cause="sqlstate", sqlstate}`), and `ConcurrentMoveDetected` under its own label (`db.retries{cause="concurrent-move", sqlstate="none"}`); every `db.retries` meter carries the same tag keys, as Micrometer's Prometheus registry requires, which the concurrency tests read to assert "no `40P01`" and to see the move re-runs separately (CONC §0.4).
- Deferred-FK and unique violations raised at **commit** surface from the transaction interceptor, which is inside the retry advice, so they are classified the same way (by SQLSTATE in the cause chain, whatever the wrapper type).

### 7.3 Optimistic versions (CONC §10)
`VersionCheck.require(long expected, long actual)` → `DomainProblem(STALE_VERSION, …, {"currentVersion": actual})` is called right after loading, before any change. Hibernate's own `OptimisticLockException` at flush (a race after loading) maps to the same Problem. An ArchUnit rule requires every `Update*Request`/`Patch*Request` record to have a `long version` component (ADR-005 risk).

### 7.4 End-of-transaction phase

```java
public interface EndOfTransaction {
    /** Runs action after the producer's work, before commit, sorted by (order, registration sequence).
     *  Captures TenantContext.wedding() at registration and rebinds it before the action runs.
     *  Requires an active transaction. Exceptions roll the transaction back. */
    void run(int order, Runnable action);
}
```
- **Mechanism:** one `TransactionSynchronization` per transaction. Its `beforeCommit` first calls `EntityManager.flush()` (so pending JPA writes of the producer have taken their row locks), then runs the registered actions. Spring triggers `beforeCommit` before the transaction manager's commit, and an exception there rolls back. Used only by the in-transaction listeners marked "End phase" in §4.2.
- **Tenant per action:** `run` stores `(order, seq, TenantContext.wedding(), action)`. Before each action, if its wedding differs from the one currently bound, the phase calls `bindWedding(itsWedding)` (which runs `set_config(…, true)`, §8.2). After the last action it rebinds the wedding that was bound when the phase started. This makes a transaction that touches several weddings correct under RLS: account deletion (§6.8) with two or more case-B weddings registers each wedding's end-phase deletions under its own id. Without the capture, every action would run under the last wedding bound in the loop, delete 0 rows of the others, and fail the deferred FKs at commit. Test: T14 scenario 3 and §8.3.
- **Ordering across weddings:** actions are sorted by `order` first, so two weddings' L5 deletions run before either's L6/L7 ones, and within each wedding the levels still go only downward (CONC §0.2). Across weddings they do go back up (wedding B's L1–L4 locks are taken in the loop before wedding A's end-phase L5 deletions run). That is still deadlock-free because every L1–L8 lock is scoped to one wedding (L0 request keys are taken first, and account deletion's `identity` rows are deleted last, after every wedding's L1), and the only transaction that locks rows of several weddings (account deletion, §6.8) takes each wedding's L1 lock (`FOR UPDATE`) first, before any other lock of that wedding, in ascending wedding id. A single-wedding transaction only ever waits inside its own wedding, so it can't close a cycle through another wedding; two multi-wedding transactions meet first at the L1 lock of the lowest wedding they share, and the later one waits there holding only locks of lower-id weddings.
- **Why not `@TransactionalEventListener(phase = BEFORE_COMMIT)`:** Spring Modulith's registry records every `@TransactionalEventListener` by default [src: Modulith "Events"], so each in-transaction event would get a registry row that means nothing; a listener can't take its upward locks at publish time *and* write at commit with one annotation; and phase listeners can't be ordered with the producer's own end-phase actions (wedding's `cancelAll` must run after the listeners'). The explicit API keeps both halves in one listener method, visible in code review.

### 7.5 Email worker transactions
1. **Claim** (autocommit statement): `claim_due_emails(limit, lease)`; the definer function crosses weddings by design (TEN §4.3).
2. **Render** per message, transaction bound to its wedding: `EmailContentProvider.render`. `Cancel` → `status = CANCELLED`, attempt row `CANCELLED`, commit. The rendered body stays in memory.
3. **Send** outside any transaction, throttled by `DailyQuota` (which counts `SENT` attempts only, V5). Right before it, a short transaction bound to the wedding re-checks the claim with a guarded update that also extends the lease (`status = 'SENDING' AND attempts = :attempt AND claimed_until > now()`); if the claim is gone, the message is skipped. Throttling comes after this check, so only real sends are spaced. **Rejected credentials pause the worker:** the pass stops; the affected message and the rest of the batch go back to `PENDING` with `attempts - 1` and no lease (`releaseClaim`, guarded like every worker write), with no attempt row, event or quota use; one ERROR log (no credentials or PII); and passes are skipped for `weddingflow.notification.credentials-pause` (default 5 min). The pause is in-process, so each instance pauses on its own (single-instance demo, ADR-006). Step 2 likewise only renders a row whose lease hasn't expired. A pass over a batch can outlive the claim-time lease, and this keeps a row another instance has re-claimed from going out twice (#30 review follow-up).
4. **Record** per message, transaction bound to its wedding: insert `email_attempt`, update status (`SENT` / `PENDING` with backoff / `FAILED`), publish `EmailDispatched` or `EmailFailed` **in the same transaction**. If the row is gone (`cancelAll`), do nothing.
5. **Reap** (one transaction, no wedding context): `reap_dead_emails()` returns `(id, wedding_id, kind, content_ref, request_ref)` and the worker publishes one `EmailFailed(permanent = true, MAX_ATTEMPTS)` per row **in the same transaction**, so a crash can't leave a reaped message without its event (Phase 2 review follow-up). The registry table has no RLS, so publishing for several weddings in one transaction is fine. The richer return columns are DB delta Δ1 (§13).

---

## 8. RLS context hook (HLD §8, §13; TEN §6)

### 8.1 Decision: a custom `HibernateJpaDialect`, plus binding inside an open transaction

```java
public final class TenantAwareJpaDialect extends HibernateJpaDialect {
    @Override
    public Object beginTransaction(EntityManager em, TransactionDefinition def)
            throws PersistenceException, SQLException, TransactionException {
        Object data = super.beginTransaction(em, def);        // connection acquired, autocommit off
        em.unwrap(Session.class).doWork(conn -> TenantSql.apply(conn, tenant.user(), tenant.wedding()));
        return data;
    }
}
// TenantSql.apply: SELECT set_config('app.user_id', ?, true), set_config('app.wedding_id', ?, true)
//                  with '' for an absent value (TEN §6.1)
```
- `HibernateJpaDialect.beginTransaction(EntityManager, TransactionDefinition)` exists in Spring Framework 7.1, compatible with Hibernate ORM 7.0–7.4 [src: Javadoc, https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/orm/jpa/vendor/HibernateJpaDialect.html, 2026-12-16]. `JpaTransactionManager` takes its dialect from the `EntityManagerFactory` info, so the dialect is installed through a `HibernateJpaVendorAdapter` subclass bean overriding `getJpaDialect()` (Boot backs off its own adapter when one is defined; spike S1 confirms nothing else in Boot's JPA auto-configuration is lost).
- The `set_config` runs after `setAutoCommit(false)`, so the driver sends `BEGIN` first and the setting is transaction-local. `JdbcClient` statements in the same transaction use the same connection (TEN §6.3).
- **Rejected:** a `DataSource` proxy that sets the context on `getConnection()` (runs before `BEGIN` in autocommit, so `is_local = true` is lost at once; with `false` it would leak across pool borrowers); `SET LOCAL` in an aspect around `@Transactional` (can't bind parameters, and aspect ordering vs the transaction interceptor is fragile); Hibernate `StatementInspector` (rewrites SQL strings, no parameters).

### 8.2 Binding inside an open transaction

`DefaultTenantContext.bindWedding(w)`:
1. sets the `ThreadLocal` value;
2. if `TransactionSynchronizationManager.isActualTransactionActive()`:
   - if another wedding is already bound in this transaction, first `EntityManager.flush()`, so pending JPA writes of the previous wedding are written under **its** context (RLS would otherwise hide those rows from the flush);
   - runs `select set_config('app.wedding_id', :w, true)` through `JdbcClient` immediately (same connection);
   - on the **first** bind of the transaction only, registers **one** `afterCompletion` synchronization that restores the `ThreadLocal` value captured at that first bind. Later binds in the same transaction register nothing, so the original value is restored however often the transaction rebinds (account deletion, the end phase), and nothing leaks to a reused executor or scheduler thread.

This covers the three "learned mid-transaction" cases (TEN §6.2: provisioning's `app.user_id`, the public RSVP's wedding from the token, wedding creation's new id), `@ApplicationModuleListener` consumers (their `REQUIRES_NEW` transaction is opened by the proxy **before** the method body can bind), and account deletion's per-wedding rebinding.

`bindUser` works the same way for `app.user_id`. The request filter binds the user (from the session's `WF_USER_ID`) before the controller runs and clears it in `finally`. `callAs(w, work)` (jobs) binds, runs `work` (which opens its own transaction, so the begin hook applies), and restores the previous value. *(Slice 7.6: called inside an open transaction, as the `@ApplicationModuleListener` consumers do, it also runs `set_config('app.wedding_id', w, true)` at once, flushing pending JPA writes first when another wedding was bound, then flushes and sets the previous value back after `work`. Before 7.6 it only set the thread-local, which made those listeners see no rows once RLS was on.)*

**Rule: inside a transaction, `callAs` returns ids or DTOs, never managed entities.** After the restore, the rest of the transaction runs under the previous wedding's `app.wedding_id`. A lazy association of an entity loaded inside `work`, initialized after `callAs` returns, would run its query under that previous context and, with RLS, silently load 0 rows instead of failing. Map to an id or DTO inside `work`; load again under the right binding if an entity is needed later. (Docs-only rule: a static guard can't see what a lambda returns, so this is enforced in review.)

`ThreadLocal` and not `ScopedValue`: binding must happen in the middle of a method (after the token lookup), which a lexically scoped value can't express. Virtual threads (ADR-002) are fine with `ThreadLocal` here because the value is small and always cleared.

### 8.3 Tests (in addition to TEN T8, T10)
- A transaction started with no context, then `bindWedding` → `current_setting('app.wedding_id')` is set for the rest of that transaction and empty in the next one on the same pooled connection.
- An `@ApplicationModuleListener` for wedding A writes rows that carry A and sees none of B (T10).
- A `REQUIRES_NEW` test-only transaction inside a bound request sees the same context.
- One transaction binds A, then B, then registers end-phase actions under each: each action's SQL sees only its own wedding's rows, pending JPA writes of A are flushed before the switch to B, and after completion the thread's `TenantContext.wedding()` is the value from before the transaction (T14 scenario 3 is the end-to-end version).

---

## 9. Spring Security configuration (ADR-004, HLD §7, D-22, D-24)

### 9.1 Filter chains

| Order | Chain | `securityMatcher` | Key settings |
|---|---|---|---|
| 1 | **Public RSVP** | `/api/v1/public/**` | `sessionManagement(STATELESS)`; `securityContext(c -> c.securityContextRepository(new RequestAttributeSecurityContextRepository()))`, so the session is never read or written; `requestCache(NullRequestCache)`; CSRF off; `PublicRateLimitFilter` then `InvitationTokenFilter` before `AnonymousAuthenticationFilter`; every request requires an `InvitationAuthentication`; failures → 404 `invalid-invitation` Problem (never 401, RSVP-7) |
| — | (Bearer, Phase 11) | `Authorization: Bearer` | Not registered in the MVP (HLD §7.5) |
| 2 | **BFF** | everything else | `oauth2Login`, `oidcLogout(backChannel)`, `logout`, CSRF `spa()` with the cookie `__Host-XSRF-TOKEN` (D-45), `__Host-SESSION` via Spring Session JDBC, XHR entry point = 401 Problem |

BFF chain, as a configuration sketch:
```java
http.securityMatcher("/**")
    .authorizeHttpRequests(a -> a
        .requestMatchers("/oauth2/authorization/**", "/login/oauth2/code/**",
                         "/logout/connect/back-channel/**").permitAll()
        .requestMatchers("/api/v1/**").authenticated()
        .anyRequest().denyAll())                        // the SPA is served by Caddy, not by the app
    .oauth2Login(o -> o
        .authorizedClientRepository(new NoOpAuthorizedClientRepository())   // tokens never stored
        .successHandler(loginSuccessHandler))                                // §6.1
    .oidcLogout(o -> o.backChannel(b -> b.logoutHandler(sessionDeletingBackChannelHandler)))
    .logout(l -> l.logoutUrl("/logout")                                       // POST + CSRF
        .logoutSuccessHandler(oidcClientInitiatedLogoutSuccessHandler))      // RP-initiated, id_token_hint
    .csrf(c -> c.spa()
        .csrfTokenRepository(hostPrefixedCookieRepository)              // __Host-XSRF-TOKEN, D-45
        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())) // slice 7.1, see below
    .sessionManagement(s -> s.sessionFixation(f -> f.changeSessionId()))
    .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(
        problemEntryPoint(401), PathPatternRequestMatcher.withDefaults().matcher("/api/**")))
    .addFilterAfter(absoluteSessionLifetimeFilter, SecurityContextHolderFilter.class)
    .addFilterAfter(tenantUserFilter, AuthorizationFilter.class);
```

Decisions behind it:
- **CSRF (as built, D-62):** `csrf.spa()` (Spring Security's documented SPA configuration [src: Spring Security reference, "CSRF", https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html, 2026-12-16]) with two changes. The cookie repository is customised to **`__Host-XSRF-TOKEN` (D-45)**: `Secure`, `Path=/`, no `Domain`, so a sibling subdomain can't plant a token; the header stays `X-XSRF-TOKEN` (API.md §A10). The request handler is the plain `CsrfTokenRequestAttributeHandler`: `spa()`'s own handler compares the header plain but a `_csrf` form field as an XOR-masked value, and the logout form (a top-level POST, API.md §A10) carries the cookie value as is. Both are now compared plain, in constant time, with the cookie (ADR-004 §4 amendment). Masking defends against BREACH, which needs the token reflected in a compressed body; this token is only ever in `Set-Cookie`. A masked form value would mean copying Spring's private encoding into the SPA. A `CsrfCookieFilter` after `CsrfFilter` loads the deferred token on every response, so the cookie rotated at login and logout is re-issued at once. Spike S10 passes (§12).
- **No persisted refresh or access token:** a no-op `OAuth2AuthorizedClientRepository` (`save` and `remove` do nothing, `load` returns `null`). The app never calls downstream APIs with the user's token (ADR-004 §2). The session keeps only the `SecurityContext` with the `OidcUser`, whose ID token is needed for `id_token_hint` and whose `sid` claim is needed for back-channel logout. Spike S6 confirms that `oauth2Login` works with it and that `spring_session_attributes` then contains no `OAuth2AuthorizedClient`.
- **Principal name = `sub`** (`user-name-attribute: sub`), so Spring Session's principal-name index (`spring_session.principal_name`) holds the Keycloak subject. Back-channel logout and account deletion use it.
- **Absolute lifetime (D-24: 7 days)**: Spring Session has only an idle timeout (24 h via `maxInactiveInterval`). `AbsoluteSessionLifetimeFilter` compares `WF_AUTH_TIME` (set at login) with the clock and invalidates the session after 7 days → 401.
- **Cookie:** `DefaultCookieSerializer` with name `__Host-SESSION`, `Secure`, `HttpOnly`, `SameSite=Lax`, path `/`, no domain.
- **Login rate limit** (HLD §9.2) applies to `/oauth2/authorization/**` and `/login/oauth2/code/**` through the same in-house bucket component as the public chain (§9.3). Bucket4j would be a new dependency; an in-memory token bucket of about 50 lines covers one instance.

### 9.2 Back-channel logout with JDBC sessions (D-24)

What the docs say [src: Spring Security reference, "OIDC Logout", https://docs.spring.io/spring-security/reference/servlet/oauth2/login/logout.html, and the `BackChannelLogoutConfigurer` Javadoc, 2026-12-16]:
- `oidcLogout(o -> o.backChannel(…))` exposes `/logout/connect/back-channel/{registrationId}`; the logout token is validated (signature, claims, `aud`); with `sid` only that session ends, with only `sub` all of the user's sessions for the client end.
- By default the provider-session ↔ client-session links are kept **in memory**; a clustered or persistent setup needs a custom `OidcSessionRegistry`.
- The default per-session action **POSTs the session cookie back to the app** (`/logout` or, with `logoutHandler(new OidcBackChannelLogoutHandler())`, the back-channel URL) and assumes the cookie name `JSESSIONID` unless `setSessionCookieName` is called. `logoutHandler(LogoutHandler)` exists since 6.4.

Why the default isn't used: the internal POST would have to carry `__Host-SESSION` (a `Secure` cookie) over the container-internal HTTP hop, Spring Session encodes the cookie value in base64, and the in-memory registry loses every link on restart, while JDBC sessions survive restarts. So:

**Design:** no registry storage, and a session-deleting handler.
- `OidcSessionRegistry`: `SpringSessionOidcSessionRegistry`, where `saveSessionInformation` does nothing (the link is derivable) and `removeSessionInformation(OidcLogoutToken)` returns the matching sessions: `sessionRepository.findByPrincipalName(token.getSubject())` (supported by the JDBC repository [src: Spring Session reference, "API", https://docs.spring.io/spring-session/reference/api.html, 2026-12-16]), filtered by the ID token's `sid` claim in each session's `SecurityContext` when the logout token has a `sid`.
- `LogoutHandler`: `SessionDeletingBackChannelLogoutHandler` calls `sessionRepository.deleteById(id)` for each session the registry returns. No internal HTTP call, no cookie handling, nothing lost on restart, and no new table.
- Keycloak client `weddingflow-bff`: back-channel logout URL `https://app.<domain>/logout/connect/back-channel/keycloak`, "session required" on (so logout tokens carry `sid`). Realm settings are Phase 4.
- **Spike S7 (go/no-go for D-24):** (1) Keycloak admin "sign out" of a user deletes that user's `spring_session` rows and the next XHR gets 401; (2) ending one Keycloak session with two app sessions in two browsers ends only the matching one (`sid`); (3) the handler is invoked once per logout token, not once per session (the Javadoc wording "per-session logout" is ambiguous); (4) works after an app restart; (5) the back-channel endpoint needs no CSRF token. If (1)–(4) can't be met, ADR-004's fallback applies: shorter absolute lifetime, back to the owner.
- **Logout-token validation (Spring Security 7.2, verified in slice 7.1):** signature against the realm JWKS; `typ` `JWT` or `logout+jwt`; `exp`/`nbf`; `iss` equal to the registration's issuer; `aud` containing the client id; `iat` and `jti` present; the `events` claim holding the back-channel event; `sub` or `sid` present; no `nonce`. Any failure → 400, no session touched (`BffLoginFlowIT` covers a foreign signature, a wrong `iss`, a missing `iss`, a wrong `aud`, a missing `events` claim, `events` as a string and a present `nonce`). Spring Security 7.2.0 answers a token with **malformed claims** (e.g. missing `events` or `iss`, or `events` not an object) with 500, not 400: claim accessors such as `LogoutTokenClaimAccessor.getEvents()` assert instead of returning `null`, and the wrapped exception is rethrown. `BackChannelLogoutErrorFilter` maps exactly that shape (an `IllegalArgumentException` cause, on the back-channel path only) to 400 `invalid_request`; no session was ended either way. Remove it when Spring fixes the accessor. **`jti` replay is not tracked** (Spring keeps no replay cache): replaying a captured token before its `exp` can only end sessions that the same token was already allowed to end, so this is accepted.

### 9.3 Public chain: `Authorization: Invitation` (D-22)

`InvitationTokenFilter`:
1. Header must match `^Invitation ([A-Za-z0-9_-]{43})$`; base64url-decode to exactly 32 bytes; otherwise → generic 404 without a DB lookup (DBD §4.4).
2. `resolve_invitation_token(sha256(bytes))`; no row → generic 404, and the IP's failed-lookup bucket is charged.
3. Charge the per-token bucket (keyed by the hash); exceeded → 429 `rate-limited` with `Retry-After`.
4. `SecurityContext` (request attribute only) gets `InvitationAuthentication(InvitationPrincipal(weddingId, invitationId, householdId, tokenGeneration))`. The token bytes are dropped; `InvitationPrincipal.toString()` prints ids only.

*As built (slice 7.5):* the public chain is declared in `invitation.internal.publicweb` (`PublicRsvpSecurityConfiguration`, order 1), so `identity` doesn't depend on `invitation`; both chains share `platform.web.ApiSecurityHeaders`. Rate limiting and the token check are one filter (`InvitationTokenFilter`, API.md §B7 "Built"), with the buckets in `platform.ratelimit` (named interface `platform::ratelimit`). The guest side is `GuestRsvp` (household read, L3 lock, plus-one add/update/remove).

`RsvpService` then binds the wedding (`bindWedding` inside its transaction) and re-checks revocation and generation under L2 (CONC §5 step 2). Spike S8: with STATELESS and the request-attribute repository, no `spring_session` row is read or written for `/api/v1/public/**`, even when the browser sends `__Host-SESSION` (Spring Session's `SessionRepositoryFilter` runs before Spring Security, but loads lazily).

### 9.4 Things deliberately absent
- No `@EnableMethodSecurity` role annotations: authorization is per wedding, decided by `WeddingAccess.require` inside the transaction (a method annotation can't see the wedding role without a second query).
- No CORS configuration (same origin).
- No remember-me.

---

## 10. Error handling: exception → Problem type

All responses are `application/problem+json` (ADR-005 §3) with `type = https://<app-domain>/problems/<slug>`, `title`, `status`, `detail` (safe text), `instance` (path), plus `code`, `errors[]` and `traceId` extensions. `ProblemDetailsAdvice` (`@RestControllerAdvice`) and the two security entry points produce them. Stack traces, SQL, constraint names and ids from other weddings never appear.

| Source | Condition | Problem `slug` | Status | Notes |
|---|---|---|---|---|
| `DomainProblem` | any | its `ProblemType` | its status | Domain rules, e.g. `capacity-exceeded`, `guest-not-attending`, `seat-changed`, `capacity-below-assigned`, `stale-rsvp`, `rsvp-closed`, `last-owner`, `import-not-committable`, `wedding-archived`; added in Phase 4: `wedding-not-planning`, `invitation-revoked`, and `conflict` with a `code` for other state rules (`ALLOWANCE_BELOW_PLUS_ONES`, `ANONYMIZED`) ([PROBLEM_TYPES](../api/PROBLEM_TYPES.md)) |
| `WeddingAccess` | not a member / role too low | `not-found` / `forbidden` | 404 / 403 | IAM-5 |
| `MethodArgumentTypeMismatchException` (malformed path variable, e.g. a non-UUID id), `NoResourceFoundException` (no handler) | | `not-found` | 404 | Added in Phase 4 (PROBLEM_TYPES §4) |
| `InvitationTokenFilter` | unknown, malformed, revoked, expired token | `invalid-invitation` | 404 | identical body for every cause (RSVP-7) |
| Invite acceptance | any failure incl. email mismatch (D-26) | `invalid-invite` *new* | 404 | identical body |
| `MethodArgumentNotValidException`, `HandlerMethodValidationException`, `HttpMessageNotReadableException`, missing header | | `validation-failed` | 400 | `errors[]` with JSON pointers; missing `Idempotency-Key` → `errors[].code = IDEMPOTENCY_KEY_REQUIRED` (the top-level `code` stays `VALIDATION_FAILED`, PROBLEM_TYPES §1) (D-33) |
| `MaxUploadSizeExceededException` | CSV > 1 MB | `payload-too-large` *new* | 413 | GST-5 |
| `ObjectOptimisticLockingFailureException` / `OptimisticLockException` | flush-time version race | `stale-version` | 409 | `currentVersion` when known |
| SQLSTATE `23505` | by constraint name: `uq_seat_assignment_plan_guest` → `guest-already-seated`; the `(wedding_id, lower(name))` indexes and `seating_table`'s D-46 index `(wedding_id, plan_id, lower(name))` → `name-taken` *new*; `member_invite` pending index → `invite-pending` *new*; anything else | as listed; else `conflict` | 409 | A `ConstraintProblemMap` in each module registers its own constraint names; unknown names are logged as bugs |
| SQLSTATE `23503` | deferred FK at commit | `not-found` (public path: `stale-rsvp`) | 404 / 409 | CONC §0.3 |
| SQLSTATE `23514` | CHECK missed by validation | `validation-failed` | 400 | logged at ERROR as a bug |
| SQLSTATE `42501` | RLS `WITH CHECK` / missing privilege | `not-found` | 404 | security log event |
| SQLSTATE `40P01`, `40001`; `ConcurrentMoveDetected` (§7.2) | after the retries | `temporarily-unavailable` *new* | 503 | `Retry-After: 1` |
| SQLSTATE `55P03`, `57014` | lock or statement timeout | `temporarily-unavailable` | 503 | `Retry-After: 1` |
| `IdempotentExecutor` | key reused by another user or body | `idempotency-key-reused` *new* | 422 | |
| Rate limiter | bucket empty | `rate-limited` | 429 | `Retry-After` |
| `AuthenticationException` (BFF chain, `/api/**`) | | `unauthenticated` *new* | 401 | never a 302 for XHR |
| `AccessDeniedException` | CSRF failure | `forbidden` | 403 | code `CSRF` |
| anything else | | `internal-error` *new* | 500 | `traceId` only; full detail in the log (no PII) |

The SQLSTATE rows use `SqlStates.sqlState(ex)` on the cause chain, so they work whatever the wrapper (`DataIntegrityViolationException`, Hibernate `ConstraintViolationException`, `JpaSystemException` at commit). *New* types extend the Phase 4 catalog together with CONC §0.3's list.

---

## 11. Package layout and enforced rules

### 11.1 Layout

```
com.weddingflow
├── WeddingFlowApplication                    @Modulithic(sharedModules = {"shared", "platform"})
├── shared/                                   ids, WeddingContext, TenantContext, ProblemType, Page
├── platform/                                 (shared module)
│   ├── tenancy/   TenantAwareJpaDialect, DefaultTenantContext, TenancyConfiguration (TenantUserFilter: identity's ProvisioningFilter, slice 7.1)
│   ├── tx/        @NamedInterface("tx"): RetryOnTransientDbError, TransientDbErrorPredicate, ConcurrentMoveDetected, EndOfTransaction, SqlStates
│   ├── idempotency/ IdempotentExecutor
│   ├── web/       @NamedInterface("web"): ProblemDetailsAdvice, Problems, ProblemResponseWriter, @ProblemTypes, TraceIdFilter, ConstraintProblemMap, RateLimiter
│   ├── openapi/   OpenApiConfiguration (springdoc customisation, internal)
│   ├── crypto/    TokenCodec (SHA-256, AES-GCM, key ring from WF_TOKEN_KEYS)
│   └── events/    EventPublicationHousekeeping, health indicators
├── identity/                                  CurrentUser, Workspaces, Accounts, AccountDeleted, …
│   └── internal/{domain,persistence,app,security,keycloak,listeners}
├── wedding/                                   WeddingAccess, WeddingQueries, events
│   └── internal/{domain,persistence,app,web,jobs,email,listeners}
├── guest/                                     GuestQueries, GuestLocks, GuestCommands, GuestFacetProvider, events
│   └── internal/{domain,persistence,app,web,jobs,importing,listeners}
├── invitation/                                InvitationQueries, RsvpQueries, RsvpSubmitted
│   └── internal/{token,delivery,response}/{app,persistence} + internal/{web,publicweb,email,facet,listeners}
├── seating/                                   SeatingQueries
│   └── internal/{domain,persistence,app,web,facet,listeners}
├── notification/                              OutboundEmails, EmailContentProvider, EmailRequest, events
│   └── internal/{app (OutboundEmails impl, worker transactions), persistence (queue SQL), transport, jobs}
├── audit/                                     AuditLog, AuditEntry, AuditAction
│   └── internal/{app,persistence}
└── dashboard/
    └── internal/{app,web}
```
Spring Modulith treats a module's base package as its API and every sub-package as internal unless it is a `@NamedInterface`. Business modules need no named interfaces; the explicit `internal` segment makes the rule visible in imports. **Correction (slice 7.1):** `platform`'s sub-packages are internal too, even though `platform` is a shared module, so the sub-packages other modules use are named interfaces: `platform.web` (`@NamedInterface("web")`) and `platform.tx` (`@NamedInterface("tx")`), and a module that uses one declares it, for example `allowedDependencies = {"audit", "shared", "platform", "platform :: web"}` for `identity`. Verified: without `"platform :: web"` Modulith `verify()` fails with "depends on named interface(s) 'platform :: web'". Each later platform sub-package used by a module (`idempotency`, `crypto`, …) gets the same treatment; `ModularityTest` checks that the module part of every such entry is an HLD §5.1 arrow.

Package roles used by the rules below (any depth under `internal`): `..app..` = application services **and** the implementations of the module's API interfaces (incl. the `MANDATORY` ones of §7.1) and the email worker's transactions; `..persistence..` = repositories and every `JdbcClient` statement; `..listeners..` = in-transaction and durable event listeners; `..web..`/`..publicweb..` = controllers; `..jobs..` = `@Scheduled` triggers that only call `..app..`.

### 11.2 Rules

| # | Rule | Tool |
|---|---|---|
| R1 | No cycles; no access to another module's internal packages; only the DAG of HLD §5.1 | `ApplicationModules.of(WeddingFlowApplication.class).verify()` |
| R2 | Allowed dependencies per module, declared with `@ApplicationModule(allowedDependencies = …)` in each `package-info.java` (e.g. `guest`: `wedding`, `audit`; `identity`: `audit`, see HLD §5.1) | Modulith verify |
| R3 | No `@Entity`, `@Embeddable` or `Repository` type in a module's base (API) package | ArchUnit |
| R4 | Controllers live in `..internal.web..` / `..internal.publicweb..`; no controller method returns or accepts an `@Entity` type | ArchUnit |
| R5 | Only `invitation.internal.publicweb` maps paths under `/api/v1/public`; no other controller does | ArchUnit + a request-mapping test |
| R6 | `JdbcClient`/`JdbcTemplate`/`EntityManager` only in `..internal..persistence..` and `platform..` (the `EntityManager.flush()` calls of §7.4/§8.2 live in `platform`); SQL strings in a module reference only that module's schema (`<module>.`), `platform.ctx_*`, or its own definer functions | ArchUnit + a SQL-text scan test |
| R7 | No string-concatenated SQL: `JdbcClient.sql(…)` arguments are compile-time constants | ArchUnit (constant-argument check), TEN §3.5 |
| R8 | `@Transactional` (incl. via `@ApplicationModuleListener`) only on classes in `..internal..app..`, `..internal..listeners..` and `platform.idempotency..`; never in `..web..`, `..publicweb..`, `..jobs..` or `..persistence..` | ArchUnit |
| R9 | Every `Update*Request`/`Patch*Request` record has a `long version` component | ArchUnit/reflection (ADR-005) |
| R10 | Event records: in a module's base package, are `record`s, contain only typed ids, enums, numbers, booleans, `Instant`, `LocalDate` and collections of those. No `String` fields, except an explicit allow-list: `providerMessageId` (`EmailDispatched`, an opaque provider id) and `AccountDeleted.subject` (`OidcSubject`: issuer URL + Keycloak subject, pseudonymous, needed to delete the Keycloak user) | ArchUnit (guards "no PII in events", HLD §6) |
| R11 | Application code never calls `set_config(…, false)`, `SET app.`, `SET ROLE` | SQL-text scan test (TEN §6.4) |
| R12 | `@Retryable`/`@RetryOnTransientDbError` only on `..internal..app..` public methods that are also `@Transactional` | ArchUnit |
| R13 | `MANDATORY` propagation on the module API implementations listed in §7.1 | ArchUnit |
| R14 | Types named `*Token*` in `invitation` and `wedding` override `toString` without the value | ArchUnit + log-scanning test (HLD §9.1) |
| R15 | `AccessIntent.DELETE` is referenced only by `WeddingDeletionService`, `GuestErasureService`, `AccountDeletionService` (§3.2) and the `WeddingAccess` implementation, which has to evaluate it (besides the `AccessIntent` enum's own declaration). **`AccessIntent.MEMBERSHIP` (D-47)** is referenced only by `MembershipService` and the `WeddingAccess` implementation | ArchUnit |

Modulith's `Documenter` generates the module canvas into `target/` for review; it isn't committed.

---

## 12. Phase 6 spike items

| # | Spike | Pass criterion | Fallback |
|---|---|---|---|
| S1 | `TenantAwareJpaDialect` via a `HibernateJpaVendorAdapter` subclass under Boot 4.2 | `JpaTransactionManager` uses it; Boot's JPA properties still apply; T8 passes | `EntityManagerFactoryBuilderCustomizer` or a `JpaTransactionManager` subclass overriding `doBegin` |
| S2 | `bindWedding` inside an `@ApplicationModuleListener` transaction | T10 passes; the `JdbcClient` statement uses the transaction's connection | Listener delegates to a `TransactionTemplate` started after binding |
| S3 | Modulith 2.2 registry: property names (`staleness.*`, `resubmission.abandon-after-attempts`), `ResubmissionOptions` API, DDL vs DBD §4.6 | Resubmission and purge jobs work against the Flyway-created table | Adjust names; DDL fix by migration |
| S4 | In-transaction `@EventListener` exceptions roll back the publisher, `@Order` respected, and Modulith doesn't record them | Rollback test per event in §4.2 | — |
| S5 | SQL emitted by Hibernate 7.4 for `PESSIMISTIC_READ`/`WRITE` on PostgreSQL | Documented; only relevant if JPA locks are ever used (§1.2 says native) | Keep native SQL |
| S6 | `oauth2Login` with a no-op `OAuth2AuthorizedClientRepository` | Login works; `spring_session_attributes` holds no `OAuth2AuthorizedClient`, access or refresh token | Custom success handler that removes the authorized client |
| S7 | Back-channel logout with JDBC sessions (§9.2 items 1–5) | All five pass | ADR-004 fallback (shorter absolute lifetime), owner decision |
| S8 | Public chain never touches `spring_session` | SQL statement counter shows 0 session statements on `/api/v1/public/**` | Exclude the path from `SessionRepositoryFilter` |
| S9 | Keycloak admin API user deletion with a client-credentials service account limited to `manage-users` | Deletes a user; 404 on repeat is treated as success | Manual deletion runbook |
| S10 | `csrf.spa()` with the SPA and the `__Host-XSRF-TOKEN` cookie (D-45, API.md §A10) | (1) `spa()` accepts a cookie repository customised to `__Host-XSRF-TOKEN` (`Secure`, `Path=/`, no `Domain`); (2) the cookie is set on `GET /api/v1/users/me` after login and after logout; (3) mutations then succeed without a reload | Explicit `CookieCsrfTokenRepository` + handler (ADR-004 §4) plus a filter that loads the deferred token on every response |
| S11 | `EndOfTransaction`: `beforeCommit` runs before the JPA flush at commit, its `flush()` takes the row locks, an exception rolls back | Unit + Testcontainers test; CONC §7 test (d) and the new tests of Q-L1 without `40P01` | — |
| S12 | Schema-qualified `platform.spring_session` (DBD §4.6) | Works with `setTableName` | `search_path` for `wf_app` |

**Outcomes recorded in slice 7.1** (tests in `backend/src/test`; "real Keycloak" = a throwaway Compose stack with the committed realm, Keycloak 26.8.3):

| # | Outcome |
|---|---|
| S1 | **Pass.** `TenancyConfiguration` registers a `HibernateJpaVendorAdapter` subclass returning `TenantAwareJpaDialect`; Boot's JPA properties are copied onto it; `TenantContextIT` (bind before/inside the transaction, restore, no leak across 20 pooled transactions) passes. Boot 4.2 detail: `getJpaDialect()` must be declared with the covariant return type `HibernateJpaDialect` |
| S6 | **Pass** (fake IdP in `BffLoginFlowIT` and real Keycloak). With the no-op authorized-client repository, `spring_session_attributes` holds only `SPRING_SECURITY_CONTEXT` (≈4.8 KB with Keycloak; contains the `OidcIdToken`, needed for `id_token_hint` and `sid`), `WF_USER_ID` and `WF_AUTH_TIME`; no `OAuth2AuthorizedClient`, access or refresh token |
| S7 | **Pass (1)–(5).** (1) real Keycloak admin "sign out" of a user deleted both of that user's app sessions and the next XHR got 401 (also with the fake IdP: logout token without `sid`); (2) a logout token with `sid` ends only the matching session (`BffLoginFlowIT`, and Keycloak's RP-initiated logout of one browser left the other signed in); (3) one back-channel call ends all matching sessions (one handler invocation per token, logged as `sessions_ended=<n>`); (4) by construction: the registry stores nothing, and a fresh registry instance finds sessions created before it (`aFreshRegistryFindsSessionsCreatedBeforeIt`); a real process restart wasn't scripted; (5) the endpoint needs no CSRF token or cookie. A logout token not signed by the realm → 400, sessions kept. Locally Keycloak reaches the app through `host.docker.internal` (Compose `extra_hosts: host-gateway`), verified on Colima |
| S8 | **Partial.** The public-chain stub (slice 7.1) is stateless and answers the generic 404 without `Set-Cookie`, even with a session cookie; the SQL statement counter assertion comes with the real public endpoint in slice 7.5 |
| S10 | **Pass** (with the plain handler, §9.1, D-62). (1) `spa()` accepts the `__Host-XSRF-TOKEN` repository (`Secure`, `Path=/`, no `Domain`, not `HttpOnly`); (2) after login the rotated cookie is set by the time `getMe` answers, and after logout the 401 response sets a fresh one; (3) an unsafe request with the cookie value in `X-XSRF-TOKEN`, and the logout form with it in `_csrf`, pass CSRF |
| S12 | **Pass.** `spring.session.jdbc.table-name: platform.spring_session` works with `initialize-schema: never` (tables from Flyway V1) |

---

## 13. Open questions raised by the LLD

The owner answered Q-L1…Q-L5 and Q-L8 on 2026-12-16, all with the recommended option; they are **D-35…D-40** (the orchestrator records them in OPEN_QUESTIONS and amends CONCURRENCY §0.3/§7 and TENANCY §4.3 in a separate PR). Q-L6 and Q-L7 were answered at the Phase 6 dependency gate on 2026-12-16 as **D-49** (FastCSV) and **D-50** (in-house UUIDv7).

### Q-L1 — Lock-order defect in CONC §7 household deletion, fixed by the end-of-transaction phase — **Decided (D-35)**
**Decision (2026-12-16):** adopt the end-of-transaction rule: listeners lock top-down at once and delete lower-level rows before commit (§4.2, §7.4).

CONC §7 has `HouseholdDeleted` delete the invitation (cascading the answers at L5) **before** the guest module locks the household (L3). A concurrent couple-initiated deletion of one of its guests holds L3 → L4 and then waits for that guest's answer row (L5), while the household deletion waits for L3: a two-party deadlock. PostgreSQL resolves it with `40P01` and the retry makes the outcome correct, but CONC claims deadlock freedom and the tests assert no `40P01`. The same shape would have hit D-27's move. **Recommended:** adopt the rule in §4.2 (listeners lock upward immediately, write downward in the end phase, §7.4) and the corrected `HouseholdDeleted` trace; add test "household deletion vs deletion of one of its guests, both forced orders, no `40P01`" to CONC §7. CONC is an accepted gate document, so it isn't edited in this PR; the owner decides, and the orchestrator applies the change.

### Q-L2 — `55P03` not retried on the server — **Decided (D-36)**
**Decision (2026-12-16):** return 503 with `Retry-After: 1`; the SPA retries once; `40P01`/`40001` are still retried on the server (§7.2).

CONC §0.3 says "retry once". §7.2 maps it straight to 503 + `Retry-After: 1` and lets the SPA retry, because a server retry doubles a 5-second wait. **Recommended:** accept; update CONC §0.3 in the next DB-docs PR.

### Q-L3 — What may change in a `CANCELLED` wedding? — **Decided (D-37)**
**Decision (2026-12-16):** read-only like `ARCHIVED`; wedding deletion, PRV-3 single-guest erasure and the export stay allowed (§3.2 `AccessIntent` list, §5.1).

WED-4 only makes `ARCHIVED` read-only. After cancellation, RSVPs are already blocked (INV-7), but the couple could still edit guests, seat people and send nothing. **Recommended:** treat `CANCELLED` like `ARCHIVED` for `WRITE` intents (409 `wedding-archived`, renamed `wedding-read-only` in Phase 4); exports and deletion stay allowed.

### Q-L4 — A plus-one moved to another household (GST-8) — **Decided (D-38)**
**Decision (2026-12-16):** the moved guest becomes `MANUAL` (§6.6).

A `PLUS_ONE` guest moved by the couple would count against the target household's allowance and could be removed by that household's next RSVP. **Recommended:** a moved guest's `origin` becomes `MANUAL` (the couple now manages it), so it never counts as a plus-one again.

### Q-L5 — Account deletion when the user is the last owner of a wedding in someone else's workspace — **Decided (D-39)**
**Decision (2026-12-16):** block the deletion with 409 `last-owner`, shown as a blocker in the preview (§6.8 case C).

§6.8 case C refuses the whole deletion with `last-owner`. The alternative is to delete that wedding as in case B, but it lives in another user's workspace, so deleting it would destroy someone else's data. **Recommended:** refuse and show it as a blocker in the preview.

### Q-L6 — CSV parser dependency (Phase 6 dependency approval) — **Decided (D-49): FastCSV**
GST-5 needs a streaming RFC 4180 parser with strict decoding. **Recommended:** FastCSV (MIT, no transitive dependencies) or Apache Commons CSV (Apache-2.0); versions and licences checked at the Phase 6 dependency gate. A hand-written parser is not recommended (quoting edge cases are a classic source of injection bugs).

### Q-L7 — UUIDv7 generator — **Decided (D-50): in-house generator**
JDK 25 has no UUIDv7 factory. **Recommended:** a small in-house generator (RFC 9562 §5.7, monotonic within a millisecond) with property tests, rather than a dependency; decide at the Phase 6 gate.

### Q-L8 — DB deltas to apply when the migrations are written (no schema redesign) — **Decided (D-40)**
**Decision (2026-12-16):** accept Δ1 and Δ3 (with the review fix: the caller may be a member **or** the owner of the wedding's workspace); Δ2 dropped in favour of the existing `audit.purge_expired_audit_entries()`. The orchestrator folds them into TENANCY §4.3.

| Δ | Change | Migration |
|---|---|---|
| Δ1 | `notification.reap_dead_emails()` also returns `kind, content_ref, request_ref` (ids), so `EmailFailed` can be published in the reaping transaction (§7.5) | V4 |
| Δ3 | `wedding.weddings_in_my_personal_workspace()` and `wedding.co_owner_personal_workspace_id(p_wedding_id, p_user_id)` replace `identity.personal_workspace_id` (§6.8). Context-checked: `p_user_id` must be an `OWNER`, and the caller must be a member **or** own the wedding's workspace. Both are definer functions in `wedding` that read `identity.workspace` (a cross-module read, stated in TEN §4.3 when folded in); T14 extended to the six scenarios of §6.8 | V5 |
| Δ4 | `AccessIntent.DELETE` and `invalid-invite`, `name-taken`, `invite-pending`, `payload-too-large`, `unauthenticated`, `internal-error` Problem types | Phase 4 catalog |

(There is no Δ2: the audit purge function `audit.purge_expired_audit_entries()` already exists in TEN §4.3.) **Recommended:** accept; the orchestrator folds Δ1 and Δ3 into TEN §4.3 (an accepted gate document, so not edited in this PR) before the slices that write V3–V5.
