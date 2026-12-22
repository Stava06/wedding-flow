# Assumptions

These have **not been validated** by the product owner yet. Once one is confirmed, rejected or replaced, move it to the "Validated / retired" section with a link to where the decision now lives.

| ID | Assumption | Why it matters | Default in use | Validate by |
|---|---|---|---|---|
| A-01 | "WeddingFlow" is a working name | Package names, domain and branding | Keep `com.weddingflow` | Before public demo |
| A-02 | One developer (the owner) with Claude; no hard deadline | Scope and pacing | Vertical slices, each demoable | — |
| A-08 | Guests never have accounts. A household's invitation token is their only credential | Security model | As stated | Confirmed by Phase 0 decision D-07 |
| A-10 | Under GDPR the couple is the **controller** of guest data and WeddingFlow is the **processor** | Privacy notice, deletion rights, terms | As stated | Before public demo (not legal advice; review the wording) |
| A-13 | Undoing a household move (D-123) is one history step but **not atomic**: it unseats the members who were unseated before, then makes one `seatHousehold` call per table they came from, so a 409 partway (a partner filled a table meanwhile) leaves the household split, as `compositeCommand` already does. Redo is atomic (one call). The page refetches and shows the refusal | A partner can see a half-undone household; an atomic "restore" endpoint would need a new contract | Not atomic; the couple re-drags the rest (PR #131 review) | When couples report split households after an undo, or before an atomic restore endpoint is planned |

## Validated / retired
| ID | Outcome |
|---|---|
| A-04 | Confirmed as D-16 (email/password + Google) |
| A-05 | Approved with the MVP scope (2026-12-15): the partner joins as a wedding `OWNER` |
| A-06 | Approved: `PLANNING → COMPLETED → ARCHIVED`, plus `CANCELLED` |
| A-07 | Approved: one seating plan per wedding in the MVP; the schema keeps `seating_plan_id` |
| A-03 | Confirmed at the Phase 1 gate (2026-12-16): 1,000 guests and 100 tables per wedding; ≤ 20 concurrent users and ≤ 100 weddings in the demo |
| A-09 | Confirmed at the Phase 1 gate (2026-12-16): no-reply platform sender, Reply-To set to the couple, in the wedding's language |
| A-11 | Confirmed by the owner (2026-12-16) as D-58: polling every 10–15 s, no real-time push in the MVP |
| A-12 | Replaced by D-19 (infants take a seat only when `needs_seat` is set) |
