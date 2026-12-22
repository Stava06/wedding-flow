# WeddingFlow — Accessibility, Internationalization and RTL

| | |
|---|---|
| Status | **PROPOSED** (Phase 5, UX design) |
| Last updated | 2026-12-16 |
| Companions | [UX](UX.md) · [DESIGN_TOKENS](DESIGN_TOKENS.md) |
| Binding inputs | PRD §6 (WCAG 2.2 AA for the couple portal and the RSVP page; EN LTR + HE RTL with full mirroring; times shown in the wedding's timezone); RSVP-10 (RSVP page in EN and HE, chosen per wedding, with a guest toggle); SEAT-3 (keyboard alternative to drag-and-drop); D-03 (international, English-first) |

Success-criterion numbers, names and levels were checked against the W3C Recommendation [src: WCAG 2.2, W3C Recommendation 12 December 2024, https://www.w3.org/TR/WCAG22/, 2026-12-16]. WCAG 2.2 removed 4.1.1 Parsing, so it is not listed. AAA criteria are mentioned only where we meet them for free.

---

## 1. Accessibility baseline (all screens)

| Area | Rule | WCAG 2.2 |
|---|---|---|
| Language | `<html lang="en|he" dir="ltr|rtl">` from the active locale. User content in another language is not tagged (names are proper names, an allowed exception) | 3.1.1 (A), 3.1.2 (AA) |
| Landmarks and headings | One `<main>`, `<nav aria-label>` for the sidebar, `<header>`; one `<h1>` per page equal to the page title; headings don't skip levels | 1.3.1 (A), 2.4.6 (AA) |
| Page title | `document.title` = "<Page> · <Wedding name> · WeddingFlow"; the RSVP page uses the wedding name only | 2.4.2 (A) |
| Skip link | "Skip to main content", first focusable element, visible on focus | 2.4.1 (A) |
| Route changes | After a client-side navigation, focus moves to the new page's `<h1>` (`tabIndex=-1`) and a polite live region announces the title | 2.4.3 (A), 4.1.3 (AA) |
| Focus visible | Token ring of [DESIGN_TOKENS §1.5](DESIGN_TOKENS.md#15-focus-indicator), never suppressed | 2.4.7 (AA) |
| Focus not obscured | Sticky top bar, bulk-action bar and toasts never cover the focused element: `scroll-padding-block`, toasts in a corner that doesn't overlap the main form's actions | 2.4.11 (AA) |
| Keyboard | Everything operable by keyboard; no traps (dialogs trap focus *intentionally* and release on Escape/close) | 2.1.1, 2.1.2 (A) |
| Pointer targets | ≥ 24 × 24 CSS px everywhere (`size.target.min`), 44 px on the RSVP page and on phones | 2.5.8 (AA) |
| Dragging | Every drag has a single-pointer alternative without dragging (§2.7) | 2.5.7 (AA) |
| Label in name | Icon buttons' accessible name contains any visible text; visible labels start the accessible name | 2.5.3 (A) |
| Color | Never the only carrier of meaning: status badges have text and an icon (DESIGN_TOKENS §1.2) | 1.4.1 (A) |
| Contrast | All text ≥ 4.5:1, control boundaries and focus ≥ 3:1 (table in DESIGN_TOKENS §1.3) | 1.4.3, 1.4.11 (AA) |
| Resize, reflow, spacing | rem units; works at 200 % text zoom and at 320 CSS px width; survives the 1.4.12 overrides | 1.4.4, 1.4.10, 1.4.12 (AA) |
| Orientation | No orientation lock (the RSVP page works in landscape) | 1.3.4 (AA) |
| Input purpose | 1.3.5 covers fields about the user. The portal collects almost nothing about the signed-in user (profile from Keycloak); Keycloak's own forms use `username`, `current-password`, `new-password`. Household and guest fields describe *other* people, so they get `autocomplete="off"` (stops the browser filling the couple's own address into a guest's record) | 1.3.5 (AA) |
| Hover/focus content | Tooltips are dismissible (Escape), hoverable and persistent; essential info is never tooltip-only | 1.4.13 (AA) |
| Status messages | Toasts, "saved", counts after filtering and the import progress use live regions without moving focus (§2.6) | 4.1.3 (AA) |
| Errors | Identified in text next to the field and in a summary; suggestions where we know the fix (UX §7) | 3.3.1 (A), 3.3.3 (AA) |
| Labels | Every input has a visible `<label>`; required fields say "required" in text, not only `*` | 3.3.2 (A) |
| Data-changing submissions | Deletions, erasure, cancellation and account deletion are **confirmed** (typed confirmation where the API requires it); RSVP answers are **reversible** until the deadline | 3.3.4 (AA) |
| Redundant entry | The import wizard and multi-step dialogs carry values forward; the household editor pre-fills the last name of a new member from the household's other members | 3.3.7 (A) |
| Consistent help | A "Help" link sits in the same place (account menu) on every portal page; the RSVP page footer always shows the same text, "Questions? Please contact <couple names>." (UX §6.15) | 3.2.6 (A) |
| Authentication | Sign-in happens in Keycloak (D-08). Keycloak's login form must allow paste and password managers (no paste-blocking theme); Google sign-in is the non-cognitive alternative. Checked in the Keycloak theme review (THREAT_MODEL §6) | 3.3.8 (AA) |
| Timing | The only time limit is the 24 h idle session (D-24), above the 20-hour exception of 2.2.1; toasts that carry required information don't auto-dismiss (§2.6) | 2.2.1 (A) |
| Name, role, value | Native elements first; ARIA only through the component library's tested patterns (DESIGN_TOKENS §10) | 4.1.2 (A) |

Testing (planned for `testing/TEST_STRATEGY.md`): axe-core checks in Playwright on every route in both locales and both themes; keyboard-only E2E paths for the RSVP form, the import wizard and seating; a manual screen-reader pass (VoiceOver on iOS Safari for `/rsvp`, NVDA + Firefox for the portal) before the public demo. axe-core and its Playwright integration are Phase 6 dependency-gate items.

---

## 2. Per-component requirements

### 2.1 Buttons, links, icon buttons
- A button acts, a link navigates. "Copy link" is a button.
- Icon-only buttons have `aria-label` (translated) and a tooltip with the same text.
- Destructive buttons use `action.danger` **and** a verb ("Delete household"), never only a red trash icon.
- Disabled buttons are avoided for permission reasons: actions a role can't use are hidden (UX §5.1); actions temporarily blocked (e.g. "Commit" while rows load) stay focusable with `aria-disabled="true"` and an explanation, so screen-reader users can find out why.

### 2.2 Forms
- Visible label above the field (no floating labels; they shrink below readable size and fight 1.4.12). **One exception (design part B):** the search box in a list toolbar (`SearchInput`) shows a magnifier and its label as the placeholder; the label stays in the DOM, visually hidden, as the accessible name, and the help text ("Type at least 2 letters") still shows below it. Every other field keeps its visible label.
- Help text and error text linked with `aria-describedby`; errors also set `aria-invalid="true"`.
- On submit with errors: an error summary at the top of the form (`role="alert"` container, links to each field), focus moved to the summary heading. Inline errors appear on blur only after the first submit attempt, so typing isn't interrupted.
- Required: `required` attribute + "(required)" in the label text.
- Character limits shown as "123 / 500" with a polite live region that speaks only at 80 %, 100 % and when over.
- Email and phone inputs: `type="email"` / `type="tel"`, `inputmode`, `dir="ltr"` (§3.4).
- Date inputs: a date field (segmented, keyboard-editable) rather than a calendar-only picker; the wedding's local date has no timezone conversion (§4.4).

### 2.3 Data tables (guest list, invitations, import rows)
- Real `<table>` with `<caption>` (visually hidden) and `<th scope="col">`; sortable headers are buttons inside `<th>` with `aria-sort`.
- Row selection: a checkbox per row labelled with the guest's name ("Select Ruth Levi"); "Select all on this page" checkbox in the header with the mixed state. Selection count announced politely ("3 guests selected").
- The bulk-action bar appears after the table header, as a `role="toolbar"` with a label; it does not steal focus when it appears.
- Below `bp.md` the table becomes a list of cards with the same order and the same checkbox.
- Pagination: `<nav aria-label="Pagination">`, the current page has `aria-current="page"`; after a page change, focus goes to the table caption so screen-reader users hear "Guests, page 2 of 4".

### 2.4 Filters and search
- Filter chips are toggle buttons (`aria-pressed`) or a checkbox group inside a disclosure; the result count ("42 guests") is a polite live region, debounced 500 ms after the last change.
- The search box is `role="searchbox"` with a label; results update after 300 ms of no typing; no focus movement.

### 2.5 Dialogs and confirmation
- Modal dialog with `aria-modal`, labelled by its title, focus moved to the first field or the least destructive button; Escape closes; focus returns to the invoking control.
- Typed confirmations (wedding deletion, account deletion): the instruction names the exact text to type, shown in a code style and **copyable** (copy button), so the check tests intent, not memory or spelling of a long name (aligns with 3.3.8's spirit even though it isn't authentication).
- `alertdialog` role for destructive confirmations.

### 2.6 Toasts and live regions
- Two app-level live regions exist from first render (they must exist before content is injected, or screen readers miss it): `aria-live="polite"` (`role="status"`) and `aria-live="assertive"` (`role="alert"`).
- Success toasts → polite region; auto-dismiss after 6 s, paused while hovered or focused, and never the only record of an outcome that needs action.
- Error toasts → assertive region; stay until dismissed; contain the action ("Retry", "Reload").
- Toasts sit in a labelled "Notifications" region reachable by keyboard (landmark navigation); each has a close button, and a toast with an action stays until dismissed.
- Background polling updates (UX §8.4) are **not** announced, except the one-line "Updated just now" when the user explicitly presses Refresh.

### 2.7 Seating: drag-and-drop and its alternatives (SEAT-3, 2.5.7)
Three ways to do every seating action, all hitting the same API (`assignSeat`, `moveSeat`, `unassignSeat`):

1. **Drag-and-drop** (pointer, ≥ 1024 px): drag a guest chip from the unseated panel or from a table onto a table.
2. **Pick-and-place, single pointer without dragging** (2.5.7): tap/click a guest to pick it (chip shows "Picked"), then tap/click a table or "Unseat". Works on tablets and with switch or voice control.
3. **Keyboard / screen reader:**
   - Guest chips and tables are focusable buttons in a logical order (unseated panel, then tables by number, D-98), **not** spatial order.
   - On a guest: `Enter`/`Space` opens the "Seat at…" menu listing tables with free seats ("Table 4, 3 of 10 free"); full tables are listed as unavailable with the reason. Choosing one assigns; for a seated guest the menu offers "Move to…" and "Unseat".
   - The library's keyboard DnD (if option A of DESIGN_TOKENS §10 is chosen) is offered too, but the menu is the primary path, because it doesn't require knowing the canvas layout.
   - Every result is announced politely: "Ruth Levi seated at Table 4. 7 of 10 seats taken." Rejections are announced assertively with the reason: "Table 4 is full. Ruth Levi was not seated."
- Moving a **table** on the canvas: drag, or focus the table and use arrow keys (8 px steps, Shift = 40 px); the new position saves after 600 ms of no movement. The list view doesn't need positions. Venue items (dance floor, stage, bar, entrance; D-99) move the same way, and the map is not mirrored in RTL (UX §6.10).
- The canvas region is a `role="group"` with a label and instructions ("Tables are listed by number. Press Enter on a guest to seat them."); it is not `role="application"`, so screen-reader browse mode still works.
- Snap-back of a rejected drop animates with `motion.duration.slow`, instant under reduced motion.

### 2.8 RSVP form (mobile-first)
- One `<fieldset>` per member with `<legend>` = the member's name; "Attending?" is a radio group (Yes / No), not a toggle switch (its state is clearer to screen readers and on touch).
- Meal choice: radio group when ≤ 5 options, otherwise a native `<select>`; it appears only when "Yes" is chosen, and its appearance is not announced as an error. It is optional (D-91): no required-field error for a missing meal.
- Dietary notes: textarea with the PRV-1 warning as visible help text ("Please don't include medical details"), linked by `aria-describedby`.
- Submit result: the confirmation replaces the form and receives focus (`<h2 tabIndex=-1>`), so the outcome is unambiguous (P2's "not knowing whether her answer was saved").
- Closed (after the deadline, `closed: true`): the form is rendered as a read-only summary (text, not disabled inputs), with the reason first.

### 2.9 Reduced motion and other preferences
- `prefers-reduced-motion`: DESIGN_TOKENS §6. No content depends on animation.
- `prefers-color-scheme`: DESIGN_TOKENS §9.
- `forced-colors: active` (Windows high contrast): status badges keep their icon and text; the focus ring uses `outline` (survives forced colors); seating table shapes use `border`, not background, to stay visible.

---

## 3. RTL rules
Hebrew (`he`) is a supported locale from the start for the RSVP page (RSVP-10) and the portal (PRD §6); Arabic or Persian later would follow the same rules.

### 3.1 Direction source
- `<html dir>` comes from the active UI locale (`he` → `rtl`), set before first render.
- **Couple portal:** locale = the user's choice in the account menu, defaulting to `Me.user.locale` (from Keycloak; see UX §13, gap G-3).
- **RSVP page:** locale = `RsvpPage.wedding.locale`, overridable by the guest's toggle (RSVP-10); the toggle's choice is kept in `localStorage` (`wf.rsvp.locale`, no PII).
- The language toggle labels each language **in its own language** ("English", "עברית"), with `lang` on each option.

### 3.2 Logical CSS only
| Use | Not |
|---|---|
| `margin-inline-start`, `padding-inline-end`, `inset-inline-start`, `border-inline-start` | `margin-left`, `padding-right`, `left`, `border-left` |
| `text-align: start` / `end` | `left` / `right` |
| `float: inline-start` (avoid floats generally) | `float: left` |
| `border-start-start-radius` | `border-top-left-radius` |
| Flex/grid with `gap` (follows direction automatically) | Spacing by margins on one side |
| Tailwind `ms-*`, `me-*`, `ps-*`, `pe-*`, `start-*`, `end-*`, `text-start`; the `rtl:` variant only for icon flips | `ml-*`, `mr-*`, `pl-*`, `pr-*`, `left-*`, `right-*`, `text-left` |

Enforced by a lint rule over CSS and class names (a Stylelint logical-properties plugin, or a blocklist of physical Tailwind classes; tool chosen at the Phase 6 gate). Vertical properties (`margin-top`) are fine but `margin-block-*` is preferred for consistency.

### 3.3 What mirrors and what doesn't
| Mirrors in RTL | Does not mirror |
|---|---|
| Overall layout: sidebar moves to the right, the drawer opens from the right, breadcrumb order, table column order (first column at the right), form label alignment | The **seating canvas coordinates**: `posX`/`posY` describe a physical room; mirroring would misplace tables relative to the real venue. The canvas sits inside mirrored chrome but keeps `direction: ltr` for positioning, with labels inside tables isolated (§3.4) |
| Directional icons: back/forward arrows, chevrons for "next"/"previous", "expand" chevrons pointing toward the content, pagination arrows, "send" (paper plane, points forward), "reply", list-indent, progress steps (step 1 at the right) | Icons without direction: check, cross, plus, search magnifier, lock, warning, info, calendar, clock, phone, email envelope, link, trash, download, upload (vertical), user, table shapes, logos |
| Progress bars and meters fill from the inline start (right) | Numerals stay Western Arabic digits (`0–9`), the Hebrew default; clock times and dates keep their locale format from `Intl` |
| Toast stack position (bottom-end corner) | Media-style controls (none in the MVP) |
| Swipe directions (none in the MVP; don't add any without this rule) | Phone numbers, emails, URLs, the copy-link value: always LTR (§3.4) |

Implementation: directional icons get a `data-mirror` attribute and one rule, `[dir="rtl"] [data-mirror] { transform: scaleX(-1); }`. Icons are inline SVG in the bundle (no icon font, no external sprite).

### 3.4 Bidirectional text isolation
User content can be in any script regardless of the UI direction (a Hebrew name in an English portal, an English email in a Hebrew page). Without isolation, neutral characters (spaces, punctuation, digits) next to it reorder wrongly, e.g. "Ruth Levi (3)" rendering as "(3) Ruth Levi" in an RTL paragraph, or a `+` jumping to the end of a phone number.

- **Every interpolated user value** in a translated sentence is wrapped in `<bdi>` (or an element with `dir="auto"`): guest and household names, tag names, table names, meal option names, wedding display name, venue. The message-format layer does this centrally (a `bdi` rich-text tag in the ICU messages, §4.2), so translators don't need to think about it.
- **Standalone user values** (table cells, chips, headings) get `dir="auto"` on their element, so each value takes its own first-strong direction.
- **Always-LTR values** get `dir="ltr"` plus isolation: email addresses, phone numbers (E.164), URLs and the copy-link field, trace ids, CSV file names. Their inputs are `dir="ltr"` too, with `text-align: start` of the *page* direction so the field still lines up with the form.
- **Free-text inputs** (names, notes, dietary notes, invitation message) use `dir="auto"`, so typing Hebrew in an English UI right-aligns the text naturally.
- **Server-provided English strings** (Problem `title`/`detail`) are never shown to users (§4.1), so no mixed-direction error text appears.
- **Emails** (backend templates, HLD §6.3) set `dir` on the root element by the email's locale and wrap names in `<bdi>`; that rule belongs to the email template slice.
- Plain-text contexts (the browser tab title, CSV export) can't use markup; the export is data, not UI, and is left untouched (no invisible control characters inserted into data).

### 3.5 RTL testing
Playwright visual snapshots of the six wireframed screens in `he` (pseudo-content where translations are missing), plus the axe run in `he`. A **pseudo-locale** (`en-XA`: accented, 40 % longer, wrapped in `⟦ ⟧`) and an **RTL pseudo-locale** (`en-XB`: English text, RTL direction) are built only in development, to catch hard-coded strings, truncation and physical CSS before real translations exist.

---

## 4. Internationalization

### 4.1 Message catalogs
- One catalog per locale: `web/src/i18n/en.json` (source of truth) and `he.json`. Keys are semantic and namespaced by screen: `guests.bulk.delete.confirm.title`, never the English text as the key.
- **Error texts come from the catalog keyed by the Problem `code`** (and sub-codes such as `PREVIEW_CHANGED`, field `errors[].code` from the closed list of [PROBLEM_TYPES §5](../api/PROBLEM_TYPES.md#5-field-error-codes-g-2), `Invitation.lastFailureCode` from §6), never from the Problem's `title`/`detail`, which are fixed English for developers (PROBLEM_TYPES §1). Unknown codes fall back to a per-status generic message (UX §7).
- Enum values (RSVP status, invitation state, age group, role, wedding status) are translated through catalog keys; unknown enum values from a newer API (API.md §A2) render as the neutral "Other" label.
- Missing keys: a CI check fails when `he.json` lacks a key in `en.json`, unless the key is listed in an allowlist during development (Hebrew translation can lag the first slices; the RSVP page's keys can't).
- **Every new English key gets its Hebrew translation in the same PR** (PR #57): `pnpm check:i18n` fails when `he.json` lacks a key of `en.json` or a message doesn't parse (it uses `@formatjs/icu-messageformat-parser`, D-89). Hebrew is live before the native-speaker proofread (D-88), which is a pre-deploy blocker.
- **A button's accessible name contains its visible text in both languages** (WCAG 2.5.3 Label in Name): an `aria-label` may add context ("Copy link for The Levis") but must start with, or at least contain, the translated visible label, so voice-control users can say what they see in English and in Hebrew.
- The catalogs are bundled (no runtime fetch from another origin, CSP `connect-src 'self'`); code-split per route so the RSVP page loads only its own keys.

### 4.2 ICU MessageFormat
- All messages use ICU MessageFormat: plurals, select and rich-text tags. Library: **FormatJS `react-intl`** (D-60, decided 2026-12-17), which implements ICU natively; the alternatives were i18next with an ICU plugin and Lingui. The `<bdi>` and `<b>` tags of §3.4 are react-intl rich-text tags mapped to React elements (`web/src/i18n/richTags.tsx`).
- **Plurals** always use ICU `plural` with `other` present; English uses `one`/`other`, Hebrew needs at least `one`, `two` and `other` (CLDR), so a message written as "1 guest / N guests" in code would be wrong in Hebrew. Never concatenate counts and words.
  ```
  guests.count = {count, plural, =0 {No guests} one {# guest} other {# guests}}
  ```
- **Gendered text:** Hebrew addresses people with gendered verb forms. Guest-facing text addresses the household in the plural ("Will you attend?" phrased for a group) or with neutral constructions, because the API carries no gender and we won't collect it (PRV-1 minimization). Translators get this rule in the catalog's README.
- **Rich text**: `<b>`, `<bdi>` and link tags are ICU tags mapped to React elements; no HTML strings, no `dangerouslySetInnerHTML` (THREAT_MODEL TM-I6).

### 4.3 Numbers and currency
- `Intl.NumberFormat(locale)` for every number; tabular digits in tables.
- Response rate (`Dashboard.responseRate`, 0..1, D-44): `style: 'percent', maximumFractionDigits: 0`, plus the raw fraction next to it ("62 % · 31 of 50 households").
- **Currency:** the wedding has a currency (WED-1) but the MVP has no money fields (API.md §A2). When budget arrives (Phase 9), amounts are formatted with `Intl.NumberFormat(uiLocale, { style: 'currency', currency: wedding.currency })`: the **UI locale** decides separators and symbol position, the **wedding** decides the currency.

### 4.4 Dates, times and timezones
Two kinds of time values come from the API (API.md §A2), and they are handled differently:

| Value | Examples | Rule |
|---|---|---|
| **Wedding-local values** (`LocalDate`, `LocalTime` + `timeZone`) | `eventDate`, `startTime`, `rsvpDeadline` | Shown **as is**, never converted to the viewer's zone: a wedding at 18:00 in Lisbon is at 18:00 for every guest. Format a `LocalDate` by constructing it in UTC and formatting with `timeZone: 'UTC'` (`new Date(Date.UTC(y, m - 1, d))`), which avoids the classic off-by-one day for viewers west of UTC. Label the zone when it differs from the viewer's: "Sat, 12 June 2027 · 18:00 (Lisbon time)" using `Intl.DateTimeFormat(…, { timeZoneName: 'long' })` or the city from the IANA id |
| **Instants** (`Instant`, UTC) | `lastSentAt`, `submittedAt`, `joinedAt`, `expiresAt`, `generatedAt` | Shown in the **wedding's timezone** (PRD §6: "shown in the wedding's timezone"), so both partners see the same time even when one is travelling. Recent ones are relative ("5 minutes ago", `Intl.RelativeTimeFormat`) with the absolute wedding-local time in a tooltip and in the accessible name. **Exception:** account-level instants with no wedding (none in the MVP UI) use the viewer's zone |
| **Deadline semantics** | `rsvpDeadline` | Inclusive local date: "Please answer by Friday, 30 April 2027". `daysUntilDeadline` comes from the server (wedding zone) and is not recomputed by the browser |

- Date formats come from `Intl.DateTimeFormat(locale, { dateStyle: … })`, never a hand-written pattern. Week starts (Sunday in Israel, Monday in most of Europe) come from the date-picker's locale support.
- Timezone input when creating a wedding: a searchable combobox of IANA region ids (the API rejects fixed offsets, API.md §A4), defaulted to the browser's `Intl.DateTimeFormat().resolvedOptions().timeZone`, displayed as "Europe/Lisbon (UTC+01:00 now)".
- **Temporal API:** cleaner than `Date` for `LocalDate`, but use it only if every browser of PRD §6 ships it by Phase 7 (verify then); until then, plain strings plus `Intl` are enough for display-only use.

### 4.5 Text expansion and layout
- Design for **+40 %** on labels and sentences relative to English, and up to **+100 %** on very short strings (one-word buttons, badges). German, Finnish and Russian are the usual stress cases; Hebrew is usually shorter than English but needs the same layout resilience.
- No fixed widths on buttons, badges, tabs or table headers; text wraps instead of truncating, except in dense table cells and seating chips, which truncate with an ellipsis and expose the full text in the accessible name and a tooltip.
- Navigation labels are short nouns; the sidebar width (15 rem) fits the longest English label + 40 %.
- Screens are checked with the `en-XA` pseudo-locale (§3.5).

### 4.6 Locale-sensitive comparisons
- Sorting is server-side (API.md §A3) for paged lists. Client-side sorts (table lists in seating, the meal options) use `Intl.Collator(locale, { sensitivity: 'base', numeric: true })` so "Table 10" sorts after "Table 9".
- Client-side search filtering (seating's unseated panel) uses the same normalization idea as the server (case- and accent-insensitive: NFD + strip combining marks + `toLocaleLowerCase`).
