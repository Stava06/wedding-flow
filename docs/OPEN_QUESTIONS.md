# Open Questions

Each question lists a recommended answer. Questions that block a phase are marked **(blocks Phase N)**.

## Open

### Q-07 — Hosted demo topology (Phase 1) — **PROPOSED in [ADR-006](adr/ADR-006-hosted-demo-topology.md)**
Proposal: one 8 GB VM (Hetzner CX33/CAX21, or OVHcloud VPS-2) running Docker Compose (Caddy, app, Keycloak, Postgres 18), with nightly encrypted `pg_dump` to Cloudflare R2's free tier. About €9–13/month. Fly.io + managed Postgres (about $19–24) is the fallback. Railway and Render are over budget once Keycloak's ~1.25 GB is counted. **Owner: approve or pick an alternative.**

### Q-08 — Production email provider (decide by deployment)
Candidates: Amazon SES, Resend, Postmark, Brevo, Mailgun. Compared in [ADR-006](adr/ADR-006-hosted-demo-topology.md#email-provider-q-08). **Recommended:** Resend free tier for the demo (3,000/month, 100/day, webhooks, `Idempotency-Key` support); SES for a real product. The 100/day cap means bulk sends span days.

### Q-10 — Guest link format (Phase 1, refines D-14 / RSVP-8)
**Recommended:** put the token in the URL fragment (`/rsvp#<token>`). The SPA sends it in a header, so it never reaches server or proxy logs or `Referer`, and link scanners that don't run JavaScript never see it. Alternative: token in the path (`/r/<token>`), which is simpler but needs log scrubbing at every hop. See [HLD §9.2](architecture/HLD.md#92-link-format-and-public-endpoints).

### Q-11 — Lifecycle trigger dates (Phase 1, WED-3/4, PRV-2)
(a) When does `PLANNING → COMPLETED` happen? **Recommended:** automatically at 00:00 on the day after the event, in the wedding's timezone. (b) A `CANCELLED` wedding: anonymize guest PII 12 months after the cancellation date, or after the original event date? **Recommended:** whichever is earlier. (c) Can an owner un-cancel? **Recommended:** no.

### Q-12 — Session lifetime (Phase 1, IAM-7)
**Recommended:** 24 h idle and 7 days absolute for the BFF session, with Keycloak SSO session settings aligned to them.

### Q-13 — Cross-module composite FKs (blocks Phase 2)
SEAT-6 requires a DB FK from `seating` to `guest` (and `invitation` → `guest`), which crosses module schemas and bends the "never use another module's tables" rule. **Recommended:** allow FKs **only** to another module's `(wedding_id, id)` key, `ON DELETE RESTRICT`, with deletion done by the owning module's in-transaction events. Alternative: no cross-module FKs, with application checks only. That is weaker than SEAT-6 requires.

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
