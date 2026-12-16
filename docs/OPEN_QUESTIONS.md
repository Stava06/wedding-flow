# Open Questions

Each question lists a recommended answer. Questions that block a phase are marked **(blocks Phase N)**.

## Open

### Q-08 — Production email provider (decide by deployment)
Candidates: Amazon SES, Resend, Postmark, Brevo, Mailgun. Compared in [ADR-006](adr/ADR-006-hosted-demo-topology.md#email-provider-q-08). **Recommended:** Resend free tier for the demo (3,000/month, 100/day, webhooks, `Idempotency-Key` support); SES for a real product. The 100/day cap means bulk sends span days.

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
| D-20 (Q-13) | Cross-module foreign keys | Allowed **only** to another module's primary key or `(wedding_id, id)` key. Each owning module deletes its own rows through in-transaction events. Cross-module FKs are `NO ACTION DEFERRABLE INITIALLY DEFERRED`. Two exceptions: `audit` has no FK to `wedding.wedding`, so the append-only log survives deleting a wedding (2026-12-16); and D-32 allows one FK to a non-primary key (the household-level RSVP FK) |
| D-21 (Q-13 follow-up) | RLS and migrations | A dedicated Flyway/owner role with `BYPASSRLS`, used only for migrations. The app runtime role has no bypass. `FORCE ROW LEVEL SECURITY` stays on as defence in depth (under this setup it filters no current role; see ADR-003 §5). Testcontainers tests prove that a backfill migration updates rows and that the app role can't bypass RLS (2026-12-16) |
| D-22 (Q-10) | Guest link format | Token in the URL fragment (`/rsvp#<token>`), sent by the SPA as `Authorization: Invitation <token>`, with a log-scanning test (2026-12-16) |
| D-23 (Q-11) | Lifecycle dates | `PLANNING → COMPLETED` automatically at 00:00 on the day after the event, in the wedding's timezone. For a `CANCELLED` wedding, guest PII is anonymized 12 months after the earlier of the cancellation date and the original event date. A cancellation can't be undone (2026-12-16) |
| D-24 (Q-12) | Session lifetime | BFF session: 24 h idle, 7 days absolute, aligned with Keycloak. **OIDC back-channel logout is a must-have** (verify it works with JDBC sessions in Phase 3) (2026-12-16) |
| D-25 (Q-07) | Hosted demo target | One 8 GB VM running Docker Compose; OVH VPS-2 primary (read its contract terms before buying), Hetzner if in stock, Fly.io as fallback. Nothing gets provisioned until the Phase 10 approval (2026-12-16) |
| D-26 (Q-15) | Co-owner invite acceptance | Only a user signed in with the invited, **verified** email (case-insensitive) can accept; anyone else gets the generic "invite not valid" response. If the partner signs up with another address, the owner re-invites it (2026-12-16) |
| D-27 (Q-16) | Moving a guest between households (GST-8) | Kept. New in-transaction event `GuestHouseholdChanged`: `invitation` deletes the guest's answer and bumps both households' `rsvp_version` (Phase 3) (2026-12-16) |
| D-28 (Q-17) | Wedding deletion (WED-6) | New in-transaction event `WeddingDeleted`; each module deletes its own rows; `notification` cancels and purges queued mail via `OutboundEmails.cancelAll(weddingId)` (2026-12-16) |
| D-29 (Q-18) | Global lock order | invitation → household → guest → seating table → seat assignment (full order in CONCURRENCY §0.2), replacing HLD §5.2's order; HLD updated in Phase 3 (2026-12-16). Phase 4 placed co-owner invites (`member_invite`, level L1a) between the wedding and the invitation (PR #10 review, no change to the decision) |
| D-30 (Q-19) | Audit log retention | 24 months, then deleted by a daily purge; review before any real-customer launch (2026-12-16) |
| D-31 (Q-20) | Backups vs erasure | Accept for the demo: disclose ~8-week backup retention in the privacy notice (PRV-6); re-run retention after every restore; replay `GUEST_ERASED` audit entries when the old DB is readable (2026-12-16) |
| D-32 (Q-21) | Household-level RSVP FK | One D-20 exception: `invitation.rsvp_response (wedding_id, household_id, guest_id) → guest.guest (wedding_id, household_id, id)`, key-only and deferrable (2026-12-16) |
| D-33 (Q-22) | `Idempotency-Key` | Required on `POST …/invitations/send` and `POST …/imports/{id}/commit` (400 when missing); to be written into ADR-005 / the API design in Phase 4 (2026-12-16) |
| D-34 (Q-23) | Slice order | Email queue (`notification`) moves into slice 7.2 (V5); `invitation.invitation` and the `HouseholdCreated` listener into slice 7.3 (V6 guest, V7 invitation); sending, reveal and regenerate stay in 7.4 (2026-12-16) |
| D-35 (Q-L1) | Lock order of in-transaction listeners (end-of-transaction rule) | A listener takes its locks above the producer's rows top-down, immediately; its deletes of lower-level rows run in a before-commit end-of-transaction phase (LLD §4.2, §7.4). Fixes the CONCURRENCY §7 deadlock between household deletion and deletion of one of its guests (2026-12-16) |
| D-36 (Q-L2) | Lock wait timeout (`55P03`) | Not retried on the server: 503 `temporarily-unavailable` with `Retry-After: 1`, and the SPA retries once. `40P01`/`40001` are still retried on the server (3 attempts in total) (LLD §7.2, amends CONCURRENCY §0.3) (2026-12-16) |
| D-37 (Q-L3) | Writes on a `CANCELLED` wedding | Read-only like `ARCHIVED`: `WRITE` intents get 409. `DELETE` intents (wedding deletion, PRV-3 single-guest erasure, account-deletion internals) and `READ` (including the export) stay allowed (LLD §3.2, §5.1) (2026-12-16) |
| D-38 (Q-L4) | A plus-one moved to another household (GST-8) | Its `origin` becomes `MANUAL`: a regular guest managed by the couple, no longer counted against any household's allowance (LLD §6.6) (2026-12-16) |
| D-39 (Q-L5) | Account deletion while the last `OWNER` of a wedding in someone else's workspace | Blocked: 409 `last-owner` naming the wedding, shown as a blocker in the deletion preview so the user can promote someone first (LLD §6.8 case C) (2026-12-16) |
| D-40 (Q-L8) | DB deltas for V3–V5 | Δ1: `notification.reap_dead_emails()` also returns `kind, content_ref, request_ref` (V5). Δ3: `wedding.weddings_in_my_personal_workspace()` and the caller-checked `wedding.co_owner_personal_workspace_id(p_wedding_id, p_user_id)` (only when `p_user_id` is an `OWNER` and the caller is a member or the owner of the wedding's workspace) replace `identity.personal_workspace_id` (V3). Δ2 dropped; the existing `audit.purge_expired_audit_entries()` stays (TENANCY §4.3) (2026-12-16) |
| D-41 (Q-A1) | Edge rate limiting in Caddy (needs a non-standard build) | "App limits only (Recommended)". No Caddy rate limiting in the MVP; standard Caddy image (keeps `request_body max_size`); the app's token buckets are the only rate limits (API.md §A8); revisit in Phase 10 (2026-12-16) |
| D-42 (Q-A2) | Who may download the guest-list CSV export (GST-7) | "EDITOR and OWNER (Recommended)". `exportGuests` needs `EDITOR`; a `VIEWER` gets 403 (API.md §B5) (2026-12-16) |
| D-43 (Q-A3) | Minimum password length (Keycloak realm, email+password accounts) | "15 characters (Recommended)". Minimum 15, maximum ≥ 64, a breached/common-password blocklist, no composition rules (NIST SP 800-63B-4); Google sign-in unaffected (THREAT_MODEL §6) (2026-12-16) |
| D-44 (Q-A4) | Dashboard response rate (DSH-3) | "Households answered (Recommended)". Response rate = households that submitted ÷ households invited (API.md §B8) (2026-12-16) |
| D-45 (Q-A5) | CSRF cookie name | "__Host-XSRF-TOKEN (Recommended)". Cookie `__Host-XSRF-TOKEN` (Secure, `Path=/`, no `Domain`), header `X-XSRF-TOKEN`, via `csrf.spa()`; verified by spike S10 (API.md §A10, LLD §9.1, §12) (2026-12-16) |
| D-46 (Q-A6) | Unique seating-table names per plan | "Unique, case-insensitive (Recommended)". Unique index `(wedding_id, plan_id, lower(name))` on `seating.seating_table` in V10; a duplicate → 409 `name-taken` (DATABASE_DESIGN §4.5) (2026-12-16) |
| D-47 (Q-A7) | Account deletion vs read-only weddings (D-37 × D-39) | "Allow membership changes (Recommended)". New `AccessIntent.MEMBERSHIP` (role changes and leaving) is allowed on `ARCHIVED`/`CANCELLED` weddings: an `OWNER` may promote someone, any member may leave, and the last `OWNER` may leave, so account deletion is never stuck. Such a wedding stays with its workspace, read-only, until retention or the workspace owner's account deletion. Demoting the last `OWNER` is still refused on every status; co-owner invites can't be accepted on a read-only wedding (API.md §B0, §B2; LLD §3.2, §6.8; CONCURRENCY §12) (2026-12-16) |
| D-48 (Q-14) | Build tool | "Maven (Recommended)". Maven with the committed wrapper (`mvnw`) (2026-12-16) |
| D-49 (Q-L6) | CSV parser | "FastCSV (Recommended)". FastCSV (MIT, no transitive dependencies) for GST-5; exact version and licence confirmed when it is added (2026-12-16) |
| D-50 (Q-L7) | UUIDv7 generator | "In-house generator (Recommended)". In-house RFC 9562 §5.7 generator, monotonic within a millisecond, with property tests; no dependency (2026-12-16) |
| D-51 | TypeScript client generator | "Orval (Recommended)". Orval (API.md §C3; fetch client + TanStack Query hooks); its OpenAPI 3.1 support is checked in the first Phase 6 PR that uses it, fallback: springdoc emits 3.0 (2026-12-16) |
| D-52 (UX-Q1) | Where the RSVP page keeps the token | "sessionStorage, per tab (Recommended)". After `replaceState`, the token lives in per-tab `sessionStorage`; deleted on `invalid-invitation`; a newer link in the same tab overwrites it (UX.md §14) (2026-12-16) |
| D-53 (UX-Q2) | Unsaved edits on session expiry | "No drafts, offer copy (Recommended)". No drafts in browser storage; the expiry modal offers "Copy my changes" (2026-12-16) |
| D-54 (UX-Q3) | Answers the couple receives by phone | "Use the household's link (Recommended)". The couple opens the household's link and fills in the form; its side effects (UX.md §14) are accepted; a couple-side "Record answer" endpoint is post-MVP (2026-12-16) |
| D-55 (UX-Q4) | Portal language preference | "Browser-local now (Recommended)". A browser-local override of `Me.user.locale`; `PATCH /users/me { locale }` later, with NTF-3 (2026-12-16) |
| D-56 (UX-Q5) | Dark mode | "Light and dark (Recommended)". Both themes ship in the MVP (DESIGN_TOKENS §1) (2026-12-16) |
| D-57 (UX-Q6) | Who sees dietary notes in the portal | "EDITOR and OWNER (Recommended)". Dietary notes are shown to `EDITOR`+ only; `VIEWER`s see meal choices and counts (applies when API gap G-1 is added) (2026-12-16) |
| D-58 (A-11) | Polling instead of push | "Polling is fine (Recommended)". Pages poll every 10–15 s; no WebSockets/SSE in the MVP (2026-12-16) |
| D-59 | UI component approach (DESIGN_TOKENS §10) | "React Aria + Tailwind (Recommended)". React Aria Components (unstyled, accessible primitives, incl. keyboard drag-and-drop for SEAT-3) + Tailwind, with the design tokens as CSS custom properties (DESIGN_TOKENS §9, option A of §10); applied in the frontend scaffold PR (2026-12-16) |

Where they live. D-48…D-51 (Phase 6 dependency gate), D-52…D-58 (UX answers) and D-59 (UI component approach): recorded here; the UX ones apply to [UX.md](ux/UX.md), D-59 to [DESIGN_TOKENS §10](ux/DESIGN_TOKENS.md#10-component-approach-recommendation-for-the-phase-6-dependency-gate) and `web/`. The UX API gaps G-1…G-8 (UX.md §13) are not yet in API.md and will be added in a follow-up PR before the slices that use them. ADRs (Phase 1 ADR-001…006 and Phase 2 ADR-007…009, all **Accepted** 2026-12-16): D-04/D-10/D-20/D-21 → [ADR-003](adr/ADR-003-multi-tenancy.md); D-08/D-09/D-16/D-24 → [ADR-004](adr/ADR-004-authentication.md) (D-45 added as an amendment note); D-12 → [ADR-005](adr/ADR-005-api-design.md) (amended by API.md §A16); D-02 (budget)/D-25 → [ADR-006](adr/ADR-006-hosted-demo-topology.md) (D-41 added as an amendment note). Architecture: D-06/D-14/D-15/D-18 → [HLD](architecture/HLD.md) §6 and §9; D-22 → HLD §9; D-27/D-28/D-35…D-39 → [LLD](architecture/LLD.md) (Phase 3). Database (`docs/database/`): D-26/D-29/D-32/D-34 → TENANCY, CONCURRENCY, DATABASE_DESIGN, MIGRATIONS; D-35/D-36/D-38 → CONCURRENCY; D-39/D-40 → TENANCY; D-30/D-31 → OPERATIONS. API design (Phase 4): D-33; D-41…D-47 → [API.md](api/API.md) ("Decisions raised by the API design") and [THREAT_MODEL](security/THREAT_MODEL.md) (D-41, D-43, D-45, D-47), applied to HLD, LLD, CONCURRENCY, DATABASE_DESIGN, MIGRATIONS and TENANCY by the Phase 4 bookkeeping PR (API.md §C4). Product decisions (D-01, D-03, D-05, D-07, D-11, D-13, D-17, D-19) stay in the PRD.
