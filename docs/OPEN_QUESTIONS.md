# Open Questions

Each question lists a recommended answer. Questions that block a phase are marked **(blocks Phase N)**.

## Open

### Q-07 — Hosted demo topology (Phase 1) — **PROPOSED in [ADR-006](adr/ADR-006-hosted-demo-topology.md)**
Proposal: one 8 GB VM running Docker Compose (Caddy, app, Keycloak, Postgres 18), with nightly encrypted dumps to free-tier object storage, for about €7–13/month excl. VAT.
- **Primary: OVHcloud VPS-2** (€7.21/month excl. VAT). Every Hetzner cloud plan, Cost-Optimized and Regular Performance, showed as "currently unavailable" on 2026-12-16. OVH's contract terms haven't been read yet.
- Hetzner CX33/CAX21 if in stock.
- Fly.io + managed Postgres (about $19–24) is the fallback.
- Railway and Render are over budget once Keycloak's ~1.25 GB is counted.

**Owner:** accept OVH as the primary choice (after reading its terms), or pick another.

### Q-08 — Production email provider (decide by deployment)
Candidates: Amazon SES, Resend, Postmark, Brevo, Mailgun. Compared in [ADR-006](adr/ADR-006-hosted-demo-topology.md#email-provider-q-08). **Recommended:** Resend free tier for the demo (3,000/month, 100/day, webhooks, `Idempotency-Key` support); SES for a real product. The 100/day cap means bulk sends span days.

### Q-10 — Guest link format (Phase 1, refines D-14 / RSVP-8)
**Recommended:** the token goes in the URL fragment (`/rsvp#<token>`), and the SPA sends it as `Authorization: Invitation <token>`.
- What this achieves: the token is not in any URL sent to a server, so it can't appear in request lines, access-log URLs or `Referer`, and link scanners that don't run JavaScript never send it.
- The header is redacted by Caddy's access log by default (Caddy redacts `Authorization` but would log a custom `X-` header in full).
- What it does **not** guarantee: the token is still present in the browser, in app memory, and in any log someone configures to record the `Authorization` header. A log-scanning test covers the logs we control.

Alternative: the token in the path (`/r/<token>`). Simpler, but the token is in every request line, so it needs log scrubbing at every hop. See [HLD §9.2](architecture/HLD.md#92-link-format-and-public-endpoints).

### Q-11 — Lifecycle trigger dates (Phase 1, WED-3/4, PRV-2)
(a) When does `PLANNING → COMPLETED` happen? **Recommended:** automatically at 00:00 on the day after the event, in the wedding's timezone. (b) A `CANCELLED` wedding: anonymize guest PII 12 months after the cancellation date, or after the original event date? **Recommended:** whichever is earlier. (c) Can an owner un-cancel? **Recommended:** no.

### Q-12 — Session lifetime and account disable (Phase 1, IAM-7)
**Recommended:** 24 h idle and 7 days absolute for the BFF session, with Keycloak's SSO session settings aligned.

Gap: disabling a user in Keycloak doesn't end their existing app session before it expires, because no refresh token is stored. Wedding membership is still re-checked on every request. **Recommended:** make OIDC back-channel logout a must-have, subject to a Phase 3 check with JDBC sessions. Otherwise, shorten the absolute lifetime (e.g. 24 h).

### Q-13 — Cross-module FKs (blocks Phase 2)
DB-level referential integrity across module schemas bends the "never use another module's tables" rule. These are the crossings:
- `seating.assignment → guest.guest` (SEAT-6)
- `invitation.invitation → guest.household` (INV-1)
- `invitation.rsvp_response → guest.guest`
- `wedding_id → wedding.wedding` on every wedding-owned table in `guest`, `invitation`, `seating`, `notification` and `audit`
- `wedding.wedding → identity.workspace`
- `wedding.wedding_membership → identity.user`

**Recommended:** allow FKs **only** to another module's primary key or `(wedding_id, id)` key, with deletion done by the owning module's in-transaction events. `ON DELETE RESTRICT` is checked immediately and Hibernate's flush order across repositories isn't guaranteed, so use `NO ACTION DEFERRABLE INITIALLY DEFERRED` or require an explicit flush in listeners (decided in Phase 2). The alternative, application checks only with no cross-module FKs, is weaker than SEAT-6 requires.

### Q-14 — Build tool (Phase 6)
**Recommended:** Maven (wrapper), for its declarative build and the springdoc Maven plugin used by the drift check. Gradle is equally viable; this is the owner's preference.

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

Where they live as ADRs (Phase 1, all **Proposed**): D-08/D-09/D-16 → [ADR-004](adr/ADR-004-authentication.md); D-04/D-10 → [ADR-003](adr/ADR-003-multi-tenancy.md); D-12 → [ADR-005](adr/ADR-005-api-design.md); D-02 (budget) → [ADR-006](adr/ADR-006-hosted-demo-topology.md); D-06/D-14/D-15/D-18 → [HLD](architecture/HLD.md) §6 and §9. Product decisions (D-01, D-03, D-05, D-07, D-11, D-13, D-17, D-19) stay in the PRD.
