# WeddingFlow — Concurrency, Transactions and Locking

| | |
|---|---|
| Status | **ACCEPTED** (Phase 2 initial-schema gate approved by the owner 2026-12-16). Decisions **D-26…D-34** (2026-12-16) apply; where the text below says "Q-15…Q-23" or "proposed/recommended" for those, read the decision (Q-n → D-(n+11)) |
| Last updated | 2026-12-16 |
| Requirements | IAM-3/US-01, SEAT-4/5/6/7/8, D-15, D-19, RSVP-4/5/6/9, INV-4/6, GST-5/9, WED-2/3/4, PRV-2, PRD §6 Concurrency, PRD §8.4 |
| Resolves | HLD §13 items 5, 11 (lock order, plus-one removal, `40P01`/`40001` retry) |

PostgreSQL behaviour cited as `[PG: page]` = `https://www.postgresql.org/docs/18/<page>.html`, checked 2026-12-16.

---

## 0. Global rules

### 0.1 Isolation level: READ COMMITTED everywhere
Every transaction runs at PostgreSQL's default, READ COMMITTED. Each invariant that spans rows is protected by an **explicit row lock** taken before the read it depends on. Under READ COMMITTED, "each command [starts] with a new snapshot that includes all transactions committed up to that instant" [PG: transaction-iso], so a `SELECT` that runs *after* a lock is acquired sees everything the previous lock holder committed. That property is what every protocol below relies on.

- **Why not REPEATABLE READ:** its snapshot is taken at the first statement of the transaction, so a count taken after waiting for a lock would miss the previous holder's commit, and a conflicting update raises "could not serialize access", which must be retried [PG: transaction-iso]. It adds retries and protects nothing that our locks don't already protect.
- **Why not SERIALIZABLE:** it would detect the SEAT-5 and D-15 write skews without explicit locks, but every transaction then needs a retry loop for `40001`, and predicate locks plus false positives make failures harder to reason about and test. With a few well-defined lock points, explicit locking is simpler and deterministic.
- Consequence: `40001` (`serialization_failure`) is **not expected** in the MVP. It is still treated as retryable, so that raising one transaction's level later stays safe.

### 0.2 The lock hierarchy (deadlock freedom)
Every transaction that takes more than one row lock takes them **in this order** (L0 → L1 → L1a → L2 → … → L8), and rows of the same class in **ascending `id`** order. Skipping levels is fine; going back up is not.

| Level | Rows | Typical lock |
|---|---|---|
| L0 | Request serialization points: `platform.idempotency_key` (unique-index wait), `guest.import_batch` | insert / `FOR UPDATE` |
| L1 | `wedding.wedding` | `FOR NO KEY UPDATE` (membership changes, lifecycle) |
| L1a | `wedding.member_invite` (co-owner invites) | conditional `UPDATE` (accept, revoke, revoke on cancel/archive) / insert (create). *(Added in Phase 4, 2026-12-16, PR #10 review: cancellation and archiving run L1 → L1a → L8; acceptance runs L1a, then inserts `wedding_member`, whose FK takes only `FOR KEY SHARE` on the wedding, which doesn't conflict with L1's `FOR NO KEY UPDATE`; creation runs L1a → L8. Acceptance and creation also take `FOR KEY SHARE` on L1 through the immediate `wedding_member`/`member_invite → wedding` FKs. No cycle with cancel/archive; accept and cancel serialize on the invite row. Versus deletion's L1 `FOR UPDATE` (wedding and account deletion, whose wedding delete cascades to `member_invite`), a `40P01` is possible: that is the accepted race of §15.2, so the "no `40P01`" assertions apply to the cancel/archive tests, not to deletion races.)* |
| L2 | `invitation.invitation` (one per household) | `FOR UPDATE` (RSVP, send) / `FOR SHARE` (seating, D-15 consumer) |
| L3 | `guest.household` | `FOR NO KEY UPDATE` (household edits, RSVP, guest deletion) |
| L4 | `guest.guest` | `FOR SHARE` (seating reads `needs_seat`) / `FOR NO KEY UPDATE` (edits) / `FOR UPDATE` (delete) |
| L5 | `invitation.rsvp_response`, `invitation.rsvp_submission` | row writes |
| L6 | `seating.seating_table` | `FOR NO KEY UPDATE` (capacity) |
| L7 | `seating.seat_assignment` | row writes |
| L8 | `notification.email_message` | insert / coalescing upsert |

Row-lock conflicts used below [PG: explicit-locking, Table 13.3]: `FOR KEY SHARE` conflicts only with `FOR UPDATE`; `FOR SHARE` conflicts with `FOR NO KEY UPDATE` and `FOR UPDATE`; `FOR NO KEY UPDATE` conflicts with `FOR SHARE`, `FOR NO KEY UPDATE` and `FOR UPDATE`. `DELETE` and an `UPDATE` of a column with an FK-usable unique index take `FOR UPDATE`; any other `UPDATE` takes `FOR NO KEY UPDATE` [PG: explicit-locking].

**Late locks from deferred FKs.** A deferred FK is checked at commit by `SELECT 1 FROM ONLY <pk table> x WHERE … FOR KEY SHARE OF x` (`ri_triggers.c`, REL_18_STABLE), so it takes `FOR KEY SHARE` on the referenced row *at commit*, outside the order above. That lock conflicts only with `FOR UPDATE`, i.e. with deleting the referenced row or changing its key. In this design the referenced rows' keys are immutable (except `guest.household_id`, which only GST-8, a should-have, changes; Q-16), meal options are never deleted, and deletions of guests and households take their L2/L3 locks first (§7), so a late `KEY SHARE` can only wait for a deletion that is itself ordered. The one exception is wedding deletion (§15.2).

> **This hierarchy changes HLD §5.2.** The HLD fixed "the assignment transaction locks the seating table row (capacity) **before** the invitation row". That order is deadlock-free for the two transactions the HLD considered, but not once the guest row has to be locked to read `needs_seat` consistently (D-19, §2 and §13). Counter-example under the HLD order: T_A assigns guest Y (household H) to table X and holds X, waiting for H's invitation; T_C, the RSVP of H removing plus-one P, holds the invitation and waits for P's row; T_B, the couple toggling P's `needs_seat`, holds P and waits for X, where P sits. That's a three-way cycle. Putting the invitation (L2) and the guest (L4) **before** the table (L6) removes every cycle. The D-15 argument in HLD §5.2 still holds unchanged, because the RSVP transaction never locks seating rows. Raised as **Q-18** so the HLD can be amended.

### 0.3 Error mapping and retry
| SQLSTATE | Meaning | Handling | HTTP / Problem type |
|---|---|---|---|
| `40P01` `deadlock_detected` | Shouldn't happen given §0.2; a backstop | **Retry** the whole transaction | after retries: 503 `temporarily-unavailable` |
| `40001` `serialization_failure` | Not expected (§0.1) | **Retry** | same |
| `55P03` `lock_not_available` | `lock_timeout` (5 s for `wf_app`) expired | **No server retry (D-36).** The SPA retries the request once | 503 `temporarily-unavailable` + `Retry-After: 1` |
| `57014` `query_canceled` | `statement_timeout` | No retry | 503 `temporarily-unavailable` |
| `23505` `unique_violation` | Domain conflict (e.g. SEAT-4) | No retry; mapped per constraint name | 409 (e.g. `guest-already-seated`) |
| `23503` `foreign_key_violation` | Referenced row gone or in another wedding | No retry | 404 `not-found` (or 409 `stale-rsvp` on the public path) |
| `23514` `check_violation` | Validation missed by the app | No retry | 400 `validation-failed` (and a logged bug) |
| `42501` (RLS `WITH CHECK`) | Tenant bug | No retry | 404 `not-found` + security log event |

**Where retries happen:** a `@RetryOnTransientDbError` advice in `platform` wraps the **application-service method outside** its `@Transactional` boundary (retry advice ordered before the transaction advice), so each attempt is a new transaction on a fresh snapshot. It retries only `40P01` and `40001`, at most 3 attempts with jittered backoff (≈ 10 ms, 50 ms, capped at 200 ms; LLD §7.2). **`55P03` is not retried on the server (D-36, 2026-12-16):** it already means a 5-second lock wait, and a server retry would double that for a user-facing request, so it maps straight to 503 + `Retry-After: 1` and the SPA's mutation handler retries once. It is applied only to the commands in this document. Durable event listeners aren't wrapped: the Modulith registry already resubmits failed publications (HLD §6.4). Retrying is safe because nothing leaves the process before commit: emails go through the queue (L8), and audit and events are in the same transaction.

Problem types marked *new* below (`guest-not-attending`, `seat-changed`, `capacity-below-assigned`, `last-owner`, `import-not-committable`, `idempotency-key-reused`, `temporarily-unavailable`) are proposals for the Phase 4 catalog.

### 0.4 How the tests are built
Every scenario below is a Testcontainers (PostgreSQL 18) integration test that runs as `wf_app`. Two techniques are used:
1. **Races:** N threads released together by a `CyclicBarrier`, repeated 100 times per run (PRD §8.4 asks for 100 consecutive green CI runs).
2. **Forced interleavings:** test-only pause points (a `TestBarrier` bean invoked between protocol steps, no-op in production) hold transaction A after a chosen step while transaction B runs, so both orders of a race are tested deterministically.

Every concurrency test also asserts that **no `40P01` was raised** (from a SQLSTATE counter in the retry advice), which turns the deadlock-freedom claim of §0.2 into a checked property. The exceptions are the deletion races §15.2 accepts. Re-runs caused by `ConcurrentMoveDetected` (§7, LLD §7.2) are counted under their own label (`cause="concurrent-move"`), so they never hide or fake a `40P01`.

---

## 1. First login creates profile and workspace (IAM-3, US-01)

- **Invariant:** exactly one `app_user` per `(issuer, subject)`; exactly one personal workspace per user, with one `OWNER` membership.
- **Transaction:** one transaction, at login and on the first API call of a session without the "provisioned" flag (ADR-004 §5).
- **Protocol:**
  ```sql
  INSERT INTO identity.app_user (id, issuer, subject, email, email_verified, display_name)
  VALUES (:newUserId, :iss, :sub, :email, :verified, :name)
  ON CONFLICT (issuer, subject) DO NOTHING;
  SELECT id FROM identity.app_user WHERE issuer = :iss AND subject = :sub;      -- fresh snapshot
  SELECT set_config('app.user_id', :userId, true);
  INSERT INTO identity.workspace (id, kind, name, personal_for_user_id)
  VALUES (:newWsId, 'PERSONAL', :name, :userId)
  ON CONFLICT (personal_for_user_id) DO NOTHING;
  SELECT id FROM identity.workspace WHERE personal_for_user_id = :userId;
  INSERT INTO identity.workspace_member (workspace_id, user_id, role)
  VALUES (:wsId, :userId, 'OWNER') ON CONFLICT DO NOTHING;
  ```
- **Locks:** none explicit. Uniqueness is the lock: when T1 has inserted `(iss, sub)` but not committed, T2's insert waits on the in-progress index entry; when T1 commits, T2 takes the `DO NOTHING` path. `ON CONFLICT` "guarantees an atomic INSERT or UPDATE outcome … even under high concurrency" [PG: sql-insert]. The order `app_user → workspace → workspace_member` is the same in every transaction.
- **Concurrent behaviour:** T2 blocks for the length of T1's transaction (milliseconds), then its `SELECT`, a new statement with a new snapshot, sees T1's rows. If T1 rolls back, T2 inserts. The workspace `ON CONFLICT` passes RLS because the proposed row satisfies `personal_for_user_id = ctx_user_id()` ([TENANCY §3.3](TENANCY_AND_SECURITY.md#33-tables-read-before-a-wedding-context-exists-user-keyed)).
- **Failure:** none expected. A missing `(iss, sub)` after `DO NOTHING` is impossible unless the row was deleted concurrently (account deletion), which yields 401.
- **Retry:** generic only.
- **Test (US-01):** 2 and 8 threads provision the same `(iss, sub)` behind a barrier, 100 iterations → exactly 1 `app_user`, 1 `workspace`, 1 `workspace_member` each time; a second login creates nothing.

## 2. Seat assignment under capacity (SEAT-5, D-19)

- **Invariant:** for every table T, `count(assignments at T WHERE takes_seat) ≤ T.capacity`, and `takes_seat = guest.needs_seat` for every assignment. Adults and children always take a seat; infants only with `needs_seat` (D-19). Flagged (declined) assignments still count (D-15).
- **Transaction:** `POST /weddings/{w}/seating/assignments {guestId, tableId}`, one transaction.
- **Protocol (lock order L2 → L4 → L6 → L7):**
  1. `WeddingAccess.require(w, EDITOR)`.
  2. **L2** `RsvpQueries.lockAttendanceForSeating(guestId)`: `SELECT 1 FROM invitation.invitation WHERE wedding_id = :w AND household_id = :h FOR SHARE`, then a **new statement** reads `attending` from `rsvp_response`. Not attending or no answer → 409 `guest-not-attending` (SEAT-7). `:h` comes from an unlocked read of the guest; L4 below re-checks it.
  3. **L4** `GuestQueries.lockSeatRequirement(guestId)`: `SELECT household_id, needs_seat FROM guest.guest WHERE wedding_id = :w AND id = :g FOR SHARE`. Missing → 404; `household_id ≠ :h` (moved meanwhile) → retry from step 2.
  4. **L6** `SELECT capacity, plan_id FROM seating.seating_table WHERE wedding_id = :w AND id = :t FOR NO KEY UPDATE`. Missing → 404.
  5. `SELECT count(*) FILTER (WHERE takes_seat) FROM seating.seat_assignment WHERE table_id = :t`. If `needs_seat` and `count + 1 > capacity` → 409 `capacity-exceeded`.
  6. **L7** `INSERT INTO seating.seat_assignment (…, takes_seat) VALUES (…, :needs_seat)`. `23505` on `(plan_id, guest_id)` → 409 `guest-already-seated` (§3).
  7. Commit. The deferred SEAT-6 FK is checked here.
- **The rule that makes the count safe:** *every operation that can increase the number of seat-taking guests at T holds T's L6 lock from before its count until it commits*: assign to T, move to T (§4), `needs_seat` false→true for a guest at T (§13), and capacity reduction at T (SEAT-8). Operations that only *decrease* the count (unassign, delete a guest or table, move away from T, `needs_seat` true→false) don't need T's lock. A concurrent decrease that hasn't committed yet is still counted, so the check errs on the safe side (a spurious `capacity-exceeded` that succeeds on retry, never an overflow).
- **Why `FOR NO KEY UPDATE`, not `FOR UPDATE`:** it conflicts with itself (mutual exclusion among increasers) and is the lock an `UPDATE … SET capacity` takes anyway, but it doesn't block the `FOR KEY SHARE` that other transactions' FK checks take on the table row [PG: explicit-locking].
- **Concurrent behaviour (US-06 #1):** capacity 10, 9 seated; T1 and T2 assign different guests. T1 locks T and counts 9 → inserts. T2 waits on L6; after T1 commits, T2's count (new snapshot) is 10 → 409 `capacity-exceeded`.
- **Retry:** generic (`40P01`/`40001`; `55P03` → 503, D-36). The domain 409s aren't retried.
- **Tests:** (a) US-06 #1 as above, 100 iterations: exactly one 201 and one `capacity-exceeded`, final count 10; (b) a full table plus an infant with `needs_seat = false` → 201, count unchanged; (c) the same infant with `needs_seat = true` → 409; (d) 10 threads filling a table of 5 → exactly 5 succeed.

## 3. One seat per guest (SEAT-4)

- **Invariant:** a guest has at most one assignment per plan (one plan per wedding in the MVP, SEAT-1).
- **Mechanism:** `UNIQUE (plan_id, guest_id)` on `seating.seat_assignment`. This is the "database unique constraint" SEAT-4 requires, so no lock is needed for this invariant.
- **Concurrent behaviour:** T1 assigns guest G to table 2 and T2 assigns G to table 3. Both take L2 `FOR SHARE` and L4 `FOR SHARE` (compatible), lock **different** tables, and both see G unseated (neither has committed). Both insert; T2's insert waits on T1's in-progress index entry. If T1 commits, T2 fails with `23505` → 409 `guest-already-seated`. If T1 rolls back, T2 succeeds. A pre-check `SELECT … WHERE plan_id = :p AND guest_id = :g` gives a friendlier error when the seat is already committed, but correctness comes only from the constraint.
- **Retry:** none (domain conflict).
- **Test:** 2 threads assign the same unseated guest to two different tables, 100 iterations → exactly one row, and one 201 plus one 409 every time.

## 4. Table moves (SEAT-3, SEAT-5, SEAT-7, US-06 #2)

- **Invariant:** after any interleaving the guest is at exactly one table, and the destination's capacity holds.
- **Transaction:** `PUT /weddings/{w}/seating/assignments/{guestId} {tableId, fromTableId}`, one transaction.
- **Protocol:** as §2 steps 1–5, with the **destination** table at L6 (moving a declined guest is rejected with `guest-not-attending`, as in HLD §5.2), then
  ```sql
  UPDATE seating.seat_assignment
     SET table_id = :to, takes_seat = :needs_seat, updated_at = now()
   WHERE wedding_id = :w AND guest_id = :g AND table_id = :from;   -- 0 rows → 409 seat-changed
  ```
- **Only the destination is locked.** Leaving the source can't break the source's capacity, so the source table isn't locked. That's simpler than HLD §13.11's "lock both tables in ascending id order", and because each move holds one L6 lock, two crossing moves (A: T1→T2, B: T2→T1) can't deadlock. If a future operation must lock two tables (for example, a swap), it locks them in ascending id order (§0.2).
- **Concurrent behaviour (US-06 #2):** G at T1; U1 moves G to T2 and U2 to T3. Each locks its own destination; both then update the **same** assignment row. The second waits for the first's row lock. When the first commits, the second's `WHERE` "is re-evaluated to see if the updated version of the row still matches" [PG: transaction-iso]: `table_id` is now T2 ≠ `:from` (T1), so it updates 0 rows → 409 `seat-changed` (*new*). G ends at exactly one table. Without `fromTableId` the outcome would be last-writer-wins, which still satisfies "exactly one table" but silently discards one user's intent; hence the precondition.
- **Capacity reduction (SEAT-8):** `SELECT … FOR NO KEY UPDATE` on the table (L6), count, then `UPDATE … SET capacity = :c, version = version + 1 WHERE id = :t AND version = :v`. Count > new capacity → 409 `capacity-below-assigned` (*new*).
- **Tests:** (a) US-06 #2, 100 iterations: one 200 and one `seat-changed`, one row at T2 or T3; (b) crossing moves between two full-minus-one tables → no `40P01`; (c) capacity reduction racing an assignment → never more seated than capacity.

## 5. Household RSVP (RSVP-4/5/6/9, US-05)

- **Invariant:** a submission applies only if it is based on the household's current `rsvp_version`, so no family member's answers are silently overwritten (RSVP-6). Plus-ones stay within `plus_one_allowance` (RSVP-4). Nothing is accepted after the deadline or once the wedding has left `PLANNING` (RSVP-5, INV-7).
- **Transaction:** `PUT /api/v1/public/rsvp` (`Authorization: Invitation <token>`, D-22), one transaction.
- **Protocol (L2 → L3 → L4 → L5 → L7 → L8):**
  1. `invitation.resolve_invitation_token(sha256(token))` (definer, [TENANCY §4.1](TENANCY_AND_SECURITY.md#41-public-rsvp-token-lookup-rsvp-1-rsvp-7-d-14-d-22)); no row → 404 `invalid-invitation`. Bind `app.wedding_id`.
  2. **L2** `SELECT … FROM invitation.invitation WHERE wedding_id = :w AND id = :i FOR UPDATE`. Then check `revoked_at IS NULL` and that `token_generation` equals the generation the resolver returned; otherwise (regenerated in between, §16) → 404 `invalid-invitation`.
  3. Wedding status `PLANNING` and today ≤ `rsvp_deadline` in the wedding's zone (`WeddingQueries`); otherwise → 409 `rsvp-closed`, or 404 for INV-7.
  4. `rsvp_version ≠ request.rsvpVersion` → 409 `stale-rsvp`.
  5. **L3** `GuestQueries.lockHouseholdForRsvp(h)`: `SELECT plus_one_allowance FROM guest.household … FOR NO KEY UPDATE`, then read the members (new statement). Every `guestId` in the body must be a member; otherwise → 409 `stale-rsvp` (the household changed). Plus-ones in the request must be ≤ the allowance; otherwise → 400 `validation-failed`.
  6. **L4** plus-ones: additions through `GuestCommands.addPlusOne` (new rows, origin `PLUS_ONE`); removals through `GuestCommands.removePlusOne` in ascending id (§7). Only guests with origin `PLUS_ONE` count against the allowance and can be removed here. A plus-one the couple moves to another household (GST-8, D-27) becomes `MANUAL` in the same update (**D-38**), so it never counts against the target household's allowance and that household's RSVP can't remove it (LLD §6.6).
  7. **L5** upsert answers: `INSERT … ON CONFLICT (wedding_id, guest_id) DO UPDATE`; delete answers of removed plus-ones; insert one `rsvp_submission` with the diff (RSVP-9). The submission is recorded on every accepted `PUT`, even when the diff is empty, so a no-op save and an edit hidden from a `VIEWER` (a dietary-notes-only change, D-57/D-67) look the same in the history ([THREAT_MODEL TM-I15](../security/THREAT_MODEL.md#information-disclosure)).
  8. `UPDATE invitation SET rsvp_version = rsvp_version + 1, last_responded_at = now() WHERE id = :i`.
  9. **L8** enqueue the confirmation email (coalescing upsert, §14) if the household has a contact email (D-18); publish `RsvpSubmitted` (registry row, same transaction).
- **Why a lock and not only a conditional `UPDATE … WHERE rsvp_version = :v`:** the version check has to cover a multi-row write (answers, plus-ones, history), and the same invitation lock is the conflict point for D-15 (§6). `FOR UPDATE` follows HLD §9.2. `FOR NO KEY UPDATE` would be equally correct here, since it conflicts with seating's `FOR SHARE` too; `FOR UPDATE` additionally blocks `FOR KEY SHARE`, which only this transaction's own child inserts take.
- **Concurrent behaviour (US-05 #2):** two family members submit with version 7. T1 locks and commits version 8. T2 was waiting on L2; it then gets the lock on the updated row (`FOR UPDATE` "will … lock and return the updated row" [PG: explicit-locking]), sees `8 ≠ 7`, and returns 409 `stale-rsvp` → the SPA reloads. Nothing is lost.
- **Retry:** generic only. A client that retries a `PUT` whose response was lost gets `stale-rsvp` and reloads, which shows the saved answers. That's the HTTP-level idempotency of this endpoint; it doesn't use `Idempotency-Key`.
- **Tests:** (a) US-05 #2, 100 iterations: one 200 and one `stale-rsvp`, stored answers equal the winner's; (b) US-05 #1: 3 members + 1 plus-one → 4 responses; (c) deadline passed in the wedding's zone (fixed `Clock`) → `rsvp-closed`; (d) a guest id from another household in the body → 409 and nothing written (TENANCY T3b); (e) allowance lowered by the couple concurrently → either the couple's edit waits on L3 or the RSVP sees the new allowance; never more plus-ones than allowed.

## 6. The D-15 write skew: `FOR SHARE` on the invitation

- **Invariant (D-15, SEAT-7, US-07):** once both transactions have committed and the `RsvpSubmitted` consumer has run, a seated guest whose answer is "not attending" has `needs_attention = true`, and an attending one has `needs_attention = false`. A guest who isn't attending can't be newly assigned.
- **The race (HLD §5.2):** an assignment reads "attending", the guest declines and commits, the consumer finds no seat, then the assignment commits → seated, declined, never flagged.
- **Mechanism:** the assignment (§2 step 2) and the move (§4) take `FOR SHARE` on the household's invitation row **as their first lock** and read the answer **in a later statement**. The RSVP (§5 step 2) holds `FOR UPDATE` on the same row. `FOR SHARE` and `FOR UPDATE` conflict [PG: explicit-locking].
  - RSVP first: the assignment waits, then reads the committed decline (new snapshot) → 409 `guest-not-attending`.
  - Assignment first: the RSVP waits until the seat is committed. The consumer runs after the RSVP commits, so it sees the seat and sets the flag.
- **The consumer is also locked.** It reconciles from state: for each guest id in the event, `needs_attention := seated ∧ ¬attending`. Reading and writing aren't atomic without a lock: consumer C1 (for a decline) could read "declined", a re-confirmation could commit, its consumer C2 could clear the flag, then a slow C1 would write the stale flag. So the consumer also calls `lockAttendanceForSeating` (**L2 `FOR SHARE`**) before reading, then updates the assignment rows (**L7**). With the read and the write under one shared lock that every RSVP must wait for, duplicate and out-of-order deliveries converge (US-07 #3).
  ```sql
  UPDATE seating.seat_assignment
     SET needs_attention = :flag,
         attention_reason = CASE WHEN :flag THEN 'DECLINED' END,
         attention_since  = CASE WHEN :flag THEN coalesce(attention_since, now()) END,
         updated_at = now()
   WHERE wedding_id = :w AND guest_id = :g AND needs_attention IS DISTINCT FROM :flag;
  ```
- **Failure:** 409 `guest-not-attending` for the assignment; the consumer has no HTTP response (registry retry on failure).
- **Tests (US-07):** (a) forced interleaving, both orders (assignment paused after its L2 lock; RSVP paused after its L2 lock) → final state flagged, or assignment rejected; (b) deliver `RsvpSubmitted` twice and out of order (decline, then re-confirm, consumers run in reverse) → final flag matches the latest answer; (c) re-confirmation clears the flag and changes nothing else; (d) counts on the dashboard include the flagged seat (DSH-4).

## 7. Plus-one removal versus seating (HLD §13.11)

- **The problem (HLD §13.11):** the RSVP transaction holds the invitation lock (L2). Removing a seated plus-one triggers `GuestDeleted`, whose seating listener must not lock a **seating table** row (L6) while L2 is held, or the RSVP and an assignment (which, in the HLD order, held L6 then wanted L2) would deadlock.
- **Options:**
  - **A. `GuestDeleted` deletes only the assignment row** (L7). No table lock.
  - **B. A removed plus-one is marked "not attending" instead of being deleted**, and D-15 flags the seat.
- **Decision: A.**
  - *Correctness:* deleting an assignment can only **decrease** a table's count, so SEAT-5 doesn't need the table lock (§2 rule). The RSVP path is then L2 → L3 → L4 → L5 → L7 and never touches L6. Under the §0.2 order there's no cycle even in the three-party case.
  - *Product:* a plus-one the guest removed is a person who no longer exists. Option B leaves ghost guests in the guest list, headcounts and exports (GST-3, DSH-1, GST-7) for the couple to clean up, and contradicts GST-9 ("deleting a guest who has a seat removes the seat in the same transaction").
  - *Cost:* the seat is freed without an attention flag (there's no row left to flag). Mitigation: the removal is recorded in `rsvp_submission` (RSVP-9) and shows in the seating view as a freed seat. Recent activity (DSH-5) would also show it, if that should-have ships.
- **Protocol inside the RSVP transaction (after L2, L3 from §5):** for each removed plus-one in ascending id: `GuestCommands.removePlusOne(id)` → **L4** `SELECT … FROM guest.guest WHERE wedding_id = :w AND id = :p AND household_id = :h AND origin = 'PLUS_ONE' FOR UPDATE` → publish `GuestDeleted` → `invitation` deletes the response (L5, already covered by L2) → `seating` runs `DELETE FROM seating.seat_assignment WHERE wedding_id = :w AND guest_id = :p` (**L7**, no L6) → `DELETE FROM guest.guest …`. The deferred FKs are satisfied at commit, because both referencing rows are gone.
- **Concurrent behaviour:** a couple member moving or assigning P at the same moment takes L2 `FOR SHARE` first (§2/§4), so the move and the removal are fully serialized on the invitation row. Move first: the RSVP then deletes P and the new assignment. RSVP first: the move reads "no such guest" → 404. No orphan assignment can survive, and if a code path ever forgets the listener, the deferred SEAT-6 FK fails the commit (`23503`) instead of leaving an orphan.
- **Couple-initiated guest deletion (GST-1/2, GST-9)** follows the same shape from L3: lock the household (L3, `FOR NO KEY UPDATE`), then the guest (L4, `FOR UPDATE`), then publish `GuestDeleted` (responses L5, assignment L7), then delete. Taking the **household** lock (the guest module's own row) serializes guest deletion against an in-flight RSVP of that household (which holds L3 from §5 step 5) without `guest` having to lock an `invitation` row.
  - **The guest lock re-checks the household** *(Phase 4, 2026-12-16, PR #10 review)*. Guest deletion takes no `version` (single `deleteGuest` and `bulkDeleteGuests`, API.md §A5, §B4), so a `moveGuests` (GST-8) that commits between reading the guest's `household_id` and taking L4 would otherwise go unnoticed, and the deletion would hold the wrong household's L3. The L4 lock is therefore `SELECT … FROM guest.guest WHERE wedding_id = :w AND id = :g AND household_id = :h FOR UPDATE`, as for plus-ones above. 0 rows while the guest still exists → the guest moved in between: the service throws `ConcurrentMoveDetected` (LLD §7.2), which `TransientDbErrorPredicate` retries like `40P01`, so the attempt rolls back and the next one re-reads `household_id` and locks L3 → L4 again in order; after 3 attempts → 503 `temporarily-unavailable` (LLD §10). A guest that no longer exists → 404. D-36 is unchanged (`55P03` is still not retried). Bulk deletion does the same per household: all L3 ascending, then the guests' L4 ascending, each with its own household's predicate.
- **Household deletion (GST-1), amended by D-35 (2026-12-16).** It has to remove the invitation (L2) as well, so the order matters more. The guest module publishes `HouseholdDeleted` **first**: the `invitation` listener **only locks** the invitation `FOR UPDATE` (L2) at publish time. Then `guest` locks the household (L3) and its guests (L4, ascending id), publishes `GuestDeleted` per guest (answers L5, assignments L7), and deletes the guests and the household. The invitation listener's writes run in the **end-of-transaction phase** (LLD §4.2, §7.4), after the producer has finished and before commit: it deletes the invitation (cascading the submission history; the answers are already gone through `GuestDeleted`) and cancels queued `INVITATION` and `RSVP_CONFIRMATION` mail (L8). Deleting the invitation after the household row in the same transaction is fine: the FKs are deferred (D-20). Lock trace: L2 → L3 → L4 asc → L5 → L7 → (end phase) L2 row delete, L5 cascade, L8. This matches the RSVP's order, so a concurrent RSVP either finishes first or finds no invitation (404).
  - *Why the amendment:* the original protocol deleted the invitation immediately, which cascaded the answer rows (L5) **before** `guest` locked the household (L3). A concurrent couple-initiated deletion of one of its guests holds L3 → L4 and then waits for that guest's answer row (L5), while the household deletion waits for L3: a two-party deadlock (found in Phase 3, LLD §13 Q-L1).
  - **General rule for in-transaction events (D-35):** when a listener locks a level above the producer's own rows, the producer publishes the event before it locks anything, and the listener takes **only those locks**, top-down, at publish time. Its deletes of lower-level rows run in the before-commit end-of-transaction phase, so no transaction ever writes a lower level before locking a higher one.
- **Adding a member to a household (GST-2 `createGuest`, GST-8 `moveGuests` target), amended by D-78 (2026-12-18, PR #39 review).** A guest erasure anonymizes the household and revokes its link once no un-erased member remains (D-77, D-78): it takes L2 (through `GuestErasureStarting`), then the household `FOR NO KEY UPDATE` (L3), and counts the members. The FK check of a new or moved guest only takes `FOR KEY SHARE` on the household, which does not conflict with that L3, so an add could commit unseen and leave a live member in an anonymized household with a revoked link. Both writes therefore lock the receiving household `FOR NO KEY UPDATE` (L3) before writing the guest: `createGuest` as its first lock, `moveGuests` after the `GuestHouseholdChanged` L2 locks and before the guests' L4, so the order stays L2 → L3 → L4. An anonymized household → 409 `conflict` `ANONYMIZED`; a household deleted meanwhile → 404. The erasure and the add now serialize: erasure first → the add finds the household anonymized (409); add first → the erasure counts the new member and leaves the household and its link alone. Updating the household already refuses an anonymized one; the import commit only creates new households, and plus-one additions (slice 7.5) run under the RSVP's L3 and must apply the same check.
- **Deleting a guest of a household with erased members (`deleteGuest`, `bulkDeleteGuests`), D-80 (2026-12-18).** A deletion that leaves a household with erased members and no un-erased one (some remain, or none remain because erased members were deleted too) anonymizes it and revokes its link as an erasure does (D-77, D-78; a household emptied of live members only is left as it is). The revocation writes the invitation (L2), above the deletion's L3, so by the D-35 rule the deletion first reads unlocked which households may qualify and publishes `GuestDeletionStarting`, whose `invitation` listener locks those invitations `FOR NO KEY UPDATE` (L2, ascending id); then L3 → L4 as above. Under L3 it re-reads the decision: no member can now be erased, added, moved in or moved out (they all take this L3; moving out since D-83). A household that qualifies only now (a member erased or moved out after the unlocked read) has no L2, so the attempt throws `ConcurrentMoveDetected` and the retry pre-locks it. After the `DELETE`, `HouseholdAnonymization` anonymizes each qualifying household and publishes `HouseholdAnonymized`, which revokes the link (L2 already held) and cancels its queued invitation email in the end phase (L8). Lock trace: L2 asc → L3 asc → L4 asc → L5 → L7 → (end phase) L8. Deletions that can't anonymize anything take no L2, as before. (Until D-83 a move took no L3 on its *source* household, so a live member moved out after the re-check could still leave only erased members behind, un-anonymized; D-83 closes that.)
- **Moving the last un-erased member out (`moveGuests`), D-83 (2026-12-20).** A move that leaves a *source* household with erased members and no un-erased one anonymizes it and revokes its link exactly as an erasure (D-78) or a deletion (D-80) does; a source household emptied of live members only stays usable. The move therefore locks the target **and every source household** `FOR NO KEY UPDATE` in one ascending pass (L3), after the `GuestHouseholdChanged` L2 locks and before the guests' L4. No extra pre-lock event is needed: `GuestHouseholdChanged` already locks the invitations of every source household the request names (L2, ascending), and a guest whose current household isn't the named source is 409 `stale-version`, so every real source is pre-locked. Under L3 the move re-reads the decision with the D-80 helper (the qualifying households must be among the pre-locked ones, else `ConcurrentMoveDetected`, which can't happen here but keeps the one rule), moves the guests, and calls `HouseholdAnonymization`, which publishes `HouseholdAnonymized` (L2 already held) and cancels the queued invitation email in the end phase (L8). Lock trace: L2 asc → L3 asc (target and sources) → L4 asc → (end phase) L5, L8. Because the move now holds the source's L3, it serializes with a deletion's D-80 re-check: a move out can no longer commit unseen after it. `GuestConcurrencyIT` covers a deletion that qualifies only under L3 (one `concurrent-move` retry, no `40P01`, household anonymized) and a move out queued behind a deletion of the same household (anonymized, no `40P01`).
- **Retry:** generic.
- **Tests:** (a) RSVP removes a seated plus-one while a couple member moves that plus-one, both forced orders, 100 iterations → never an orphan, never `40P01`; (b) the HLD-order three-party scenario of §0.2 (assignment of Y, RSVP of H removing P, `needs_seat` toggle of P) under forced interleaving → completes without `40P01`; (c) GST-9: deleting a seated guest removes the seat in the same transaction, and a rollback keeps both; (d) deleting a household while its RSVP is submitted, both forced orders → no `40P01`, and either the RSVP lands first or it gets 404; (e) **D-35:** deleting a household while a couple member deletes one of its guests, both forced orders, 100 iterations → never `40P01`; the household and all its guests end up gone, the guest deletion either commits first or gets 404, the household's invitation is gone, and no orphan `rsvp_response` or `seat_assignment` row remains for any of its guests; (f) **guest deletion versus a move** of the same guest, single and bulk, both forced orders → the deletion always ends up holding the guest's current household's L3 (the `household_id = :h` predicate matches on the committed attempt), never `40P01`; when the move wins, the retry counter shows one `ConcurrentMoveDetected` re-run (label `cause="concurrent-move"`) and the deletion then succeeds.

## 8. Idempotent invitation send (INV-4)

- **Invariant:** for one send request (one `Idempotency-Key`), each household gets at most one invitation email. A retry or double-click never creates a second email row.
- **Transaction:** `POST /weddings/{w}/invitations/send` with an `Idempotency-Key` header. **Proposal: the header is required on this endpoint and on import commit** (400 when it's missing), because INV-4's guarantee can't hold for a client that doesn't send one. ADR-005 §5 says "optional"; Phase 4 confirms.
- **Protocol (L0 → L2 → L8):**
  1. **L0** `INSERT INTO platform.idempotency_key (wedding_id, idem_key, user_id, endpoint, request_hash, response_status, …) VALUES (…, 0, …) ON CONFLICT (wedding_id, idem_key) DO NOTHING`. If 0 rows were inserted: load the existing row; a different `request_hash` or `user_id` → 422 `idempotency-key-reused`; otherwise **replay** the stored status and body. The `requestId` used below is a fresh UUID stored in the row.
  2. **L2** `SELECT … FROM invitation.invitation WHERE wedding_id = :w AND id = ANY(:ids) ORDER BY id FOR UPDATE`.
  3. Per invitation: skip (and report) if revoked, if the household has no contact email, or if it's already `SENDING` (another request's email is queued). Otherwise `UPDATE … SET delivery_status = 'SENDING', send_request_id = :requestId`, and `OutboundEmails.enqueue(kind = INVITATION, contentRef = id, contentVersion = token_generation, requestRef = :requestId, idempotencyKey = 'inv:' || id || ':' || :requestId)`, which inserts with `ON CONFLICT (idempotency_key) DO NOTHING`.
  4. `UPDATE platform.idempotency_key SET response_status = 202, response_body = :summary WHERE wedding_id = :w AND idem_key = :k AND response_status = 0`; commit. This is why `wf_app` has `UPDATE` on the table (TENANCY §5.3). `CHECK (response_status = 0 OR response_status BETWEEN 200 AND 599)` makes the placeholder explicit, and because the placeholder and this update are in one transaction, no other transaction ever sees status `0`.
- **Concurrent behaviour:** a duplicate with the same key blocks on the unique index at step 1 until the first commits, then replays. If the first rolled back, the duplicate becomes the first. So there's no `IN_PROGRESS` state that a crash could strand. Two **different** keys selecting overlapping households serialize on L2 (ascending id, so no deadlock); the second sees `SENDING` and skips those households.
- **Downstream:** the worker claims the row (§14), renders at send time, and cancels if `token_generation ≠ content_version` or the invitation was revoked (HLD §6.3). It passes `idempotency_key` to the provider's idempotency header (Resend, ADR-006). `EmailDispatched` → `UPDATE invitation SET delivery_status = 'SENT', last_sent_at = … WHERE id = :i AND delivery_status = 'SENDING' AND send_request_id = :requestRef` (a replay is a no-op, HLD §6.1).
- **Residual risk:** HLD R5 (crash between provider acceptance and recording the attempt) remains at-least-once where the provider has no idempotency key.
- **Retry:** generic (the whole transaction, including step 1).
- **Tests:** (a) the same key twice concurrently → one set of email rows, identical responses; (b) same key, different body → 422; (c) two keys with overlapping households concurrently → each household has exactly one pending invitation email; (d) failure injected after enqueue → no rows, no state change; (e) `EmailDispatched` delivered twice → one transition.

## 9. All-or-nothing CSV import commit (GST-5, US-03)

- **Invariant:** a confirmed import creates all of its selected households, guests, tags and invitations (INV-1) or none. A batch is committed at most once.
- **Transaction:** `POST /weddings/{w}/imports/{b}/commit` (`Idempotency-Key`), **one** transaction, with `SET LOCAL statement_timeout = '60s'` (≤ 2,000 rows).
- **Protocol (L0, plus L1 when the rows carry tags, plus new rows):** idempotency placeholder row (as §8 step 1; completed with the final status as in §8 step 4 just before commit) → `SELECT … FROM guest.import_batch WHERE wedding_id = :w AND id = :b FOR UPDATE` → `COMMITTED` → replay the stored `result` (200); `CANCELLED` or `expires_at < now()` → 409 `import-not-committable` (*new*) → insert households (JDBC batches of 100; app-generated UUIDs keep Hibernate batching possible) → `HouseholdCreated` → `invitation` inserts one invitation per household with a new token (in-transaction event, HLD §6.2) → insert guests and tag links → `UPDATE import_batch SET status = 'COMMITTED', committed_at = now(), preview = NULL, result = :counts` → audit `IMPORT_COMMITTED` → commit.
- **Amendment (slice 7.3, PR #39):** after the batch lock and the version check, the commit takes the wedding row (L1 `FOR NO KEY UPDATE`, `WeddingAccess.requireUnderWeddingLock`) when the committed rows carry tags, so the 200-tag cap is counted under the same lock as `createTag` (GST-4). L0 → L1 is hierarchy order, so no deadlock is introduced; existing tags are then held `FOR KEY SHARE` until commit.
- **Concurrent behaviour:** a double commit of the same batch serializes on the batch row; the second replays the result. Commit versus cancel: same lock, so exactly one wins. The hourly purge (`DELETE … WHERE status = 'PREVIEWED' AND expires_at < now()`) waits on a committing row, then re-evaluates its `WHERE` on the new version (`COMMITTED`) and skips it [PG: transaction-iso]. Imports don't lock existing guests, so they don't block other editors. Two different batches with overlapping people both commit: duplicates are warnings, not errors (GST-6).
- **Failure:** any constraint or validation error → rollback → 409/400 with the row number where known; nothing is written.
- **Retry:** generic (safe: all or nothing).
- **Tests (US-03):** 300 rows, 5 invalid excluded → 295 guests and the matching invitations in one transaction; a failure injected at row 200 → 0 guests, 0 households, 0 invitations; two concurrent commits → 295 exactly; commit after 24 h → 409.

## 10. Optimistic `version` edits (WED-2, ADR-005 §4)

- **Invariant:** an edit based on version *v* applies only if the row is still at *v*; otherwise 409 `stale-version` with the current version.
- **Applies to:** `wedding`, `meal_option`, `wedding_member`, `household`, `guest`, `tag`, `seating_plan`, `seating_table` (name/shape/position), `import_batch`. **Not** to `invitation` (its own `rsvp_version` and conditional transitions) or `seat_assignment` (lock-protected commands, §2–4).
- **Mechanism:** JPA `@Version` → `UPDATE … SET …, version = version + 1 WHERE id = :id AND version = :loaded`. Under READ COMMITTED a concurrent second `UPDATE` waits, re-evaluates its `WHERE` against the committed row, matches 0 rows [PG: transaction-iso], and Hibernate raises `OptimisticLockException` → 409.
- **Subtlety:** Hibernate compares against the version it **loaded in this transaction**, not the version the **client** sent. If the other edit committed *before* this transaction loaded the row, Hibernate sees no conflict. So the service must check `request.version == entity.version` explicitly after loading (or load with the client's version as the expected one) → 409 `stale-version`. A shared helper and an ArchUnit/reflection test (ADR-005 risk) enforce this.
- **Retry:** **never automatic**. The user must see the other change (A-11).
- **Tests:** WED-2: two threads edit the wedding with the same version → one 200 and one 409 with the current version; the sequential variant (edit, commit, then edit with the old version) → 409.

## 11. Retention and anonymization job (PRV-2, D-11, D-23, US-08)

- **Invariant:** for each wedding past its retention date, all guest PII listed in [DATABASE_DESIGN §6](DATABASE_DESIGN.md#6-pii-inventory-and-retention) is anonymized exactly once (idempotent), and aggregate counts are unchanged.
- **Transactions:**
  1. **Trigger (wedding module, daily):** `wedding.retention_due()` (definer; the 12-month cutoff is fixed inside the function, TENANCY §4.3) → for each wedding, in its **own** short transaction: `UPDATE wedding.wedding SET retention_published_at = now() WHERE id = :w AND retention_published_at IS NULL` and, only if 1 row changed, publish `WeddingRetentionDue` (registry row, same transaction). Exactly one publication per wedding, even if two job runs overlap. **No advisory lock:** HLD §10 proposed `pg_try_advisory_xact_lock` for singleton jobs, but a transaction-level lock only lasts as long as its transaction. Holding it across the per-wedding loop would keep an outer connection idle in transaction (killed after 60 s by `idle_in_transaction_session_timeout`) and use a second pooled connection. The conditional `UPDATE` already makes overlapping runs safe; at worst two instances both call the discovery function, and the second one's updates match 0 rows. The lifecycle job (`WHERE status = :from`) is the same.
  2. **Consumers** (`guest`, `invitation`; each in its own registry transaction with `app.wedding_id` bound): set-based, guarded updates, e.g.
     ```sql
     UPDATE guest.guest
        SET first_name = 'Guest', last_name = NULL, email = NULL, phone = NULL, notes = NULL,
            name_key = 'guest', email_key = NULL, phone_key = NULL,
            anonymized_at = now(), version = version + 1, updated_at = now()
      WHERE wedding_id = :w AND anonymized_at IS NULL;
     ```
     `invitation`: `rsvp_response.dietary_notes = NULL`, `DELETE FROM rsvp_submission WHERE wedding_id = :w`, token columns nulled with `anonymized_at`. `seating` holds no guest PII and has nothing to do (the HLD §6.1 listing of `seating` as a consumer is unnecessary).
- **Locks:** the bulk `UPDATE` locks the wedding's rows in scan order, not in id order. That's acceptable only because nobody else writes then: the wedding is `ARCHIVED` (writes rejected by `WeddingAccess`, WED-4), or `CANCELLED` 12 months ago. A stray concurrent edit would wait, or fail with `stale-version` afterwards because `version` was bumped. A deadlock, if it ever happened, fails the consumer, and the registry resubmits it.
- **Failure:** consumer failures stay visible as incomplete or failed publications (HLD §6.4 metric). A partial state (guest done, invitation not yet) converges on resubmission.
- **Tests (US-08):** run the job → PII columns null or placeholder, dashboard aggregates identical before and after; run again → 0 rows changed; a `CANCELLED` wedding uses the earlier of the cancellation and event dates; deliver `WeddingRetentionDue` twice → same result.

---

## Further operations (not in the brief's list, but they need a protocol)

## 12. Membership changes and the last owner (extra)
- **Invariant:** every wedding keeps at least one `OWNER` **while it is `PLANNING` or `COMPLETED`** (IAM-6, PRV-4). *(Amended by D-47 / Phase 4, 2026-12-16: on an `ARCHIVED` or `CANCELLED` wedding the last `OWNER` may leave, so account deletion is never stuck between D-39 and D-37. Demoting the last `OWNER` without leaving is still refused on every status. Such a wedding stays with its workspace, read-only, until retention anonymizes it or the workspace owner deletes their account, LLD §6.8 case A′.)*
- **Protocol:** **L1** `SELECT … FROM wedding.wedding WHERE id = :w FOR NO KEY UPDATE` → **re-read the actor's own `wedding_member` row in a new statement and re-apply the requirement** (no longer a member → 404; `OWNER` needed to change a role or remove someone else → 403; the `WeddingAccess` check before L1 can be stale, e.g. two owners removing each other) → count owners → update or delete the member (version-checked) → audit. Fewer than 1 owner afterwards → 409 `last-owner` (*new*), except when the last `OWNER` removes themselves from an `ARCHIVED`/`CANCELLED` wedding (D-47; the status is read under the same L1 lock, so it can't change in between). Adding members (invite acceptance) can't break the invariant and doesn't take L1.
- **Test:** two owners demote themselves concurrently → one succeeds, one gets `last-owner`; two owners demote each other concurrently → one succeeds, the other is no longer an `OWNER` under L1 → 403 (one `OWNER` left either way). Two owners remove each other from an `ARCHIVED` wedding concurrently → one 204, one 404, one `OWNER` left. An `OWNER` demoted while their own demotion of a third `OWNER` waits on L1 → 403. **D-47:** the last `OWNER` leaves a cancelled wedding → 204, and the wedding has no `OWNER`; demoting the last `OWNER` of a cancelled wedding → `last-owner`; the last `OWNER` leaving a `PLANNING` wedding → `last-owner`.

## 13. Seat requirement change (D-19, `GuestSeatRequirementChanged`) (extra)
- **Invariant:** §2's, when an infant's `needs_seat` flips.
- **Protocol (L4 → L6 → L7):** the guest module **locks the guest row first** (`SELECT … FOR NO KEY UPDATE`; check in Phase 6 which SQL Hibernate emits for `PESSIMISTIC_WRITE`; a native query is the fallback), then publishes the event. The `seating` listener reads the guest's **committed** assignment. If there is none, nothing to do. Otherwise it takes L6 on that table, counts, and for false→true with `count + 1 > capacity` throws → whole transaction rolls back → 409 `capacity-exceeded`; else `UPDATE seat_assignment SET takes_seat = :v` (L7).
- **Why no race with §2:** an in-flight assignment of the same guest holds L4 `FOR SHARE`, which conflicts with this `FOR NO KEY UPDATE`. Assignment first: the flip waits, then sees the committed assignment and re-checks capacity under L6. Flip first: the assignment's `FOR SHARE` waits, then reads the new `needs_seat`.
- **Test:** an infant flip racing an assignment to the same nearly full table, both forced orders → never over capacity, and `takes_seat = needs_seat` afterwards.

## 14. Email queue claim and coalescing (NTF-2, D-18) (extra; HLD §13.5)
- **Claim:** `notification.claim_due_emails` (definer) selects the due rows with `FOR UPDATE SKIP LOCKED` in a `MATERIALIZED` CTE and then runs `UPDATE … SET status = 'SENDING', attempts = attempts + 1, claimed_until = now() + lease FROM` that CTE (TENANCY §4.3). The CTE is evaluated once; a `WHERE id IN (SELECT … LIMIT n FOR UPDATE SKIP LOCKED)` subquery can be rescanned and claim more than `n` rows. Two workers (a rolling deploy) never claim the same row, and a crashed worker's rows become claimable when the lease expires. Only rows with `attempts < 6` are claimable. A row that crashes the worker every time therefore stops after 6 claims, and `reap_dead_emails` turns it into `FAILED` (`MAX_ATTEMPTS`) with an `EmailFailed{permanent}` event (TENANCY §4.3). Before each send, the worker re-checks its claim with a guarded update (`status = 'SENDING' AND attempts = :attempt AND claimed_until > now()`) that also extends the lease, so a pass that outlived its lease never sends a row another instance has re-claimed. The send happens **outside** any DB transaction; the result is recorded in a new transaction (`email_attempt` insert, status update, `EmailDispatched`/`EmailFailed`).
- **Coalescing upsert (RSVP transaction, L8):**
  ```sql
  INSERT INTO notification.email_message (id, wedding_id, kind, content_ref, recipient_email, locale,
                                          coalesce_key, not_before, first_enqueued_at)
  VALUES (:id, :w, 'RSVP_CONFIRMATION', :householdId, :email, :locale,
          'rsvp-confirm:' || :householdId, now() + interval '5 minutes', now())
  ON CONFLICT (coalesce_key) WHERE status = 'PENDING'
  DO UPDATE SET not_before = LEAST(now() + interval '5 minutes',
                                   notification.email_message.first_enqueued_at + interval '15 minutes'),
                recipient_email = EXCLUDED.recipient_email, updated_at = now();
  ```
  The partial unique index is the arbiter (`index_predicate` inference [PG: sql-insert]). If the worker has already claimed the pending row (status `SENDING`), it no longer matches the arbiter, so a **new** pending row is inserted, and a second, later email reflects the newer answers. That's correct: the content is rendered from current state at send time (D-18).
- **Tests:** 5 edits within 5 minutes → 1 email; continuous edits → the email goes out ≤ 15 minutes after the first; an edit racing a claim → at most one pending row at any time, and no lost final state.

## 15. Accepted races (documented, no lock)
1. **Lifecycle transition versus in-flight writes (WED-4, INV-7).** The hourly job sets `COMPLETED`/`ARCHIVED` with a conditional update; writers don't lock the wedding row. A write (or an RSVP) that started just before the transition can commit just after it. Making every write take `FOR SHARE` on the wedding row would close this, at the cost of one more lock on every write path. The window is one in-flight transaction, at 00:00 local time the day after the event (or 30 days later), when nobody edits, and no invariant other than "read-only from now on" is affected. **Since D-37 the same race applies to a user's cancellation** (`PLANNING → CANCELLED`, which makes the wedding read-only like `ARCHIVED`), and that can happen at any time of day. The outcome is the same and still acceptable: only writes already in flight at that moment can commit just after the cancellation, and the wedding is read-only for everything after it. **Accepted.**
   - **Invite creation versus cancellation or archiving** *(Phase 4, 2026-12-16, PR #10 review)*. Cancellation and the `→ ARCHIVED` transition revoke every pending co-owner invite in the same transaction (L1 → L1a → L8, LLD §5.1). A `createMemberInvite` that passed `WeddingAccess` before the transition can commit its invite afterwards, so the revocation's `UPDATE` didn't see it. Two backstops make this harmless: acceptance checks the wedding status after binding and returns the generic `invalid-invite` on a read-only wedding (TEN §4.2), and the `MEMBER_INVITE` email renderer cancels the message when the wedding is read-only or the invite is no longer pending (LLD §3.2), so no dead link goes out. The orphaned invite expires after 7 days and is purged. **Accepted.**
2. **Wedding deletion versus concurrent writes (WED-6, a should-have).** Deletion locks the wedding (L1 `FOR UPDATE`) and deletes children through each module's listener. A concurrent writer's deferred FK check to `wedding.wedding` takes `FOR KEY SHARE` at commit, which conflicts with the deletion's `FOR UPDATE`. If that writer holds a row the deletion is about to delete, a deadlock is possible; PostgreSQL resolves it with `40P01`, the writer retries and then gets 404. **Accepted**, because typed confirmation by an owner (WED-6) makes it rare. WED-6's in-transaction `WeddingDeleted` event is missing from HLD §6.2 (Q-17).

## 16. Revoke/regenerate versus RSVP and rendering (INV-6)
- Regenerate/revoke is `UPDATE invitation … WHERE id = :i` (changes the uniquely indexed `token_hash`, so it takes `FOR UPDATE` [PG: explicit-locking]) → it waits for an in-flight RSVP holding L2. That RSVP commits under the old token, which was valid when it started.
- An RSVP that resolved the token **before** the regeneration but locks **after** it sees `token_generation` changed (§5 step 2) → 404 `invalid-invitation`. The old link stops working immediately (INV-6) even for requests already in flight.
- A queued invitation email whose `content_version` ≠ the current `token_generation` is cancelled at render time (HLD §6.3).
- **Test:** regenerate racing an RSVP with the old token, both forced orders → the old token never writes after the regeneration commits.
