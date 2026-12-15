# Open Questions

Each question lists a recommended answer. Questions that block a phase are marked **(blocks Phase N)**.

## Open

### Q-07 — Hosted demo topology (Phase 1)
Candidates within about $20/month: Neon (Postgres) + Fly.io or Render (backend + Keycloak) + Cloudflare Pages (web), or one small VM running Docker Compose. **To be compared in the Phase 1 HLD.**

### Q-08 — Production email provider (decide by deployment)
Candidates: Amazon SES, Resend, Postmark, Brevo. To be compared on free tier, deliverability and webhook support (bounce tracking).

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

These decisions will become ADRs in Phase 1.
