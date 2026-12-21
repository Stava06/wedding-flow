# WeddingFlow — Design Tokens

| | |
|---|---|
| Status | **PROPOSED** (Phase 5, UX design) |
| Last updated | 2026-12-16 |
| Companions | [UX](UX.md) · [ACCESSIBILITY_AND_I18N](ACCESSIBILITY_AND_I18N.md) |
| Binding inputs | PRD §6 (WCAG 2.2 AA, EN/HE with RTL, responsive from 360 px); HLD §2 (React + TypeScript + Vite + Tailwind); API.md §A12 (CSP `style-src 'self'`, `font-src 'self'`, no third-party origins) |

One token set serves the couple portal and the public RSVP page (one bundle, HLD §3). Tokens have three tiers:

1. **Primitive** (`--wf-plum-700`): raw values. Only the semantic tier references them.
2. **Semantic** (`--wf-color-text-primary`): what components use. Light and dark mode swap values here.
3. **Component** (rare; `--wf-button-height-md`): only where a component needs a value that isn't a semantic token.

Components never use primitives or literal hex values. A lint rule (Stylelint `declaration-strict-value` or a Tailwind config with only the token palette) enforces this from Phase 7; the exact tool is a Phase 6 dependency-gate item.

---

## 1. Color

### 1.1 Primitives
| Ramp | Values used |
|---|---|
| Neutral (cool grey, slightly violet) | `050 #F6F5F7` · `100 #EDEBF0` · `200 #DEDBE3` · `400 #84808D` · `500 #77727F` · `600 #55525C` · `900 #1B1A1F` · dark: `d-950 #141317` · `d-900 #1D1B22` · `d-850 #26232C` · `d-200 #ABA7B5` · `d-050 #EEEDF2` |
| Plum (brand accent) | `050 #F6E7EF` · `700 #8A2C5A` · `800 #6F2148` · `d-300 #F09AC2` · `d-900 #3A1D2C` · `d-ink #1F0A15` |
| Green (success) | `050 #E6F4EC` · `700 #1E6B45` · `d-300 #7FD3A6` · `d-900 #16291F` |
| Amber (warning) | `050 #FDF1DC` · `700 #8A4B00` · `900 #5B3A00` · `d-300 #F2C46B` · `d-900 #2E2410` |
| Red (danger) | `050 #FCE9E7` · `700 #B3261E` · `d-300 #FF9C93` · `d-900 #351816` |
| Blue (info, focus) | `050 #E7F0FB` · `700 #1F5CA8` · `d-300 #8DBBF5` · `d-900 #15233A` |

Plum was chosen as a quiet, recognisably "wedding" accent that still reaches 8:1 on white. It is used sparingly: primary buttons, the current navigation item, links, selection. Status meaning never comes from the accent.

### 1.2 Semantic color tokens

| Token | Light | Dark | Use |
|---|---|---|---|
| `color.bg.canvas` | `#FFFFFF` | `#141317` | Page background, cards on the RSVP page |
| `color.bg.surface` | `#F6F5F7` | `#1D1B22` | Sidebar, table header rows, panels |
| `color.bg.sunken` | `#EDEBF0` | `#26232C` | Seating canvas, inputs' read-only background |
| `color.bg.selected` | `#F6E7EF` | `#3A1D2C` | Selected rows, the current nav item |
| `color.text.primary` | `#1B1A1F` | `#EEEDF2` | Body text, headings |
| `color.text.secondary` | `#55525C` | `#ABA7B5` | Help text, metadata, placeholders' replacement (see §1.4) |
| `color.text.accent` | `#8A2C5A` | `#F09AC2` | Links, accent text |
| `color.text.on-accent` | `#FFFFFF` | `#1F0A15` | Text on `color.action.primary` |
| `color.action.primary` | `#8A2C5A` | `#F09AC2` | Primary button fill |
| `color.action.primary-hover` | `#6F2148` | `#F6B8D4` | Hover/pressed |
| `color.action.danger` | `#B3261E` | `#FF9C93` | Destructive button fill (text `color.text.on-danger`: `#FFFFFF` / `#1F0A0A`) |
| `color.status.{success,warning,danger,info}.text` | `#1E6B45` · `#8A4B00` · `#B3261E` · `#1F5CA8` | `#7FD3A6` · `#F2C46B` · `#FF9C93` · `#8DBBF5` | Status text and icons |
| `color.status.{success,warning,danger,info}.subtle` | `#E6F4EC` · `#FDF1DC` · `#FCE9E7` · `#E7F0FB` | `#16291F` · `#2E2410` · `#351816` · `#15233A` | Badge and banner backgrounds |
| `color.border.subtle` | `#DEDBE3` | `#2F2C36` | Decorative dividers only (not a component boundary) |
| `color.border.strong` | `#84808D` | `#77727F` | Input, checkbox and card-as-control boundaries (needs 3:1 on every background it sits on, §1.3) |
| `color.focus.ring` | `#1F5CA8` | `#8DBBF5` | Focus indicator (§1.5) |
| `color.readonly.banner.text` / `.bg` | `#5B3A00` / `#FDF1DC` | `#F2C46B` / `#2E2410` | The ARCHIVED/CANCELLED banner (UX §5.2) |

Domain mappings (one place, so every screen agrees):

| Domain value | Token | Icon (always shown with the color, WCAG 1.4.1) |
|---|---|---|
| RSVP `ATTENDING` | `status.success` | check |
| RSVP `DECLINED` | `status.danger` | cross |
| RSVP `NO_ANSWER` | `text.secondary` on `bg.surface` | dashed circle |
| Seating `NEEDS_ATTENTION` (D-15) | `status.warning` | warning triangle |
| Invitation `NOT_SENT` / `SENDING` / `SENT` / `OPENED` / `RESPONDED` / `FAILED` / `REVOKED` | neutral / info / info / info / success / danger / neutral (struck) | dot / spinner (static under reduced motion) / paper plane / open envelope / check / warning / slashed link |
| Wedding `ARCHIVED` / `CANCELLED` | `readonly.banner` | lock |
| Table full (`seatsTaken = capacity`) | `status.warning` border + "Full" text | — |

### 1.3 Contrast ratios (WCAG 2.2 AA)
Computed with the WCAG 2.2 relative-luminance and contrast-ratio formulas (sRGB linearization, `(L1 + 0.05) / (L2 + 0.05)`), rounded to two decimals. Thresholds: **1.4.3** text 4.5:1 (3:1 for large text, ≥ 18 pt or ≥ 14 pt bold); **1.4.11** non-text UI boundaries and focus indicators 3:1 against adjacent colors [src: W3C WCAG 2.2 Recommendation, 12 Dec 2024, https://www.w3.org/TR/WCAG22/, checked 2026-12-16]. Every text pair below meets 4.5:1, so no token is "large text only".

| Pair (foreground on background) | Light | Dark | Needed |
|---|---|---|---|
| `text.primary` on `bg.canvas` | 17.30 | 15.88 | 4.5 |
| `text.primary` on `bg.surface` | 15.91 | 14.63 | 4.5 |
| `text.primary` on `bg.selected` | 14.49 | 12.95 | 4.5 |
| `text.secondary` on `bg.canvas` | 7.64 | 7.86 | 4.5 |
| `text.secondary` on `bg.surface` | 7.03 | 7.24 | 4.5 |
| `text.secondary` on `bg.sunken` | 6.46 | 6.57 | 4.5 |
| `text.accent` on `bg.canvas` | 8.11 | 8.90 | 4.5 |
| `text.accent` on `bg.surface` | 7.46 | 8.20 | 4.5 |
| `text.accent` on `bg.selected` | 6.80 | 7.26 | 4.5 |
| `text.on-accent` on `action.primary` | 8.11 | 9.08 | 4.5 |
| `text.on-accent` on `action.primary-hover` | 10.57 | — | 4.5 |
| `text.on-danger` on `action.danger` | 6.54 | 9.43 | 4.5 |
| `status.success.text` on `bg.canvas` / on `success.subtle` | 6.47 / 5.71 | 10.37 / 8.59 | 4.5 |
| `status.warning.text` on `bg.canvas` / on `warning.subtle` | 6.80 / 6.09 | 11.35 / 9.36 | 4.5 |
| `status.danger.text` on `bg.canvas` / on `danger.subtle` | 6.54 / 5.59 | 9.19 / 8.06 | 4.5 |
| `status.info.text` on `bg.canvas` / on `info.subtle` | 6.66 / 5.79 | 9.30 / 7.92 | 4.5 |
| `readonly.banner.text` on `readonly.banner.bg` | 9.17 | 9.36 | 4.5 |
| `border.strong` on `bg.canvas` / `bg.surface` (non-text) | 3.85 / 3.54 | 3.96 / 3.65 | 3.0 |
| `border.strong` on `bg.sunken` (seating canvas table outlines) / `bg.selected` (checkboxes on selected rows) | 3.25 / 3.23 | 3.31 / 3.23 | 3.0 |
| `border.strong` on `status.warning.subtle` / `status.danger.subtle` (checkboxes on import duplicate and error rows) | 3.45 / 3.29 | — | 3.0 |
| `focus.ring` on `bg.canvas` / `bg.surface` (non-text) | 6.66 / 6.13 | 9.30 / 8.57 | 3.0 |
| `focus.ring` on `bg.sunken` / `bg.selected` | 5.62 / 5.58 | 7.77 / 7.59 | 3.0 |
| `action.primary` (checked checkbox fill) on `bg.selected` | 6.80 | 7.26 | 3.0 |
| `status.warning.text` as the full-table border on `bg.sunken` | 5.75 | 9.48 | 3.0 |

Notes:
- `border.strong` was darkened from `#8B8794` (2.94:1 on `bg.selected`, 2.96:1 on `bg.sunken`, PR #14 review) to `#84808D`; it is now checked on every background a control boundary sits on, not only canvas and surface.
- `border.subtle` (1.37:1 on white) is decorative only. Anything a user must perceive as a control boundary (inputs, checkboxes, the table shapes on the seating canvas, selectable cards) uses `border.strong`.
- The focus ring against a plum button is only 1.22:1, so the ring is always drawn **outside** the control with a 2 px `bg.canvas` gap (`outline-offset: 2px`); the adjacent color is then the page background, where it reaches ≥ 6:1.
- `action.primary-hover` in dark mode (`#F6B8D4`) is lighter than the base, so `text.on-accent` (`#1F0A15`) only gains contrast.
- Disabled controls are exempt from 1.4.3, but we still use `text.secondary` for their labels and never rely on "greyed out" alone: disabled actions on read-only weddings are **hidden or explained** (UX §5.2), not just dimmed.
- Any new pair added in Phase 7 must be added to this table; a Vitest unit test over the token JSON (no new dependency: the formula is 10 lines) recomputes every row, including the `border.strong` and `focus.ring` pairs on `bg.sunken`, `bg.selected` and the status `subtle` backgrounds, and fails under the threshold. Rule for the test data: every background a control can sit on is paired with `border.strong` and `focus.ring`.

### 1.4 Placeholders
Placeholder text is not used as a label and not used for essential hints (it disappears on input). Where shown, it uses `text.secondary` (≥ 6.4:1).

### 1.5 Focus indicator
`outline: 2px solid var(--wf-color-focus-ring); outline-offset: 2px;` on `:focus-visible`, never removed. This satisfies 2.4.7 (AA); it also roughly follows the AAA 2.4.13 Focus Appearance geometry (a ≥ 2 px perimeter, ≥ 3:1 change), though AAA is not a target.

---

## 2. Typography
System font stack only: no web fonts, which keeps `font-src 'self'` trivially satisfied, needs no licence review, and every platform's default UI font covers Hebrew.

| Token | Value |
|---|---|
| `font.family.sans` | `system-ui, -apple-system, "Segoe UI", Roboto, "Noto Sans", "Noto Sans Hebrew", Arial, sans-serif` |
| `font.family.mono` | `ui-monospace, "SF Mono", Menlo, Consolas, monospace` (links, trace ids) |
| `font.weight.regular / medium / semibold` | 400 / 500 / 600 |

Type scale (1.2 ratio, rem-based so browser zoom and 1.4.4 Resize Text work):

| Token | Size / line height | Use |
|---|---|---|
| `font.size.xs` | 0.75 rem / 1.0 rem | Badges, captions (never body text) |
| `font.size.sm` | 0.875 rem / 1.25 rem | Table cells, help text |
| `font.size.md` | 1 rem / 1.5 rem | Body, inputs (≥ 16 px stops iOS Safari zooming on focus) |
| `font.size.lg` | 1.125 rem / 1.75 rem | RSVP page body on mobile, card titles |
| `font.size.xl` | 1.375 rem / 1.875 rem | Section headings |
| `font.size.2xl` | 1.75 rem / 2.25 rem | Page titles, dashboard numbers |
| `font.size.3xl` | 2.25 rem / 2.75 rem | RSVP page couple names |

Rules: body line height ≥ 1.5; layouts must survive the 1.4.12 Text Spacing overrides (line height 1.5, letter spacing 0.12 em, word spacing 0.16 em) without clipping, so no fixed-height text boxes. Hebrew gets the same scale; `font.family.sans` resolves to a Hebrew-capable face automatically. Numbers in tables use `font-variant-numeric: tabular-nums`.

## 3. Spacing (4 px base)
`space.0` 0 · `space.1` 0.25 rem · `space.2` 0.5 rem · `space.3` 0.75 rem · `space.4` 1 rem · `space.5` 1.25 rem · `space.6` 1.5 rem · `space.8` 2 rem · `space.10` 2.5 rem · `space.12` 3 rem · `space.16` 4 rem.

Applied only through logical properties (`padding-inline`, `margin-block-start`, `gap`), see [ACCESSIBILITY_AND_I18N §3](ACCESSIBILITY_AND_I18N.md#3-rtl-rules).

Sizing tokens tied to accessibility:

| Token | Value | Why |
|---|---|---|
| `size.target.min` | 24 px | WCAG 2.5.8 floor (AA) for dense desktop controls (row checkboxes, icon buttons in tables) |
| `size.target.comfortable` | 44 px | Every control on the RSVP page and on screens < 768 px (above the floor; matches common platform touch guidance) |
| `size.target.row` | 32 px | Small inline actions in list rows and cards (row menus, view toggles); above the 24 px floor on desktop. Phones still owe 44 px here: open for the design pass |
| `size.field.min` | 16 rem | Least width of a toolbar's search field before the buttons beside it wrap to the next line |
| `size.label.min` | 10 rem | Least width of a row's name (an unseated household, a member, an invite) before the actions beside it wrap |
| `size.control.md` | 40 px | Default button/input height on desktop |
| `size.sidebar` | 15 rem | Couple portal side navigation |
| `size.content.max` | 72 rem | Max content width; RSVP page uses `size.content.narrow` 36 rem |

## 4. Radius
`radius.sm` 4 px (badges, inputs) · `radius.md` 8 px (buttons, cards) · `radius.lg` 12 px (dialogs, RSVP cards) · `radius.full` 9999 px (chips, avatars, round tables on the canvas). Corner radii use logical longhands (`border-start-start-radius`) when only some corners are rounded.

## 5. Elevation
| Token | Light | Dark | Use |
|---|---|---|---|
| `elevation.0` | none | none | Flat content |
| `elevation.1` | `0 1px 2px rgb(27 26 31 / 0.08)` | `0 0 0 1px #2F2C36` | Cards, table cards on the canvas |
| `elevation.2` | `0 4px 12px rgb(27 26 31 / 0.12)` | `0 0 0 1px #3A3642, 0 4px 12px rgb(0 0 0 / 0.5)` | Popovers, menus, the dragged guest chip |
| `elevation.3` | `0 12px 32px rgb(27 26 31 / 0.18)` | `0 0 0 1px #3A3642, 0 12px 32px rgb(0 0 0 / 0.6)` | Dialogs, toasts |

Dark mode leans on a 1 px light ring instead of shadows, which barely show on dark backgrounds. Shadow is never the only boundary of a control (`border.strong` does that).

## 6. Motion
| Token | Value | Use |
|---|---|---|
| `motion.duration.instant` | 0 ms | — |
| `motion.duration.fast` | 120 ms | Hover, press, checkbox |
| `motion.duration.base` | 200 ms | Popover, toast enter, drawer |
| `motion.duration.slow` | 320 ms | Dialog, snap-back of a rejected drop |
| `motion.easing.standard` | `cubic-bezier(0.2, 0, 0, 1)` | Most transitions |
| `motion.easing.exit` | `cubic-bezier(0.4, 0, 1, 1)` | Leaving elements |

Under `@media (prefers-reduced-motion: reduce)` every duration token becomes `0.01ms` (not `0`, so `transitionend` handlers still fire), spinners become a static "Loading…" label, and the seating snap-back becomes an instant move plus the text announcement. No parallax, no auto-playing animation, nothing flashes (2.3.1).

## 7. Z-index
`z.base` 0 · `z.canvas-drag` 10 (dragged chip above tables) · `z.sticky` 100 (table headers, bulk-action bar) · `z.banner` 150 (read-only banner) · `z.nav` 200 (top bar, mobile drawer) · `z.popover` 300 (menus, comboboxes, tooltips) · `z.dialog` 400 · `z.toast` 500 · `z.skip-link` 600.

Sticky bars must not cover the focused element (2.4.11 Focus Not Obscured, AA): scrollable regions under sticky headers/footers set `scroll-padding-block` to the bar heights (`--wf-size-topbar`, `--wf-size-bulkbar`).

## 8. Breakpoints
Mobile-first `min-width` queries:

| Token | Min width | Layout |
|---|---|---|
| `bp.base` | 0 (designed from 360 px, PRD §6) | Single column; nav in a drawer; RSVP page native size; seating **view-only list** |
| `bp.sm` | 600 px | Two-column forms; RSVP cards get side padding |
| `bp.md` | 768 px | Guest list as a table (cards below); seating list view becomes **editable** through menus |
| `bp.lg` | 1024 px | Persistent sidebar; **seating canvas** with drag-and-drop (PRD §6: editing optimized for ≥ 1024 px) |
| `bp.xl` | 1440 px | Wider content; seating side panel always open |

Reflow (1.4.10): every screen works at 320 CSS px (a 1280 px window at 400 % zoom) without two-dimensional scrolling, except the seating canvas and wide data tables, which are allowed two-dimensional scrolling as content "which requires two-dimensional layout" (1.4.10 exception). Both have a list alternative that reflows.

---

## 9. Mapping to CSS custom properties
Tokens live in one source file, `web/src/styles/tokens.css` (Phase 7), as custom properties. Naming: `--wf-<category>-<path>` with dots replaced by dashes (`color.text.primary` → `--wf-color-text-primary`).

```css
:root {
  color-scheme: light dark;
  --wf-color-bg-canvas: #FFFFFF;
  --wf-color-text-primary: #1B1A1F;
  --wf-color-action-primary: #8A2C5A;
  --wf-color-focus-ring: #1F5CA8;
  --wf-space-4: 1rem;
  --wf-radius-md: 8px;
  --wf-motion-duration-base: 200ms;
  /* … */
}
:root[data-theme="dark"] { /* explicit user choice */
  --wf-color-bg-canvas: #141317; --wf-color-text-primary: #EEEDF2; /* … */
}
@media (prefers-color-scheme: dark) {
  :root:not([data-theme="light"]) { /* follow the OS unless the user chose light */
    --wf-color-bg-canvas: #141317; /* … same values as [data-theme="dark"] */
  }
}
@media (prefers-reduced-motion: reduce) {
  :root { --wf-motion-duration-fast: 0.01ms; --wf-motion-duration-base: 0.01ms; --wf-motion-duration-slow: 0.01ms; }
}
```

- **Theme choice:** "System / Light / Dark" in the account menu; stored in `localStorage` (`wf.theme`, no PII). It is applied by the external bundle's first module before React renders, so the CSP (`script-src 'self'`, no inline script) still holds; the brief flash on a cold load is avoided by `color-scheme` plus the canvas color being the same as the browser default in light mode.
- **Tailwind (in the HLD stack):** the Tailwind theme is configured to reference the variables (`colors: { canvas: 'var(--wf-color-bg-canvas)' … }`, `spacing` from `--wf-space-*`), and its default palette is removed, so a class like `bg-red-500` doesn't exist. Tailwind's output is a static stylesheet, which fits `style-src 'self'` (API.md §A12).
- **Seating canvas positions** are set through React's `style` prop (CSSOM, allowed by the CSP, API.md §A12 note); colors there still come from variables.
- **Emails** (rendered by the backend, HLD §6.3) can't use custom properties reliably in mail clients; the email templates inline the **light** values of the same tokens at build time.

---

## 10. Component approach (recommendation for the Phase 6 dependency gate)
Nothing is added now; this is the recommendation the dependency gate should decide on. The fixed constraints: React + TypeScript, Tailwind (HLD §2), CSP without `'unsafe-inline'` for styles (API.md §A12), WCAG 2.2 AA including a drag-and-drop alternative (SEAT-3), RTL (PRD §6), and a solo developer.

| Option | Pros | Cons |
|---|---|---|
| **A. React Aria Components (Adobe) + Tailwind + tokens** (recommended) | Unstyled, accessible primitives with keyboard and screen-reader behavior built in, including the ones we need most: combobox, listbox, grid list with multi-select, menu, dialog, date field, and **drag-and-drop with keyboard and screen-reader support** (useful for SEAT-3). Locale-aware: RTL keyboard behavior and date/number formatting through its internationalized packages. Styling through `className` with render props or data attributes, which fits Tailwind and a static stylesheet | Larger API to learn; more JavaScript than a hand-rolled minimum; some components are opinionated about structure. Exact package set, licence and version to verify at the gate |
| B. Radix Primitives + Tailwind (the shadcn/ui pattern) | Popular; good dialog, popover, menu, tabs; copy-in components give full ownership | No drag-and-drop, so seating needs another library (for example dnd-kit) and its own announcements; fewer form primitives (date field, combobox) |
| C. Full styled kit (MUI, Chakra, Mantine) | Fastest to a working screen; many components | All: their own theme system duplicates our tokens and fights Tailwind, and they ship a heavy bundle to the mobile RSVP page. **MUI and Chakra** style through Emotion, which injects `<style>` tags that each need a nonce [src: MUI "Content Security Policy" guide, https://mui.com/material-ui/guides/content-security-policy/, 2026-12-16]; Caddy serves static files, so there is no per-response nonce and `style-src 'self'` would need `'unsafe-inline'`. **Mantine** (v7+) uses CSS modules [src: https://mantine.dev/styles/css-modules/, 2026-12-16], so it has no CSP problem; it's rejected on the theming, Tailwind and bundle grounds only |
| D. Hand-written components + CSS Modules | Zero dependencies; smallest bundle | Accessible combobox, grid selection and drag-and-drop are each weeks of work and a classic source of a11y bugs |

**Recommendation: A.** The Phase 6 gate should verify under the real CSP (a production build served with API.md §A12's headers) that the chosen components inject no `<style>` elements at runtime; any violation shows up as a CSP report in the browser console. It is the only option that covers the hardest a11y requirement (SEAT-3 drag-and-drop with a keyboard alternative) and RTL-aware keyboard handling without a second library, and its unstyled approach keeps the token system authoritative. Tailwind stays the styling layer (already in the HLD stack); CSS Modules are not needed. The RSVP page imports only the few primitives it uses (radio group, text field, select or radio group for meals, dialog), so its bundle stays small; the gate should set a size budget (proposal: ≤ 120 kB gzipped JavaScript for the `/rsvp` route).

**Decided:** option A, React Aria Components + Tailwind with the tokens as CSS variables (D-59). The CSP verification found two constant `<style>` elements React Aria injects (pressable, and iOS modal scroll containment); they are allowed by SHA-256 hash in `style-src`, without `'unsafe-inline'` (D-61, API.md §A12), and `pnpm check:csp:browser` checks it in desktop Chrome and emulated iOS WebKit. RSVP budget: **~120 kB gzipped** through a separate `/rsvp` Vite entry without React Router or TanStack Query (D-63, UX.md §6.15).
