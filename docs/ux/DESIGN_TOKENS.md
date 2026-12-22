# WeddingFlow — Design Tokens

| | |
|---|---|
| Status | **PROPOSED** (Phase 5, UX design) |
| Last updated | 2026-12-22 (the D-117 design foundation: palette, fonts, radius, elevation, motion; page polish part A: progress fills, the RSVP arrival, fine-pointer hover; design part B: page patterns for the signed-in app, §9.2) |
| Companions | [UX](UX.md) · [ACCESSIBILITY_AND_I18N](ACCESSIBILITY_AND_I18N.md) |
| Binding inputs | PRD §6 (WCAG 2.2 AA, EN/HE with RTL, responsive from 360 px); HLD §2 (React + TypeScript + Vite + Tailwind); API.md §A12 (CSP `style-src 'self'`, `font-src 'self'`, no third-party origins) |

One token set serves the couple portal and the public RSVP page (one bundle, HLD §3). Tokens have three tiers:

1. **Primitive** (`mulberry 700`): raw values. Only the semantic tier references them.
2. **Semantic** (`--wf-color-text-primary`): what components use. Light and dark mode swap values here.
3. **Component** (rare; `--wf-button-height-md`): only where a component needs a value that isn't a semantic token.

Components never use primitives or literal hex values. A lint rule (Stylelint `declaration-strict-value` or a Tailwind config with only the token palette) enforces this from Phase 7; the exact tool is a Phase 6 dependency-gate item.

---

## 1. Color

**D-117 (2026-12-22), "linen and mulberry".** The owner asked for an app that is attractive and
interactive but "gentle and comftarble to read". The palette is warm and low-glare for long
planning sessions: a linen page, warm-white cards, warm greys for text, and one confident accent,
mulberry, used sparingly (the primary button, the current navigation item, links, selection and the
focus ring). Status meaning never comes from the accent. It replaces the cool grey and plum of
Phase 5; the semantic token names are unchanged, so pages pick it up without edits.

### 1.1 Primitives
| Ramp | Light | Dark |
|---|---|---|
| Linen (neutrals) | `app #F7F4EF` · `canvas #FFFDFA` · `surface #F3EFE8` · `sunken #EBE5DC` · `border.subtle #E8E2D8` · `border.default #D9D0C3` | `app #141110` · `canvas #1C1916` · `surface #231F1B` · `sunken #2B2622` · `border.subtle #302A25` · `border.default #433B34` |
| Warm grey (text, boundaries) | `ink #2A2420` · `secondary #675D53` · `border.strong #857C70` | `ink #F2EDE6` · `secondary #B3A99E` · `border.strong #8A8075` |
| Mulberry (the accent) | `050 #F6E8EE` · `700 #8A3A5C` · `800 #702F4B` | `d-300 #EBA3C1` · `d-200 #F2BDD3` · `d-900 #3A2430` · `d-ink #2A0F1C` |
| Green (success) | `050 #E6F1E9` · `700 #2D6A47` | `d-300 #86D3A8` · `d-900 #17291F` |
| Amber (warning) | `050 #FBEFD9` · `700 #8A4B00` · `900 #5B3A00` | `d-300 #F0C36E` · `d-900 #2E2410` |
| Red (danger) | `050 #FBE8E5` · `700 #B0302A` | `d-300 #FF9C93` · `d-900 #351816` · `d-ink #2A0B08` |
| Blue (info) | `050 #E7EEF7` · `700 #2B5C93` | `d-300 #93BDF2` · `d-900 #16233A` |

### 1.2 Semantic color tokens

| Token | Light | Dark | Use |
|---|---|---|---|
| `color.bg.app` (new) | `#F7F4EF` | `#141110` | The page behind everything: the shell, the side navigation, the top bar |
| `color.bg.canvas` | `#FFFDFA` | `#1C1916` | Cards, inputs, dialogs, menus, toasts: the raised surfaces on the page |
| `color.bg.surface` | `#F3EFE8` | `#231F1B` | Quiet panels inside a page, table header rows, hover fills |
| `color.bg.sunken` | `#EBE5DC` | `#2B2622` | Seating canvas, segmented-control track, skeleton blocks |
| `color.bg.selected` | `#F6E8EE` | `#3A2430` | Selected rows and chips, the current settings link |
| `color.text.primary` | `#2A2420` | `#F2EDE6` | Body text, headings |
| `color.text.secondary` | `#675D53` | `#B3A99E` | Help text, metadata, placeholders |
| `color.text.accent` | `#8A3A5C` | `#EBA3C1` | Links, accent text, the current navigation item |
| `color.text.on-accent` | `#FFFFFF` | `#2A0F1C` | Text on `color.action.primary` |
| `color.action.primary` | `#8A3A5C` | `#EBA3C1` | Primary button fill |
| `color.action.primary-hover` | `#702F4B` | `#F2BDD3` | Hover/pressed |
| `color.action.danger` | `#B0302A` | `#FF9C93` | Destructive button fill (text `color.text.on-danger`: `#FFFFFF` / `#2A0B08`) |
| `color.status.{success,warning,danger,info}.text` | `#2D6A47` · `#8A4B00` · `#B0302A` · `#2B5C93` | `#86D3A8` · `#F0C36E` · `#FF9C93` · `#93BDF2` | Status text and icons |
| `color.status.{success,warning,danger,info}.subtle` | `#E6F1E9` · `#FBEFD9` · `#FBE8E5` · `#E7EEF7` | `#17291F` · `#2E2410` · `#351816` · `#16233A` | Badge, banner and inline-alert backgrounds |
| `color.border.subtle` | `#E8E2D8` | `#302A25` | Dividers and card edges (decorative only) |
| `color.border.default` (new) | `#D9D0C3` | `#433B34` | Edges of buttons and chips, whose text identifies them (decorative, no 3:1 needed) |
| `color.border.strong` | `#857C70` | `#8A8075` | Input, checkbox and card-as-control boundaries (3:1 on every background it sits on, §1.3) |
| `color.focus.ring` | `#8A3A5C` | `#EBA3C1` | Focus indicator (§1.5); now the accent, so focus reads as part of the brand |
| `color.readonly.banner.text` / `.bg` | `#5B3A00` / `#FBEFD9` | `#F0C36E` / `#2E2410` | The ARCHIVED/CANCELLED banner (UX §5.2) |
| `color.backdrop` (new) | `rgb(42 36 32 / 0.32)` | `rgb(0 0 0 / 0.55)` | The layer behind a modal dialog or the navigation drawer |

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

**Checked by a test.** `web/src/styles/tokens.test.ts` reads both themes from `tokens.css`, recomputes every pair below and fails under the threshold (224 tests, the relation group colours of §1.6 included). The rule for new pairs: every background a control can sit on is paired with `border.strong` and `focus.ring`; every background text can sit on is paired with `text.primary`, `text.secondary` and `text.accent`.

| Pair (foreground on background) | Light | Dark | Needed |
|---|---|---|---|
| `text.primary` on app / canvas / surface / sunken / selected | 13.96 / 15.08 / 13.36 / 12.23 / 12.90 | 16.14 / 15.03 / 14.05 / 12.85 / 12.23 | 4.5 |
| `text.secondary` on app / canvas / surface / sunken / selected | 5.86 / 6.33 / 5.61 / 5.13 / 5.42 | 8.13 / 7.57 / 7.08 / 6.48 / 6.16 | 4.5 |
| `text.accent` on app / canvas / surface / sunken / selected | 6.74 / 7.28 / 6.45 / 5.91 / 6.23 | 9.43 / 8.78 / 8.21 / 7.51 / 7.15 | 4.5 |
| `border.strong` on app / canvas / surface / sunken / selected | 3.74 / 4.04 / 3.58 / 3.28 / 3.46 | 4.86 / 4.52 / 4.23 / 3.87 / 3.68 | 3 |
| `focus.ring` on app / canvas / surface / sunken / selected | 6.74 / 7.28 / 6.45 / 5.91 / 6.23 | 9.43 / 8.78 / 8.21 / 7.51 / 7.15 | 3 |
| `text.on-accent` on `action.primary` | 7.39 | 8.91 | 4.5 |
| `text.on-accent` on `action.primary-hover` | 9.56 | 10.98 | 4.5 |
| `text.on-danger` on `action.danger` | 6.36 | 9.07 | 4.5 |
| `readonly.banner-text` on `readonly.banner-bg` | 9.00 | 9.26 | 4.5 |
| `status.success.text` on app / canvas / surface / `success.subtle` | 5.86 / 6.34 / 5.61 / 5.55 | 10.65 / 9.91 / 9.27 / 8.66 | 4.5 |
| `status.warning.text` on app / canvas / surface / `warning.subtle` | 6.20 / 6.70 / 5.94 / 5.98 | 11.40 / 10.61 / 9.92 / 9.26 | 4.5 |
| `status.danger.text` on app / canvas / surface / `danger.subtle` | 5.80 / 6.26 / 5.55 / 5.38 | 9.33 / 8.69 / 8.13 / 8.06 | 4.5 |
| `status.info.text` on app / canvas / surface / `info.subtle` | 6.27 / 6.77 / 6.00 / 5.88 | 9.67 / 9.00 / 8.42 / 8.09 | 4.5 |
| `text.primary` on success / warning / danger / info `subtle` | 13.21 / 13.45 / 12.96 / 13.10 | 13.13 / 13.10 / 13.94 / 13.50 | 4.5 |
| `border.strong` on success / warning / danger / info `subtle` (non-text) | 3.54 / 3.61 / 3.48 / 3.51 | 3.95 / 3.94 / 4.19 / 4.06 | 3 |
| `action.primary` (checked control fill) on `bg.selected` | 6.23 | 7.15 | 3 |
| `status.warning.text` as the full-table border on `bg.sunken` | 5.43 | 9.08 | 3 |
| `border.default` on canvas (decorative only, no threshold) | 1.50 | 1.59 | — |

Notes:
- The lowest light-theme ratios are `border.strong` on `bg.sunken` (3.28) and `text.secondary` on `bg.sunken` (5.13); anything new placed on `sunken` must be added to the test.
- `border.subtle` and `border.default` are decorative. Anything a user must perceive as a control boundary (inputs, checkboxes, radio rings, the table shapes on the seating canvas, selectable cards) uses `border.strong`. Buttons don't need a boundary: their text and fill identify them.
- The focus ring is drawn **outside** the control with a 2 px gap (`outline-offset: 2px`), so its adjacent color is the page or card, where it reaches ≥ 5.9:1, even around a mulberry button.
- In dark mode `action.primary` is lighter than its text (`#2A0F1C`), and the hover is lighter still, so the hover only gains contrast.
- Disabled controls are exempt from 1.4.3; they are drawn at 55 % opacity, and disabled actions on read-only weddings are **hidden or explained** (UX §5.2), not just dimmed.

### 1.4 Placeholders
Placeholder text is not used as a label and not used for essential hints (it disappears on input). Where shown, it uses `text.secondary` (≥ 5.1:1).

### 1.5 Focus indicator
`outline: 2px solid var(--wf-color-focus-ring); outline-offset: 2px;` on `:focus-visible`, never removed. Inside menus, list boxes and tabs, where a 2 px outside offset would be clipped, the ring is drawn 2 px inside the item. This satisfies 2.4.7 (AA); it also roughly follows the AAA 2.4.13 Focus Appearance geometry (a ≥ 2 px perimeter, ≥ 3:1 change), though AAA is not a target.

### 1.6 Relation group colours (D-121)
The seating page's group dots, legend chips and highlight rings (UX.md §6.10). Ten earthy hues that sit with "linen and mulberry", warm and cool alternating in this order so neighbouring groups differ, plus a neutral for "Not set" (the `border.strong` value, drawn as a ring, so it also differs by shape). Colours belong to the **relation** (D-121 follow-up, 2026-12-22): Family, Friends, Work and Other always take `group.1`…`group.4`, the couple's own relation types take `group.5`…`group.10` in id order (repeating past six), and a relation's sides share its hue and differ by the dot's shape (circle bride, square groom, diamond both sides, ring no side; `data-group-side` in `relations.css`). They are **non-text** marks: each reaches 3:1 against every background (app, canvas, surface, sunken, selected) in both themes, checked by `tokens.test.ts`; the meaning is always also in text. CSS: `--wf-color-group-1` … `-10` and `--wf-color-group-none`; an element with `data-group-colour="1…10"` (or `0`) gets the hue as `--wf-group` (`web/src/styles/relations.css`). The highlight tint is `color-mix(in srgb, var(--wf-group) 14%, transparent)` under text-primary, which keeps text contrast well above 4.5:1.

| Token | Light | Dark | Lowest ratio, light | Lowest ratio, dark |
|---|---|---|---|---|
| `group.1` (terracotta) | `#B4532A` | `#E8916A` | 3.98 | 5.89 |
| `group.2` (blue) | `#2F63B0` | `#8BB4F0` | 4.75 | 6.70 |
| `group.3` (olive) | `#5F7A1F` | `#A9C46A` | 3.91 | 7.32 |
| `group.4` (plum) | `#8E44A0` | `#D29BE0` | 4.81 | 6.44 |
| `group.5` (ochre) | `#8F6A00` | `#D9B350` | 3.97 | 7.13 |
| `group.6` (teal) | `#1D7A7A` | `#5CC8C8` | 4.07 | 7.15 |
| `group.7` (rose) | `#B8406A` | `#F094B5` | 4.21 | 6.51 |
| `group.8` (indigo) | `#5A4FB5` | `#A9A2F0` | 5.21 | 6.18 |
| `group.9` (green) | `#2F7D4F` | `#6FCF97` | 4.03 | 7.49 |
| `group.10` (brown) | `#8A5A3C` | `#CFA184` | 4.65 | 6.16 |
| `group.none` ("Not set", a ring) | `#857C70` | `#8A8075` | 3.28 | 3.68 |

The lowest ratio is against `bg.sunken` (light) or `bg.selected` (dark). Some hues sit close for colour-blind users (olive, green and teal; rose and terracotta): the legend's names, not the hue, carry the meaning.

---

## 2. Typography
**D-117:** two self-hosted variable fonts, both under the SIL Open Font License 1.1 and both with Latin **and Hebrew**, so the two languages share one voice:

- **Rubik** (interface): slightly rounded, warm and very legible at small sizes; its Hebrew is one of the best-drawn on Google Fonts. Weights 300–800.
- **Frank Ruhl Libre** (page titles, the couple's names, the product mark): a classic Hebrew-and-Latin book serif that gives the app its wedding character without a decorative script. Weights 300–900.

The files (`web/src/styles/fonts/*.woff2`, with `OFL-Rubik.txt` and `OFL-FrankRuhlLibre.txt`) are split by script with `unicode-range` (latin, latin-ext, hebrew), so a page downloads only what its text uses: about 35 kB (interface) and 44 kB (titles) for an English page, plus 9 kB and 19 kB when Hebrew appears. They are served from `'self'` (`font-src 'self'`) and declared in `fonts.css`; `font-display: swap` shows the system font until they arrive. No npm dependency. Alternatives considered: Assistant (Source Sans with Hebrew; calm but small and light in Hebrew), Heebo (Roboto with Hebrew; crisp but generic), Inter or Geist (no Hebrew, so Hebrew would fall back to a mismatched system face).

| Token | Value |
|---|---|
| `font.family.sans` | `'Rubik', system-ui, -apple-system, "Segoe UI", Roboto, "Noto Sans", "Noto Sans Hebrew", Arial, sans-serif` |
| `font.family.display` (new) | `'Frank Ruhl Libre', Georgia, "Times New Roman", "Noto Serif Hebrew", serif` (Tailwind `font-display`) |
| `font.family.mono` | `ui-monospace, "SF Mono", Menlo, Consolas, monospace` (links, trace ids) |
| `font.weight.regular / medium / semibold` | 400 / 480 / 580 (variable weights: Rubik's 500 and 600 read heavier than system faces) |
| `font.tracking.tight` (new) | `-0.01em` for headings (Tailwind `tracking-tight`) |

Type scale (rem-based so browser zoom and 1.4.4 Resize Text work):

| Token | Size / line height | Use |
|---|---|---|
| `font.size.xs` | 0.75 rem / 1.0 rem | Badges, captions (never body text) |
| `font.size.sm` | 0.875 rem / 1.375 rem | Table cells, help text, field labels |
| `font.size.md` | 1 rem / 1.625 rem | Body, inputs (≥ 16 px stops iOS Safari zooming on focus) |
| `font.size.lg` | 1.125 rem / 1.75 rem | RSVP page body on mobile, card titles |
| `font.size.xl` | 1.375 rem / 1.875 rem | Section headings, dialog titles, the couple's names in the side navigation |
| `font.size.2xl` | 1.875 rem / 2.375 rem | Page titles (display face), dashboard numbers |
| `font.size.3xl` | 2.375 rem / 2.875 rem | RSVP page couple names |

Rules: body line height 1.625 (≥ 1.5); prose is capped at `size.measure` (68 ch) per line; headings use `text-wrap: balance`, paragraphs `pretty`. Layouts must survive the 1.4.12 Text Spacing overrides (line height 1.5, letter spacing 0.12 em, word spacing 0.16 em) without clipping, so no fixed-height text boxes. Hebrew gets the same scale. Numbers in tables use `font-variant-numeric: tabular-nums` (applied to every `table` and `[data-numeric]` by the base styles).

## 3. Spacing (4 px base)
`space.0` 0 · `space.1` 0.25 rem · `space.2` 0.5 rem · `space.3` 0.75 rem · `space.4` 1 rem · `space.5` 1.25 rem · `space.6` 1.5 rem · `space.8` 2 rem · `space.10` 2.5 rem · `space.12` 3 rem · `space.16` 4 rem. (Tailwind compiles **only** these steps: `p-7` or `basis-7` produce nothing, see `web/README.md`.)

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
| `size.measure` (new) | 68 ch | Longest comfortable line for prose (Tailwind `max-w-measure`) |

## 4. Radius
`radius.sm` 6 px (badges' inner items, menu items, tabs) · `radius.md` 10 px (buttons, inputs) · `radius.lg` 16 px (cards, dialogs, menus, toasts) · `radius.full` 9999 px (chips, badges, avatars, round tables on the canvas). Softer than Phase 5's 4/8/12 px, for the calmer look of D-117. Corner radii use logical longhands (`border-start-start-radius`) when only some corners are rounded.

## 5. Elevation
Soft, layered shadows tinted with the warm ink color, so raised things look lifted, not outlined.

| Token | Light | Dark | Use |
|---|---|---|---|
| `elevation.0` | none | none | Flat content |
| `elevation.1` | `0 1px 2px rgb(42 36 32 / 0.05), 0 1px 3px rgb(42 36 32 / 0.05)` | `0 0 0 1px #302A25` | Cards, buttons, inputs, the current navigation item |
| `elevation.2` | `0 1px 3px rgb(42 36 32 / 0.06), 0 8px 24px -4px rgb(42 36 32 / 0.12)` | `0 0 0 1px #3D3630, 0 8px 24px -4px rgb(0 0 0 / 0.5)` | Popovers, menus, the dragged guest chip |
| `elevation.3` | `0 2px 6px rgb(42 36 32 / 0.06), 0 24px 56px -8px rgb(42 36 32 / 0.22)` | `0 0 0 1px #3D3630, 0 24px 56px -8px rgb(0 0 0 / 0.6)` | Dialogs, the drawer, toasts |

Dark mode leans on a 1 px light ring instead of shadows, which barely show on dark backgrounds. Shadow is never the only boundary of a control (`border.strong` does that).

## 6. Motion
**D-117.** Interactions should feel alive but never slow. The rules (in `web/src/styles/motion.css`):

- **Only `transform` and `opacity` animate**, never `transition: all`. Hover colour changes are instant (they happen tens of times a minute).
- **Should it animate at all?** Keyboard-driven and high-frequency actions don't: a key press gives no press scale, and nothing on the seating canvas animates while a guest is moved by keyboard.
- **Easing:** enter and exit use the strong ease-out; on-screen movement the ease-in-out; the side drawer the iOS-like drawer curve. Never ease-in (it delays the moment the user is watching).
- **Exits are faster than entrances.** Nothing starts from `scale(0)`: popovers from 0.95, dialogs from 0.96 plus a 8 px rise.
- **Origin-aware:** a popover grows from its trigger (React Aria's `--trigger-anchor-point`); a modal stays centred.
- **Interruptible:** transitions, not keyframes, for anything that can be reversed (React Aria retargets an overlay that is reopened mid-exit; a toast closed while entering reverses from where it is). Keyframes only for the one-shot page entrance and the skeleton pulse.
- **Entrances on first view only:** a page's title and content rise in once when the page mounts (40 ms apart), not when its data refetches.
- **Progress fills:** a progress bar is a full-width fill scaled to its value from the inline start (`wf-fill`, `scaleX`, so only `transform` moves; the origin mirrors in RTL). It grows in once when it mounts, 120 ms after the page's rise, and glides to a new value when a poll changes it. The text next to the bar carries the number.
- **One arrival per confirmation:** a moment that confirms what the user did (the RSVP page's "answers saved") may settle in once from `scale(0.9)` with the fade (`wf-arrive`). It is rare, so it may take a little longer than the UI's 240 ms.
- **Hover only for a fine pointer:** Tailwind's `hover:` is narrowed to `(hover: hover) and (pointer: fine)` in `index.css`, so a tap on a phone never leaves a sticky hover colour. The query checks the **primary** pointer only. The trade-off is on record: an iPad with a trackpad, or a touch-first convertible with a mouse attached, gets no hover styles (nothing depends on hover; every state also shows on focus or press). `(any-hover: hover) and (any-pointer: fine)` would give them hover, but would bring back the sticky hover on phones that report a secondary fine pointer, which is the failure this rule exists to stop.

| Token | Value | Use |
|---|---|---|
| `motion.duration.press` | 140 ms | Button press scale (`wf-press`, to 0.97) |
| `motion.duration.fast` | 150 ms | Small state changes |
| `motion.duration.popover` | 180 ms | Menus, selects, combobox lists, popovers |
| `motion.duration.base` | 200 ms | Toast and drawer exit, small panels |
| `motion.duration.dialog` | 240 ms | Dialog enter, the page entrance |
| `motion.duration.exit` | 150 ms | Dialog and popover exit |
| `motion.duration.drawer` | 320 ms | Navigation drawer enter |
| `motion.duration.toast` | 360 ms | Toast enter |
| `motion.duration.slow` | 320 ms | Snap-back of a rejected drop; a progress fill gliding to a new value |
| `motion.duration.fill` | 560 ms | A progress fill's one-time grow-in (`wf-fill`) |
| `motion.duration.arrive` | 420 ms | The one-time arrival of a confirmation mark (`wf-arrive`) |
| `motion.easing.out` | `cubic-bezier(0.23, 1, 0.32, 1)` | Enter, exit, press (Tailwind `ease-out`); `motion.easing.standard` is an alias |
| `motion.easing.in-out` | `cubic-bezier(0.77, 0, 0.175, 1)` | Movement on screen (Tailwind `ease-in-out`) |
| `motion.easing.drawer` | `cubic-bezier(0.32, 0.72, 0, 1)` | The drawer (Tailwind `ease-drawer`) |
| `motion.press-scale` · `popover-scale` · `dialog-scale` · `arrive-scale` · `rise` · `toast-offset` · `drawer-offset` | 0.97 · 0.95 · 0.96 · 0.9 · 8 px · 100 % · 100 % | How far things move; reduced motion sets them to "no movement" |

**Reduced motion** (`prefers-reduced-motion: reduce`) means fewer and gentler, not none: every movement and scale token becomes "none" (`1` or `0px`), so overlays, toasts and the page entrance only **fade**; the drawer fades instead of sliding; the skeleton stops pulsing; progress bars appear at their value without growing; the RSVP confirmation mark only fades in; the seating snap-back is instant (`motion.duration.slow` 0 ms) plus the text announcement; spinners become a static "Loading…" label. No parallax, no auto-playing animation, nothing flashes (2.3.1).

**Motion off** (`<html data-motion="off">`) sets every duration to zero. It is an automation hook: the E2E fixtures set it so assertions and axe never meet a half-faded overlay.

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
  --wf-color-bg-app: #F7F4EF;
  --wf-color-bg-canvas: #FFFDFA;
  --wf-color-text-primary: #2A2420;
  --wf-color-action-primary: #8A3A5C;
  --wf-color-focus-ring: #8A3A5C;
  --wf-space-4: 1rem;
  --wf-radius-md: 10px;
  --wf-motion-duration-popover: 180ms;
  /* … */
}
:root[data-theme="dark"] { /* explicit user choice */
  --wf-color-bg-canvas: #1C1916; --wf-color-text-primary: #F2EDE6; /* … */
}
@media (prefers-color-scheme: dark) {
  :root:not([data-theme="light"]) { /* follow the OS unless the user chose light */
    --wf-color-bg-canvas: #1C1916; /* … same values as [data-theme="dark"] */
  }
}
@media (prefers-reduced-motion: reduce) {
  :root { --wf-motion-press-scale: 1; --wf-motion-rise: 0px; /* … no movement; fades stay */ }
}
```

- **Theme choice:** "System / Light / Dark" in the account menu; stored in `localStorage` (`wf.theme`, no PII). It is applied by the external bundle's first module before React renders, so the CSP (`script-src 'self'`, no inline script) still holds; the brief flash on a cold load is avoided by `color-scheme` plus the canvas color being the same as the browser default in light mode.
- **Tailwind (in the HLD stack):** the Tailwind theme is configured to reference the variables (`colors: { canvas: 'var(--wf-color-bg-canvas)' … }`, `spacing` from `--wf-space-*`), and its default palette is removed, so a class like `bg-red-500` doesn't exist. Tailwind's output is a static stylesheet, which fits `style-src 'self'` (API.md §A12).
- **Seating canvas positions** are set through React's `style` prop (CSSOM, allowed by the CSP, API.md §A12 note); colors there still come from variables.
- **Emails** (rendered by the backend, HLD §6.3) can't use custom properties reliably in mail clients; the email templates inline the **light** values of the same tokens at build time.

### 9.1 Using the tokens in the web code (D-117)
The token-to-Tailwind table is in `web/README.md` ("Design tokens and Tailwind"); these are the classes and files the design foundation added:

| Token | Tailwind / file |
|---|---|
| `color.bg.app` | `bg-app` (the page; `bg-canvas` is for cards, inputs and overlays) |
| `color.border.default`, `color.backdrop` | `border-line` (buttons, chips), `bg-backdrop` (behind modals and the drawer) |
| `font.family.display`, `font.tracking.tight` | `font-display` (page titles), `tracking-tight` |
| `size.measure` | `max-w-measure` (68ch prose) |
| `motion.easing.*` | `ease-out`, `ease-in-out`, `ease-drawer`; durations as `duration-(--wf-motion-duration-popover)` etc. |

- **Fonts:** Rubik and Frank Ruhl Libre are woff2 files in `web/src/styles/fonts/` (SIL OFL 1.1, licences next to them), declared in `web/src/styles/fonts.css` and split by script with `unicode-range`. No npm package and no third-party origin.
- **Shared styles:** use `web/src/components/buttons.ts` (primary, secondary, danger, ghost, icon, row, links, segmented) and `web/src/components/surfaces.ts` (overlay, modal, popover, menu item and check mark, card, panel, badge tones, chip, tabs) instead of new class strings, plus the `EmptyState` and `Skeleton` components. `Page` takes an optional `description` and `actions` for the page header.
- **Motion (`web/src/styles/motion.css`):** only `transform` and `opacity` animate. React Aria overlays (menus, popovers, combobox lists, modals) animate through their `data-entering` / `data-exiting` attributes, so a page needs no code for it. A modal overlay of your own should use `overlayClass`; a side panel should carry `wf-drawer`. Press feedback is the `wf-press` class, already in the button styles. Never add `transition: all`, and never animate a keyboard-driven action.
- **Progress and arrival:** a progress bar is a track with a `wf-fill` child whose inline style is `transform: scaleX(value)` (the dashboard's `Bar`). `wf-arrive` is for one confirmation moment per flow, not for lists or repeated actions.
- **Status badges:** an invitation's display state has one look everywhere (`web/src/pages/invitations/invitationStates.tsx`): a badge tone and an icon per state, and the dashboard's bar segment colour matched by its legend swatch.
- **Hover:** write `hover:` (or React Aria's `data-hovered:`) as usual; both already ignore touch.
- **Tests:** the E2E fixtures set `<html data-motion="off">`, which zeroes every duration, so assertions and axe never meet a half-faded overlay. `web/e2e/motion.spec.ts` opts out (`test.use({ motion: 'on' })`) to check, with real transitions, that the account menu, a confirmation dialog, the navigation drawer and a toast animate and are removed after their exit; `web/src/shell/Toasts.test.tsx` covers the toast's timed exit path. `web/src/styles/tokens.test.ts` recomputes every contrast pair in §1.3; add a pair there when a new text or control colour meets a new background.

### 9.2 Page patterns for the signed-in app (design part B)
The signed-in screens follow one set of patterns, so each page starts and reads the same way. Calm and professional; readability first.

- **Shell:** the sidebar is its own column with a hairline at its inline end. At its top the wedding's **place card** (the couple's name in the display face and the date, on a small card with an inner hairline, like the place cards on the tables) is the one decorative element of the chrome. The active navigation item is `bg-selected` with accent text; the others are muted until hovered.
- **Page header (`Page`):** an optional way back above the title (`back`: the breadcrumb, or a `BackLink` with a start-pointing chevron, `web/src/components/BackLink.tsx`), the title in the display face (`text-2xl`, `text-3xl` from `bp.sm`), a one-line `description` at 68ch, and `actions` at the end of the title row with the **primary action first** (full width on a phone). A hairline separates the header from the content on every page.
- **Toolbars (`toolbarClass`):** above a list, finding (search, filters, quick filters, sort) at the start and the list's data actions (import, export) at the end as ghost buttons with icons. A toolbar's search box is `SearchInput` (a magnifier, the label as the placeholder and visually hidden; ACCESSIBILITY_AND_I18N §2.2 records the exception). Every control in a toolbar is `size.control-md` tall, so the row lines up.
- **Sections (`sectionCardClass`, `sectionTitleClass`, `sectionHelpClass`):** a page with several parts (a household: details, relation, members, invitation) gives each one a card with an `<h2>` at `text-lg`. A page's main form sits on `formCardClass` at about 42rem.
- **Tables (`tableWrapClass`, `tableHeadRowClass`, `tableHeadCellClass`, `tableCellClass`):** in a card, a quiet `text-xs` header, hairline rows, 16 px at the card's edges, no line under the last row. Long names wrap; the other columns don't. Loading shows `TableSkeleton` at the real row height, so the table doesn't move the page.
- **Lists of settings (tags, relation types):** one card with dividers, not a card per row.
- **Empty states (`EmptyState`):** an icon, one line on what is missing, and the action that fixes it.
- **Icons:** 16 px, stroke 1.5, inline SVG in `web/src/shell/icons.tsx`, always next to text (the text is the name). Directional icons carry `data-mirror`.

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
