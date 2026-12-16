# Open Questions

Each question lists a recommended answer. Questions that block a phase are marked **(blocks Phase N)**.

## Open

### Q-08 — Production email provider (decide by deployment)
Candidates: Amazon SES, Resend, Postmark, Brevo, Mailgun. Compared in [ADR-006](adr/ADR-006-hosted-demo-topology.md#email-provider-q-08). **Recommended:** Resend free tier for the demo (3,000/month, 100/day, webhooks, `Idempotency-Key` support); SES for a real product. The 100/day cap means bulk sends span days.

### Q-14 — Build tool (Phase 6)
**Recommended:** Maven (wrapper), for its declarative build and the springdoc Maven plugin used by the drift check. Gradle is equally viable; this is the owner's preference.

### Q-15 — Must a co-owner invite be accepted by the invited e-mail address? (blocks slice 7.2)
IAM-6 sends an invite to an address; anyone holding the link and signed in could accept it. [TENANCY §4.2](database/TENANCY_AND_SECURITY.md#42-co-owner-invite-lookup-iam-6-hld-85). **Recommended:** yes: acceptance requires the signed-in user's **verified** e-mail (from Keycloak) to equal the invite's address, case-insensitively; otherwise the same generic "invite not valid" response. The owner re-invites if the partner signs up with another address. This stops a forwarded or leaked link from granting `OWNER`.

### Q-16 — Moving a guest to another household (GST-8, should-have) needs a new in-transaction event
The guest's RSVP answer is filed under the old household's invitation. HLD §6.2 has no event for "household changed", so `invitation` can't move or drop the answer in the same transaction. **Recommended:** add `GuestHouseholdChanged` (in-transaction; the `invitation` listener deletes the guest's answer and bumps both households' `rsvp_version`) in the Phase 3 LLD, or leave "move" out of GST-8 for the MVP.

### Q-17 — Wedding deletion (WED-6, should-have) needs a `WeddingDeleted` in-transaction event
With D-20's deferrable `NO ACTION` FKs, deleting a wedding needs `guest`, `invitation` and `seating` to delete their rows in the same transaction, and `notification` to cancel and purge queued mail. HLD §6.2 doesn't list this event. **Recommended:** add `WeddingDeleted` (in-transaction) to the Phase 3 event catalog together with `OutboundEmails.cancelAll(weddingId)`; the concurrency caveat is in [CONCURRENCY §15](database/CONCURRENCY.md#15-accepted-races-documented-no-lock).

### Q-18 — Amend HLD §5.2's seating lock order (blocks slice 7.8)
HLD §5.2 says a seat assignment locks the seating table **before** the invitation row. Once the guest row is locked too (needed to read `needs_seat` consistently, D-19), that order allows a three-way deadlock between an assignment, an RSVP that removes a plus-one, and a `needs_seat` change ([CONCURRENCY §0.2](database/CONCURRENCY.md#02-the-lock-hierarchy-deadlock-freedom)). **Recommended:** adopt the global order invitation → household → guest → seating table → seat assignment, and update HLD §5.2 in the Phase 3 LLD. The D-15 write-skew fix is unchanged.

### Q-19 — Retention of the audit log
`audit.audit_entry` holds no PII by design (ids only), but actor ids are pseudonymous personal data, and the table survives wedding deletion (D-20). **Recommended:** keep audit entries for 24 months, then delete them with a daily purge; review before any real-customer launch.

### Q-20 — Backups versus erasure and anonymization
Backups (14 daily + 8 weekly, ADR-006) keep guest PII for up to about 8 weeks after it was anonymized or erased in the live database. A full restore can undo up to 24 h of erasures (PRV-3) when the old database is unreadable. [OPERATIONS §2.3](database/OPERATIONS.md#23-privacy-duties-after-a-restore). **Recommended:** accept both for the demo: disclose the backup retention in the privacy notice (PRV-6), re-run retention right after every restore, and replay `GUEST_ERASED` audit entries when the old database is still readable.

### Q-21 — Allow one more cross-module FK key shape: `(wedding_id, household_id, id)` (D-20 exception)
D-20 limits cross-module FKs to a primary key or a `(wedding_id, id)` key. A DB-level guarantee that an RSVP answer belongs to a member of **its own** household (RSVP-2, against an intra-wedding IDOR through client-supplied guest ids) needs `invitation.rsvp_response (wedding_id, household_id, guest_id) → guest.guest (wedding_id, household_id, id)`. The design currently enforces this in the application only ([TENANCY §2.2](database/TENANCY_AND_SECURITY.md#22-cross-household-integrity-rsvp-2)). **Recommended:** allow this single exception. It's still key-only and deferrable, costs one extra unique index on `guest.guest`, and makes GST-8 depend on Q-16.

### Q-22 — Make `Idempotency-Key` required on invitation send and import commit
ADR-005 §5 calls the header optional. INV-4 ("a retried send never emails the same household twice for the same request") can't hold for a client that doesn't send one. **Recommended:** required on `POST …/invitations/send` and `POST …/imports/{id}/commit` (400 when missing); confirm in Phase 4.

### Q-23 — Create the invitation table in slice 7.3 instead of 7.4
INV-1 creates the invitation in the same transaction as its household. If 7.3 ships households before the invitation table exists, 7.4 must backfill invitations, which needs the AES key and so can't be a SQL migration ([MIGRATIONS §3](database/MIGRATIONS_AND_ENVIRONMENTS.md#3-planned-migration-sequence-proposal-numbers-are-assigned-by-the-orchestrator)). **Recommended:** move `invitation.invitation` and the `HouseholdCreated` listener into slice 7.3 (sending, reveal and regenerate stay in 7.4). In the same spirit, the e-mail queue (`notification`) moves into slice 7.2, because IAM-6 co-owner invites are e-mailed (MIGRATIONS §3, V5). Orchestrator and owner decide.

### Q-01 — Final product name and domain (low priority)

## Resolved

| ID | Question | Decision (2026-12-15) |
|---|---|---|
| D-01 | Who is the MVP for? | Couples first, each with a personal workspace; planners later |
| D-02 | Goal and budget | Portfolio project that could become a product; hosted demo ≤ $20/month |
| D-03 | Market and language | International, English-first; Hebrew RTL second; GDPR baseline |
| D-04 | Who owns a wedding | A workspace owns the wedding; people join as wedding members |
| D-05 | Vendors | Records owned by a workspace, with no login; platform-wide identity with the vendor portal |
| D-06 | Invitation delivery | Email through a provider abstraction, plus a copyable link; no paid SMS or WhatsApp |
| D-07 | What one invitation covers | One invitation and token per household; an RSVP for each person; a cap on extra guests |
| D-08 | Identity provider | Keycloak; code relies only on standard OIDC |
| D-09 | Web authentication | BFF session cookie inside the monolith; Bearer JWT for mobile later |
| D-10 | Row-Level Security | Switched on after the first vertical slice; schema RLS-ready from V1 |
| D-11 | Data retention | Archived 30 days after the event; guest PII anonymized after 12 months; CSV export; erasure on request |
| D-12 | API contract | Code-first (springdoc), `contracts/openapi.yaml` committed, CI drift check |
| D-13 | Documentation | About 15 files instead of the full tree in the brief |
| D-14 (Q-02) | Copy link when tokens are hashed | Store the SHA-256 hash (lookup) plus an AES-GCM encryption of the token, with the key outside the DB; never store the plaintext |
| D-15 (Q-03) | A seated guest declines | Keep the assignment and flag it as needing attention; it counts toward capacity until resolved; the flag clears if the guest confirms again |
| D-16 (Q-04) | Sign-in methods | Email/password with verification, plus Google, both through Keycloak |
| D-17 (Q-05) | Account deletion with a shared wedding | Transfer the wedding to the co-owner's personal workspace; delete the user's other weddings after a warning |
| D-18 (Q-06) | Guest confirmation email | Yes, when a contact email exists; a summary only, with no link; quick edits combined into one email |
| D-19 (Q-09) | Children and infants and seats | Adults and children always take a seat; infants only when `needs_seat` is set |
| D-20 (Q-13) | Cross-module foreign keys | Allowed **only** to another module's primary key or `(wedding_id, id)` key. Each owning module deletes its own rows through in-transaction events. Cross-module FKs are `NO ACTION DEFERRABLE INITIALLY DEFERRED`. **Exception:** `audit` has no FK to `wedding.wedding`, so the append-only log survives deleting a wedding (2026-12-16) |
| D-21 (Q-13 follow-up) | RLS and migrations | A dedicated Flyway/owner role with `BYPASSRLS`, used only for migrations. The app runtime role has no bypass. `FORCE ROW LEVEL SECURITY` stays on as defence in depth (under this setup it filters no current role; see ADR-003 §5). Testcontainers tests prove that a backfill migration updates rows and that the app role can't bypass RLS (2026-12-16) |
| D-22 (Q-10) | Guest link format | Token in the URL fragment (`/rsvp#<token>`), sent by the SPA as `Authorization: Invitation <token>`, with a log-scanning test (2026-12-16) |
| D-23 (Q-11) | Lifecycle dates | `PLANNING → COMPLETED` automatically at 00:00 on the day after the event, in the wedding's timezone. For a `CANCELLED` wedding, guest PII is anonymized 12 months after the earlier of the cancellation date and the original event date. A cancellation can't be undone (2026-12-16) |
| D-24 (Q-12) | Session lifetime | BFF session: 24 h idle, 7 days absolute, aligned with Keycloak. **OIDC back-channel logout is a must-have** (verify it works with JDBC sessions in Phase 3) (2026-12-16) |
| D-25 (Q-07) | Hosted demo target | One 8 GB VM running Docker Compose; OVH VPS-2 primary (read its contract terms before buying), Hetzner if in stock, Fly.io as fallback. Nothing gets provisioned until the Phase 10 approval (2026-12-16) |

Where they live as ADRs (Phase 1, all **Accepted** 2026-12-16): D-08/D-09/D-16 → [ADR-004](adr/ADR-004-authentication.md); D-04/D-10/D-20/D-21 → [ADR-003](adr/ADR-003-multi-tenancy.md); D-24 → ADR-004; D-25 → ADR-006; D-22 → HLD §9; D-12 → [ADR-005](adr/ADR-005-api-design.md); D-02 (budget) → [ADR-006](adr/ADR-006-hosted-demo-topology.md); D-06/D-14/D-15/D-18 → [HLD](architecture/HLD.md) §6 and §9. Product decisions (D-01, D-03, D-05, D-07, D-11, D-13, D-17, D-19) stay in the PRD.
