# Assumptions

These have **not been validated** by the product owner yet. Once one is confirmed, rejected or replaced, move it to the "Validated / retired" section with a link to where the decision now lives.

| ID | Assumption | Why it matters | Default in use | Validate by |
|---|---|---|---|---|
| A-01 | "WeddingFlow" is a working name | Package names, domain and branding | Keep `com.weddingflow` | Before public demo |
| A-02 | One developer (the owner) with Claude; no hard deadline | Scope and pacing | Vertical slices, each demoable | — |
| A-03 | Design ceiling of 1,000 guests and 100 tables per wedding; demo load of ≤ 20 concurrent users and ≤ 100 weddings | Indexes, pagination, the seating algorithm, performance targets | As stated | Carried forward: the Phase 1 HLD uses it as the design basis (§12.1 NFR mapping, R9). The owner confirms it at the Phase 1 gate |
| A-08 | Guests never have accounts. A household's invitation token is their only credential | Security model | As stated | Confirmed by Phase 0 decision D-07 |
| A-09 | Emails come from a platform domain, with Reply-To set to the couple's address, in the wedding's language | Deliverability, i18n | As stated | Carried forward: the HLD uses it (§6.3, emails rendered with `Reply-To` = couple, in the wedding's locale). The owner confirms it at the Phase 1 gate; the sending domain depends on Q-01 |
| A-10 | Under GDPR the couple is the **controller** of guest data and WeddingFlow is the **processor** | Privacy notice, deletion rights, terms | As stated | Before public demo (not legal advice; review the wording) |
| A-11 | Concurrent editors see each other's changes on refresh or by short polling (≈ 10–15 s). There is no real-time push in the MVP | Infrastructure (no WebSockets) | Polling plus version conflicts | Phase 5 UX |

## Validated / retired
| ID | Outcome |
|---|---|
| A-04 | Confirmed as D-16 (email/password + Google) |
| A-05 | Approved with the MVP scope (2026-12-15): the partner joins as a wedding `OWNER` |
| A-06 | Approved: `PLANNING → COMPLETED → ARCHIVED`, plus `CANCELLED` |
| A-07 | Approved: one seating plan per wedding in the MVP; the schema keeps `seating_plan_id` |
| A-12 | Replaced by D-19 (infants take a seat only when `needs_seat` is set) |
