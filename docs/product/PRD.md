# WeddingFlow — Product Requirements Document

| | |
|---|---|
| Status | **APPROVED (MVP scope, 2026-12-15)** |
| Phase | 0 — Discovery (closed) |
| Last updated | 2026-12-21 (SEAT-18…23, the AI seating suggestion, D-101…D-104; earlier: Q-02…Q-06 and Q-09 resolved 2026-12-15) |
| Related | [ASSUMPTIONS](../ASSUMPTIONS.md) · [OPEN_QUESTIONS](../OPEN_QUESTIONS.md) · [ROADMAP](../ROADMAP.md) |

Items marked **[A-nn]** depend on an unvalidated assumption. Items marked **[Q-nn]** depend on an open question.

---

## 1. Overview

### 1.1 Problem
Couples usually plan a wedding across spreadsheets, messaging apps and paper. Three problems follow from that:
- The guest list, the RSVPs and the seating chart drift apart.
- Guests are asked for the same information several times.
- Two partners editing the same spreadsheet overwrite each other's changes.

Late RSVP changes (a guest cancels a week before) have to be fixed by hand in the seating plan, and they are easy to miss.

### 1.2 Product vision
A single platform where a couple's guest list is the one source of truth for invitations, RSVPs, headcounts and seating. Over time it grows into a multi-wedding tool for professional planners and event companies, and then into a general event-coordination platform.

### 1.3 Goals for the MVP
1. One complete, working journey: **sign up → create wedding → import guests → send invitations → collect RSVPs → seat guests → watch progress.**
2. Show production-grade engineering on that journey: tenant isolation, concurrency safety, secure guest access, reliable events, and real tests.
3. Run as a hosted demo for **≤ $20/month**, using synthetic data only.

### 1.4 Non-goals for the MVP
- Payment processing, a vendor marketplace, or AI assistants. (Exception, added by the owner on 2026-12-21: the AI seating suggestion, SEAT-18…23, D-101…D-104.)
- Paid SMS or WhatsApp delivery.
- Native mobile apps. (The API must support them later.)
- Interfaces for planners, vendors or event staff. (The data model must support them later.)
- An automatic seating optimizer (Phase 8). The first part of it, an AI-drafted first seating checked against the couple's hard rules, joined the MVP on 2026-12-21 (SEAT-18…23).
- Budget, tasks, timeline and documents (Phase 9).

### 1.5 Market and context
- **International, English-first.** Hebrew is supported from the start as the second language, with full RTL layout.
- The privacy baseline is **GDPR-style**: data minimization, a lawful purpose, data-subject rights, and limited retention.
- Weddings use one currency, chosen per wedding (ISO 4217). There is no platform default currency.
- Typical wedding size is 50–400 guests. The design ceiling is **1,000 guests and 100 tables per wedding**. **[A-03]**

---

## 2. Personas

### P1 — Couple member (primary user)
Dana and Alex are planning their own wedding with about 180 guests. They are comfortable with technology and mostly use their phones, with a laptop for heavy editing (import, seating). They both edit the same wedding, sometimes at the same moment.
- **Needs:** one guest list; to know who is coming; meal counts for the caterer; a seating plan that stays correct as RSVPs change.
- **Frustrations:** chasing RSVPs; partners overwriting each other's edits; recounting by hand.

### P2 — Guest (no account)
Ruth is an invited relative, aged 25–85. She opens a link on her phone from an email or a forwarded message.
- **Needs:** answer for herself and her family in under a minute; change her answer later; nothing to install or register.
- **Frustrations:** logins; long forms; not knowing whether her answer was saved.

### P3 — Wedding planner (future, Phase 9+)
Noa manages 15–30 weddings a year for clients. She needs a dashboard across all her weddings, and her clients collaborate inside her workspace. The MVP data model must support this without a redesign.

### P4 — Vendor (future)
A photographer working with several couples and planners. They see only the details of their own engagements. In the MVP, vendors are not modeled at all. When they are, each vendor will be a record owned by a workspace.

### P5 — Platform administrator (internal)
The operator of the platform. Handles support and abuse cases. Access must be tightly limited and audited. In the MVP this role has no UI; it is operational access only.

---

## 3. Core concepts and ownership

| Concept | Definition | Owned by |
|---|---|---|
| User | An authenticated person. Identity lives in Keycloak; the profile lives in WeddingFlow | Platform-global |
| Workspace | The tenant container. In the MVP every user gets one **personal workspace** automatically | Platform-global (the tenant) |
| Workspace membership | A user's role in a workspace (`OWNER`, `MEMBER`) | Workspace |
| Wedding | One event, owned by exactly one workspace | Workspace |
| Wedding membership | A user's role on a wedding (`OWNER`, `EDITOR`, `VIEWER`) | Wedding |
| Household | An invitation party (e.g. "The Levi family"). The unit that is invited | Wedding |
| Guest | A person in a household. The unit that answers an RSVP and is seated | Wedding |
| Invitation | One per household. Holds the personal link token, the delivery state and the RSVP | Wedding |
| RSVP response | One guest's answer (attending, meal choice, dietary notes) | Wedding |
| Seating plan / table / assignment | Where each attending guest sits | Wedding |

Ownership rules (fixed in Phase 0; refined in Phase 2):
- A wedding belongs to a workspace. When planners arrive, a planner's workspace can own a wedding and add the couple as wedding members.
- Every table owned by a wedding carries `wedding_id`. A reference between two wedding-owned rows must stay inside the same wedding.
- Guests are **not** users. They have no account and are reached only through their household's invitation token.

---

## 4. Primary user journeys

### J1 — Couple onboarding
1. Dana signs up through Keycloak with email and password (email verification required) or Sign in with Google (D-16).
2. On her first authenticated request, WeddingFlow creates her user profile and her personal workspace. This must be idempotent.
3. Dana creates a wedding: display name, partners' names, event date and local start time, timezone, venue name and address, currency, and RSVP deadline.
4. Dana invites Alex by email as a co-owner. Alex accepts and sees the wedding.

### J2 — Building the guest list
1. The couple imports a CSV, or adds households and guests by hand.
2. The import shows a **preview**: valid rows, errors per row, and likely duplicates. The couple fixes the problems or skips rows, then confirms.
3. The confirmed import is applied **all-or-nothing**.
4. Guests can be tagged (e.g. "Groom's family", "University") for filtering and, later, seating.

### J3 — Sending invitations
1. Each household has one invitation, which holds a personal link.
2. The couple sends invitation emails to selected households, or copies each link to share it some other way.
3. Each invitation shows its delivery state: not sent / sent / failed / opened / responded / revoked.
4. The couple can **revoke and regenerate** a link. The old link stops working immediately.

### J4 — Guest RSVP
1. Ruth opens her link and sees the wedding details and **only her own household's** members.
2. For each member she chooses attending or not, a meal, and dietary notes. She can name extra guests up to the household's allowed number.
3. She submits and sees a confirmation. If the household has a contact email, a summary email is sent: each member's answer and meal, **without the link**. Edits within a few minutes are combined into one email (D-18).
4. Until the RSVP deadline she can reopen the link and change her answers. After the deadline the form is read-only.

### J5 — Monitoring
The couple's dashboard shows:
- how many people were invited, are attending, have declined, or haven't answered;
- adult and child headcounts;
- meal totals;
- the response rate;
- how many attending guests are seated and how many are not;
- recent RSVP activity.

### J6 — Manual seating
1. The couple creates tables (name, capacity, shape) on a simple canvas.
2. They drag attending guests onto tables. Two rules always hold, even when both partners edit at the same time:
   - a table never exceeds its capacity;
   - a guest sits at exactly one table, or none.
3. When a seated guest's RSVP changes to declined, their seat is flagged for attention and kept until the couple resolves it.

---

## 5. Functional requirements (MVP)

Priority: **M** = must, **S** = should (in the MVP if time allows), **C** = could (later).

### 5.1 Identity and access (IAM)
| ID | Requirement | P |
|---|---|---|
| IAM-1 | Users authenticate with the OIDC provider (Keycloak). WeddingFlow stores no passwords | M |
| IAM-2 | The web app uses a server-side session (BFF). Tokens never reach browser JavaScript | M |
| IAM-3 | First login creates the user profile and a personal workspace, idempotently (safe under concurrent first requests) | M |
| IAM-4 | `GET /users/me` returns the profile, workspaces and weddings the user can access | M |
| IAM-5 | Every wedding-scoped request checks that the user is a member of that wedding and holds a sufficient role. A wedding the user can't access returns **404**, not 403, so its existence isn't revealed | M |
| IAM-6 | A wedding owner can invite a co-owner or editor by email. The invite is single-use, expires after 7 days and can be revoked | M |
| IAM-7 | Users can sign out, which invalidates the server session | M |

### 5.2 Workspace and wedding (WED)
| ID | Requirement | P |
|---|---|---|
| WED-1 | Create a wedding with: display name; partner names; event date; start time; IANA timezone; venue name and address (free text); currency; RSVP deadline; expected guest count | M |
| WED-2 | Edit wedding details. Concurrent edits are detected through a version check, and the second writer gets a conflict | M |
| WED-3 | Lifecycle: `PLANNING → COMPLETED → ARCHIVED`, plus `PLANNING → CANCELLED` | M |
| WED-4 | 30 days after the event the wedding becomes `ARCHIVED` and read-only | M |
| WED-5 | Configure meal options per wedding (e.g. Meat, Fish, Vegetarian, Kids) | M |
| WED-6 | Delete a wedding (owners only, with typed confirmation). Personal data is removed or anonymized | S |
| WED-7 | A user may create several weddings in their workspace. The UI is optimized for one | M |

### 5.3 Guests and households (GST)
| ID | Requirement | P |
|---|---|---|
| GST-1 | Create, read, update and delete households: display name, contact email, contact phone (optional, E.164), number of allowed extra guests (0–10), notes. **Solo guests (D-112):** "Add guest" adds one person directly; the app creates a one-person household named after them ("First Last") in the same transaction. The name follows the guest's name until the owner renames it or a second member joins. Wherever a household has one member, the UI, the RSVP page and the emails show just the person and never say "household"; "Add a family member" turns it into an ordinary household | M |
| GST-2 | Create, read, update and delete guests within a household: first and last name, age group (`ADULT`/`CHILD`/`INFANT`), `needs_seat` (always true for adults and children; default false for infants), email and phone (optional), tags, notes. **D-106:** an adult who isn't a plus-one may have an own plus-one allowance (0–10, "Dana +1"); each plus-one records who brought them, shown as "Dana +1" in the guest list, RSVP history, export and seating | M |
| GST-3 | A guest list page with server-side pagination, search by name, and filters by RSVP status, tag and seated/unseated | M |
| GST-4 | Tags per wedding (create, rename, delete), assignable to many guests | M |
| GST-5 | CSV import: upload, then a preview with errors per row and duplicate warnings, then commit or cancel. All-or-nothing commit. A row with an empty `household` becomes a solo guest (D-112). At most 2,000 rows or 1 MB per file. Defensive parsing (encoding, injection) | M |
| GST-6 | Duplicate detection compares normalized full name and normalized email or phone, within the same wedding. Matches produce warnings, not hard errors | M |
| GST-7 | Export the guest list and RSVPs as CSV (also serves the GDPR right of access and data portability). Cells are escaped against formula injection | M |
| GST-8 | Bulk actions: tag, delete, and move to another household | S |
| GST-9 | Deleting a guest who has a seat removes the seat in the same transaction | M |
| GST-10 | **Relations (D-116).** Each guest, a solo guest too, has an optional side (the bride's, the groom's, or both), one optional relation (Family, Friends, Work, Other, or one of the couple's own relation types) and an optional closeness (immediate, extended, acquaintance). "Apply to the whole family" sets one member's values on the whole household; "Set relation" sets them on a selection. The guest list filters by side, relation and relation type and shows a Relation column; the CSV import and export carry `side`, `relation` and `closeness` | M |
| GST-11 | **The couple's own relation types (D-116).** Create, rename and delete up to 50 per wedding (for example "Army"), each counted as one of the built-in relations for seating. Deleting one keeps that relation on its guests | M |
| GST-12 | **Links between guests (D-116).** "Seat near": the couple links two guests of the wedding, from any household or side, with an optional label ("Cousins"); a link is symmetric, at most one per pair, and goes with either guest when they are deleted or erased | M |
| GST-13 | **"Add them to…" (D-119).** Add guest, Add family / group and Add from contacts have an optional preset of side, relation (or one of the couple's relation types) and tags, given to every guest the flow creates (in the household form to each new member, whose own side and relation can still differ). The last preset is remembered for the session in page memory only and is always visible while set ("Adding to: Bride's side · Friends · Bride friends"); Add guest has "Save and add another" | M |
| GST-14 | **Add from contacts (D-119).** From the Guests page (and a shortcut on Invitations): on Android Chrome the phone's own contact picker (name, email, phone; several at once); everywhere a `.vcf` (vCard 2.1/3.0/4.0) file, read in the browser. A review list with a checkbox per contact (checked by default), editable first and last name, the phone and email to use (a choice when there are several), and contacts already on the guest list (same email or phone, normalized) flagged and unchecked. Then the preset (GST-13) and "Add N guests": each checked contact becomes a solo guest (D-112) with its own invitation, all or nothing, at most 200 at a time | M |
| GST-15 | **Contacts stay private (D-119).** Contact data stays in the browser until the user confirms; only the checked contacts, and of them only the name, one phone and one email, are sent and stored, as ordinary guests. Nothing from the address book is logged or kept elsewhere | M |
| GST-16 | **Plus-ones share their host's relation (D-122).** A plus-one starts with the side, relation and closeness of the guest who brought them (a plus-one nobody brought: the values the household's adults all share, if they do), and when that guest's values change, the plus-ones they brought get the same change. The couple can still change a plus-one by hand until the host changes again | M |
| GST-17 | **Add several guests (D-119 part c).** From the Guests page: a list typed by hand of people who aren't one family ("friends from school"), a row each with first name (required), last name, email and phone; it starts with 3 rows, "Add another row" and Enter after the last row add one, and a list pasted into a first name (one name a line, or spreadsheet columns) fills a row a line. Duplicates by email or phone are flagged as in GST-14 (a warning only). Each filled row becomes its own solo guest with its own invitation (D-112), all with the "Add them to…" preset (GST-13), whose relation can be a relation type created on the spot | M |

### 5.4 Invitations (INV)
| ID | Requirement | P |
|---|---|---|
| INV-1 | Exactly one invitation per household, created together with the household | M |
| INV-2 | The token is ≥ 128 bits of secure randomness, URL-safe. Two values are stored: its SHA-256 hash (unique, used for lookup) and an AES-GCM encryption of it, with the key kept outside the database (so "copy link" works). The plaintext token is never stored or logged (D-14) | M |
| INV-3 | Delivery states: `NOT_SENT`, `SENDING`, `SENT`, `FAILED`, plus `OPENED`, `RESPONDED` and `REVOKED` | M |
| INV-4 | Send invitation emails to selected households. Sending runs asynchronously and is idempotent: a retried send never emails the same household twice for the same request | M |
| INV-5 | Copy a household's link from the UI (decrypted on demand, owners and editors only, audited) | M |
| INV-6 | Revoke and regenerate a link. The previous token stops working immediately | M |
| INV-7 | Tokens expire automatically once the wedding is `COMPLETED`, `CANCELLED` or `ARCHIVED` | M |
| INV-8 | Basic invitation template: wedding details plus an optional message from the couple. No visual designer | M |
| INV-9 | Reminder email to households that haven't answered (manual trigger) | S |
| INV-10 | D-106: a per-household switch "each adult answers separately" (off by default; nothing changes while it's off). While it's on, every adult of the household who isn't a plus-one can get a personal link | M |
| INV-11 | D-106: personal links follow the household link's rules: hashed at rest, copy link (owners and editors, audited), revoke and regenerate, expiry with the wedding (INV-7), "link needs regenerating" (D-86). Switching off stops every personal link of the household at once | M |
| INV-12 | D-106: send personal links by email to each adult's own address (copy link when they have none), alone or in the bulk send with households; the send preflight counts them | M |
| INV-13 | D-106: the household counts as responded (D-44) once any of its links, household or personal, saved an answer | M |

### 5.5 Public RSVP (RSVP)
| ID | Requirement | P |
|---|---|---|
| RSVP-1 | The guest-facing page opens from the token link. No account is needed | M |
| RSVP-2 | The page shows only: public wedding details, the household's members and its current answers. No other guest data is reachable | M |
| RSVP-3 | Each member answers attending (yes/no), meal (from the wedding's options) and dietary notes (free text, 500 characters max) | M |
| RSVP-4 | The guest may name extra guests up to the household's allowance. Each one becomes a guest record with origin `PLUS_ONE` | M |
| RSVP-5 | Answers can be changed until the RSVP deadline (in the wedding's timezone). After that the page is read-only | M |
| RSVP-6 | Concurrent submissions for one household are serialized. A submission based on stale data is rejected with a "reload" message, so it can't silently overwrite another family member's answers | M |
| RSVP-7 | Public endpoints are rate-limited by IP and by token. Invalid tokens return the same generic response whether a token is unknown, revoked or expired | M |
| RSVP-8 | The token is never logged and never sent in a Referer header (`Referrer-Policy: no-referrer`). No third-party scripts on the page | M |
| RSVP-9 | Every submission is recorded in RSVP history: who answered, when, and what changed | M |
| RSVP-10 | The page is available in English and Hebrew (chosen per wedding, with a guest-side toggle) | M |
| RSVP-11 | D-106: a personal link answers only for its person and the plus-ones they bring, within the person's own allowance. The page shows only them: no other member's name or answer | M |
| RSVP-12 | D-106: the household link still answers for everyone, including plus-ones brought by a member. Concurrent saves through the household link and a personal link never silently overwrite each other (RSVP-6) | M |
| RSVP-13 | D-106: the RSVP history records which personal link saved an answer; the confirmation email after a personal answer goes to that person's own address | M |

### 5.6 Dashboard (DSH)
| ID | Requirement | P |
|---|---|---|
| DSH-1 | Counts: invited, attending, declined, no answer; adults, children and infants among the attending | M |
| DSH-2 | Meal totals among attending guests | M |
| DSH-3 | Response rate and days until the RSVP deadline | M |
| DSH-4 | Seating progress: attending guests seated vs unseated; seats that need attention | M |
| DSH-5 | Recent RSVP activity (last 20 events) | S |
| DSH-6 | Statistics are computed from the source tables with SQL aggregation. There is no separate copy of the data | M |

### 5.7 Manual seating (SEAT)
| ID | Requirement | P |
|---|---|---|
| SEAT-1 | One seating plan per wedding in the MVP. Versioning and draft/published plans are deferred | M |
| SEAT-2 | Tables: name, capacity (1–30), shape (`ROUND`/`RECT`), position on the canvas. Since seating v2 every table also has a number (SEAT-14), and its name may be automatic (SEAT-13) | M |
| SEAT-3 | Assign attending guests to tables by drag-and-drop, or by a keyboard-accessible alternative | M |
| SEAT-4 | Invariant: a guest appears at most once in the plan. Enforced by a database unique constraint | M |
| SEAT-5 | Invariant: the number of **seat-taking** guests at a table never exceeds its capacity, even under concurrent assignment. Adults and children always take a seat; infants take one only when `needs_seat` is set (D-19). Enforced in a transaction with row locking (design in Phase 2) | M |
| SEAT-6 | Invariant: a guest and a table must belong to the same wedding. Enforced by a composite foreign key | M |
| SEAT-7 | Only guests whose answer is attending can be newly assigned. When a seated guest declines, the assignment is kept and **flagged as needing attention**; it still counts toward capacity until the couple resolves it. If the guest confirms again, the flag clears (D-15). A guest whose answer becomes attending after their family was seated is seated with them when there is room, else waits (SEAT-36, D-124) | M |
| SEAT-8 | Reducing a table's capacity below its current number of assigned guests is rejected | M |
| SEAT-9 | The UI shows changes made by another user after a refresh or a short polling interval. Real-time push is deferred | M |
| SEAT-10 | Export the seating chart as CSV, and a printable view. The printable floor map moved into the MVP as SEAT-17 (D-99); the seating-chart CSV stays a should-have | S |
| SEAT-11 | **Venue setup (D-95).** The couple enters the hall's table inventory as rows of count × capacity × shape (for example 25 round tables of 12 and 1 rectangular table of 24), and the app creates the tables, numbered and automatically named. More rows can be added later; removing tables from the inventory removes only empty tables (a table with guests is never removed this way). A "suggest tables" helper divides the expected guests (seat-taking guests attending, plus those who haven't answered yet) by the plan's default table size, which the couple sets, and shows seats available against attending guests. A plan holds at most 150 tables | M |
| SEAT-12 | **Table from a group (D-96).** One action creates tables for the selected household(s), or for every guest with a tag, at the default table size, seating only their attending, not-yet-seated guests. If they don't fit one table they are split over several ("School friends 1", "School friends 2"…), never splitting a household; a household bigger than the largest table (30) is refused with a clear error. All or nothing, and SEAT-4…7 hold under concurrent requests | M |
| SEAT-13 | **Automatic table names (D-97).** A table without a custom name is named after the groups seated there ("Cohen & Levi", "School friends & Cohen", "Cohen, Levi +2") and the name follows the guests as they move. A name the couple types stays fixed until they reset it to automatic. Names need not be unique; the number is the table's identity | M |
| SEAT-14 | **Table numbers (D-98).** Every table has a number, unique in the plan, given as the next free number and editable. "Renumber by position" numbers the tables top to bottom, then in the reading direction. The number is shown wherever a table appears: as the main label on the map and in the printable view, and as "Table <number>" with the name everywhere else (guest list, seat badges, needs attention, move menus, CSV export) | M |
| SEAT-15 | **Floor map editing (D-99).** Tables and venue items are dragged freely on the map with grid snap; a keyboard user selects one and moves it with the arrow keys. Positions are saved per wedding. Long tables and venue items can also be rotated (0–359°, 15° steps by button or `[`/`]`, or an exact angle) so the map matches the hall; labels stay upright (D-108). The map is never mirrored in right-to-left languages | M |
| SEAT-16 | **Venue items and the couple's table (D-99).** Fixed items of the hall (dance floor, stage, bar, entrance) are placed, moved, resized and labeled on the map (at most 30 per plan). The couple's table is a real table with a flag, because guests can sit at it; a plan has at most one | M |
| SEAT-17 | **Printable floor map (D-99, the printable half of SEAT-10).** A print view of the map with every table's number and name and the venue items | M |
| SEAT-18 | **AI seating suggestion (D-101, D-103).** Owner request, 2026-12-21: "I want AI agent that suggest the first seating by all data he has from owners. then, they can change and work on his suggestion." An `EDITOR`+ asks for a draft in one of two modes, **Fill empty seats** (unseated attending guests around the current seats) or **Start over** (a new plan that keeps needs-attention seats). Claude proposes it and the server's rule checker enforces every hard rule (capacity with D-19, attending only, one seat each, households together unless larger than every table, SEAT-19's rules and pins), fixing or dropping what breaks one. Off when the server has no Claude API key | M |
| SEAT-19 | **Seating preferences (D-104).** Keep-together / keep-apart rules between two subjects (a guest, a household or a tag); pins of a subject to a table or near a venue item; one free-text instructions box (≤ 2,000 characters) for the AI. Rules and pins are hard constraints the suggestion never breaks; the text guides the AI only. The box tells couples not to type personal details (D-102) | M |
| SEAT-20 | **Preview with reasons.** A ready draft shows each proposed seat against the current one, a short reason per table, the guests it left out and why (no room, a rule conflict), and a summary. Guest data sent to the AI is minimized: aliases, groupings, tags, age groups and the plan, never names, contacts, notes or meals (D-102) | M |
| SEAT-21 | **One job at a time.** Generation runs in the background (pending → running → ready or failed, polled); one per wedding at a time, at most 10 a day; a failure says why in plain words; drafts can be discarded | M |
| SEAT-22 | **Apply.** Applying writes the draft in one transaction under SEAT-4…7 and the seating lock order. If the plan changed since the draft, "Fill empty seats" applies what still holds and lists the rest; "Start over" is refused and offers to suggest again (D-103) | M |
| SEAT-23 | **Fix warnings (D-103; built).** A third mode for a plan with warnings (tables over capacity after late attendees, D-107; seats of guests who declined, D-15; infants seated without family, D-111): the fewest moves of whole households (adding seats up to the seats a table already held, at most 30, when nobody fits elsewhere), each with a reason and the AI's one-line note, as a draft the couple reviews, applies and can undo. Declined guests' seats are freed; no attending guest loses a seat; a plan without warnings is told there is nothing to fix. Shown only while the plan has warnings. Since D-124 a late attendee never takes a table over capacity, so its over-capacity branch is reached only by plans that were over capacity before (unreachable through late attendees by design) | S |
| SEAT-24 | **An infant sits with their family (D-111).** An infant is seated only at a table where a non-infant member of its household sits; seating it elsewhere is refused with the reason. When the household's last non-infant member at a table moves or is unseated, the household's infants there move or are unseated with them (all or nothing, within the destination's capacity). A household of only infants is exempt; tables made from a group leave out infants whose family isn't seated with them. **Amended (owner, 2026-12-21):** the other ways an infant ends up alone (a seated guest changed to an infant, a parent moved to another household, deleted or erased, every non-infant at the table declining) stay allowed, and the infant's seat is flagged *needs attention* ("Infant seated without family", reason `INFANT_WITHOUT_FAMILY`; infants-only households included) until a family member who is coming sits at that table, the infant is moved to its family, or it is no longer an infant | M |
| SEAT-25 | **Reset all (D-110).** "Reset all…" unseats every guest, and on request also deletes every table; tables keep their names, numbers and positions when they stay, and venue items always stay. The dialog states the counts, and the reset can be undone (SEAT-27) | M |
| SEAT-26 | **Reset by tag (D-110).** "Reset by tag…" unseats only the guests with the chosen tag; tables stay, even when they end up empty. The dialog lists only tags held by seated guests, with the count; undoable (SEAT-27) | M |
| SEAT-27 | **Undo and redo this session (D-110).** Back and Forward buttons and Ctrl/Cmd+Z, Ctrl/Cmd+Shift+Z and Ctrl+Y undo and redo every seating step since the page was opened: seat, unseat or move a guest, move or rotate a table or venue item, add, edit or delete a table, tables from a group, and both resets. "Undo this session's changes…" undoes them all after a confirmation with the count. The history is lost on reload and isn't shared between devices. A step whose table or guest someone else changed meanwhile stops with a message instead of overwriting their change | M |
| SEAT-28 | **The AI suggestion changes tables (D-115).** Owner request, 2026-12-21: "another note - the AI assistant can add/remove tabels." A draft may add tables when attending guests don't fit (up to the venue's table limit; automatic names, the next numbers, free spots on the floor map), each sized to fit its guests (D-120: the smallest step of 5 seats that holds them, at least 5, never above the default size unless it is a table that may be raised) and round unless the couple's instructions ask for rectangular tables (D-120 c); the plan's own tables keep their size, remove tables it leaves empty (never one the couple named, pinned, or the couple's table), and raise a capacity, never lower it and at most 30, only at a friends table (from a tag, or households sharing a tag) or to keep a whole household with another household. Every change shows in the preview, each table under the name it will have after the apply (D-120) and nothing changes until the couple applies; apply returns what it changed so it can be undone | M |
| SEAT-29 | **Grouped by side and relation (D-116 a).** New tables from households or a tag, and the AI suggestion's checker, seat guests of the same side and relation together and mix groups only when they don't fit apart | M |
| SEAT-30 | **Family near the couple (D-116 b).** When there is a couple's table, the new family tables (from households, a tag or the AI suggestion) take the free spots nearest it, immediate family first. Tables the couple placed never move | M |
| SEAT-31 | **Family and friends tables (D-116 c).** The friends table of SEAT-28 is one whose households are all friends (relation Friends, or a relation type counted as Friends); only when no guest there has a relation does the shared-tag rule decide. Family of one side is kept together where possible | M |
| SEAT-32 | **Links are a wish (D-116 d).** Linked guests are seated together when the rules allow; a link never overrides keep-together, keep-apart or a pin. The AI sees side, relation and closeness codes, the relation type names and the links by alias, never a link's label or a name | M |
| SEAT-33 | **The hall's table limit (D-118).** In the venue setup the couple may enter "Max tables this hall fits" (1–150; empty = no limit). When it is set, adding a table by hand, from the inventory, from a group (D-96) or by the AI suggestion (D-115), and restoring tables by an undo (D-110), never goes past it: the request is refused with the reason and nothing is created. The AI draft never proposes more tables than the limit; guests who then don't fit are left unplaced with "The hall is full: raise its table limit or table sizes". The limit can't be set below the number of tables the plan already has. Without it, the plan cap of 150 tables (SEAT-11) applies as before | M |
| SEAT-34 | **Relation colours (D-121).** On the seating page every guest row has a small dot in the colour of their relation (the couple's own relation type, else the relation; "Not set" without either), and a legend lists the relations with their guest counts. Pressing a relation (for example "Friends") highlights its guests on every side and shows its sides right after it ("Bride 3", "Both sides 3"); pressing a side narrows the highlight to that side, and pressing the relation again turns it off. Highlighted guests get a tint, a ring and a heavier name, the tables they sit at a ring and "N highlighted" (in the canvas, list and floor map), and the rest is dimmed; several relations can be on, "Clear" turns them off, and the choice is kept in the page's address. Colours come from a fixed accessible palette (3:1 against every background, light and dark), are fixed per relation and shared by its sides, which differ by the dot's shape; never colour alone (the legend and each guest's accessible name name the relation and side). | M |
| SEAT-36 | **Late attendees join their family (D-124).** When a guest's answer becomes attending after their family was seated, the server seats them at the family's table if it has a free seat: a plus-one at their bringer's table, anyone else at the table where most of the household's seated non-infant members sit (ties: the lower table number). Guests who say yes together and head for one table are seated together or not at all. Otherwise they stay unseated and the seating page lists them first under "Waiting for a seat", with their family's table; the dashboard counts them. Tables never go over capacity (SEAT-5) and an infant only joins a table with its family (D-111). A household with nobody seated isn't late, and a guest whose attending answer is only re-saved isn't seated again | M |
| SEAT-35 | **A household moves as one (D-123).** Dragging a guest to a table moves every attending member of their household there (plus-ones too; members waiting for an answer or who declined stay where they are), in one step that can be undone as one. Holding Alt (Option on a Mac) while dropping, or "Move only <name> to…" in the guest's menu, moves just that guest; the keyboard menu moves the household by default. While dragging, the drag image names the household and how many move, and the members' rows are highlighted. If the household doesn't fit, nothing moves and the table says why ("Table 2 has 3 free seats; the Riveras are 5.") with "Enlarge Table 2 to …" and "Move only some…". All or nothing on the server, also when two people move guests to the same table at once. | M |

### 5.8 Notifications (NTF)
| ID | Requirement | P |
|---|---|---|
| NTF-1 | Sending email goes through a provider abstraction. Mailpit is used locally; the hosted provider is chosen at deployment | M |
| NTF-2 | Every email attempt is recorded with its status, and transient failures are retried with backoff | M |
| NTF-5 | Guest RSVP confirmation email (see J4, D-18) | M |
| NTF-3 | The couple receives an email when an RSVP arrives (either immediately or as a daily digest, as a setting) | S |
| NTF-4 | In-app notifications | C |

### 5.9 Privacy and data lifecycle (PRV)
| ID | Requirement | P |
|---|---|---|
| PRV-1 | Collect only the guest fields listed above. Dietary notes are optional free text, and the UI warns against entering medical details | M |
| PRV-2 | Guests' personal data is anonymized automatically 12 months after the event. Aggregate statistics are kept | M |
| PRV-3 | A couple can erase a single guest's data on request (right to erasure) | M |
| PRV-4 | Account deletion: each wedding that has another `OWNER` moves to that owner's personal workspace; the other weddings are deleted after a warning listing what will be lost; the profile and memberships are removed (D-17) | S |
| PRV-5 | Audit log of security-relevant actions: membership changes, invitation revocation, exports, deletions | M |
| PRV-6 | Privacy notice on the RSVP page explaining who controls the data. The couple is the controller and WeddingFlow is the processor **[A-10]** | M |

---

## 6. Non-functional requirements

| Area | Requirement |
|---|---|
| Security | OWASP Top 10 and API Top 10 addressed. Authorization is enforced on the backend for every request. Tenant isolation is checked in the application and in the database (composite FKs; RLS after the first slice) |
| Isolation testing | Automated tests prove that a user of wedding A cannot read or change any resource of wedding B through any endpoint |
| Performance | At demo scale (≤ 1,000 guests per wedding, ≤ 20 concurrent users): p95 ≤ 300 ms for reads and single writes; guest list page ≤ 500 ms; CSV preview of 2,000 rows ≤ 5 s; dashboard ≤ 500 ms |
| Concurrency | The seating invariants (SEAT-4/5/6) and the RSVP invariant (RSVP-6) hold under concurrent requests. Each is proven by a multi-threaded integration test against real PostgreSQL |
| Reliability | Domain events are published durably (Spring Modulith event publication registry). Consumers are idempotent. Failed events are visible and can be replayed |
| Availability | Demo: best effort, no SLA. RPO ≤ 24 h, RTO ≤ 4 h, with restore tested at least once before the public demo |
| Accessibility | WCAG 2.2 AA for the couple portal and the RSVP page. Seating has a keyboard alternative to drag-and-drop |
| i18n | English (LTR) and Hebrew (RTL) with full mirroring. Dates and numbers formatted per locale. Times stored as instants and shown in the wedding's timezone |
| Devices | Responsive from 360 px wide. The RSVP page is mobile-first. Seating editing is optimized for screens ≥ 1024 px, and view-only on phones |
| Browsers | The last two versions of Chrome, Safari, Firefox and Edge, including iOS Safari |
| Observability | Structured JSON logs with correlation IDs and no PII or tokens; health endpoints; basic metrics (HTTP, connection pool, email and event failures) |
| Cost | Hosted demo ≤ $20/month |
| Maintainability | Module boundaries checked in CI. Schema changes only through Flyway. The OpenAPI contract is checked in CI |

---

## 7. MVP scope

### In scope
IAM-1…7, WED-1…5 and WED-7, GST-1…7 and GST-9…17 (GST-10…12 added by the owner on 2026-12-21, D-116; GST-13…15 and GST-17 on 2026-12-22, D-119; GST-16 on 2026-12-22, D-122), INV-1…8 and INV-10…13, RSVP-1…13 (INV-10…13 and RSVP-11…13 added by the owner on 2026-12-21, D-106), DSH-1…4 and DSH-6, SEAT-1…9 and SEAT-11…17 (seating v2, added by the owner on 2026-12-21, D-95…D-99), SEAT-18…22 (the AI seating suggestion, added by the owner on 2026-12-21, D-101…D-104), SEAT-24 (an infant sits with their family, D-111), SEAT-25…27 (seating resets and undo, added by the owner on 2026-12-21, D-110), SEAT-29…32 (seating by relations, added by the owner on 2026-12-21, D-116), SEAT-33 (the hall's table limit, D-118), SEAT-34 (relation colours, added by the owner on 2026-12-22, D-121), SEAT-35 (a household moves as one, added by the owner on 2026-12-22, D-123), SEAT-36 (late attendees join their family, owner decision 2026-12-28, D-124), NTF-1…2 and NTF-5, PRV-1…3 and PRV-5…6, and every NFR above.

### "Should" items, in the MVP if time allows
WED-6, GST-8, INV-9, DSH-5, SEAT-10, SEAT-23 (designed, a follow-up PR), NTF-3, PRV-4.

### Explicitly deferred
| Feature | Target phase |
|---|---|
| Seating optimizer (greedy → CP-SAT), soft constraints and scoring, plan versioning, publish workflow (the AI draft, hard rules and pins of SEAT-18…22 are in the MVP) | 8 |
| Vendors, budget, tasks and timeline, documents, advanced notifications, analytics | 9 |
| Planner workspaces and a multi-wedding dashboard; workspace member management UI | 9+ |
| Vendor portal and platform-wide vendor identity | 9+ |
| Real-time collaboration (WebSockets/SSE) | when justified |
| In-app notifications, push notifications | 9 / 11 |
| SMS or WhatsApp sending | post-MVP, needs budget approval |
| Visual invitation designer and custom templates | post-MVP |
| Mobile app, live event mode, check-in | 11 |

---

## 8. Success criteria for the MVP
1. A fresh developer can run the full stack locally with the documented commands in ≤ 15 minutes, apart from download time.
2. The full journey (J1–J6) runs end-to-end in an automated Playwright test using synthetic data.
3. The cross-tenant test suite passes for every wedding-scoped endpoint.
4. The concurrency tests for seating capacity, duplicate seating and household RSVP pass reliably (100 consecutive CI runs with no flaky failure).
5. The hosted demo runs within budget, with a seeded demo account.
6. Every "M" requirement meets its acceptance criteria (§9).

---

## 9. Key user stories and acceptance criteria

Detailed acceptance criteria for every requirement will be filled in per vertical slice. The stories below hold the highest risk and are fixed now.

**US-01 — First login creates a workspace (IAM-3)**
- Given a newly registered user, when their first two API requests arrive at the same time, then exactly one user profile and one personal workspace exist.
- Given an existing user, when they sign in again, then no new workspace is created.

**US-02 — Tenant isolation (IAM-5)**
- Given Dana is a member of wedding A only, when she requests any guest, invitation, table or dashboard of wedding B by ID, then she gets 404 and no data from B.
- Given Dana sends a request to wedding A's endpoint with a guest ID that belongs to wedding B, then the request is rejected and nothing changes.

**US-03 — CSV import (GST-5, GST-6)**
- Given a CSV of 300 rows where 5 are invalid and 3 look like existing guests, when previewed, then the 5 errors are listed by row number and reason, the 3 duplicates are flagged, and nothing is written yet.
- When the couple confirms the import with the invalid rows excluded, then 295 guests are created in one transaction. If anything fails, no guests are created.
- Given a cell starting with `=`, `+`, `-` or `@`, when it is later exported, then it is escaped.

**US-04 — Secure invitation link (INV-2, INV-6, RSVP-7)**
- Given an invitation, the database contains the token's hash and its encrypted form, never the plaintext; a database dump without the encryption key reveals no usable link.
- Given a link has been regenerated, when the old link is opened, then the guest sees the generic "this link is not valid" page, the same one shown for a random token.
- Given more than N failed token lookups from one IP within a time window, then further requests get 429.

**US-05 — Household RSVP (RSVP-2…6)**
- Given Ruth's household has 3 members and 1 extra-guest slot, when she answers for all 3 and names 1 extra guest, then 4 RSVP responses exist and the dashboard counts reflect them.
- Given two family members opened the form and both submit, then the first submission succeeds and the second is rejected as stale, with a reload prompt. No answer is silently lost.
- Given the RSVP deadline has passed in the wedding's timezone, then the form is read-only and submissions are rejected.
- The response contains no data about any other household.

**US-06 — Seating invariants (SEAT-4, SEAT-5, SEAT-6)**
- Given a table with capacity 10 and 9 seated guests, when two users each assign a different guest to it at the same moment, then exactly one assignment succeeds and the other gets a capacity conflict.
- Given a guest seated at table 1, when two users move that guest to tables 2 and 3 at the same moment, then the guest ends up at exactly one table.
- Given a table of wedding B, when an assignment request in wedding A references it, then the request is rejected and the database would reject it too.

**US-07 — RSVP change after seating (SEAT-7)**
- Given a seated guest, when their RSVP changes to declined, then the assignment is kept, flagged as needing attention, and counted on the dashboard.
- Given that flagged guest confirms attendance again, then the flag clears and nothing else changes.
- Given the RSVP event is delivered twice, then the result is the same (the consumer is idempotent).

**US-08 — Anonymization (PRV-2)**
- Given a wedding whose event date was more than 12 months ago, when the retention job runs, then guest names, contact details and notes are anonymized, aggregate counts stay correct, and running the job again changes nothing.

---

## 10. Risks
| Risk | Impact | Mitigation |
|---|---|---|
| Scope creep from the 13-module vision | The MVP never ships | Strict MVP list; deferred features need explicit approval |
| Email deliverability (spam folders) | Guests never see invitations | Copy-link fallback (INV-5); SPF, DKIM and DMARC on a sending domain at deployment |
| Keycloak memory and hosting cost on a ≤ $20 budget | Budget overrun | Code depends only on OIDC, so the hosted IdP can be swapped; costed in Phase 1 |
| A tenant-isolation bug | Severe: leaked PII | Composite FKs, 404 on non-members, an isolation test suite, then RLS |
| RLS added after the first slice is harder than expected | Delay | Schema is RLS-ready from V1 (wedding_id on every wedding-owned table, separate DB roles) |
| Seating drag-and-drop on touch devices and in RTL | UX quality | Desktop-first editor, view-only on phones, a keyboard alternative |
| A solo developer with no hard deadline | Momentum | Vertical slices, each one demoable |
