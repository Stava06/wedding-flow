# WeddingFlow — UX Design (MVP)

| | |
|---|---|
| Status | **PROPOSED** (Phase 5, awaiting the owner's review) |
| Last updated | 2026-12-22 (§6.10: a household moves as one, D-123; §6.10: relation colours, D-121, and the legend by relation then side, D-121 follow-up; §6.10a: the D-115 table changes and the undo of an apply as built; the rule and table-choice dialogs redesigned, D-114 follow-up; §6.10: the undo history is shared with the assistant) |
| Scope | The couple portal and the public pages of the MVP (PRD §7), including the should-haves the API already designs (WED-6, GST-8, PRV-4) |
| Binding inputs | [PRD](../product/PRD.md); D-01…D-47 ([OPEN_QUESTIONS](../OPEN_QUESTIONS.md#resolved)); [API.md](../api/API.md); [PROBLEM_TYPES](../api/PROBLEM_TYPES.md); [THREAT_MODEL](../security/THREAT_MODEL.md); [HLD](../architecture/HLD.md) (SPA: React + TypeScript + Vite + TanStack Query + Tailwind) |
| Companions | [DESIGN_TOKENS](DESIGN_TOKENS.md) · [ACCESSIBILITY_AND_I18N](ACCESSIBILITY_AND_I18N.md) · [wireframes/](wireframes/) |

The UI uses only data the API provides. Where a screen would need more, it is listed as a gap in [§13](#13-api-gaps-found-by-the-ux-design) and the screen is designed to work without it.

Contents: [1 Principles](#1-design-principles) · [2 IA and routes](#2-information-architecture) · [3 Navigation](#3-navigation-model) · [4 Global states](#4-global-screen-states) · [5 Roles and read-only](#5-roles-and-read-only-weddings) · [6 Screens](#6-screens) · [7 Validation and errors](#7-form-validation-and-error-display) · [8 Concurrency, retries, session](#8-concurrency-retries-and-session) · [9 Toasts](#9-notifications-and-toasts) · [10 Flows](#10-key-user-flows) · [11 Wireframes](#11-wireframes) · [12 Privacy rules in the UI](#12-privacy-and-security-rules-in-the-ui) · [13 API gaps](#13-api-gaps-found-by-the-ux-design) · [14 Questions (decided)](#14-questions-raised-by-the-ux-design)

---

## 1. Design principles
1. **The guest list is the hub.** Every other area (invitations, seating, dashboard) links back to guests and households, and every guest row shows its RSVP and seating state.
2. **Say what happened.** Every write ends in a visible, announced result; partial outcomes (skipped sends, excluded rows) are itemized, never summarized as "done".
3. **Conflicts are normal, not errors.** Two partners editing at once (P1) is a designed-for case: no silent overwrite, no scary red; a calm "changed by someone else" with a merge (§8.1).
4. **Guests get one screen.** The RSVP page is a single mobile page: no login, no navigation, nothing to install (P2).
5. **Hide what you can't do, explain what you temporarily can't.** Role limits hide actions; read-only weddings show a banner that says why (§5).
6. **No PII where it doesn't need to be:** not in URLs, not in browser storage, not in toasts that linger (§12).

---

## 2. Information architecture

### 2.1 Sitemap
```mermaid
flowchart TD
    root["Landing: route / (signed out)"] --> login["Keycloak sign-in / sign-up (auth domain)"]
    login --> app["Post-login entry: route /app"]
    app --> picker["Wedding picker: /weddings"]
    app --> create["Create wedding: /weddings/new"]
    picker --> w["Dashboard: /weddings/:weddingId"]
    create --> w
    w --> guests["Guests"]
    guests --> hh["Household editor"]
    guests --> imp["Import CSV"]
    imp --> impPrev["Import preview and commit"]
    w --> inv["Invitations"]
    w --> seat["Seating"]
    seat --> seatPrint["Printable seating (SEAT-10, should)"]
    w --> settings["Settings: details, meals, tags"]
    settings --> members["Members and co-owner invites"]
    settings --> danger["Cancel or delete wedding"]
    app --> account["Account: /account"]
    account --> accDel["Delete account: /account/delete"]
    rsvp["Public RSVP: /rsvp, token in the fragment"]
    invite["Co-owner invite: /invite, token in the fragment"] --> login
```

### 2.2 Route table (SPA, React Router-style paths)
`:wid` = wedding id, `:hid` = household id, `:iid` = import id. Routes under `/weddings/:wid` load `getWedding` and use `Wedding.myRole` and `Wedding.status` for the whole subtree (§5).

| Route | Screen | Auth | Main API calls | Notes |
|---|---|---|---|---|
| `/` | Landing | Public | none (a `getMe` probe decides the button) | Signed in → redirect `/app`. "Sign in" / "Create account" are top-level links to `/oauth2/authorization/keycloak` (API.md §A1) |
| `/app` | Post-login entry | Session | `getMe` | Fixed post-login target (API.md §A14). Restores `wf.returnTo` from `sessionStorage` (a path, never a token); else 0 weddings → `/weddings/new`, 1 → its dashboard, several → `/weddings` |
| `/weddings` | Wedding picker | Session | `getMe` | Cards from `Me.weddings` (name, date, status badge, my role, "in my workspace" marker) |
| `/weddings/new` | Create wedding | Session | `createWedding` | Two-step form (§6.3) |
| `/weddings/:wid` | Dashboard | V | `getDashboard`, `listSeatingAttention`; for the checklist `listMealOptions` and (OWNER) `listMembers` | Index route. Attention items show names only with gap G-8; without it, the count and a link |
| `/weddings/:wid/guests` | Guest list | V | `listGuests`, `listTags`, `listHouseholds` (move target picker) | Filters in the query string except the name search (§12) |
| `/weddings/:wid/households/new` | New household | E | `createHousehold` | |
| `/weddings/:wid/households/:hid` | Household editor | V (read-only for V) | `getHousehold`, `listGuests?householdId=` (RSVP and seating state per member; client-side join by guest id), `listInvitations?householdId=`, `updateHousehold`, `createGuest`, `updateGuest`, `deleteGuest`, `eraseGuest`, `deleteHousehold` | Guest edit opens in a side panel, no own route |
| `/weddings/:wid/import` | Import: upload | E | `createImport` | Hidden for VIEWER |
| `/weddings/:wid/import/:iid` | Import: preview / result | E | `getImport`, `listImportRows`, `commitImport`, `cancelImport` | Reload-safe: state comes from `ImportBatch.status` |
| `/weddings/:wid/invitations` | Invitations | V | `listInvitations`, `sendInvitations`, `revealInvitationLink`, `regenerateInvitationLink`, `revokeInvitationLink` | `?state=` filter |
| `/weddings/:wid/invitations/:invitationId` | Invitation detail (side panel over the list) | V | `getInvitation`, `listRsvpSubmissions`, `getHousehold` (resolves history guest ids to names; one call) | RSVP history (RSVP-9) |
| `/weddings/:wid/seating` | Seating | V (view-only for V and below 768 px) | `getSeatingPlan`, `listSeatingAttention`, table and assignment ops | `?view=canvas|list` |
| `/weddings/:wid/seating/print` | Printable chart | V | `getSeatingPlan` | SEAT-10 (should); print stylesheet, no extra API |
| `/weddings/:wid/seating/suggest` | AI seating assistant: three steps, preferences → create a draft → review and apply (§6.10a, D-114) | V (read-only for V) | `getSeatingPreferences`, `updateSeatingPreferences`, rule and pin ops, `createSeatingSuggestion`, `getSeatingSuggestion`, `listSeatingSuggestions`, `applySeatingSuggestion`, `discardSeatingSuggestion`, `getSeatingPlan` (names, tables) | `?suggestion=<id>` keeps the preview reload-safe (SEAT-18…23) |
| `/weddings/:wid/settings` | Wedding details, meal options, tags | V (read-only for V) | `getWedding`, `updateWedding`, meal-option and tag ops | Tabs: Details · Meals · Tags |
| `/weddings/:wid/settings/members` | Members and invites | V | `listMembers`, `listMemberInvites` (O), `createMemberInvite`, `revokeMemberInvite`, `updateMemberRole`, `removeMember` | |
| `/weddings/:wid/settings/danger` | Cancel / delete | O | `cancelWedding`, `deleteWedding` | Hidden for E and V |
| `/account` | Account | Session | `getMe` | Name/email (read-only, managed in Keycloak), language, theme, sign out |
| `/account/delete` | Delete account | Session | `getAccountDeletionPreview`, `deleteAccount` | §6.14 |
| `/rsvp` + `#<token>` | Public RSVP | Guest token | `getPublicRsvp`, `submitPublicRsvp` | Separate minimal shell, no portal chrome (§6.15) |
| `/invite` + `#<token>` | Co-owner invite acceptance | Session (after sign-in) | `getMe`, `acceptMemberInvite` | §6.16, API.md §B2 |
| `/signed-out` | Signed-out confirmation | Public | none | Fixed `post_logout_redirect_uri` target; also after account deletion |
| `*` | Not found | Any | none | Same page for unknown routes and 404 `not-found` on a wedding (IAM-5: doesn't reveal existence) |

Paths never contain names, emails or tokens; ids only (THREAT_MODEL §8.5).

---

## 3. Navigation model
- **App shell (portal):** a top bar and, at `bp.lg` and wider, a persistent side navigation; below `bp.lg` the side navigation becomes a drawer behind a menu button.
  - Top bar: product mark (→ `/weddings`), **wedding switcher** (shown only when `Me.weddings.length > 1`; a listbox of names with status badges), **account menu** (Account, Language, Theme, Help, Sign out). Sign out is the CSRF form post to `/logout` (API.md §A10).
  - Side navigation, per wedding: Dashboard · Guests · Invitations · Seating · Settings. Import is reached from Guests ("Import CSV"), not a top-level item, because it's a step of building the guest list. The current item has `aria-current="page"` and `bg.selected`.
  - Breadcrumbs only on second-level pages (Guests › The Levi family; Guests › Import › Preview; Settings › Members).
- **Wedding context** is always visible: the wedding's display name and event date sit at the top of the side navigation, with the status badge when not `PLANNING`.
- **Deep links** work for every portal route (reload, bookmark, a partner sharing a URL). A deep link to a wedding the user can't access shows the not-found page.
- **Public pages** (`/rsvp`, `/invite`, `/signed-out`, not found) use a minimal shell: wedding or product name, language toggle, footer with the privacy notice. No portal navigation, no account menu.
- **Mobile portal:** same routes; the guest list becomes cards; seating becomes a view-only list (PRD §6); the bulk-action bar sticks to the bottom.
- **Back behavior:** side panels (guest editor, invitation detail) are closed by browser Back when they own a route (invitation detail) and by Escape/close otherwise. Unsaved-changes guard: leaving a dirty form asks "Discard changes?" (in-app navigation and `beforeunload`).

---

## 4. Global screen states
Every data screen implements the same five states, so they don't need repeating per screen below; §6 lists only what is specific.

| State | Pattern |
|---|---|
| **Loading (first load)** | Skeleton of the screen's layout (no spinner-only pages); after 10 s add "Still loading…" text. `aria-busy="true"` on the main region |
| **Refreshing (background poll or refetch)** | No skeleton; a small "Updated 12 s ago" indicator in the page header; rows that changed briefly highlight (instant under reduced motion) |
| **Empty** | An illustration-free message with the next action: "No guests yet. Add a household or import a CSV." (role-aware: VIEWERs see the text without the buttons) |
| **Error (load failed)** | Inline panel replacing the content: a translated message by Problem `code` (§7), a "Try again" button, and the `traceId` in small monospace text ("Reference: 4bf9…") for support |
| **Not found** | The shared not-found page (§2.2 `*`): "We can't find that page or you don't have access." with a link to `/weddings` |

Polling (A-11, SEAT-9): dashboard, guest list and invitations refetch every 15 s, seating every 10 s, only while the tab is visible (`refetchInterval` + `refetchIntervalInBackground: false`), plus on window focus. Polling pauses while a form on the screen is dirty or a drag is in progress, so incoming data never moves things under the user's pointer.

---

## 5. Roles and read-only weddings

### 5.1 What each role sees
Derived from the authorization matrix (THREAT_MODEL §5). The UI hides actions the role can't perform; the backend still enforces them (a stray 403 `ROLE` is handled in §7).

| Area / action | OWNER | EDITOR | VIEWER |
|---|---|---|---|
| Dashboard, guest list, household and guest details, invitations list and RSVP history, seating plan, wedding details, members list | view | view | view |
| Add/edit/delete households and guests, bulk tag/delete/move, tags | ✓ | ✓ | — |
| Import CSV; **export guest CSV** (D-42) | ✓ | ✓ | — (buttons hidden) |
| Erase a guest (PRV-3) | ✓ | ✓ | — |
| Send invitations, copy/regenerate/revoke links | ✓ | ✓ | — |
| Edit seating (tables, assignments) | ✓ | ✓ | — |
| Edit wedding details, meal options | ✓ | ✓ | — (read-only form) |
| Co-owner invites (list, create, revoke) | ✓ | — (section hidden) | — |
| Change a member's role, remove a member | ✓ | — | — |
| Leave the wedding | ✓ (not as last OWNER of a `PLANNING`/`COMPLETED` wedding) | ✓ | ✓ |
| Cancel the wedding (`PLANNING` only), delete the wedding | ✓ | — | — |

A role change (another owner demotes me) shows up on the next `getWedding` refetch (window focus or the next 403): the UI re-renders with the new role and a toast "Your role on this wedding is now Viewer."

### 5.2 Read-only weddings (`ARCHIVED`, `CANCELLED`; WED-4, D-37, D-47)
- A persistent banner under the top bar (`readonly.banner` tokens, lock icon, `role="status"` on first show only):
  - `ARCHIVED`: "This wedding was archived on 12 July 2027 and is read-only." followed by a role-aware line: EDITOR/OWNER "You can still view and export the guest list."; VIEWER "You can still view it." (export is EDITOR+, D-42)
  - `CANCELLED`: "This wedding was cancelled on 3 March 2027 and is read-only. Invitation links no longer work."
- All `WRITE` actions are hidden (add, edit, import, send, seating edits, settings edits). Forms render as read-only text, not disabled inputs.
- Still available, matching the `READ`, `DELETE` and `MEMBERSHIP` intents (API.md §B0): viewing everything; **export** (E+); **erase a guest** (E+); **delete the wedding** (O); **change roles** (O) and **leave** (any member, including the last OWNER, D-47). The members page explains this by role: OWNER "This wedding is read-only. You can still change roles or leave."; EDITOR/VIEWER "This wedding is read-only. You can still leave it."
- Co-owner invites: the section shows "Invites can't be sent for a read-only wedding." (pending ones were revoked by the transition, API.md §B3).
- **Ownerless read-only wedding** (its last OWNER left, D-47): the remaining members see an extra line: "This wedding has no owner. It stays read-only until it's deleted by the workspace owner or anonymized on <date>." The date is computed client-side: `ARCHIVED` → `eventDate` + 12 months; `CANCELLED` → `min(cancelledAt, eventDate)` + 12 months (D-23, THREAT_MODEL §8.4). No owner-only actions are shown.
- **`COMPLETED`** (event day passed, not yet archived) is *not* read-only: editing works, but invitation links are dead (INV-7). The Invitations screen shows "The wedding has taken place. Invitation links no longer work." and hides Send / Copy / Regenerate; the dashboard shows "Archives on <eventDate + 30 days>" (WED-4; `completedAt` is already the day after the event, D-23).
- **Status changes while a page is open** (the lifecycle job runs, or a co-owner cancels): the next write gets 409 `wedding-archived` (or `wedding-not-planning`). The SPA refetches `getWedding` and `getMe`, switches the subtree to read-only, keeps the user's unsaved input visible in the (now read-only) form with a "Copy my changes" button, and shows the banner.

---

## 6. Screens
For each screen: purpose, content, states beyond §4, and roles. Low-fidelity wireframes: [§11](#11-wireframes).

### 6.1 Landing (`/`)
Product name, one-line value proposition, "Sign in" and "Create account" (both top-level navigations to Keycloak; sign-up uses Keycloak's registration page with email verification, Google as an option, D-16). Password rules are Keycloak's (15-character minimum, D-43); the Keycloak theme shows the rule *before* the user types ("At least 15 characters. A long phrase works well."), not only as an error.

- *As built (D-117 page polish part A, #112):* the landing is on the D-117 tokens and fonts (light only), with real product screenshots in the reader's language: the dashboard, and a guest's RSVP page on a phone in front, captured from the E2E fake API with synthetic data and bundled same-origin. The public-site redesign may replace this; see that PR.

### 6.2 Post-login entry and wedding picker (`/app`, `/weddings`)
- `/app` shows the loading skeleton while `getMe` provisions the user (IAM-3, idempotent), then routes (§2.2).
- `/weddings`: cards sorted by event date (from `Me.weddings`), each with name, date (wedding-local), status badge, my role and "Shared with you" when `inMyWorkspace` is false. "Create wedding" button. Empty state routes to `/weddings/new`.

### 6.3 Create wedding (`/weddings/new`, onboarding)
- Step 1 "The basics": display name (prefilled "<Partner 1> & <Partner 2>" as the user types partner names, still editable), partner 1 name (required), partner 2 name, event date (≥ today in the chosen zone), start time, **timezone** (combobox, default = browser zone, ACCESSIBILITY_AND_I18N §4.4).
- Step 2 "Details for guests": venue name and address, RSVP deadline (≤ event date; help: "Guests can change answers until the end of this day, <zone> time"), language of the guest pages and emails (`locale`: English / עברית), currency (default from the browser locale's region where it maps, else required), expected guest count, invitation message (≤ 2,000, plain text, preview shows it as guests will see it).
- Step 2 values are optional except currency; "Create wedding" is available from step 2. Values of step 1 are kept when going back (3.3.7).
- On 201 → the dashboard with the **getting-started checklist** (§6.4).

### 6.4 Dashboard (`/weddings/:wid`) — [wireframe](wireframes/dashboard.svg)
- **Getting-started checklist** (shown until all done or dismissed; dismissal stored in `localStorage` per wedding id): Add meal options (`listMealOptions` non-empty) · Add guests (`guests.invited > 0`) · Invite your partner (`listMembers` > 1, owners only) · Send invitations (`invitations.SENT + OPENED + RESPONDED > 0`) · Create tables (`seating.totalCapacity > 0`).
- **Headline cards** (`getDashboard`): Attending / Declined / No answer / Invited (guests, DSH-1); **Response rate** = `responseRate` as a percentage with "31 of 50 households answered" (D-44); "RSVP deadline in 12 days" (`daysUntilDeadline`; "passed 3 days ago" when negative; hidden when null).
- **Headcount**: attending adults / children / infants (DSH-1).
- **Meals** (DSH-2): bars per meal option with counts; retired options marked "(retired)"; "N attending without a meal choice" (`attendingWithoutMeal`) links to the guest list.
- **Invitations** (from `invitations` map): a stacked bar with a legend per display state; each segment links to `/invitations?state=…`.
- **Seating** (DSH-4): seated vs unseated attending guests; seats taken / total capacity; "**3 guests waiting for a seat**" (a neutral badge with a clock, only when non-zero; D-124, `seating.waitingForSeat`); **needs attention** count with the first 3 items from `listSeatingAttention` and a link to seating. `AttentionItem` carries ids only, so the lines read "Dan Levi declined but is seated at Table 4" only once gap G-8 adds `guestName`/`tableName`; until then the dashboard shows "2 seats need attention" with the link (loading the whole `getSeatingPlan` on the dashboard to resolve two names is not worth it). The seating page resolves the names from its own `getSeatingPlan`.
- Recent activity (DSH-5, should): placeholder slot, hidden until the endpoint exists (gap G-6).
- Numbers update by polling; `generatedAt` drives "Updated 12 s ago".
- Empty: zero guests → the checklist dominates; the cards show "—" rather than "0 %".
- *As built in slice 7.7 (functional pass; visual polish later):* the checklist's "Add meal options" step reads `Dashboard.meals` (every option, retired ones included) instead of a second `listMealOptions` request, and the checklist shows only to EDITOR+ on a writable wedding (a VIEWER can't act on it). A failed poll keeps the last figures on screen with "We couldn't refresh the figures. They may be out of date." and Try again (the stale state); the first load failing shows the §4 error panel. "N attending without a meal choice" opens the guest list filtered to attending guests (there is no meal filter). The invitations screen's filter chips read their counts from the same `getDashboard` query (§6.9).

- *As built (D-117 page polish part A, #112, and design part B):* the panels are ordered by progress: the getting-started checklist, then **Response rate** (the lead figure, with the deadline note) beside the four headline cards, then **Seating, Invitations, Meals, Headcount** (was Headcount, Meals, Invitations, Seating). The freshness line ("Updated 12 s ago · Refresh") is in the page header, at the end of the title row. The invitations bar's segments grow by their counts (`flex: <count>`), so the 2 px gaps never push the last segment out of the bar.

### 6.5 Guest list (`/weddings/:wid/guests`) — [wireframe](wireframes/guest-list.svg)
- **Toolbar:** search by name (`q`, 2–100 chars, sent in the body of `searchGuests`, which takes the same filters as `listGuests`, [G-4](../api/API.md#b10-ux-gap-additions-g-1g-8); fewer than 2 chars → hint "Type at least 2 letters", no request), "Add several guests" (D-119, §6.5d), "Add household", "Add from contacts" (D-119, §6.5c), "Import CSV", "Export CSV" (E+). The SPA `fetch`es `exportGuests` (same origin, `connect-src 'self'`), and on 200 saves the body as a Blob through a temporary `<a download>` with the file name from `Content-Disposition`; a top-level navigation would replace the SPA with raw Problem JSON on 401/429/503. Errors go through the normal Problem handling (§7): 401 → session expiry (§8.3), 429 (W4) → "You've exported many times in the last hour. Try again in N minutes.", 503 → one retry. The button shows "Preparing export…" while the request runs (≤ 1,000 guests, a small file).
- **Filters** (chips with a "More filters" disclosure): RSVP status (Attending, Declined, No answer), Seating (Seated, Unseated, Needs attention), Tag (multi-select), Age group, Origin (Manual, Imported, Plus-one). Multiple values in one filter are OR; filters combine with AND (API.md §A3), stated in the disclosure's help text. A quick view "Seated but not answered" applies `seating=SEATED&rsvpStatus=NO_ANSWER` (API.md §B4). "Clear filters".
- **Table columns:** select · Name (last, first) · Household (link to the household editor) · RSVP (badge) · Seating (badge, with the table name once gap G-8 lands; "Needs attention" in warning) · Age group · Tags (chips, first 3 + "+2") · Origin (icon only for Plus-one, with label). Sort by name, first name, household, created (whitelist, API.md §B4). Page size 50; pagination below.
- **Bulk-action bar** (after selecting rows; E+): "N selected" · Add tag · Remove tag · Move to household… · Delete… · Clear selection. Selection is per page; "Select all 50 on this page"; there is no "select all matching" because the bulk endpoints take explicit ids (≤ 1,000; move ≤ 100).
  - **Tag:** a dialog with a tag combobox ("Create tag 'University'" inline when no match, `createTag` first).
  - **Move** (GST-8): a dialog to pick the target household (searchable, `searchHouseholds`), listing what will happen: "Their RSVP answers move with them to the new household. Seats are kept. Plus-ones become regular guests." (D-27 as amended by D-100, D-38). Sends each guest's `version` and `fromHouseholdId`. 409 `stale-version` → `staleIds` rows highlighted, "Some guests changed since you selected them. Review and try again." The selection keeps the non-stale guests.
  - **Delete:** an `alertdialog` listing up to 5 names + "and 12 more", stating that seats are removed too (GST-9) and that this can't be undone. Not typed; the count is in the button ("Delete 17 guests").
- **States:** "No guests match these filters" with "Clear filters"; read-only (§5.2) hides add/import/bulk and keeps Export for E+.
- **Mobile:** cards (name, household, RSVP and seating badges); the filter chips scroll horizontally; the bulk bar sticks to the bottom.
- **"Dana +1" (D-106):** a plus-one someone brought shows a small caption under the name, "Dana Levi +1" (`broughtByName`), in the list, the household editor's member table, the RSVP history ("Gil (Dana's guest): attending"), the seating guest pool and table lists, and the export's `brought_by` column. Unattributed plus-ones keep the plain "Plus-one" origin badge.
- **Relations (D-116, GST-10…12):** filters for Side (Bride, Groom, Both, Not set) and Relation (Family, Friends, Work, Other, each of the couple's own relation types, Not set); a **Relation** column ("Groom · Friends", "Both · Army"); a bulk **Set relation** button (E+) opening a dialog with Side, Relation and Closeness, each starting at "Leave as is", applied all-or-nothing with `bulkSetGuestRelations`.

### 6.5a Solo guests: Add guest (`/weddings/:wid/guests/new`, D-112)
The guest list's primary action is **Add guest**; **Add family / group** (the household form, `/households/new`) is the second action, and the empty states on the guest list and the dashboard offer both. Add guest is one person's form (first and last name, age group, email, phone, tags, plus-one allowance) with no household question; the email doubles as the invitation's address. Saving creates a one-person household named "First Last" in one request and opens it.

A household is **solo** while it has one member (erased members excluded). Solo households never say "household":
- **Guest list:** the column is "Invited with"; a solo row shows a muted "On their own" link (accessible name "On their own: open <name>") instead of the household name. Sorting by it reads "Family or group".
- **Household editor (§6.6):** the h1 is the person's name; the sections are "Invitation details" (name on the invitation, the invitation's email and phone) and "Guest"; the action is **Add a family member** with a hint that this turns it into a family invitation answered together. Deleting reads "Delete guest…". With a second member the page is the ordinary household editor.
- **Invitations (§6.9):** rows show the person's name; the column is "Invitation for"; the row's link reads "Open guest". Bulk-send, revoke and error texts count "invitations", not households.
- **Import (§6.7):** `household` is optional; a row without one becomes a solo guest, shown as "On their own" in the preview. The template includes a solo row.
- **Seating (§6.10):** an unseated solo guest is a single row with no group heading and no "Seat … at…" section in its "⋯" menu.
- **Public RSVP page (§6.15) and emails:** with exactly one guest (plus-ones excluded) the page asks "Will you attend?" and the emails speak to the person ("This link is personal to you").
- **Dashboard (§6.4):** answer counts read "invitations answered".

### 6.5b Relations and "Seat near" (D-116, GST-10…12)
- **Guest form** (Add guest, the household form and the guest panel): a **Relation to the couple** fieldset with Side (radio: Bride, Groom, Both, Not set; helper "Friends can be from either side or both"), Relation (select: Family, Friends, Work, Other, then the couple's own types, then Not set) and Closeness (radio: Immediate, Extended, Acquaintance, Not set). A guest needs no household for any of this; a solo guest can be on both sides.
- **Apply to the whole family:** in the household form, a button under member 1 copies side, relation and closeness to every member; in the guest panel of a household with more than one member, "Apply to the whole family" sets the saved values on all non-erased members (`bulkSetGuestRelations`), shown only while the form has no unsaved changes.
- **Plus-ones share their host's relation (D-122, GST-16):** a plus-one starts with the relation of the guest who brought them, and follows that guest's later changes (single edit or bulk). In the guest panel of a guest who brought plus-ones, under the Relation fieldset: "Their plus-ones get the same relation." In a plus-one's own panel: "Same as <host>. It follows their changes." (the host's full name, bidi-isolated). A direct edit of the plus-one stays until the host changes again. No other UI change.
- **Seat near** (guest panel, E+): the guest's links ("Ruth Cohen · Best friends", remove button), and "Add" with a guest search (`searchGuests`) and an optional label (≤ 50 characters). A link is a soft preference for the seating helpers and the AI; it never blocks a seat. Errors: a 409 `conflict` with code `LINK_EXISTS` → "Already seated near Ruth Cohen."; a self-link → field error.
- RTL: the fieldset follows the reading direction; names in the links list are bidi-isolated. a11y: radio groups and the select have visible labels; the links list is a `ul` with accessible remove buttons ("Remove link to Ruth Cohen").

### 6.5c Add from contacts and "Add them to…" (`/weddings/:wid/guests/from-contacts`, D-119, GST-13…15)
- **Where:** "Add from contacts" sits in the guest list toolbar after "Add family / group" (E+), and the Invitations toolbar has the same link (E+), since invitations come from guests.
- **"Add them to…"** (Add guest, Add several guests, Add family / group, Add from contacts): a card with Side (radio: Not set, Bride's side, Groom's side, Both sides), Relation (select: Not set, the built-ins, the couple's relation types; under it "+ New relation" opens a small inline group, New relation name and Category, "Add relation" and "Cancel", which creates one of the couple's relation types (`createRelationType`, D-116) and chooses it; Enter in the name adds it rather than submitting the page) and Tags (checkboxes; "No tags yet. You can create them in Settings." when there are none), plus "Clear" while anything is set. It applies to everyone the flow creates: Add guest fills the person's side, relation and tags (still editable); the household form gives it to each new member (each member's side and relation can differ; tags aren't shown per member there); contacts get it as sent. The last preset is remembered per wedding **in page memory for the session** (gone on reload; never in storage, D-53). While set it shows twice, as a highlighted line "Adding to: Bride's side · Army · Bride friends", in the card and next to the submit button, so the user never adds a batch into the wrong group unknowingly. A tag or relation type deleted meanwhile is dropped from the preset. Add guest gains a secondary "Save and add another": it saves, stays, clears the person, keeps the preset and focuses First name.
- **Step 1, choose contacts.** "Choose from your contacts" appears **only** where the Contact Picker exists (`'contacts' in navigator && 'ContactsManager' in window`: Android Chrome); it asks for name, email and tel with `multiple: true`, so the phone's own picker shows and only what the user picks comes back. "Choose a contacts file (.vcf)" is always there (a native file input, `accept=".vcf,text/vcard"`), with help that depends on whether the picker exists, and a "How do I get a .vcf file?" disclosure (iPhone: Contacts › Share › save to Files; Android: Export; Mac Contacts and Google Contacts: export vCard). A line says "Your contacts stay on this device. Only the people you check are added…". Errors (in a `role="alert"` line): a cancelled picker, a file that isn't a vCard, a file with no usable contact, a file over 20 MB. While reading and checking the guest list: "Reading your contacts and checking your guest list…".
- **Step 2, review.** "Review N contacts" (focused when it appears) and "M of N selected" (a status line); "Select all" / "Select none" (on the filtered rows); "Find in this list" above 10 contacts. Each contact is a list item with a checkbox named by the contact; checked items expand to First name (required) and Last name (editable), Phone and Email (a select when the contact has several, "None" included; otherwise the value as text, LTR). A contact matching an existing guest by normalized email or phone is **unchecked** with a warning chip "Already on your list: Ruth Cohen"; a repeat within the file, "Already earlier in this list". Numbers are shown as they'll be saved (E.164); on a Hebrew wedding a local number gets +972, and numbers that can't be made international are left out with "1 number without a country code was left out." If the guest list can't be read, a warning says duplicates weren't checked and everyone stays checked.
- **Step 3, add.** The preset card, the "Adding to: …" line, then the primary "Add N guests" (disabled at 0 and above 200, with "You can add up to 200 people at a time…"). A missing first name is caught before sending (error summary entry "Maya: First name: Enter a value."); server field errors at `/guests/<i>/<field>` map to that contact's field. One `bulkCreateSoloGuests` call with an `Idempotency-Key` kept in memory for that exact selection: retried up to three times on a network error or 503 with the same key; a 4xx drops it. Success: toast "N guests added." and the guest list.
- **Privacy (THREAT_MODEL TM-I17):** the contacts live only in the page's memory; nothing is written to storage or offered by "Copy my changes" (§8.3); only checked contacts are sent.
- **a11y and RTL:** every control has a visible label; names are `dir="auto"`, phones and emails LTR; the review heading takes focus; the count is a live status. Usable from 390 px (fields stack in one column; two columns from `sm`).

### 6.5d Add several guests (`/weddings/:wid/guests/add-several`, D-119 part c, GST-17)
- **Why:** a bunch of people who share a relation but aren't a family or group, such as friends from school. "Add family / group" would make them one invitation; here each gets their own.
- **Where:** "Add several guests" in the guest list toolbar after "Add guest" (E+).
- **Rows:** an ordered list, "Guest 1", "Guest 2", …, each a card with First name, Last name, Email (LTR) and Phone (LTR), and "Remove" (named "Remove guest N"). It starts with 3 empty rows; "Add another row" appends one and focuses its first name. **Enter** in any field moves to the next row's first name, and after the last row adds a row. The first row's first name has the help "Have a list? Paste it here, one name a line.": a paste of two or more lines fills the row pasted into and the blank rows after it, then adds rows. A line is "First Last…" (the first word is the first name) or tab-separated columns from a spreadsheet (first, last, email, phone). A row with a value keeps its email or phone when a name is pasted into it. Removing the last row leaves one empty row.
- **Checks:** empty rows are skipped. Any other row needs a first name; the email must look like one; the phone must be international, or local on a Hebrew wedding (+972 added, as in §6.5c). Errors show on the field and in the error summary ("Guest name: Email: …"). A row whose email or phone matches a guest, or an earlier row, shows the same warning chip as §6.5c; it's only a warning, and the row is still added. "N people to add" is a live status.
- **Add:** the "Add them to…" card (§6.5c, with "+ New relation"), the "Adding to: …" line, then "Add N guests" (disabled at 0 and above 200). It sends one `bulkCreateSoloGuests` (same key, retry and error handling as §6.5c), and each row becomes its own solo guest with its own invitation. Success: toast "N guests added." and the guest list.
- **Unsaved changes:** the typed rows count as unsaved changes (§8.3), as in Add guest; this is text the user typed, not address-book data.
- **Shared with §6.5c:** the duplicate chip, the preset card, the error summary and the send are one component set (`web/src/pages/guests/batch/`).

### 6.6 Household editor (`/weddings/:wid/households/:hid`, ASCII wireframe)
```
┌ Guests › The Levi family ───────────────────────────────────────────────┐
│ The Levi family                         [Invitation: Opened ●] [⋯ More] │
│                                                                         │
│ Household details                                     (saved v7)        │
│  Display name   [The Levi family          ]                             │
│  Contact email  [ruth@example.com         ]  (ltr)                      │
│  Contact phone  [+447700900123            ]  (ltr, E.164 hint)          │
│  Extra guests allowed [ 1 ▾]  "1 plus-one already named"                │
│  Notes          [                         ]                             │
│                                          [Cancel] [Save changes]        │
│                                                                         │
│ Members (3)                                          [+ Add member]     │
│  Name           Age     Seat?  RSVP        Seat        Origin           │
│  Ruth Levi      Adult   yes    ✓ Attending Table 4     Manual    [Edit] │
│  Dan Levi       Adult   yes    ✗ Declined  ⚠ Table 4   Manual    [Edit] │
│  Noa Levi       Infant  no     – No answer —           Plus-one  [Edit] │
│                                                                         │
│ Invitation                                                              │
│  Opened 2 days ago · last sent 3 June · generation 1                    │
│  [Copy link] [Send email] [Regenerate link] [Revoke link] [History →]   │
│                                                                         │
│ ⋯ More: Delete household…        (table names in "Seat": gap G-8)       │
└─────────────────────────────────────────────────────────────────────────┘
```
- Details form: `updateHousehold` with `version` (§8.1). Lowering "extra guests allowed" below the named plus-ones → 409 `conflict`/`ALLOWANCE_BELOW_PLUS_ONES` shown on the field: "1 plus-one is already named. Remove them first or keep the allowance at 1 or more."
- Members table: RSVP and seat per member come from `listGuests?householdId=` (which has `rsvpStatus` and `seating`); the current answer comes from `getHousehold`'s `members[].rsvp` ([G-1](../api/API.md#b10-ux-gap-additions-g-1g-8), slice 7.5): a Meal column for every role and a Dietary notes column for `EDITOR`+ only; for a `VIEWER` the API withholds the notes (`dietaryNotesRedacted`, D-57) and the column is not rendered. The **table name** in the Seat column needs gap G-8 (`GuestListItem.tableName`); without it the column shows the `seating` state only ("Seated", "Needs attention").
- Member edit: side panel with first/last name (new members pre-fill the household's last name, 3.3.7), age group, "Needs a seat" (shown only for infants, D-19), email, phone, tags, notes. "Erase personal data…" (PRV-3) and "Delete member…" at the bottom of the panel.
- **Erase vs delete** are explained in their dialogs: Delete removes the guest from the list (and their seat). Erase keeps a placeholder so counts stay right and removes names, contact details, notes and RSVP history text; it's for a guest's GDPR request and can't be undone. Erasing the only member also erases the household (DBD §6). Erased records show "Erased guest" and are read-only except deletion (`ANONYMIZED`).
- Invitation section (from `listInvitations?householdId=`): display state, timestamps (wedding zone), actions (§6.9). "History" opens the invitation detail.
- Delete household: `alertdialog` "Delete The Levi family and its 3 members? Their invitation link stops working and their seats are removed."
- VIEWER: everything as text; no actions. Read-only wedding: the same, plus Erase for E+.
- New household (`/households/new`): the details form plus an inline member list (≤ 20, API.md §B4) with "Add another member"; one `createHousehold` call.
- **Each adult answers separately (D-106).** In the Invitation section, a switch "Each adult answers separately" (E+, off by default, help text: "Every adult gets their own link that answers for them and their own guests. The household link still answers for everyone."). Turning it off asks first: "Personal links stop working at once. Answers stay." While on, the section lists each eligible adult (adults who aren't plus-ones) with their own state badge and the actions Copy link, Send email (disabled with "No email: copy the link instead" when the person has no email), Regenerate and Revoke; children, infants and plus-ones are listed under "Answer through the household link:". *(As built, D-106 web PR: a solo guest (D-112) has no switch, since they already answer only for themselves; it shows only while it is still on from when the household had more members, so it can be turned off. Each adult's row also says "May bring 1 guest" when they have an own allowance. Revoking the household link while the switch is on says that the adults' personal links keep working; revoking a personal link says the household link isn't affected.)*
- **Relation section (D-122 (b)).** Between Household details and Members (not for a solo guest or an erased household), a "Relation" section with Side (radio), Relation (select: Not set, the built-ins, the couple's types) and Closeness (radio), help "Side, relation and closeness for all N members at once. Their plus-ones get the same relation." Each part starts at the members' common value, or "Mixed" (an extra choice that means "leave as is") when they differ. "Save relation" (disabled until a part changes) calls `bulkSetGuestRelations` with every un-erased member and only the changed parts; when a changed part was "Mixed", a confirmation first: "Replace the members' relation?" / "This replaces the relation of N members." Save first reads the household again (and again when the "Mixed" confirmation is accepted): if a member was added, moved or erased, or a value changed, since the page loaded, nothing is sent. That case, a 409 `ANONYMIZED` or a 404 (a member deleted or moved meanwhile) shows "The members changed meanwhile. Check the values and save again." and reloads. VIEWERs see the three values (or "Mixed") as text.
- **Own plus-ones (D-106).** The member edit panel gains "Guests this person may bring" (0–10, adults who aren't plus-ones only; hidden otherwise). Lowering it below the plus-ones they already named → the field error "Dana already named 1 guest. Remove them first." The household's "Extra guests allowed" is relabelled "Extra guests anyone may name" (the pool) with the hint "Plus-ones a member brings count against that member instead". *(As built: a solo guest keeps one allowance, on the details form, labelled "Guests they may bring"; their member panel doesn't repeat it. Changing a member's age group away from adult resets their own allowance to 0.)*

### 6.7 Import (`/weddings/:wid/import`, `/import/:iid`) — [wireframe](wireframes/import-preview.svg)
- **Upload step:** a file input (drop zone + "Choose file" button; drop is an enhancement, the button is the accessible path), the column list from the CSV format (API.md §B5), "Download template" (a static CSV in the bundle with the header row and one synthetic example), limits "Up to 2,000 rows and 1 MB". The SPA checks size and extension before uploading (the server still enforces).
- **Processing:** "Checking 1,214 rows…" with an indeterminate progress label (≤ 5 s, PRD §6).
- **Preview step** (`ImportBatch` + `listImportRows`):
  - Summary: "1,214 rows · 1,202 ready · 12 with errors · 9 possible duplicates"; expiry "This preview is kept until 14:05 tomorrow."
  - Tabs/filter: All · Errors (12) · Possible duplicates (9) (`filter=ERRORS|DUPLICATES`).
  - Rows table: row number, household, first/last name, email, phone, tags, then a status column. **Error rows** show each `errors[].column` + translated `code` ("Row 41 · phone: not in international format (+…)") and are always excluded (their checkbox is checked-and-locked as "Excluded"). **Duplicate rows** show "Looks like Ruth Levi (already in your list)" once gap G-8 adds the matched guest's name; until then "Looks like a guest already in your list (open)" (`matchedGuestId` → a link opening that guest in a side panel, one `getGuest` on demand, never one per row) or "Same as row 88" (`matchedRowNo`), and an "Exclude" checkbox, unchecked by default (duplicates are warnings, GST-6).
  - Excluded row numbers are kept in `sessionStorage` keyed by import id (numbers only, no PII), so a reload keeps the choices.
  - Footer: "Import 1,201 rows" (`validCount` minus the excluded duplicates; the household count is known only from `ImportResult`) · "13 rows will be skipped" · "Cancel import".
- **Commit:** confirmation inline (not a modal): the button turns into "Importing…". `commitImport` with `{ version, excludedRows }` and an `Idempotency-Key` (§10.2).
- **Result:** "Imported 1,201 guests in 412 households. 13 rows were skipped. 3 new tags were created." (`ImportResult`) → "Go to guest list" / "Send invitations".
- **States:** a `COMMITTED` batch reopened shows the result; `CANCELLED` or expired (409 `import-not-committable`) → "This import has expired or was cancelled. Upload the file again."; 413 → "The file is larger than 1 MB. Split it into smaller files."; 400 `CSV_ENCODING` → "Save the file as CSV UTF-8 and try again" (with spreadsheet-app hints); `CSV_HEADER` → lists the expected header names; `CSV_TOO_MANY_ROWS` → "More than 2,000 rows. Split the file."; 429 (W3) → "You've uploaded many files in the last hour. Try again in N minutes."
- VIEWER: route hidden (direct navigation → 403 → "You don't have permission to import guests."). Read-only wedding: hidden.

### 6.8 Guest erasure, deletion and export
Covered in §6.5–6.6; export is also on the read-only banner for E+.

### 6.9 Invitations (`/weddings/:wid/invitations`, ASCII wireframe)
```
┌ Invitations ────────────────────────────────────────────────────────────┐
│ [Search household…]  State: [All▾] Not sent 41 · Sending 3 · Sent 88 ·  │
│                      Opened 20 · Responded 31 · Failed 2 · Revoked 1    │
│ ☐ Household            State         Email?  Last sent  Responded       │
│ ☐ The Levi family      ● Opened      yes     3 Jun      —        [⋯]    │
│ ☐ Cohen, Tamar         ✓ Responded   yes     3 Jun      5 Jun    [⋯]    │
│ ☐ The Smiths           ⚠ Failed      yes     3 Jun      —        [⋯]    │
│        "The address bounced. Check the email or copy the link."         │
│ ☐ Grandma Esther       ○ Not sent    no      —          —        [⋯]    │
│ ─────────────────────────────────────────────────────────────────────── │
│ 2 selected   [Send email…]  [Clear]                                     │
│ [⋯] menu: Copy link · Send email · Regenerate link · Revoke link ·      │
│           RSVP history                                                  │
└─────────────────────────────────────────────────────────────────────────┘
```
- List: `listInvitations` with `state` filter chips whose counts come from `Dashboard.invitations` (same poll). Sort by household, last sent, last responded. Default filter: none; the checklist link opens `?state=NOT_SENT`.
- **Send email** (bulk or per row) → the send dialog of §10.3 (preflight, idempotency, skipped list).
- **Copy link** (INV-5): `revealInvitationLink` (POST, audited) → the URL is copied with the Clipboard API, and also shown in a read-only `dir="ltr"` field in a **modal dialog** for manual copy (clipboard permission can fail). *(As built in PR #55, approved by the owner: a modal dialog rather than the popover first drawn here, because it traps focus, works from the row's `[⋯]` menu and is announced the same way on every screen reader.)* The dialog says "Anyone with this link can answer for this household." The URL is never kept in app state after the dialog closes, never in a toast, never in `localStorage`.
- **Regenerate** (INV-6): `alertdialog` "The current link will stop working immediately. Guests who already have it will need the new one." → `regenerateInvitationLink` → offers "Copy new link" / "Send email".
- **Revoke:** "The link stops working. The household can't answer until you regenerate a link." → `revokeInvitationLink`.
- **Failed: link needs regenerating** (D-86): a row whose `lastFailureCode` is `LINK_UNREADABLE` (the stored link can't be decrypted, for example after a key was retired) offers **Regenerate** instead of resend, since resending can't help; a row with `anonymized: true` (the link was removed for good, shown as Revoked) never offers Regenerate.
- **Failed** rows show the translated `lastFailureCode` (closed list in [PROBLEM_TYPES §6](../api/PROBLEM_TYPES.md#6-invitation-delivery-failure-codes-g-2), gap G-2; unknown codes fall back to "The email couldn't be delivered.") and the two remedies: fix the email in the household (link) and resend, or copy the link.
- **No contact email** rows show "No email" and the row's Send action is replaced by "Add email" (link to the household) and "Copy link".
- **Detail panel** (`/invitations/:invitationId`): state timeline (sent, opened, responded, revoked, timestamps in the wedding zone), and RSVP history (`listRsvpSubmissions`): "5 June 14:02 · link v1 · Ruth: attending → not attending; Dan: meal Fish → Vegetarian". Field names are translated; guest ids are resolved to names from `getHousehold` (an id with no current guest renders as "a former member"). Scrubbed entries: "Details removed (erasure)".
- **Personal links (D-106):** a household with "each adult answers separately" on shows a "Personal links" chip and expands to one sub-row per eligible adult (name, own state, own email yes/no) with the same ⋯ menu (Copy link, Send email, Regenerate, Revoke). The bulk selection can include people as well as households; the send dialog's preflight counts both ("3 households and 4 people will get an email; 1 person has no email: copy their link instead"), and the skipped list names people as well (`NOT_ELIGIBLE` → "No longer gets a personal link"). The household's own state stays the household's (D-44: Responded once anyone answered). RSVP history entries saved through a personal link read "via Dana's link". *(As built: the send dialog's preflight counts households and people together ("3 invitations will be emailed"), and its no-email, revoked and skipped lists name both; a person's ⋯ menu has no History item, since the history is the household's.)*
- `COMPLETED`: banner (§5.2), actions hidden. VIEWER: list and history only.

### 6.10 Seating (`/weddings/:wid/seating`) — [wireframe](wireframes/seating.svg)
- **Layout (≥ 1024 px, canvas view):** a side panel (inline-start) with **Unseated** attending guests (search, tag filter, compact and side by side when there is room; one card per household: a header with the select box, the name, a muted member count and a "⋯" menu holding "New table…" and "Seat <household> at…" (the same table menu, for all members), then the members as rows, never a wall of pills; while households are selected, a bar sticks to the bottom of the panel: "2 selected · New table · Clear"), a **Needs attention** section (D-15), and the canvas: the table cards in number order, wrapping to the width in the reading direction (D-109; positions are the floor map's). A header shows "142 of 160 attending guests seated · 150 / 170 seats".
- **Table card:** the **number** as the primary, large label (D-98: "numbers needs to be visible to owners. they need to know which table seats on the map"), readable at the default zoom and in print; the name below it as the secondary label; "7 / 10" seats taken (`seatsTaken` / `capacity`), shape (round/rect outline), guest chips inside (name + age icon; infants without a seat show "no seat"). Full tables get a "Full" label and the warning border. The couple's table (`coupleTable`) carries a heart icon and "Couple's table" (D-99).
- **Assign / move / unassign:** drag-and-drop, pick-and-place, or the keyboard menu (ACCESSIBILITY_AND_I18N §2.7). Flow and errors: §10.5.
- **A household moves as one (D-123, SEAT-35).** Dragging a guest whose household has another attending member moves the household: every attending member not already at that table (plus-ones too; waiting and declined members stay, D-100), with the infants a move leaves alone (D-111), in one `seatHousehold` request. The drag image reads "The Riveras (3)" and "Hold Alt to move only Maria" ("Option" on a Mac), and the members' rows are highlighted (accent outline) while dragging. **One guest:** Alt/Option held while dropping (any drop modifier counts: Ctrl on Windows and Linux, Cmd+Option on a Mac, which the browser reports as a copy or link drop, move one guest too; the hint names only Alt/Option), or the guest's menu: its first section is "Move The Riveras (3 guests) to…" / "Seat The Riveras (3 guests) at…" with every table ("Table 1 · Garden · already there" is unavailable; a table that is too small reads "Table 3 · Corner · 2 of 3 free · not enough for 3" and stays available), then the submenu "Move only Maria Rivera to…" / "Seat only Maria Rivera at…" with the single-guest table list as before. **Doesn't fit:** nothing moves; an alert inside the table card (above the floor map in the map view) says "Table 2 has 3 free seats; The Riveras are 5." with **Enlarge Table 2 to 12** (for a table of 10 with 7 seated; raises the capacity to the seats taken plus those needed, up to 30, then moves the same members the refused request named: the whole household, or only the ones chosen in "Seat … at…" or "Move only some…") and **Move only some…** (a dialog with a checkbox per member, the dragged guest checked: "Who from The Riveras moves to Table 2?", "Move 2 guests"; more seat-takers than free seats → "Choose guests for at most 3 seats."), and Close. The result is announced: "The Riveras moved to Table 2 (3 guests). 7 of 10 seats taken." One undo step: "Back (undo: move The Riveras to Table 2)". "Seat <household> at…" on a household card sends one `seatHousehold` with the listed members. Solo guests and households with one attending member behave as before; dropping on the Unseated panel unseats only the guest dropped.
- **An infant sits with their family (D-111).** The "Seat at… / Move to…" menu of an infant lists a table where no one from its household sits as unavailable: "Table 4 · Terrace · no one from The Cohens here (unavailable)". A drop there is refused by the server and explained inline: "Seat Dana with their family: no one from The Cohens is at Table 4." When the last adult or child of a household moves or is unseated, the household's infants at that table go along, and the live region says so: "Avi Cohen seated at Table 4. 3 of 10 seats taken. Baby Cohen moved along with them." / "… Baby Cohen unseated too: an infant sits with their family." The move menu counts the infants who would follow against the destination's free seats. "Seat household together" seats the adults and children first. A table from a group says how many infants were left out because their family isn't seated with them.
- **Tables:** "Add table" dialog (name optional, 1–50, may repeat; number optional, 1–9,999, the next free one by default; capacity 1–30, default the plan's table size; shape; "This is the couple's table"); new tables appear at the next free grid spot (`posX`/`posY` sent). Edit via the table's menu (name, number, capacity, shape, couple's table); a taken number → field error from 409 `table-number-taken` ("Table 12 already exists. Pick another number, or renumber by position."); a second couple's table → 409 `couple-table-exists` ("Table 1 is already the couple's table."); lowering capacity below the seated count → field error from 409 `capacity-below-assigned` ("7 guests are seated here. Move some first or keep capacity at 7 or more."). Delete table: "Its 7 guests will become unseated."
- **Venue setup (D-95, `/seating/setup`, also offered by the empty state).** Step 1, "Your hall's tables": the default table size (`updateSeatingPlan`) and rows of count × capacity × shape ("25 round tables of 12", "+ Add row", "1 rectangular table of 24"); a live total ("26 tables · 324 seats"). Step 2, the **suggestion** (`getTableSuggestion` with the default size): "You expect 290 guests (240 attending, 50 haven't answered). At 12 per table that's 25 tables. Your hall has 324 seats." When the inventory has fewer seats than expected guests the line turns to a warning ("34 seats short: add 3 tables of 12"). "Create tables" → `createTables`. Later the same screen shows the current inventory grouped by capacity and shape, with "Add more" (appends rows) and "Remove empty tables" (picks empty tables of that kind, highest numbers first → `deleteEmptyTables`; 409 `table-not-empty` names the tables that filled up meanwhile and removes none).
- **Hall size (D-118, SEAT-33), on the venue setup after the default table size.** An optional number field, **"Max tables this hall fits"**, with the help "Optional, from 1 to 150. New tables, tables made from a group and the AI assistant never go past it. Leave it empty for no limit." and **"Save limit"** (`updateSeatingPlan {maxTables}`; empty sends `null`). Under it, once set: "12 of 20 tables used." (VIEWERs see only that line, when a limit is set). Validation on submit, as a field error: not a whole number from 1 to 150 → the `OUT_OF_RANGE` text; below the tables the plan has → "The plan already has 14 tables. Remove empty tables first, or set at least 14." (the same text for the server's 409 `hall-table-limit-below-tables`, with its count, after a refetch). Saved: toast "The hall fits at most 20 tables." or "The hall's table limit is removed."; a stale version reloads the values and says so.
- **When the hall is full (D-118).** The inventory wizard checks the limit before sending and the server answers 409 `hall-table-limit-reached` on every way of adding tables. The text is the same everywhere: "The hall holds at most 20 tables. Raise its table limit in the venue setup, or remove an empty table." It shows in the wizard's form alert, in the "Add a table" dialog and the group-table dialog (nothing was created), and as the error toast elsewhere (an undo that would re-create tables).
- **A table from a group (D-96).** In the unseated panel, each household group has "New table for this household", a multi-select "New table for selected households", and the tag filter has "New table(s) for <tag>". The confirm dialog says what happens: "Seats 12 attending guests of School friends at 2 new tables of 10 (School friends 1, 2). 3 haven't said yes and aren't seated." Result toast: "2 tables created, 12 guests seated." Errors: `no-guests-to-seat` ("Nobody in School friends is attending and unseated."), `household-too-large` ("The Cohens need 31 seats, more than any table (30). Seat them by hand across two tables."), `guest-already-seated` (someone seated one of them meanwhile: refetch, "Someone just seated a guest of this group. Try again.").
- **Automatic names (D-97).** A table without a custom name shows the groups seated there ("Cohen & Levi", "School friends 1 & Cohen", "Cohen, Levi +2"), joined in the user's language from `nameGroups` (Hebrew "כהן ולוי"); an empty table shows only its number ("Table 7" / "שולחן 7"). The name dialog says "Named automatically after who sits here" with a text field; typing a name fixes it; "Use automatic name" (`"name": null`) resets it.
- **Group tables by relation (D-116, SEAT-29…32):** "New table(s) for <tag>" and the auto-arrange helpers pack attending households by side and relation (the groom's friends together, the bride's family together), keep same-side family together where they fit, prefer linked guests ("Seat near") at the same table, and place new family tables nearest the couple's table by closeness (immediate first). Tables the couple already placed never move. A table counts as a friends table (for the AI's capacity raises) when every household there has a friend; the shared-tag rule is only the fallback when no guest at it has a relation.
- **Numbers (D-98).** Everywhere else a table is referenced it reads "Table <number> · <name>": the guest list's seating column and facet badge (`tableNumber`, `tableName`), the needs-attention list (`tableNumber`), the "Seat at… / Move to…" menus (sorted by number) and the CSV export. "Renumber by position" (toolbar, with a confirm: "Number the tables 1–26 from the top, reading right to left?") calls `renumberTables` with `readingDirection` from the UI language (`RTL` for Hebrew, `LTR` for English); the map itself is never mirrored, only the reading order follows the language.
- **Floor map (D-99).** The **Floor map** view (`?view=map`, next to Canvas and List at 1024 px and wider) draws the hall: venue items behind the tables, each table with its number as the large label and its name and "7 / 10" under it. For editors it is the layout mode: tables and venue items are dragged freely and snap to a 20-unit grid; each drop saves the position (`updateTable`/`updateVenueItem` with `posX`/`posY` and `version`; `stale-version` snaps it back and refetches). **Keyboard alternative:** Tab selects a table or item (focus ring), the arrow keys move it one grid step (Shift + arrow: 10 steps), Enter or leaving the item saves, Escape cancels the move; every move is announced ("Table 12 moved to row 3, column 5"). Selecting a node (click or tap) also shows a panel with ↑ ↓ ← → buttons (the single-pointer alternative, 2.5.7) and its actions (edit the table; edit or remove the item). The "Add venue item" menu places a dance floor, stage, bar or entrance at the centre of the view (`createVenueItem`); an item's menu edits the label and size or removes it. Items are drawn behind tables, labelled (their label or the kind's name), and are not drop targets. **RTL:** the map is a picture of the hall, so it is never mirrored in Hebrew; only the panels, toolbars and text follow the reading direction.
- **Rotation (D-108, owner: "each hall looks different and I want the owners be able to make it look as similar as possible").** Long (`RECT`) tables and every venue item turn about their centre; round tables don't (it would make no visible difference): `[` on one says "Table 3 is round, so it doesn't rotate." and the panel shows no rotation controls. **Keyboard:** with a node focused, `[` turns it 15° left (counter-clockwise) and `]` 15° right, saved at once (`rotation` + `version`, like a move button) and announced politely ("Table 4 rotated to 90°."); the keys don't clash with the arrow-key moves and need no modifier. **Panel:** "Rotate left" (↺) and "Rotate right" (↻) buttons, named "Rotate Table 4 15° left/right", and an **Angle (°)** field (0–359, Enter or "Set angle" applies; anything else shows "Enter a whole number from 0 to 359." and saves nothing). An angle between steps (typed 50°) steps to the neighbouring multiple of 15 (60° right, 45° left). Snapping to 0/90/180/270 while typing was considered and left out: a typed angle is taken as meant. **The label stays upright:** the shape turns, the number, name and seats don't; they sit in an upright box inside the turned shape (with the proportions of its horizontal and vertical chords through the centre, shrunk until every corner is inside the shape on a diagonal), and are clipped to that box. **Hit area and bounding box:** the node itself is turned (a CSS transform), so pointer and focus ring follow the turned shape; the map's scroll extent and the print page's fit use the turned shape's axis-aligned bounding box. Position, grid snap and drag are unchanged: `posX`/`posY` stay the unrotated top-left corner and snap to the 20-unit grid, so a turn never moves the centre (a turned shape's visible edges can sit between grid lines). Quick turns build on the last angle asked for, not on a refetched plan, so pressing `]` six times always ends at 90°. **Resizing** venue items to match the hall needs nothing new: their panel's "Edit item…" dialog has numeric Width and Depth fields (10–5,000 units), reachable by keyboard; tables keep the capacity-based size (5-seat steps).
- **Needs attention** (`listSeatingAttention`, names joined client-side from the already loaded `getSeatingPlan` by `guestId`/`tableId`): "Dan Levi declined on 5 June but is still seated at Table 4." Actions: "Unseat" (`unassignSeat`, resolves it) or "Keep for now" (does nothing server-side; the text explains the flag clears automatically if Dan says yes again). There is no dismiss (API.md §B9). **An infant seated without family (D-111 amendment, owner 2026-12-21):** an infant whose table no longer holds an attending adult or child of its household (one was changed to an infant, moved to another household, deleted or erased, or declined) is listed with reason `INFANT_WITHOUT_FAMILY`: "Infant seated without family: Baby Cohen is at Table 4 · Terrace, but no one from The Cohens who is coming sits there." Its chip reads "Baby Cohen · infant, no seat, without family" with the warning mark. Actions: "Move to family's table" when an attending family member sits at another table with room (the one with most of the family, then the lowest number; aria-label "Move Baby Cohen to Table 2 · Garden, where their family sits"), "Unseat" and "Keep for now". The help line says the flag clears by itself once a family member who is coming sits at that table.
- **List view** (`?view=list`; the only view below 1024 px and the screen-reader-friendly view at any size): tables as sections with their guests; each guest has the "Seat at… / Move to… / Unseat" menu (editable from 768 px, view-only below, PRD §6).
- **Guests who can't be placed:** `SeatingGuest` includes attending or seated guests, plus the members without an answer of every household with an attending guest (D-100). In the unseated panel each household lists its unseated attending members as rows (a drag grip, the name, a "child" or "infant" badge) and, after them, its members still waiting for an answer as muted rows with a clock and a "Waiting for RSVP" badge: plain text, not draggable, no menu (SEAT-7). The heading counts only unseated attending guests. A household whose attending members are all seated still appears when someone is waiting, without seat actions. The "⋯" menu's "Seat … at…" section appears when a household has an unseated attending member and more than one listed member; its header says how many are waiting ("Seat The Levis (3 guests; 1 waiting for RSVP) at…") and it seats only the attending ones. Declined guests and households with no attending guest aren't listed. The footer says "Guests can be seated once they've said yes. Household members who haven't answered yet are shown greyed out."
- **Waiting for a seat (D-124, SEAT-36).** When a guest says yes after their family was seated, the server seats them at the family's table if it has a free seat (a plus-one: at the bringer's table); the page sees it at its next poll (10 s), like any change by someone else, and a focused table announces it ("… was updated by someone else."). Otherwise they stay unseated, and the Unseated panel lists them first, in a sunken group headed with a clock, "Waiting for a seat (2)", and the hint "Their family already has seats; they don't yet. Make room at the family's table, or use “Fill empty seats” in the AI seating assistant." The group holds the household cards whose family is seated (a non-infant member has a seat) and that still have an unseated attending member, each with "Family at Table 4 · Garden" under its count (the table with most of the family, then the lower number); the cards work as everywhere else (drag, menu, select). The other households follow in the usual list. The same rule also lists a household the couple seated only partly, which the hint's wording covers. Tables never go over capacity because of a late answer, so no capacity warning comes from it. An undo step whose table the server changed meanwhile stops with the usual message (SEAT-27).
- **Print** (SEAT-17, D-99; the printable half of SEAT-10): `/seating/print` renders the floor map in a print stylesheet: venue items, every table with its number as the large label and its name and capacity underneath, each table and item at its angle with upright labels (D-108), fitted to one landscape page; a second page lists the tables by number with their guests. Black on white, no colour-only meaning; not mirrored in Hebrew.
- **Undo, redo and resets (D-110, SEAT-25…27).** For editors, a toolbar above every view (canvas, floor map, list) holds **Back** and **Forward** (arrows that follow the reading direction; the accessible name includes the visible word and the step, "Back (undo: seat Dan Levi at Table 2)", WCAG 2.5.3; disabled with "nothing to undo") and a **Reset…** menu: "Reset all…", "Reset by tag…" and "Undo this session's changes…" (disabled while there is nothing to undo). Ctrl/Cmd+Z undoes, Ctrl/Cmd+Shift+Z and Ctrl+Y redo, except inside a text field or an open dialog. Every seating step on this page is a step: seat, unseat or move a guest, move or rotate a table or venue item (D-108), add, edit or delete a table, tables from a group and both resets; a new step clears Forward, and one step runs at a time. "Reset all…" asks "Unseat everyone" (tables stay) or "Unseat everyone and delete all tables", with the counts, and says venue items stay. "Reset by tag…" offers the tags held by seated guests with each count. "Undo this session's changes…" states the count and undoes them newest first. The result is announced in the live region; seats that couldn't be put back (the guest is gone, declined or was seated elsewhere meanwhile, the table is full, or a baby's family isn't at the table, D-111) are counted in a status banner. Undoing "Unseat" of a parent whose infants were unseated with them (D-111) seats the parent first, then the infants. A step the server refuses because a baby would sit without their family (`infant-without-family`) stops with its own alert ("a baby sits only at a table where someone from their household sits…") and is dropped like a conflict. If someone else changed the same table or guest, the step stops with an alert ("Couldn’t undo “Seat Dan Levi”: someone else changed the same table or guest meanwhile…"), is dropped from the history and the plan reloads. The history is lost on reload. It belongs to the wedding in this browser tab, not to the page: the seating page and the AI assistant page (§6.10a) share it, so an applied AI draft is one more step ("Back (undo: apply the AI draft)") when the couple goes back to the seating plan. It is dropped once neither page is open.
- **Relation colours (D-121, SEAT-34).** Owner: "for seating - I want colors for different relations. for example - if i click on brides friends all guests under this relation highlighted with color". Follow-up the same day (owner, verbatim): "option also to filter just by friends, and extend it by the side. why - I want to see in a glance where all the friends guests are seating so i can add or remove". Groups have **two levels**:
  - **Relation:** the guest's own relation type ("Army friends"; each of the couple's types is a group of its own), else their relation ("Friends"), else **"Not set"**.
  - **Side:** a relation split by side ("Bride · Friends", "Both sides · Friends"; a guest without a side is in "No side"). A guest's accessible name and tooltip always name both parts ("Dana Levi (Bride · Friends)"; "Friends" or "Bride" alone when one part is missing; "Not set" with neither).
  - **Dots.** Every guest row (unseated, waiting for RSVP, at a table, in the list) has an 8 px dot in its **relation's** colour before the name; "Not set" is a hollow ring. While the guest's relation is highlighted at either level, the dot's shape also marks the side: **circle** bride, **square** groom, **diamond** both sides, **ring** no side (the same marks as the legend's side chips), so the sides of one relation never differ by colour alone. The dot is decorative: the group's name is in the guest's accessible name. On the floor map, whose shapes are too small for dots, a table names its seated groups (with their sides) on hover, and (design part B) a caption under the map names them for the table that is pointed at, focused with Tab, or tapped, so keyboard and touch users see them too. The caption's line is reserved, so it never moves the page; it is hidden in print.
  - **Legend.** Under the view switch, "Relations" and one toggle chip per relation (dot, name, guest count) in a fixed order: the built-in relations (Family, Friends, Work, Other), the couple's own types, "Not set" last. Pressing a relation highlights its guests **on every side** ("Friends 6") and shows its **side chips right after it**, in a strip edged in the relation's colour ("Bride 3", "Both sides 3"; bride, groom, both, no side). Pressing a side chip **narrows** the highlight to that side; pressing another side adds it; unpicking the last picked side widens back to every side. Pressing the relation chip again turns that relation off, sides and all. Several relations can be on at once, each at its own level; **"Clear"** (shown while any is on) turns them all off. All chips are one toggle group: Tab reaches it, the arrow keys move between chips at both levels (into a relation's sides and out again), Space or Enter presses. A side chip's accessible name names its relation ("Bride 3 guests, Friends"), and its strip is a group named "Friends by side". The choice is kept in `?highlight=` as relation keys (`FRIENDS`) and side keys (`BRIDE.FRIENDS`), replace, not a history step, so a reload or a shared link keeps it across canvas, list and floor map; a D-121 link (side keys only) opens narrowed to those sides. Each change is announced politely: "Highlighting Friends: 6 guests. Its sides follow it in the legend." / "Highlighting Bride · Friends: 3 guests." / "Friends no longer highlighted." / "Highlight cleared." No legend and no dots when no guest has a side or relation yet.
  - **Highlight.** A highlighted guest's row gets a light tint and a ring in the relation's colour and a semibold name; every other guest's name steps back to the secondary text colour (not opacity, which would fail 1.4.3). A table with highlighted guests (at the active level: the whole relation, or only the picked sides) gets a ring outside its border in the colour of the relation with most highlighted guests there, and a "3 highlighted" badge (in the floor map's accessible name: "…, 3 highlighted guests"); the other tables step back (a lighter border, secondary text; the map keeps the 3:1 border on its controls). A drop target keeps its own border. Changes are instant (a frequent toggle; colours don't animate, DESIGN_TOKENS §6).
  - **Phone.** Below 768 px the label and "Clear" sit on one line and the chips (side chips included) get their own full-width row that scrolls sideways; the page itself never scrolls sideways.
  - **Colours** (DESIGN_TOKENS §1.6): fixed by relation, so they never shift as guests are added: Family, Friends, Work and Other always take hues 1–4, the couple's own types take 5–10 in id order (repeating past six; the text tells them apart), "Not set" the neutral. A relation's sides share its colour and differ by the dot's shape. A renamed type keeps its colour (keyed by id).
- **Polling:** every 10 s, paused during a drag and while a menu is open; a change by another user that affects the table under focus is announced politely ("Table 4 was updated by someone else").
- VIEWER and read-only: canvas without drag, menus, "Add table", venue setup, layout mode or "Renumber"; print stays available.

- *Design part B:* the summary ("12 of 40 attending guests seated · 16 / 40 seats") is the page header's description, and the page actions are in the header with **Add table** primary; the views are a segmented control; undo, redo and reset are quiet actions at the end of the views row. A table card shows its number in the display face, the name muted under it, a thin seat meter (static, so a keyboard move never animates it) and badges for the couple's table, highlights and Full.

### 6.10a AI seating suggestion (`/weddings/:wid/seating/suggest`; SEAT-18…23, SEAT-28, D-101…D-104, D-114, D-115, D-120)
Owner request (2026-12-21): "I want AI agent that suggest the first seating by all data he has from owners. then, they can change and work on his suggestion." After the first build the owner reported (D-114, 2026-12-21): "yes AI assistent work. but the design of the page - the UX/UI is terrible. as a user, its hard to understand how to use this page." The page is therefore a **guided three-step flow** in plain words, with the existing tokens and components (no new palette or fonts; visual polish comes later). The API calls, the polling, the error handling and every 409 message are unchanged.

**Entry point.** An **"AI seating assistant"** link in the seating toolbar, in every view and for every role (VIEWERs open it read-only). When `aiSuggestionsAvailable` is false it stays visible but disabled (`aria-disabled`, still focusable) with the reason next to it, "AI suggestions are off on this server." (owner, 2026-12-21: "the AI seating PR merged, but I dont see any option for AI assistent yet"). If the preferences can't be loaded, the entry falls back to a plain link to the page (the page shows the error). An empty-state link ("Let the AI suggest a first seating") is not built yet.

**Layout.** One column, at every width from 390 px. The page works at any width for owners and editors: it has no drag and drop, so the seating page's 768 px editing limit doesn't apply here.
- **Header:** the `<h1>`, one sentence, "The assistant drafts a seating plan from your guests, your tables and your wishes. **Nothing changes until you apply the draft.**", and "Back to seating".
- **Three numbered steps**, an `<ol>` of cards. The current step has `aria-current="step"`, the accent border and a filled number; a finished step shows a check mark (with "(done)" for screen readers); the others a plain outline. Each step's `<h2>` reads "Step N: …" to screen readers. The current step is 1 while step 1 is open and nothing is running, 3 while a draft waits for review or its result is shown, and 2 otherwise. The one primary action of the page, **"Create a seating draft"**, is visible without scrolling at 1440 × 900 and 390 × 844 on a first visit.

**Step 1, "Tell it what matters" (optional).** Closed by default. Closed, it shows one summary line: "Nothing yet. You can skip this step." or "2 rules · 1 table choice · other wishes written", with an **"Add or edit"** button (`aria-expanded`; "Show" for VIEWERs, "Close" when open). Open, under the line "Rules and table choices are always kept. Other wishes are tips the AI tries to follow.":
- **Together or apart** (rules, `getSeatingPreferences`; saved one by one): each rule reads as a sentence, "Keep **Dana Levi** and **Avi Cohen** apart", "Keep **the school friends** and **the Cohen family** together", with "Remove" (`deleteSeatingRule`). Empty: "None yet. For example: “Keep Dana and Avi apart” or “Keep the school friends together”." **"Add rule"** opens a dialog that reads as a sentence filled in from the top (redesigned as D-114's follow-up; owner, 2026-12-22: "this rule logic is complicated and nor readable"):
  1. **"Together or apart?"**: two large choices, **"Keep together"** ("For example, a couple, or best friends.") and **"Keep apart"** ("For example, exes, or relatives who don't get along.").
  2. **"Who"**: a search field over a list grouped under headings with their counts of matches, "Households (12)", "Tags and groups (4)", "Guests (60)" (the loaded `getSeatingPlan` guests, their households and `listTags`), names only, no "(guest)" suffixes. The list is part of the dialog, not a popover: it scrolls inside it at a fixed height (14rem), so it never spills past the dialog's edge, at 390 px and in RTL too. Typing filters it; Tab moves into it, the arrow keys through it, Enter picks. A pick shows as a chip with **"Change"**; it is announced ("Who: The Levi family") and focus moves to the chip. One pick per blank, as the API takes one subject per side ("One guest, one household or one tag.").
  3. **"With whom"** ("Away from whom" for Keep apart): the same picker, without the subject picked in "Who", so the same one can't be picked twice.
  4. The sentence it will add ("This adds: Keep The Levi family and Tamar Cohen together") and **"Add rule"**.

  No "(required)" markers: an empty blank says "Choose one from the list." when Add is pressed. Errors: `seating-rule-exists` → "These two already have a rule."; the server's `DUPLICATE_VALUE` → "Pick two different guests or groups."; 100 rules → "A plan can have at most 100 rules." A rule whose guest or group was deleted shows "(deleted)" in muted text and "Its guest or group was deleted, so this does nothing."
- **Table choices** (pins): "Seat **Grandma Rivka** at **Table 1 · Family**", "Seat **School friends** near **Dance floor**". Empty: "None yet. For example: “Seat Grandma Rivka at Table 1” or “Seat the kids near the dance floor”." "Add table choice" opens "Choose where someone sits", built the same way: **"Who"** (the same picker), **"Where"** (the same picker over "Tables (8)", by number and name, and "Near a venue item (2)"; "One table, or one venue item to sit near."), then the sentence preview and **"Add"**. One per guest or group (`seating-rule-exists` → "This guest or group already has a table choice. Remove the old one first.").
- **Other wishes**: the "Instructions for the AI" box (≤ 2,000 characters, counter), whose placeholder gives three examples ("Older guests away from the speakers. The kids' table near their parents. Work friends near the bar."). Saved with "Save instructions" only (no save on blur, so a half-typed text is never sent to the AI provider); while the text differs from the saved one: "Not saved yet. The next draft uses the saved text." **Privacy hint, the field's description, always visible (D-102):** "This text is sent to our AI provider, as written, to plan the seating. Don't include personal details such as health, phone numbers or addresses. Guest names from your list are never sent, but names you type here are." `stale-version` keeps a visible note, "Someone else changed the instructions. Their version is shown now.", and reloads the text.

**Step 2, "Create a draft".** The mode as radio cards (side by side from 768 px, three in a row from 1024 px), each with one plain sentence and when to use it (the "when" line from 600 px):
- **Fill empty seats** (`FILL_EMPTY`): "Keeps everyone already seated and seats the rest." "Best when you have already seated some guests."
- **Start over** (`START_OVER`): "Plans everyone from scratch. Your current seating is replaced only if you apply." "Best for a first plan, or to try a fresh layout."

- **Fix warnings** (`FIX_WARNINGS`, SEAT-23), shown only while the plan has a warning (a table over capacity, or a seat that needs attention): "Moves as few guests as it can so no table is over capacity, frees the seats of guests who declined and seats infants with their family." "Best when late replies left the plan with warnings." *(Author choice: the card is hidden, not disabled, on a plan without warnings, so the choice stays two cards for most couples; the default doesn't change.)*

The default is Fill empty seats when anyone is seated and Start over when no one is. One primary button, **"Create a seating draft"** (`createSeatingSuggestion`, 202), with "Up to 10 drafts a day."
- **Running:** an indeterminate progress bar, "Creating your draft…" (polite), "This can take up to about a minute, or longer with a local AI model. You can keep working on this page meanwhile.", the elapsed time and **Cancel** (`discardSeatingSuggestion`). Polls `getSeatingSuggestion` every 2 s (3 s after 30 s); after 2 minutes "This is taking longer than usual." `suggestion-in-progress` opens the running one (`suggestionId`). A 429 uses `Retry-After`: "You've asked for 10 suggestions today. You can ask again in about 12 minutes." (the API returns no remaining count; W6 is an in-memory token bucket). `ai-suggestions-unavailable` racing → "AI suggestions are turned off on this server."
- **Failed:** a plain message per `errorCode` (PROBLEM_TYPES §6a) above the mode cards: `NO_TABLES` "Add your tables first." (link to the venue setup); `NOTHING_TO_SEAT` "Everyone attending already has a seat."; `NOTHING_TO_FIX` "The seating plan has no warnings to fix."; `AI_REFUSED`, `AI_INCOMPLETE`, `AI_INVALID_OUTPUT` "The AI couldn't produce a plan this time. Try again, or simplify the instructions."; `AI_UNAVAILABLE`, `TIMED_OUT` "The AI service didn't answer. Try again in a few minutes."; anything else "Something went wrong on our side. Try again later." The retry button names its mode, "Try “Start over” again" (a new suggestion, counts toward W6); `NO_TABLES`, `NOTHING_TO_SEAT` and `NOTHING_TO_FIX` offer none (they would fail the same way).
- **AI off** (`aiSuggestionsAvailable` false): instead of the cards, "AI drafts are turned off on this server. You can still add rules and table choices in step 1. They are saved and used once AI drafts are turned on." and one line for whoever runs the server: "To turn them on, whoever runs the server sets `WF_SEATING_AI_PROVIDER` to `claude` (with an API key) or `ollama` (a local model)." (D-113).
- **VIEWER:** "Only owners and editors can create a draft."
- While step 3 shows a draft or a result, step 2 shrinks to one line ("Your draft is ready below. You can also create a different one; this one stays in the history." / "The draft was applied. You can create a new one whenever you like.") with **"Create another draft"**, which opens the cards again.

**Step 3, "Review and apply".** Before a draft exists: "Your draft will show up here, table by table, before anything changes." With a READY draft:
- **Summary first:** "Seats 58 of 60 guests" (the attending guests the draft leaves seated, of all attending), then "“Fill empty seats” · 45 newly seated · 12 moves · 2 couldn't be placed". For Start over, "N guests who are seated now have no seat in this draft." when it leaves someone out. If `planChanged` is true, a warning above it: Fill empty seats — "The seating changed since this was made. Applying keeps your changes and seats the rest where it still fits."; Start over — "The seating changed since this was made. Suggest again to include your changes." with "Create a new draft" and Apply disabled (`aria-disabled`).
- **Couldn't be placed (N)**, when any, grouped by plain reason: `NO_ROOM` "No table had room", `RULE_CONFLICT` "Seating them would break one of your rules", `NOT_PLACEABLE` "The AI couldn't find a place", `TABLE_GONE` "Their table was deleted" (also a table the draft would add that no longer fits because the hall's table limit was lowered between the draft and the apply: apply re-checks the limit under the plan lock, PR #110 review; the text stays "deleted" because the table never came to be), `HALL_FULL` "The hall is full: raise its table limit or table sizes" (D-118: no room once the plan has as many tables as the hall's limit), with the AI's note per guest when there is one.
- **The tables in this draft:** a key ("+ new" Newly seated; "from Table 4" Moved from another table; a plain outline Already sits here), then the tables as read-only cards in number order in the seating page's `TableCard` style (number as the large label, name, "7 / 8", shape's corners, warning border when over capacity): under the number, in muted regular text, "Named Cohen & Levi", the name the table **will have after the apply** (D-120: the server's `tableNames`, the D-97 rule applied to the draft's seats; a name the couple typed stays as typed; a table named by its number shows no name line), never its current name; an added rectangular table says "A rectangular table" and the floor map draws it as a rectangle (D-120 c); an added table shows its final size ("5 / 5": sized to fit in steps of 5, D-120); every guest the draft leaves there, new and moved guests with a dashed accent outline and the "+ new" / "from Table 4" text (not colour alone), "+3 new" on the card, and the AI's note per table. From 1024 px, "Show on the floor map" opens the draft's floor map above the cards.
- **Notes:** "From the AI:" with the summary (shown as written, `dir="auto"`; the AI writes English), and "The rule checker changed 5 seats so that every rule is kept." (`repaired`).
- **A sticky action bar** at the bottom of the viewport while the draft is on screen: "Applying puts these seats on your seating plan. You can still move anyone afterwards." (from 600 px), **Discard** and the primary **"Apply draft"**. The page adds bottom scroll padding meanwhile, so the bar never covers the focused element (2.4.11, DESIGN_TOKENS §7). Start over asks first: "Replace the current seating?" / "This replaces the current seats of 42 guests. Seats that need attention stay."
- **After apply** (`applySeatingSuggestion`) the draft is replaced by a success panel (`role="status"`, focus on its heading): "✓ Seating applied", "38 guests seated." (plus "N guests have no seat now." for Start over, and "4 couldn't be seated because the plan changed." with the skipped guests and their reasons for Fill empty seats), "You can move anyone on the seating plan." and the primary **"Go to the seating plan"**. The same text goes to the polite live region and every seating query is refetched. Staying on the page keeps the skipped list readable and avoids the route change's own announcement replacing the result. A reloaded applied draft says "This draft was applied on <time>." with the same button.
- `suggestion-outdated` keeps the draft with the Start over banner; `suggestion-not-ready` says "This suggestion was already applied or discarded." and refetches; a suggestion that no longer exists (404) says "This draft no longer exists. Someone else may have discarded it." Guest names always come from the loaded `getSeatingPlan`, never from the suggestion (D-102).

**History.** A closed disclosure at the bottom, "History (N)" (`listSeatingSuggestions`, latest 10): mode, status and time per run, with "Open" for every run not applied (a past READY draft can be reopened and applied; D-103's checks apply as usual).

**Accessibility.** Headings in order (h1 page, h2 steps and History, h3 parts, h4 table cards). `aria-current="step"` on the current step. Focus moves to a step's heading when the flow moves there (a draft becomes ready → step 3; a run starts, fails, is cancelled or the draft is discarded → step 2), except while the user is typing in a field, is in a dialog or is working in step 1, and never on the load of a reloaded or linked suggestion. Live regions: run started, ready ("Your draft is ready. Review it in step 3."), failed (assertive), cancelled, discarded, applied. A run's end is announced only for the run that was running: opening a past draft during a run says nothing. The mode choice and "Keep together / Keep apart" are radio groups with descriptions; each picker is a labelled group with a search field and a listbox with sections and headings (React Aria `Autocomplete`, `ListBoxSection`, `Header`); the disclosures use `aria-expanded`/`aria-controls`. Hebrew strings follow D-88 parity, with logical properties and RTL tested at 390 and 1440 px; axe runs on every state in English and Hebrew in the e2e suite.

**Table changes in the draft (D-115, SEAT-28; as built).** Owner: "another note - the AI assistant can add/remove tabels." and "Every added/removed table shows in the review; nothing happens until you apply. Undo-able." Everything is in **step 3**:
- **Summary:** the line adds the table changes, "“Start over” · 16 newly seated · 0 moves · adds 1 table · removes 1 table · enlarges 1 table", and seats at an added table count like any other ("Seats 18 of 18 guests" for a plan with no table at all whose draft puts everyone at four new tables: the owner's report "it didnt created anything" was this case). The action bar's sentence becomes "Applying adds and removes these tables and puts these seats on your seating plan. You can undo it afterwards." when there are any.
- **The tables in this draft:** the key gains "New" ("A table the draft adds"), "Table 5" struck through ("Will be removed (it's empty)") and "10 → 12 seats" ("Gets more seats"), each only when the draft has one. Added tables are cards among the others in number order, with a dashed accent outline, a "New" text badge, their guests and the AI's note; their accessible name is "Table 12 · Cohen & Levi, new table" (the `name` is automatic, D-97). A raised table shows "10 → 12 seats" with the reason under it: `FRIENDS_TABLE` "More seats for a friends table", `HOUSEHOLD_TOGETHER` "More seats so a family can sit together". Removed tables are listed apart under "The table this draft removes", struck through and muted, "Will be removed", "Nobody sits here in this draft, so it is removed.", with the accessible name "Table 5, will be removed". Text and badges carry the meaning, not colour alone.
- **Floor map:** the draft's map draws the added tables at the draft's positions and keeps the removed ones; each changed table carries a text mark ("New", "Removed", "10 → 12") and an outline (dashed accent, dashed muted and struck through, accent), and its accessible name adds the mark ("Table 4, 4 of 10 seats taken (New)").
- **Apply:** when there are table changes, the confirm (both modes; titled "Apply the draft with its table changes?" for Fill empty seats) lists them: "Adds 1 table: Table 4.", "Removes 1 empty table: Table 3.", "Gives more seats to Table 2 (6 → 8).", then "You can undo it afterwards."
- **After apply:** the success panel adds "1 table added. 1 table removed. 1 table enlarged." (numbers from the result: a number taken meanwhile is replaced by the next free one, and a cell taken meanwhile by the next free cell). With Fill empty seats and `planChanged`, a skipped raise or removal isn't an error; the panel says what was done.
- **Undo:** **"Undo this apply"** on the success panel ("Puts the seating and the tables back as they were. You can also undo it with Back on the seating plan."). The apply is recorded as one step of the D-110 history ("apply the AI draft"), built from the result's `seatChanges`, `addedTables` (with positions), `removedTables` and `capacityChanges` (with the raised table's new `version`). Undo unseats the seats the apply wrote (infants first, D-111), deletes the tables it added (only while empty), re-creates the removed tables and gives back the seats it replaced (`restoreSeating`), and lowers each raised capacity to `from`. Redo does the reverse. The button shows while the apply is still the latest step of the history; the result is announced ("The apply was undone. The seating and the tables are back as they were.", with the count of seats that couldn't be put back). A conflict follows D-110: "Couldn't undo the apply: someone else changed the same table or guest meanwhile. The plan was reloaded.", the step is dropped.
- **Accessibility:** the summary and marks are text; Hebrew strings follow D-88 parity (drafts, proofread later); the e2e suite runs a draft that adds, removes and enlarges tables through review, confirm, apply and undo, with axe on each state.

**Fix warnings in the review (SEAT-23; as built).** Everything else in step 3 stays as above; for a `FIX_WARNINGS` draft:
- **Summary:** "Fixes 2 of 2 warnings", then "“Fix warnings” · 2 moves · frees 1 seat" (with the D-115 table changes when any).
- **Warnings on the plan (N)** (`warnings`), one line each with its state as text first: "✓ Fixed: Table 3 has 9 guests for 8 seats", "✓ Fixed: Dana Levi isn't coming but still has a seat at Table 2", "! Not fixed: Baby Noa sits at Table 5 without their family"; "a deleted table" for a table gone since. When any is not fixed: "A warning this draft doesn't fix stays on the seating plan for you to handle."
- **The changes (N)** (`moves`), one line per guest: "Ruth Levi: Table 1 → Table 2" or "Eli Mor: No seat (was at Table 2)", the reason under it ("Off a table that was over capacity", "To sit with their family", "Isn't coming, so the seat is freed") and the AI's note when it gave one. The table cards show the moved guests with "from Table 1" as usual; a raised table shows "8 → 9 seats" with "More seats, so nobody has to move" (`OVER_CAPACITY`).
- **Changed plan:** like Start over, the banner "The seating changed since this was made. Suggest again to include your changes." with "Create a new draft", and Apply disabled; `suggestion-outdated` does the same.
- **Apply** always asks first, "Apply these fixes?": "Moves 2 guests to other tables.", "Frees the seat of 1 guest who isn't coming.", the table sentences when any, and "You can undo it afterwards."
- **After apply:** "2 guests moved. 1 seat freed." (and "1 guest keeps their seat because the move no longer fits." with the list under "Kept their seats:"). **Undo** puts the guests back where there is room: "Moves the guests back where there's room. It doesn't put a table back over capacity or give a seat back to a guest who isn't coming." (restoreSeating's `TABLE_FULL` and `NOT_ATTENDING`); after it, "N seats weren't put back: the table would be over capacity again, or the guest isn't coming."
- **Accessibility:** two `<h3>` sections (warnings, changes) labelled by their headings; "Fixed"/"Not fixed" are words, not colour alone; names in `<bdi>`; the e2e suite runs a fix through review, confirm, apply and undo with axe on each state.

**Readable notes.** The AI's notes, the per-guest notes of "Couldn't be placed" and its summary name people, households and tables (D-102 aliases never reach the couple): the server turns the AI's aliases into the guest's name, the household's name and the table's number for this response only; nothing in the prompt changes.

### 6.11 Settings: details, meal options, tags (`/weddings/:wid/settings`)
- **Details:** the create form's fields, edited with `updateWedding` (merge patch with `version`). Changing `eventDate`, `timeZone` or `rsvpDeadline` shows an inline note: "Guests' deadline and the archive date will follow the new values." The fields include "Your contact email" (slice 7.9, D-85; optional, also on create step 2 "Details for guests"): an `email` input, `dir="ltr"`, with the help text "Optional. When guests reply to their invitation or RSVP confirmation email, the reply comes to this address. It isn't shown on the guests' RSVP page." Client-side check `INVALID_EMAIL` with the server's rule; emptying it clears it (`null`).
- **Meal options:** an ordered list (`sortOrder`), add (≤ 20 active), rename, reorder (up/down buttons; drag is an enhancement), "Retire" (not delete): "Guests who chose it keep their choice; it won't be offered any more." Retired options are listed under "Retired" with their counts from the dashboard. `name-taken` → field error.
- **Tags:** list with `guestCount`, rename, delete ("Removes the tag from 23 guests"). `name-taken` → field error.
- **Relations (D-116):** a "Relations" tab listing the built-in relations (Family, Friends, Work, Other; not editable) and the couple's own relation types (≤ 50, each with a category and `guestCount`): add, rename, delete ("Its 12 guests keep the relation Friends."). `name-taken` and reserved names (a built-in label) → field error.
- VIEWER: all read-only.

### 6.12 Members and co-owner invites (`/weddings/:wid/settings/members`, ASCII wireframe)
```
┌ Settings › Members ─────────────────────────────────────────────────────┐
│ Members                                                                 │
│  Dana Cohen   dana@example.com   Owner (you)               [Leave…]     │
│  Alex Levi    alex@example.com   Owner         [Role ▾]   [Remove…]     │
│  Sam Peretz   sam@example.com    Viewer        [Role ▾]   [Remove…]     │
│                                                                         │
│ Invite someone                         (owners only)                    │
│  Email [partner@example.com ]  Role (•) Owner ( ) Editor  [Send invite]  │
│  "They must sign in with this exact email address. Invites expire       │
│   after 7 days."                                                        │
│                                                                         │
│ Pending invites                                                         │
│  jo@example.com   Editor   expires 23 Dec   [Revoke]                    │
│  max@example.com  Owner    expired          [Invite again]              │
└─────────────────────────────────────────────────────────────────────────┘
```
- Roles explained in a disclosure: Owner (everything, incl. members, cancel, delete), Editor (all guest, invitation and seating work; export), Viewer (read-only; no export).
- Invite: `createMemberInvite`. 400 `ALREADY_MEMBER` → "alex@example.com is already a member." 409 `invite-pending` → refetch, "An invite to this address is already pending." 429 (W1) → "You've sent many invites today. Try again tomorrow." The success toast says "Invite sent to jo@example.com" (the email is the user's own input, shown once, not persisted).
- "Invite again" on an expired invite = a new `createMemberInvite` (the API revokes any open one).
- Role change (`updateMemberRole` with `version`) and remove: 409 `last-owner` → "Alex is the only owner. Make someone else an owner first."
- **Leave** (`removeMember` with my own id): confirmation; on success → `/weddings` with a toast. Last owner of a `PLANNING`/`COMPLETED` wedding: the button is shown but explains "You're the only owner. Make someone else an owner, or delete the wedding." On a read-only wedding the last owner may leave (D-47) after a stronger warning: "Nobody will be able to manage this wedding afterwards. It stays read-only until it is deleted with its workspace or anonymized."
- EDITOR/VIEWER: members list (names, emails, roles; THREAT_MODEL §8.2 allows co-members) and "Leave"; no invites section.

### 6.13 Cancel and delete wedding (`/weddings/:wid/settings/danger`, OWNER)
Two clearly separated cards; flow in §10.8.
- **Cancel wedding** (only while `PLANNING`): explains the consequences (irreversible, D-23; all invitation links stop working; pending co-owner invites are revoked; the wedding becomes read-only; guest data is anonymized 12 months later). Requires ticking "I understand this can't be undone" before the button enables. Sends `version`.
- **Delete wedding** (every status): explains that all guests, answers, seating and invitations are permanently deleted and queued emails are cancelled; the audit trail is kept (D-20). Typed confirmation: "Type the wedding name, **Dana & Alex**, to confirm" with a copy button (ACCESSIBILITY_AND_I18N §2.5); the button stays enabled and the server's `CONFIRMATION_MISMATCH` is mapped to the field too, but the client compares first (trimmed, case-sensitive, same rule as the API).

### 6.14 Account and account deletion (`/account`, `/account/delete`) — [wireframe](wireframes/account-deletion.svg)
- `/account`: display name and email (read-only, "Managed by your sign-in provider" with a link to the Keycloak account console), language, theme, "Delete account…".
- `/account/delete` renders `getAccountDeletionPreview` in four groups:
  1. **Blockers** (`blockers`, D-39): "You're the only owner of **Sam & Kim** (in someone else's workspace). Make another member an owner or leave it first." Link → that wedding's members page. While any blocker exists, the delete button is `aria-disabled` and the confirmation section says "Resolve the items above to continue."
  2. **Will move to your co-owner** (`transfers`): "**Dana & Alex** will move to Alex Levi's workspace. Alex keeps full access." (`toMemberDisplayName` null → "to the other owner").
  3. **Will be permanently deleted** (`deletions`): "**Our wedding** · 180 guests in 62 households". Each with "Export guests first" when the user's role on it allows the export (EDITOR+, D-42).
  4. **You'll be removed from** (`membershipsRemoved`): "**Sam & Kim** (Editor)". When `leavesWithoutOwner`: "You're its last owner. It's read-only and will have no owner after you leave." (D-47)
- **Confirm:** type `DELETE` (a fixed English word required by the API; the instruction is translated and the word is shown in code style with a copy button). The request carries the preview's `previewHash`.
- Outcomes: 204 → the session is gone → `/signed-out?reason=deleted` "Your account was deleted." 409 `stale-version`/`PREVIEW_CHANGED` → refetch the preview, show "Something changed since you opened this page. Please review again." and clear the typed confirmation. 409 `last-owner` → refetch, the blocker is shown.

### 6.15 Public RSVP page (`/rsvp#<token>`) — [wireframe](wireframes/rsvp-mobile.svg)
- **Shell:** no portal chrome. Header: couple names (`partner1Name` & `partner2Name`), language toggle (RSVP-10). Footer: privacy notice link (PRV-6, a dialog with static text naming the couple as controller and the ~8-week backup retention, D-31) and "Questions? Please contact Dana & Alex." (the couple names; the same text on every state of the page, 3.2.6). It doesn't say "reply to your email", because guests who got the link through Copy link have no email to reply to.
- **Event block:** display name, date and time in the wedding's zone with the zone named (ACCESSIBILITY_AND_I18N §4.4), venue name and address (plain text; a "Copy address" button; no map embed: no third-party origins, API.md §A12), the couple's `invitationMessage` as escaped plain text with line breaks.
- **Deadline:** "Please answer by Friday, 30 April 2027." When `closed`: "Answers closed on 30 April 2027. Contact the couple to make changes." and the form renders as a read-only summary.
- **Form** (`householdName` as the heading, e.g. "For The Levi family"): one card per member (`members`, `PLUS_ONE` members listed under "Your guests"):
  - "Will Ruth attend?" Yes / No (large radio buttons).
  - If yes: meal, **optional** (D-91; radio group from `mealOptions`; ≤ 5 options, else a select with "No preference") and dietary notes (optional, 500 chars, "Please don't include medical details", PRV-1).
  - **Plus-ones** (only when `plusOneAllowance > 0`): "You can bring up to 1 guest." → "Add a guest" (first name required, last name, age group, then the same attending/meal/notes). Removing one: "Remove". The counter disables "Add" at the allowance with the reason.
- **Submit:** one primary button "Send answers" (sticky at the bottom on mobile, not covering focused fields: 2.4.11). Validation is client-side first (an answer for every member; meal only when attending), then `submitPublicRsvp` with `rsvpVersion`.
- **Confirmation** (replaces the form, focus to its heading): "Thank you, your answers are saved." + a summary per member + "You can change your answers until 30 April 2027 using the same link." + "Keep your invitation email: the link in it is how you come back." Then "Change answers" (re-opens the form with the saved state). If the save response has `confirmationEmailSent: true` ([G-7](../api/API.md#b10-ux-gap-additions-g-1g-8)), the page adds "We'll email you a summary." (not "We've emailed you": the summary is coalesced and sent within minutes, D-18); with `false` it doesn't mention email.
- **Errors:** 404 `invalid-invitation` → the generic invalid-link page (§6.17), identical for every cause (RSVP-7); 409 `stale-rsvp` → §10.4; 409 `rsvp-closed` → switch to the closed summary; 429 → "Too many attempts. Please wait a minute and try again." with the `Retry-After` countdown; 400 → field errors.
- **Personal link (D-106, `scope = PERSONAL`):** the heading is "For Dana Levi"; the form has one card (the person) plus "Your guests" for the plus-ones they bring, up to their own allowance ("You can bring up to 1 guest"). No other family member is named or shown (PQ-106: "Only themselves (Recommended)"). The confirmation and the confirmation email are about the person only.
- **Household link with own allowances (D-106):** "You can bring up to N guests" counts the household's pool plus every member's own allowance, listed below it ("Ruth: 1 guest", "Anyone in the household: 1 guest"). A new guest asks "Whose guest is this?" (the members with room left, then "The household's"), defaulting to the first with room; a saved guest shows "Ruth's guest" and keeps its bringer. "Add a guest" is disabled once no bringer has room.
- **Language:** `RsvpPage.wedding.locale` by default; the toggle is remembered on this device (`localStorage`, no PII).
- **Mobile-first:** single column at 360 px, 44 px targets, `font.size.lg` body, no horizontal scroll at 320 px; works without the portal's JavaScript chunks. **Bundle (D-63):** `/rsvp` is a separate Vite entry without React Router or TanStack Query, budget **~120 kB gzipped JavaScript**; a route chunk alone can't meet it, because React + React Router + TanStack Query + the React Aria primitives the page needs already weigh ~134 kB gzipped (PR #24 review). Built in the RSVP slice.

### 6.16 Co-owner invite acceptance (`/invite#<token>`)
Flow in §10.6. Screens:
- **Signed out:** "You've been invited to help plan a wedding on WeddingFlow. Sign in or create an account **with the email address the invite was sent to**." Buttons: Sign in / Create account. (No wedding name: there is no unauthenticated invite lookup, and the generic-response rule of D-26 means we can't reveal it.)
- **Accepting:** "Joining…" (one `acceptMemberInvite` call).
- **Success:** → the wedding's dashboard, toast "You're now an Owner of Dana & Alex." (wedding name from the following `getWedding`).
- **Invalid** (404 `invalid-invite`, every cause identical): "This invite can't be used with this account. You're signed in as **x@example.com**. Invites work only for the address they were sent to, after it's verified, and only once within 7 days. Ask the person who invited you to send a new one." Actions: "Sign out and use another account", "Go to my weddings". (The email shown is the user's own, from `getMe`.)
- **New tab after email verification** (no stored token): "Open your invite link again from the email to finish joining." (API.md §B2 step 5)
- 429 (U2): "Too many attempts. Try again in a few minutes."

### 6.17 Generic invalid link page (public)
Shown for every `invalid-invitation` cause: "This link isn't valid. It may have been replaced by a newer link, or the event may have passed. Please ask the couple for a new link." No wedding name (we don't know which one, and must not reveal it), no retry button (a retry won't change the answer and charges bucket P2), no `traceId` shown (nothing for a guest to report, and it differs per request).

---

## 7. Form validation and error display
**Rules:**
1. **Client-side first** for what the client can know: required fields, lengths (the DTO limits of API.md §B3–§B9), email/phone formats, deadline ≤ event date, plus-one count. Same messages as the server's, so there's one wording per rule.
2. **Server errors map by `code`, never by `title`/`detail`** (PROBLEM_TYPES §1; texts in the SPA catalog, ACCESSIBILITY_AND_I18N §4.1). `errors[].pointer` maps to the field (`/guests/2/email` → the third member's email field); pointers that match no visible field go to the form's error summary.
3. **Where errors appear:** field errors inline + error summary (forms); action errors next to the action or as an error toast (lists, menus); page errors as the error panel (§4).
4. **Unknown codes** fall back by status: 400 "Some information isn't valid. Check the highlighted fields.", 409 "This couldn't be saved because something changed. Refresh and try again.", 5xx "Something went wrong on our side." + `traceId`.
5. **Keep user input** on every error; never clear a form because a request failed.

**Treatment of every Problem type:**

| Problem `type` (code) | Status | UI treatment |
|---|---|---|
| `validation-failed` | 400 | Field errors from `errors[]`; summary at the top. Special codes: `CONFIRMATION_MISMATCH` → error on the typed-confirmation field; `ALREADY_MEMBER` → invite email field; `CSV_ENCODING` / `CSV_HEADER` / `CSV_TOO_MANY_ROWS` → upload step messages (§6.7); `VERSION_REQUIRED`, `IDEMPOTENCY_KEY_REQUIRED` → programming errors: generic error toast + console/telemetry log, never shown as a field error |
| `unauthenticated` | 401 | §8.3 |
| `forbidden` (`ROLE`) | 403 | Toast "You don't have permission to do that.", refetch `getWedding` (the role may have changed) and re-render. A whole page → "You don't have access to this page." |
| `forbidden` (`CSRF`) | 403 | Silent: refetch `getMe` once, retry once (API.md, PROBLEM_TYPES); if it fails again → treat as session expiry (§8.3) |
| `not-found` | 404 | Detail page → the not-found page. An item inside a list (deleted by someone else meanwhile) → toast "That item no longer exists." + refetch the list |
| `invalid-invitation` | 404 | Generic invalid-link page (§6.17) |
| `invalid-invite` | 404 | Invite invalid screen (§6.16) |
| `method-not-allowed`, `not-acceptable`, `unsupported-media-type` | 405/406/415 | Bugs: generic error toast with `traceId`; logged |
| `payload-too-large` | 413 | "The file is larger than {maxBytes, number} bytes" (formatted as MB) on the upload; for JSON (shouldn't happen) generic |
| `stale-version` | 409 | §8.1 (forms), §6.5 (`staleIds` on move), §6.14 (`PREVIEW_CHANGED`), §6.7 (import batch: refetch and show its current status), seating `assignSeat` (the guest's household changed twice during the request, API.md §B9): snap back, "Ruth's household just changed. Try again.", refetch plan |
| `wedding-archived` | 409 | Switch to read-only (§5.2), using `weddingStatus` for the banner text |
| `wedding-not-planning` | 409 | Refetch the wedding; invitations: "The wedding has taken place, so links no longer work."; cancel: "Only a wedding in planning can be cancelled." |
| `stale-rsvp` | 409 | §10.4 |
| `rsvp-closed` | 409 | RSVP page closed summary, with `deadline` |
| `capacity-exceeded` | 409 | Seating: snap back, "Table 4 is full (10 of 10)." from `capacity`/`seatsTaken`, refetch plan. Guest editor (infant "needs a seat" at a full table): field error "Table 4 is full; unseat or move this guest first." |
| `capacity-below-assigned` | 409 | Capacity field error with `seatsTaken` |
| `guest-already-seated` | 409 | Snap back, "Ruth is already seated (someone else just seated her).", refetch plan |
| `guest-not-attending` | 409 | Snap back, "Ruth is no longer attending.", refetch plan |
| `seat-changed` | 409 | Snap back, "Ruth's seat was changed by someone else.", refetch plan |
| `last-owner` | 409 | Explain with `weddingName`; link to that wedding's members page (§6.12, §6.14) |
| `import-not-committable` | 409 | "This import has expired or was cancelled." + "Upload again" (§6.7) |
| `name-taken` | 409 | Field error on the field named by `field`: "A table called 'Family' already exists." |
| `invite-pending` | 409 | Refetch invites; message (§6.12) |
| `invitation-revoked` | 409 | Copy link on a revoked invitation: "This link was revoked." + "Regenerate link" |
| `conflict` (`ALLOWANCE_BELOW_PLUS_ONES`, `ANONYMIZED`) | 409 | Allowance field error (§6.6); `ANONYMIZED` → "This guest's data was erased; it can only be deleted." and re-render read-only; other → generic 409 text |
| `idempotency-key-reused` | 422 | Client bug: generic error toast with `traceId`; discard the stored key so the next click uses a new one |
| `rate-limited` | 429 | Disable the action until `Retry-After` passes, with the remaining time; the SPA retries once automatically only for background reads (polling); for user actions it says "Too many requests. Try again in 30 s." Specific texts for W1–W5 and P-buckets in §6 |
| `internal-error` | 500 | Error toast or panel: "Something went wrong on our side. Reference: 4bf9…" (`traceId`), "Try again" |
| `temporarily-unavailable` | 503 | §8.2 |
| Network error / no response | — | "Can't reach WeddingFlow. Check your connection." Reads retry automatically with backoff (TanStack Query default, 3 attempts); writes are not auto-retried except the idempotent ones (§8.2) |

---

## 8. Concurrency, retries and session

### 8.1 Optimistic concurrency: 409 `stale-version`
Applies to every versioned form: wedding details, meal option, member role, household, guest, tag, table (API.md §A5). Never auto-retried.

1. The form keeps three snapshots: **base** (the record as loaded), **mine** (the form values), and on conflict **theirs** (refetched).
2. On 409: refetch the record. For each field:
   - changed only by me → keep my value;
   - changed only by them → take theirs (silently);
   - changed by both to different values → mark the field **conflicted**.
3. The form shows a banner (`role="alert"`): "Someone else changed this household while you were editing." (The API doesn't say who; the name isn't needed, so no gap is raised.) Conflicted fields show "Their value: Cohen family" with "Use theirs" / "Keep mine" buttons.
4. The form's base becomes **theirs** and its `version` becomes the refetched one; the user reviews and presses Save again. If nothing conflicted, the banner says "We merged their changes with yours. Review and save."
5. Deletion by the other user (refetch → 404): "This household was deleted by someone else." with "Copy my changes" and "Back to guests".

Lists don't need merging: they refetch. Bulk move uses `staleIds` (§6.5). The RSVP page has its own variant (§10.4). Seating has no versions on assignments; its conflicts are the specific 409s of §7.

### 8.2 503 `temporarily-unavailable` (D-36)
- The SPA's mutation layer retries **once** after `Retry-After` (1 s) for ordinary writes; during the wait the button keeps its "Saving…" state (no extra message under 2 s).
- The two `Idempotency-Key` endpoints (send, import commit) retry with the same key **up to 3 times** on network errors and 503 (API.md §A7), with the text "Still working… (attempt 2 of 3)".
- `PUT /public/rsvp` retries once (safe: `rsvpVersion` makes a duplicate a `stale-rsvp`, which reloads the saved answers).
- If the retry fails too: an error toast "The server is busy. Your change wasn't saved." with "Try again" (a new user action; for the idempotent endpoints still the same key, §10.3). Input is kept.
- Reads (GET) use TanStack Query's retries; a 503 on a page load shows the error panel only after they're exhausted.

### 8.3 Session expiry (24 h idle, 7 d absolute, back-channel logout; D-24)
- Detected reactively by 401 `unauthenticated` from any API call (the session's remaining time isn't exposed and isn't needed: an idle limit above 20 h is exempt from 2.2.1).
- **Background read (polling, page load) → 401:** store the current path in `sessionStorage` (`wf.returnTo`, a path without query values that could hold PII) and navigate top-level to `/oauth2/authorization/keycloak`. After sign-in, `/app` restores the path (API.md §A14).
- **User write → 401, or any 401 while a form is dirty:** don't navigate away. Show a modal: "Your session has ended. Sign in again to continue. Your unsaved changes on this page can't be kept after signing in." Actions: "Copy my changes" (copies the form's values as plain text to the clipboard) and "Sign in again" (as above). Drafts are deliberately **not** stored in browser storage: they contain guest PII (§12; open question UX-Q2, decided as D-53).
- Keycloak SSO usually signs the user straight back in without a password prompt within its own session (aligned lifetimes, D-24), so the round trip is a couple of redirects.
- **Sign-out in another tab:** the next poll gets 401 → the same handling. A `storage` event (`wf.signedOut` timestamp written on logout) makes other open tabs show the signed-out state immediately instead of at the next poll.

### 8.4 Freshness between partners (A-11)
- Polling intervals in §4. After any successful write, the affected queries are invalidated at once, so the writer sees their result immediately and the partner within one interval.
- A small "Updated 12 s ago · Refresh" indicator on list pages; pressing Refresh refetches and announces "Updated".
- **A-11 validation (Phase 5 asked):** the UX works with 10–15 s polling and no push: conflicts are caught by `version` (§8.1) and seating's lock-protected 409s; the remaining gap is that a partner's edit is invisible for up to 15 s, which matters only on seating, where a rejected drop explains itself. **Recommendation: confirm A-11** (no WebSockets/SSE in the MVP).

---

## 9. Notifications and toasts
In-app notifications (NTF-4) are deferred; the MVP has toasts, banners and inline status only.

| Kind | When | Region / role | Duration | Example |
|---|---|---|---|---|
| Success toast | A user action finished | polite (`role="status"`) | 6 s, paused on hover/focus | "Household saved." · "Invite sent to jo@example.com." |
| Info toast | Something changed that the user should know | polite | 8 s | "Your role on this wedding is now Viewer." |
| Error toast | An action failed and the user can retry | assertive (`role="alert"`) | Until dismissed | "The server is busy. Your change wasn't saved. [Try again]" |
| Banner | A persistent state of the page | `role="status"` on first show | Persistent | Read-only wedding (§5.2); "Wedding has taken place" (§6.9); merged conflict (§8.1) |
| Inline status | The result belongs to one control | polite region of the control | Until the next change | "Saved · 14:02" next to a form's Save button; "Copied" next to Copy link |

Rules:
- At most 3 toasts visible, newest at the end of the stack (bottom-end corner; mirrors in RTL); duplicates within 5 s are merged ("… (×3)").
- Toasts never contain tokens or links to guests' RSVP pages, and avoid guest names where a count works ("3 guests moved"). Names the user typed themselves in this action may appear (they're already on screen).
- No toast for background polling results.
- Undo is not offered: the API has no undo, so destructive actions confirm first instead (§6, 3.3.4).
- Send and import results are itemized in a dialog or the page (§10.3, §6.7), not squeezed into a toast; the toast only links to them.

---

## 10. Key user flows

### 10.1 Onboarding and create wedding (J1, IAM-3, WED-1)
```mermaid
flowchart TD
    A["Landing page"] --> B{"Has an account?"}
    B -- "No" --> C["Keycloak sign-up: email and password (15+ chars) or Google"]
    C --> D["Verify email via link"]
    B -- "Yes" --> E["Keycloak sign-in"]
    D --> F["Route /app: getMe provisions profile and workspace"]
    E --> F
    F --> G{"How many weddings in Me?"}
    G -- "0" --> H["Create wedding step 1: names, date, time, timezone"]
    G -- "1" --> M["Dashboard"]
    G -- "2 or more" --> P["Wedding picker"]
    P --> M
    H --> I["Step 2: venue, deadline, language, currency, message"]
    I --> J["createWedding"]
    J -- "201" --> K["Dashboard with getting-started checklist"]
    J -- "400 validation-failed" --> L["Field errors, step with the error opens"]
    L --> I
    K --> N["Checklist: meals, guests, invite partner, send, tables"]
```

### 10.2 Guest import: preview and commit (J2, GST-5, GST-6, D-33)
```mermaid
flowchart TD
    A["Guests: Import CSV"] --> B["Choose file"]
    B --> C{"Client check: CSV and at most 1 MB?"}
    C -- "No" --> B
    C -- "Yes" --> D["createImport, multipart"]
    D -- "413 / 400 CSV_*" --> E["Explain the problem, upload again"]
    E --> B
    D -- "429" --> F["Wait message with time"]
    D -- "201 ImportBatch" --> G["Preview: summary, All / Errors / Duplicates"]
    G --> H["User excludes duplicate rows, error rows always excluded"]
    H --> I{"Commit or cancel?"}
    I -- "Cancel" --> J["cancelImport, back to guests"]
    I -- "Commit" --> K["New Idempotency-Key for this click"]
    K --> L["commitImport with version and excludedRows"]
    L -- "network error or 503" --> M{"Attempts below 3?"}
    M -- "Yes, same key" --> L
    M -- "No" --> N["Error: not sure it finished. Try again uses the same key"]
    N --> L
    L -- "200 ImportResult, or replayed result" --> O["Result: households, guests, tags created, rows skipped"]
    L -- "409 import-not-committable" --> P["Expired or cancelled: upload again"]
    L -- "409 stale-version" --> Q["getImport: if COMMITTED show its result, else reload preview"]
    O --> R["Go to guest list or send invitations"]
```
Key lifetime: the key is created when the user clicks "Import", kept in memory **and** in `sessionStorage` with the import id until a terminal outcome, so a reload during the request can't produce a second import with a new key; a re-commit of a committed batch replays the stored result anyway (API.md §B5).

### 10.3 Send invitations: idempotency and partial failures (J3, INV-3, INV-4, D-33)
```mermaid
flowchart TD
    A["Invitations: select households"] --> B["Send email..."]
    B --> C["Preflight dialog from current list data"]
    C --> D["Will send: not sent and failed"]
    C --> E["Already sent, opened or answered: excluded unless re-send is ticked"]
    C --> F["No contact email: listed, offer Copy link"]
    C --> G["Revoked: listed, cannot send"]
    C --> G2["Link unreadable (D-86): listed, regenerate first"]
    D --> H{"Confirm Send N emails?"}
    H -- "Cancel" --> A
    H -- "Confirm" --> I["Create Idempotency-Key for this confirmation"]
    I --> J["sendInvitations with invitationIds"]
    J -- "network error or 503" --> K{"Attempts below 3?"}
    K -- "Yes, same key" --> J
    K -- "No" --> L["Dialog: we could not confirm. Retrying is safe."]
    L -- "Retry, same key" --> J
    J -- "202 queued and skipped" --> M["Result: N queued, skipped itemized by reason"]
    J -- "429 W2" --> N["Too many sends this hour, retry time shown"]
    J -- "409 wedding-not-planning" --> O["Read-only or completed state shown"]
    M --> P["Rows show Sending, polling every 15 s"]
    P --> Q{"Delivery outcome"}
    Q -- "SENT" --> R["Sent, later Opened, Responded"]
    Q -- "FAILED" --> S["Failed filter count, reason, fix email and resend, or copy link"]
    S --> B
```
- The key lives from "Confirm" until a terminal outcome (202, or a 4xx other than 429), in memory and `sessionStorage` (`wf.send.<weddingId>`: key, the id list and `createdAt`; ids only). After a reload, the invitations page finds the pending entry:
  - **younger than 23 h** (inside the API's 24 h replay window, API.md §A6): it offers "Your last send may not have finished. Check again" → re-sends with the same key → a completed request is replayed (the stored 202), never a second email batch;
  - **23 h or older:** the entry is discarded without any request (the server may have purged the key, so a "retry" could really re-send). The page refetches the list and says "Check the states below; send again only where needed." Any new send is a new user action with a new key and the normal preflight.
- **One unconfirmed send per wedding and tab (D-87, PR #56).** While a stored send is unconfirmed, the page keeps it: Send email for a **different** selection doesn't start a new request but opens the blocked-send dialog, "Your last send to N households isn't confirmed yet. Check it before sending again, so no household gets the email twice." with the action **"Check the last send"**, which re-sends the stored ids with the stored key (a finished request is replayed, never sent twice). Only once that check reaches a terminal outcome can a new selection be sent, with a new key. After a reload the banner reads "Your last send may not have finished." with **"Check again"**; its dialog ("Check your last send") says "Checking the send to N households. A send that already finished is not repeated." "Check again" never re-sends under a new key.
- **Stale key:** a stored send **older than 23 h** is discarded without a request, as above, and the page shows "An earlier send couldn't be confirmed. Check the states below; send again only where needed."
- Preflight wording for answered households: `RESPONDED` rows are in the "already sent" group, with the extra note "N have already answered; they usually don't need the email again."
- `ALREADY_SENDING` skips are explained: "3 were already being sent." `NO_CONTACT_EMAIL`: "Add an email or copy their link." `REVOKED`: "Regenerate their link first." `LINK_UNREADABLE` (D-86; in the preflight too, for rows whose `deliveryStatus` is `FAILED` with that code, whatever their display state or email): "N skipped: its link must be regenerated. The stored link can't be read, so sending won't help." These rows are never in the ids sent; after Regenerate the row is `NOT_SENT` and can be sent.
- The provider's daily quota (ADR-006: 100/day on the demo) means a large batch stays `SENDING` for hours; the result says "Emails go out gradually; large batches can take more than a day." (no ETA is available or invented).

### 10.4 Guest RSVP on mobile (J4, RSVP-1…6, D-22)
```mermaid
flowchart TD
    A["Guest taps link in email or message"] --> B["RSVP page loads, SPA reads the token from the fragment"]
    B --> C["history.replaceState removes the fragment, token kept only in the page's memory (D-90)"]
    C --> D["getPublicRsvp with Authorization: Invitation"]
    D -- "404 invalid-invitation" --> E["Generic invalid-link page"]
    D -- "429" --> F["Please wait a minute"]
    D -- "200, closed" --> G["Read-only summary with deadline"]
    D -- "200, open" --> H["Event details and one card per member"]
    H --> I["Answer yes or no, meal and notes if yes, optional plus-ones"]
    I --> J{"Client validation passes?"}
    J -- "No" --> K["Inline errors and summary"]
    K --> I
    J -- "Yes" --> L["submitPublicRsvp with rsvpVersion"]
    L -- "200" --> M["Confirmation replaces form, focus on heading"]
    L -- "409 stale-rsvp" --> N["Reload latest answers, show my unsaved choices beside them"]
    N --> I
    L -- "409 rsvp-closed" --> G
    L -- "503 or network error" --> O["Retry once automatically, then Try again button"]
    O --> L
    L -- "400 validation-failed" --> K
    M --> P["Change answers until deadline via same link"]
    P --> H
```
Token storage (D-90): the token is never written to `sessionStorage`, `localStorage` or a URL, so a reload of `/rsvp` shows "Open your invitation link again" (the link from the invitation works again at once). Unlike `/invite` (§10.6), there is no sign-in round trip to survive.

`stale-rsvp` handling (RSVP-6, US-05): the refetched `RsvpPage` becomes the form; for each member where the guest had typed something different, the card shows "Your unsaved choice: Yes, Fish" with "Use my choice". A member who disappeared (moved by the couple) is shown as "No longer part of this invitation". The banner says "Someone else in your household just saved answers. Please check and send again."

### 10.5 Seating (J6, SEAT-3…9, SEAT-11…17, D-15, D-95…D-99)
```mermaid
flowchart TD
    A["Seating page: getSeatingPlan"] --> B{"Any tables?"}
    B -- "No" --> S["Empty state: Set up your hall, or Add a table"]
    S --> W["Venue setup: default size (updateSeatingPlan), rows count x capacity x shape"]
    W --> SG["Suggestion: getTableSuggestion, seats vs expected guests"]
    SG --> CT["createTables: numbered, automatic names"]
    S --> D["createTable: capacity, shape, optional name and number"]
    D -- "409 table-number-taken" --> D
    CT --> E["Canvas or list with unseated panel"]
    D --> E
    B -- "Yes" --> E
    E --> GR{"Seat a whole group?"}
    GR -- "Household(s) or tag" --> GT["createTablesFromHouseholds or createTablesFromTag"]
    GT -- "409 no-guests-to-seat, household-too-large, guest-already-seated" --> GE["Explain, refetch plan"]
    GT -- "200" --> E
    E --> F{"How does the user place a guest?"}
    F -- "Drag and drop" --> G["Drop chip on table"]
    F -- "Pick and place" --> G
    F -- "Keyboard menu: Seat at Table N" --> G
    G --> H{"Guest already seated?"}
    H -- "No" --> I["assignSeat"]
    H -- "Yes" --> J["moveSeat with fromTableId"]
    I --> K["Optimistic: chip shown at table, automatic name follows"]
    J --> K
    K --> L{"Response"}
    L -- "201 or 200" --> M["Announce: seated at Table N, seats taken"]
    L -- "409 capacity-exceeded, guest-already-seated, guest-not-attending, seat-changed, stale-version" --> N["Snap back, explain, refetch plan"]
    L -- "503 after one retry" --> N
    E --> LY["Edit layout: drag or arrow keys, grid snap"]
    LY --> LP["updateTable or updateVenueItem with posX, posY, version"]
    LP -- "409 stale-version" --> N
    LY --> RN["Renumber by position: renumberTables, LTR or RTL"]
    E --> PR["Print: map with numbers and names"]
    M --> O["Poll every 10 s, paused while dragging"]
    O --> P{"Seated guest declined?"}
    P -- "Yes" --> Q["Needs attention list: Unseat or keep for now"]
    Q --> R["unassignSeat resolves the flag"]
```
Optimistic seating is used because assignments are small, frequent and their failures are specific and explainable; every rejection rolls back the chip and refetches the plan, so the UI never shows a seat the server didn't accept for more than one round trip. Group seating and the inventory are not optimistic: they create several tables at once, so the UI waits for the response (a progress state on the button) and then refetches.

### 10.6 Co-owner invite acceptance across login (IAM-6, D-26, API.md §B2)
```mermaid
flowchart TD
    A["Partner opens invite link from email"] --> B["Invite page loads, SPA reads token from fragment"]
    B --> C["replaceState removes the fragment"]
    C --> D["sessionStorage: token with expiresAt now plus 1 h"]
    D --> E["getMe"]
    E -- "401" --> F["Screen: sign in with the invited email"]
    F --> G["Keycloak sign-in or sign-up, same tab"]
    G --> H{"New account needs email verification?"}
    H -- "Verified in the same tab" --> I["Back at /app, returnTo is /invite"]
    H -- "Verified in a new tab" --> J["No token in that tab: open your invite link again"]
    J --> A
    E -- "200" --> K["acceptMemberInvite with token in body"]
    I --> K
    K -- "200 weddingId, role" --> L["Delete stored token, open wedding dashboard, toast with role"]
    K -- "404 invalid-invite" --> M["Delete stored token, explain, show signed-in email, offer sign out"]
    K -- "429" --> N["Delete stored token, try again later"]
    K -- "5xx or network error (D-71)" --> P["Keep stored token, something went wrong, Try again"]
    P --> K
    M --> O["Sign out and use another account"]
    O --> A
```
The stored invite entry is also deleted on logout (including "Sign out and use another account"), before the `/logout` form post (API.md §B2 step 4). A 5xx or network error on the accept keeps it (still at most 1 h) and offers "Try again" (D-71); a 401 keeps it for the sign-in round trip.

### 10.7 Account deletion with the preview hash (PRV-4, D-17, D-39, D-47)
```mermaid
flowchart TD
    A["Account: Delete account"] --> B["getAccountDeletionPreview"]
    B --> C{"Any blockers?"}
    C -- "Yes, LAST_OWNER" --> D["Explain per wedding, link to its members page"]
    D --> E["Promote another owner or leave"]
    E --> B
    C -- "No" --> F["Show transfers, deletions, memberships removed"]
    F --> G["Offer: export guests before deleting"]
    G --> H["Type DELETE"]
    H --> I["deleteAccount with confirmation and previewHash"]
    I -- "204" --> J["Session ended: signed-out page, account deleted"]
    I -- "409 PREVIEW_CHANGED" --> K["Something changed: re-fetch preview, clear typed text"]
    K --> B
    I -- "409 last-owner" --> B
    I -- "400 confirmation" --> H
```

### 10.8 Wedding cancel and delete (WED-3, WED-6, D-23, D-28, D-37)
```mermaid
flowchart TD
    A["Settings: Cancel or delete (owners only)"] --> B{"Which action?"}
    B -- "Cancel" --> C{"Status is PLANNING?"}
    C -- "No" --> D["Cancel not offered, status explained"]
    C -- "Yes" --> E["Explain: irreversible, links stop, invites revoked, read-only"]
    E --> F["Tick: I understand"]
    F --> G["cancelWedding with version"]
    G -- "200" --> H["Read-only banner: cancelled"]
    G -- "409 stale-version" --> I["Wedding changed: reload, confirm again"]
    I --> E
    G -- "409 wedding-not-planning" --> D
    B -- "Delete" --> J["Explain: everything permanently deleted, audit kept"]
    J --> K["Offer: export guests first"]
    K --> L["Type the wedding name"]
    L --> M["deleteWedding with confirmName"]
    M -- "204" --> N["Go to /app, toast: wedding deleted"]
    M -- "400 CONFIRMATION_MISMATCH" --> L
```

---

## 11. Wireframes
Low-fidelity, hand-written SVG (system font, no external assets), English LTR at desktop or mobile width. Content is synthetic.

| Screen | File | Shows |
|---|---|---|
| Dashboard | [wireframes/dashboard.svg](wireframes/dashboard.svg) | Shell and navigation, checklist, headline cards, meals, invitations bar, seating progress |
| Guest list | [wireframes/guest-list.svg](wireframes/guest-list.svg) | Search, filter chips, table with badges, selection and the bulk-action bar |
| Import preview | [wireframes/import-preview.svg](wireframes/import-preview.svg) | Summary, filter tabs, error and duplicate rows, exclusion, commit |
| Seating | [wireframes/seating.svg](wireframes/seating.svg) | Unseated panel, needs-attention, table canvas, the keyboard "Seat at…" menu |
| RSVP page (mobile, 360 px) | [wireframes/rsvp-mobile.svg](wireframes/rsvp-mobile.svg) | Event block, member cards, plus-one, sticky submit |
| Account deletion | [wireframes/account-deletion.svg](wireframes/account-deletion.svg) | Blocker, transfers, deletions, memberships, typed confirmation |
| Household editor | ASCII in [§6.6](#66-household-editor-weddingswidhouseholdshid-ascii-wireframe) | |
| Invitations | ASCII in [§6.9](#69-invitations-weddingswidinvitations-ascii-wireframe) | |
| Members and invites | ASCII in [§6.12](#612-members-and-co-owner-invites-weddingswidsettingsmembers-ascii-wireframe) | |

---

## 12. Privacy and security rules in the UI
- **Tokens** (RSVP and invite): read from the fragment, removed with `history.replaceState` before any other work, sent only in the `Authorization: Invitation` header (RSVP) or the request body (invite). The invite token is kept in `sessionStorage` for the tab only: ≤ 1 h, deleted on every terminal outcome **and on logout** (the logout handler clears `wf.invite` before posting `/logout`, API.md §B2 step 4). The RSVP token is kept **in the page's memory only** (D-90, superseding D-52): never in `sessionStorage`, so a reload asks the guest to open the link again (§10.4). Never in `localStorage`, logs, error reports, analytics (there are none) or toasts.
- **Revealed links** (Copy link) live only in the dialog's state and the clipboard.
- **No PII in URLs:** routes carry ids only; the guest-list **name search is kept out of the SPA URL** (other filters are in the query string, which only holds enum values and tag ids). A full page load sends the path and query to Caddy, whose access log would otherwise record guest names. The API keeps names out of its URLs too: the name search is a POST body (`searchGuests`, `searchHouseholds`, `searchInvitations`; [G-4](../api/API.md#b10-ux-gap-additions-g-1g-8)).
- **No PII in browser storage:** `localStorage` holds only theme, language, checklist dismissal and the RSVP language choice; `sessionStorage` holds `returnTo` paths, ids, idempotency keys, excluded import row numbers and the invite token above (never the RSVP token, D-90). Form drafts are not stored (§8.3).
- **Referrer:** the whole origin sends `no-referrer` (API.md §A12). External links (Keycloak account console only) open in the same tab or with `rel="noopener noreferrer"`.
- **No third-party content:** no map embeds, web fonts, analytics or avatars from other origins (CSP, RSVP-8).
- **Dietary notes** carry the PRV-1 warning wherever they're entered.
- **Confirmation flows** match the threat model: typed name for wedding deletion (TM-A3), typed `DELETE` + preview hash for account deletion (TM-A4), confirmation dialogs for revoke/regenerate, delete, erase and cancel.
- **The generic invalid-link page** reveals nothing about the cause or the wedding (TM-I4).
- **User text is rendered as text** (names, notes, invitation message): no HTML, no auto-linking (TM-I6, TM-A5).

---

## 13. API gaps found by the UX design
None of these blocks Phase 5; each screen above works without the change. **Status (2026-12-17):** closed in the API docs by the UX-gaps follow-up PR, see [API.md §B10](../api/API.md#b10-ux-gap-additions-g-1g-8) for each resolution and the slice that implements it; G-3 needed no API change (D-55) and G-6 is deferred with DSH-5 (should-have). The screen texts above describe the fallback until each slice ships.

| ID | Gap | Where it hurts | Proposed resolution | Status |
|---|---|---|---|---|
| G-1 | **The couple can't see a guest's current RSVP answer details** (meal choice, dietary notes) anywhere except the CSV export and the history diff. `GuestListItem` has only `rsvpStatus`; `Guest`/`HouseholdDetail` have no answer | Household editor (meal column), guest list (meal filter), answering a caterer's "who is the vegetarian?" without exporting | Add `rsvp: { attending, mealOptionId, dietaryNotes, answeredAt } \| null` to `HouseholdDetail.members[]`, and `mealOptionId` (not notes) to `GuestListItem` plus a `mealOptionId` filter. Who may read `dietaryNotes` is open question UX-Q6, decided as D-57 | **Resolved** ([API.md §B10](../api/API.md#b10-ux-gap-additions-g-1g-8); D-57 applied, to the RSVP history too by D-67; slice 7.5) |
| G-2 | **The vocabulary of field-level codes isn't catalogued:** `errors[].code` in `validation-failed`, `ImportRow.errors[].code`, and `Invitation.lastFailureCode` are free strings in the docs | The SPA needs a closed list to translate (ACCESSIBILITY_AND_I18N §4.1); otherwise every field error falls back to a generic text | Add a "Field error codes" table to PROBLEM_TYPES (e.g. `REQUIRED`, `TOO_LONG`, `TOO_SHORT`, `OUT_OF_RANGE`, `INVALID_FORMAT`, `INVALID_EMAIL`, `INVALID_PHONE`, `INVALID_TIME_ZONE`, `INVALID_CURRENCY`, `DATE_IN_PAST`, `DEADLINE_AFTER_EVENT`, `NEEDS_SEAT_REQUIRED`, `TOO_MANY_PLUS_ONES`, `MEAL_NOT_ACTIVE`, `UNKNOWN_VALUE`) and a list of `lastFailureCode` values (e.g. `BOUNCED`, `REJECTED`, `INVALID_RECIPIENT`, `PROVIDER_ERROR`); the test of PROBLEM_TYPES §1 can cover them | **Resolved** ([PROBLEM_TYPES §5](../api/PROBLEM_TYPES.md#5-field-error-codes-g-2), [§6](../api/PROBLEM_TYPES.md#6-invitation-delivery-failure-codes-g-2); slices 7.2–7.5) |
| G-3 | **No way to change the portal language:** `Me.user.locale` comes from Keycloak at login and there is no `PATCH /users/me` | The account menu's language switch | MVP: a client-side preference in `localStorage` overrides `Me.user.locale` (no API change). Later: `PATCH /api/v1/users/me { locale }`. Open question UX-Q4, decided as D-55 | **Resolved, no API change** (D-55; [API.md §B10](../api/API.md#b10-ux-gap-additions-g-1g-8)) |
| G-4 | **`listGuests?q=` puts a guest's name in the request URI**, which THREAT_MODEL §8.5 ("PII never in URLs") doesn't account for; Caddy access logs and any URI-logging layer would record it | Search on the guest list, households and invitations (`q`) | Either redact the query string of `/api/**` in Caddy's access log and the app's request logging (cheapest, no contract change), or move search to a POST body. Recommended: redaction, plus a line in THREAT_MODEL §8.5 | **Resolved: POST body**, not redaction (D-66; [API.md §B10](../api/API.md#b10-ux-gap-additions-g-1g-8) gives the reasons; slices 7.3, 7.4) |
| G-5 | `Invitation` has no member or answer counts | Invitations list can't show "2 of 3 attending" per household | Optional: add `memberCount` and `attendingCount`. Low priority; the list works without it | **Resolved** ([API.md §B10](../api/API.md#b10-ux-gap-additions-g-1g-8); slice 7.4). Erased members aren't counted (D-84) |
| G-6 | DSH-5 recent activity's response shape isn't defined (should-have; API.md §B8 names only the path) | Dashboard activity panel | Define `ActivityItem = { invitationId, householdName, submittedAt, attending, declined }` when DSH-5 is scheduled; the slot is hidden until then | **Deferred** with DSH-5, a should-have ([API.md §B10](../api/API.md#b10-ux-gap-additions-g-1g-8)) |
| G-7 | `RsvpPage` doesn't say whether a confirmation email will be sent (D-18: only when the household has a contact email), deliberately without exposing the address | The confirmation can't say "We've emailed you a summary" | Optional: add `confirmationEmail: boolean` (no PII). Without it, the page doesn't mention email | **Resolved** as `confirmationEmailSent` ([API.md §B10](../api/API.md#b10-ux-gap-additions-g-1g-8); slice 7.5) |
| G-8 | **Names the screens show are returned as ids only:** `GuestListItem.seating` is an enum without the table; `AttentionItem` is `{ guestId, tableId, reason, since }`; `ImportRow.duplicates[]` has `matchedGuestId` but no name | Guest list and household editor ("Seated · Table 2"), dashboard attention lines ("Dan Levi … Table 4"), import preview ("Looks like Ruth Levi"). Resolving them client-side costs a full `getSeatingPlan` (≤ 1,000 guests) on the guest list and dashboard, or one `getGuest` per duplicate row (N+1) | Additive fields: `GuestListItem.tableId: UUID \| null` and `tableName: string \| null`; `AttentionItem.guestName: string` and `tableName: string`; `ImportRow.duplicates[].matchedGuestName: string \| null` (same wedding, same EDITOR+ preview endpoint, so no new exposure). Until then the screens show the state without the name (§6.4–§6.7); the wireframes show the G-8 version and say so | **Resolved** ([API.md §B10](../api/API.md#b10-ux-gap-additions-g-1g-8); slices 7.3, 7.8) |

---

## 14. Questions raised by the UX design
All decided by the owner on 2026-12-16 (D-52…D-57; A-11 confirmed as D-58, [OPEN_QUESTIONS](../OPEN_QUESTIONS.md#resolved)).
Each lists alternatives and a recommendation. They don't block the UX design's review; they are for the owner's answer at the Phase 5 gate.

### UX-Q1 — Where does the RSVP page keep the token after removing it from the URL? — **Decided D-52 (B, sessionStorage per tab), superseded by D-90 (A, memory only)**
After `replaceState` (D-22) the token is gone from the address bar, so a reload, an iOS tab discard or a back-navigation loses it.
- **A. Memory only:** most private; but a reload shows "open your link again", which will hit older guests (P2) on mobile regularly.
- **B. `sessionStorage` for the tab (recommended):** survives reload and tab restore in the same tab; gone when the tab closes; same exposure as the invite token (API.md §B2: script on our origin only, which could read memory anyway); deleted on `invalid-invitation`. A new fragment (the guest opens a newer link in the same tab) overwrites the stored token.
- **C. `localStorage` ("remember on this device"):** guests can come back from a bookmark; but the token persists on shared or borrowed devices indefinitely, and a forwarded-link risk becomes a device risk.
**Recommendation: B.**

### UX-Q2 — Session expiry with unsaved changes: keep drafts? — **Decided (D-53: A, no drafts)**
- **A. Don't store drafts (recommended):** the modal of §8.3 offers "Copy my changes" before signing in again; no guest PII in browser storage. Expiry is rare (24 h idle).
- **B. Store the dirty form in `sessionStorage`** and restore it after sign-in: smoother, but puts guest PII (names, contact details, notes) in browser storage and needs a cleanup protocol.
**Recommendation: A**; revisit if users report losing work.

### UX-Q3 — How does the couple record an answer they got by phone? — **Decided (D-54: A, the household's link)**
Not in the PRD: the couple has no endpoint to answer for a guest.
- **A. Copy the household's link and fill in the RSVP page (recommended for the MVP):** no new API. Side effects the owner should accept:
  - the submission is recorded like a guest's (RSVP-9 history can't tell who typed it), and the first open sets `OPENED`;
  - each submit sends the household the D-18 confirmation summary email (when it has a contact email), as if the guest had answered;
  - copying the link is an audited reveal (`LINK_REVEALED`, INV-5) and counts against W5;
  - the submits count against the household token's P3/P4 buckets (30/min reads, 10 writes then 1 per 30 s), which a couple entering many answers in a row for one household could hit.
- **B. A couple-side "Record answer" endpoint** (`PUT …/invitations/{id}/rsvp`, EDITOR+, audited, history marked "entered by <member>"): clearer history; new endpoint, new tests, new authorization row.
**Recommendation: A for the MVP**, with a hint in the invitation menu ("Answering for a guest? Open their link"). B as a post-MVP item.

### UX-Q4 — Portal language preference (gap G-3) — **Decided (D-55: A, browser-local now)**
- **A. Browser-local override (recommended for the MVP):** `localStorage` beats `Me.user.locale`; no API change; doesn't follow the user across devices.
- **B. `PATCH /users/me { locale }`:** follows the user and lets emails to the couple use it; needs an endpoint and a decision on Keycloak sync.
**Recommendation: A now, B when couple-facing emails (NTF-3) are built.**

### UX-Q5 — Dark mode in the MVP? — **Decided (D-56: A, light and dark)**
The tokens define both themes (DESIGN_TOKENS §1).
- **A. Ship light and dark (recommended):** costs only the second token set and running axe and visual snapshots in both themes; a visible quality signal for a portfolio.
- **B. Light only:** halves visual-test runs; dark mode later needs a contrast re-check of every screen.
**Recommendation: A.**

### UX-Q6 — Who may see guests' dietary notes in the portal (if G-1 is adopted)? — **Decided (D-57: B, EDITOR+ only)**
Dietary notes can reveal health or religion (THREAT_MODEL §8.2). Today the only bulk access is the export, restricted to `EDITOR`+ (D-42).
- **A. Every member, including `VIEWER` (simplest):** consistent with VIEWERs reading guest notes today.
- **B. `EDITOR`+ only (recommended):** consistent with D-42's reasoning for the most sensitive data; VIEWERs still see meal choices and counts.
**Recommendation: B.**
