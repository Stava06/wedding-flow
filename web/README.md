# WeddingFlow web (SPA)

The couple portal and the public RSVP page, served as one bundle (HLD §3). React 19 + TypeScript
(strict) + Vite 8, React Aria Components + Tailwind 4 on the design tokens (D-59), TanStack Query 5,
React Router 8 (D-64), react-intl (D-60), and an Orval-generated API client (D-51).

Built so far: the app shell, routing, theming, i18n and the API layer (scaffold), slice 7.1's
sign-in, `/app` entry and sign-out, and slice 7.2's weddings: the wedding list, creating a wedding,
settings (details, meal options), members, co-owner invites, cancel/delete, and accepting an invite
on `/invite#<token>`, slice 7.3's guests: the guest list, households and guests, tags, the CSV
export and the CSV import wizard, and slice 7.4's invitations: the invitations list, send, copy link,
revoke and regenerate, also in the household editor. Other screens are placeholders until their slice.

## Commands

Node 26 and pnpm 9 (`packageManager` in `package.json`).

| Command | What it does |
|---|---|
| `pnpm install` | Install the exact pinned versions from `pnpm-lock.yaml` |
| `pnpm dev` | Dev server on http://localhost:5173. `/api`, `/oauth2`, `/login`, `/logout` are proxied to the BFF on `localhost:8080` |
| `pnpm lint` | ESLint (flat config, `typescript-eslint` strict type-checked, React Hooks, RTL class rule) |
| `pnpm typecheck` | `tsc --noEmit` for the app, the config files and `e2e/` |
| `pnpm test` | Vitest + Testing Library + axe-core (jsdom) |
| `pnpm build` | Production build into `dist/` |
| `pnpm preview` | Serves `dist/` on http://localhost:4173 **with the production CSP** and `Referrer-Policy: no-referrer` |
| `pnpm check:csp` | Static check of `dist/`: no inline scripts/styles/handlers, no `eval` |
| `pnpm check:csp:browser` | Loads the build in headless Chrome under the production CSP, as desktop Chrome and as emulated iOS WebKit; answers `getMe` with a synthetic user (DevTools Fetch domain, no backend); exercises the signed-in shell; fails on any violation or a `<style>` the CSP doesn't allow by hash |
| `pnpm test:e2e` | Playwright (Chromium) against `vite preview` of `dist/` with the production CSP and an in-memory fake BFF; the main flows plus axe (with contrast) on every slice 7.2, 7.3 and 7.4 route and state in light and dark; plus an RTL run on the dev server. **Run `pnpm build` first**; once, `pnpm exec playwright install chromium` |
| `pnpm test:stack` | Playwright smoke test of the **running full local stack** (root README, [Run the full stack](../README.md#run-the-full-stack)): registers a new user through Keycloak, verifies the email through Mailpit's API, sets the password, creates a wedding, signs out to `/signed-out`; fails on a CSP violation on our origin. Manual only, not in CI. `WF_STACK_PORT`/`WF_MAILPIT_UI_PORT` for other ports |
| `pnpm api:generate` | Orval: `../contracts/openapi.yaml` → `src/api/generated/` (not committed). **Run it after `pnpm install`** and after every contract change: the app imports the generated hooks. Fails if the spec is missing |

CI (`.github/workflows/ci.yml`) runs the web jobs in parallel when a change touches `web/`,
`contracts/`, `docs/api/` or `infra/`; each starts with the shared setup in `.github/actions/setup-web`
(install with a frozen lockfile, `api:generate`). `web-checks` runs lint, typecheck, build and both
CSP checks; `web-unit` runs `test` (Vitest); `web-e2e` builds, runs `playwright install --with-deps
chromium` and `test:e2e`, split into two shards (`--shard=1/2`, `--shard=2/2`) on separate runners,
and uploads the traces of failed tests as an artifact.

### Production image
`web/Dockerfile` builds the SPA (pnpm, `api:generate`, `build`) and serves `dist/` with the standard
Caddy image and `infra/caddy/Caddyfile` (history fallback, the CSP of `csp.ts` plus the Keycloak
origin in `form-action`, the API.md §A12 headers, `/api`, `/oauth2`, `/login`, `/logout` proxied to the
BFF). `src/test/cspCaddy.test.ts` fails if the Caddyfile's CSP drifts from `csp.ts`. It runs as the
`web` service of the full local stack.

### Running against the backend
Start the Compose stack and the backend (see `backend/README.md`), then `pnpm dev`. The proxy keeps
the `Host` header (`changeOrigin: false`), so Spring builds the OAuth2 `redirect_uri` on the dev
server's origin and the session and `__Host-XSRF-TOKEN` cookies land on it. Browsers treat
`http://localhost` as a secure context, so the `Secure` / `__Host-` cookies work without TLS.

## Layout

```
src/
  main.tsx              entry: applies theme + locale, then renders (no inline script needed)
  app/                  providers and the route table (UX.md §2.2)
  pages/                landing (getMe probe), /app entry, signed-out, not-found, weddings list,
                        create wedding, /invite; settings/ (details, meals, members, danger);
                        wedding/ (the wedding form model and fields)
  components/           buttons, form fields, confirm dialog, error summary, badges
  shell/                layouts (public, portal, wedding), account menu, skip link, live regions,
                        Page (title + focus on navigation), error panel, 401 handling and the
                        session-expired dialog, the unsaved-changes registry ("Copy my changes"),
                        toasts, the wedding context (getWedding) and the read-only banner
  api/http/             fetch wrapper = Orval mutator; RFC 9457 types
  api/queryClient.ts    TanStack Query defaults (retries, polling only while visible)
  api/me.ts             useMe (getMe), display name, /app routing, CSRF cookie bootstrap
  api/session.ts        login/logout paths, wf.returnTo, sign-in navigation
  api/invite.ts         the co-owner invite token: fragment capture, per-tab storage, clearing
  api/weddingAccess.ts  what a role may do on a wedding of a given status
  api/problemMessages.ts  Problem Details codes and field errors → catalog messages
  api/generated/        Orval output (git-ignored)
  i18n/                 en.json catalog, react-intl provider, rich-text tags, locale resolution
  theme/                System / Light / Dark preference
  styles/               tokens.css (DESIGN_TOKENS §9), index.css (Tailwind theme = tokens)
```

## Design tokens and Tailwind

`src/styles/tokens.css` is the single source of the token values (`--wf-*`, DESIGN_TOKENS §9).
`src/styles/index.css` resets **every** Tailwind default namespace and maps the theme onto the
variables (`@theme inline`), so only token classes exist: `bg-red-500`, `p-7` or `rounded-xl` don't
compile to anything.

| Token | Tailwind |
|---|---|
| `color.bg.app/canvas/surface/sunken/selected` | `bg-app` (the page), `bg-canvas` (cards, inputs, overlays), `bg-surface`, `bg-sunken`, `bg-selected` |
| `color.text.primary/secondary/accent` | `text-fg`, `text-fg-muted`, `text-fg-accent` |
| `color.text.on-accent/on-danger` | `text-on-accent`, `text-on-danger` |
| `color.action.primary/primary-hover/danger` | `bg-accent`, `bg-accent-hover`, `bg-danger` |
| `color.status.*.text` / `.subtle` | `text-success-fg` … / `bg-success-subtle` … |
| `color.border.subtle/default/strong`, `color.focus.ring`, `color.backdrop` | `border-line-subtle`, `border-line` (buttons, chips), `border-line-strong` (inputs, control boundaries), `outline-focus`, `bg-backdrop` |
| `color.readonly.banner.text/bg` | `text-readonly-fg`, `bg-readonly-bg` |
| `space.0…16` | `p-4`, `gap-2`, `ms-3`, … (only the token steps) |
| `size.target.min/comfortable`, `size.control.md`, `size.sidebar`, topbar | `min-h-target-min`, `min-h-target`, `size-control`, `w-sidebar`, `h-topbar` |
| `size.content.max/narrow`, `size.measure` | `max-w-content`, `max-w-narrow`, `max-w-measure` (68ch prose) |
| `font.family.sans/display/mono`, `font.tracking.tight` | `font-sans` (Rubik, the default), `font-display` (Frank Ruhl Libre: page titles), `font-mono`, `tracking-tight` |
| `font.size.xs…3xl` | `text-xs` … `text-3xl` (with their line heights) |
| `radius.*`, `elevation.1…3` | `rounded-sm/md/lg/full`, `shadow-1/2/3` |
| `z.*` | `z-(--wf-z-nav)` etc. |
| `motion.easing.*` | `ease-out`, `ease-in-out`, `ease-drawer` (durations: `duration-(--wf-motion-duration-popover)` etc.) |
| `bp.sm/md/lg/xl` (600/768/1024/1440 px) | `sm:`, `md:`, `lg:`, `xl:` |

- **Fonts (D-117):** Rubik and Frank Ruhl Libre are self-hosted woff2 files in `src/styles/fonts/`
  (SIL OFL 1.1, licences next to them), declared in `src/styles/fonts.css` and split by script with
  `unicode-range`; no npm package and no third-party origin (`font-src 'self'`).
- **Shared styles:** use `components/buttons.ts` (primary, secondary, ghost, icon, row, segmented)
  and `components/surfaces.ts` (overlay, modal, popover, menu item, card, panel, badge, chip, tabs)
  instead of new class strings, plus `EmptyState` and `Skeleton`. `Page` takes an optional
  `description` and `actions` for the page header.
- **Motion (D-117, `src/styles/motion.css`):** only `transform` and `opacity` animate. React Aria
  overlays (menus, popovers, combobox lists, modals) animate through their `data-entering` /
  `data-exiting` attributes, so a page needs no code for it; press feedback is the `wf-press` class
  (already in the button styles). Reduced motion keeps the fades and drops the movement. The E2E
  fixtures set `<html data-motion="off">`, which zeroes every duration.
- **Themes (D-56):** light, dark, or follow the OS. The choice is stored in `localStorage`
  (`wf.theme`) and applied as `data-theme` on `<html>` by `main.tsx` before React renders. The dark
  values appear twice in `tokens.css` (explicit choice and OS preference); a test fails if they drift.
- **RTL:** use logical classes only (`ms-*`, `pe-*`, `start-*`, `text-start`, `border-e`). ESLint
  rejects physical ones (`ml-*`, `pr-*`, `left-*`, `text-left`, …) in `className`. Directional icons
  get `data-mirror`. In development the language menu offers `en-XB`, an RTL pseudo-locale
  (ACCESSIBILITY_AND_I18N §3.5).
- **Focus:** the token ring on `:focus-visible` / `[data-focus-visible]` is global and never removed.

## Content Security Policy

Production: `script-src 'self'; style-src 'self'` plus two hashes, with no `'unsafe-inline'`
(API.md §A12, set by Caddy; the policy is in `csp.ts`). Rules for this code base:
- No inline `<script>` or `<style>`, no `style="…"` in `index.html`. React's `style` prop is fine (it
  goes through the CSSOM, which `style-src` doesn't govern).
- No `dangerouslySetInnerHTML` (ESLint rule; THREAT_MODEL TM-I6).
- React Aria injects two constant `<style>` elements: `usePress` (every pressable) and, on iOS/iPadOS
  WebKit only, `usePreventScroll` (every open modal). They are allowed by SHA-256 hash in
  `style-src` (D-61, `csp.ts`). React Aria skips both under `NODE_ENV=test`, so only
  `check:csp:browser` sees them: its iOS pass fails if the iOS style doesn't appear (the emulation
  stopped working) and both passes fail on any violation. After a React Aria upgrade that changes
  either text, update the hash in `csp.ts` and API.md §A12 together: `src/test/cspDoc.test.ts`
  fails if the `style-src` (and the other core directives) of §A12 and `csp.ts` differ (it reads
  `docs/api/API.md` with Node's `fs`: Vite's `?raw` import refuses files outside its workspace root).

## API layer

`src/api/http/fetcher.ts` (`apiFetch`) is the only way the SPA talks HTTP, and the Orval mutator:
- `credentials: 'same-origin'`; nothing cross-origin.
- **CSRF (D-45):** on `POST/PUT/PATCH/DELETE` to our own origin, the `__Host-XSRF-TOKEN` cookie is
  echoed in `X-XSRF-TOKEN`, read at send time (Spring rotates it after login and logout). A malformed
  cookie counts as absent. Sign-out posts the same raw value as `_csrf` (D-62). A write rejected
  with 403 `csrf` (the cookie expired or rotated in another tab) calls `getMe` once for a fresh
  cookie and is retried once with it; a second 403 is thrown.
- **Problem Details:** every non-2xx rejects with `ApiProblemError` (`status`, `code`, `traceId`,
  `errors[]`, type-specific `extensions`). Non-Problem bodies (a proxy's 502) get `code = HTTP_<status>`.
  The UI switches on `code`, never on `title`/`detail`. Network failures reject with `ApiNetworkError`.
- **D-36:** a 503 with `Retry-After` ≤ 10 s is retried **once** after the delay. A longer
  `Retry-After` isn't waited out: the error is thrown with `retryAfterSeconds`. Longer policies (the
  `Idempotency-Key` endpoints: up to 3) belong to the mutation that needs them.
- `ErrorType` (exported for Orval) makes the generated hooks' error type `ApiProblemError | ApiNetworkError`.
- **401:** `setUnauthenticatedHandler` registers the reaction; the shell's `useSessionExpiry`
  (UX.md §8.3) signs in again at once for reads (remembering the router path in `wf.returnTo`, never
  `/app` or a query) and shows a "session ended" dialog for writes, or for any 401 while a form is
  dirty. Public routes (`/`, `/rsvp`, `/invite`, `/signed-out`) ignore 401.

### Sign-in, `/app` and sign-out (slice 7.1)
- **Sign-in** is a top-level navigation to `/oauth2/authorization/keycloak` (the BFF's
  `oauth2Login().loginPage`); after login the BFF always redirects to `/app` (API.md §A14).
- **`/app`** shows a skeleton while `getMe` provisions the user, then goes to `wf.returnTo` if set,
  else by wedding count: 0 → `/weddings/new`, 1 → its dashboard, more → `/weddings` (UX.md §2.2).
  A non-401 failure shows the error panel (message by error class, "Try again", `traceId`; only the
  message is `role="alert"`).
- **`wf.returnTo` is validated on write and on read** (`isLocalPath`, THREAT_MODEL TM-E7): a path
  starting with exactly one `/`, no control characters, resolving to our own origin; never `/app`
  or `/app/`. A tampered value is dropped and `/app` routes by wedding count.
- **Sign-in loop guard:** `signIn()` stores `wf.signInAt` (a timestamp). A 401 on `/app` within
  30 s of it means the session didn't stick (cookie not stored, proxy misconfigured): `/app` shows
  "We couldn't keep you signed in" with "Try again" (a new, deliberate sign-in) instead of
  redirecting through Keycloak's SSO forever. A successful `getMe` on `/app` clears it.
- **The portal shell** calls `getMe` (`useMe`, 60 s stale time) on every portal page: it checks the
  session, bootstraps the `__Host-XSRF-TOKEN` cookie (API.md §A10) and shows "Signed in as
  `<bdi>`name`</bdi>`" (display name, else email) next to the account menu.
- **The landing page** probes `getMe` once (no retry): signed in → `/app`; 401 → stays.
- **Sign-out** is `SignOutForm`: a top-level POST to `/logout` with the raw cookie value in `_csrf`
  (D-62). If the cookie is missing, one `getMe` call sets it first; if that fails (other than 401),
  a visible error replaces the silent no-op. It clears `wf.invite` and writes
  `wf.signedOut` so other tabs show `/signed-out`. The BFF then sends the browser through Keycloak's
  end-session endpoint back to the fixed `post_logout_redirect_uri` **`/signed-out`** (D-68).
- **`/signed-out`** confirms the sign-out and links "Sign in again" (top-level, BFF login start). It
  makes no API call and never redirects on its own, even if a session still exists.
- **Session expired with unsaved changes (D-53):** forms call `useUnsavedChanges(() => text)` while
  dirty. The dialog then offers "Copy my changes" (clipboard, plain text) next to "Sign in again";
  nothing is stored in the browser.

TanStack Query defaults (`api/queryClient.ts`): reads retry up to 3 times on network errors, 408
and 5xx except 501/503 (so nothing stacks on the D-36 retry); mutations are not retried; polling
stops while the tab is hidden.

### Weddings, members and invites (slice 7.2)
- **Wedding context:** `WeddingLayout` loads `getWedding` for `/weddings/:id/*`, shows the name, date
  and status, a read-only banner for `ARCHIVED`/`CANCELLED` (with the ownerless line and its
  anonymization date when no OWNER is left, UX.md §5.2), a toast when my role changed, and the
  not-found page for a wedding I can't access. Pages read it with `useCurrentWedding()`.
- **Code splitting:** create, settings, members and cancel/delete are `React.lazy` routes
  (`lazyRoute()` in `app/routes.tsx`: a Suspense skeleton from `shell/LazyPage.tsx`). Vite emits
  them as same-origin chunks, so the CSP doesn't change. `/invite` stays in the main chunk (its
  token must leave the URL before any round trip). If a chunk can't load (typically stale hashes
  after a deploy), the route's `errorElement` (`shell/RouteError.tsx`) shows "This page couldn't
  load" with Reload inside the shell; the root route has a last-resort one. The error's own text
  is never shown.
- **Roles:** `permissionsOf(wedding)` decides what is shown: `VIEWER`s see settings as text; only
  `OWNER`s see invites, role controls and Cancel or delete. A read-only wedding hides every write,
  but role changes and leaving stay (D-47). The backend enforces all of it; the UI only hides.
- **Errors:** `problemMessages.ts` maps `code` and `errors[].pointer`/`code` to catalog messages
  next to their fields (with an error summary); `useActionError` shows the rest as an error toast
  (with `traceId` for 5xx) and refetches the wedding and `getMe` after `role`, `wedding-archived`,
  `wedding-not-planning` or `not-found`.
- **Optimistic locking (UX.md §8.1):** the details form sends only changed fields with `version`.
  On 409 `stale-version` it reloads the wedding, takes their changes to fields I didn't touch, and
  asks "Use theirs / Keep mine" only where both of us changed a field. The fields are read-only
  while a save is in flight, so nothing typed then is lost when the saved values come back.
- **Meal-option order:** up/down swaps the `sortOrder` of the option and its neighbour (two
  PATCHes); a tie is broken with one PATCH of the moved option.
- **Toasts** (`shell/Toasts.tsx`): success 6 s, info 8 s, errors stay until dismissed; paused while
  hovered or focused; duplicates within 5 s are merged; at most 3; each one is also announced.
- **Co-owner invite (API.md §B2, UX.md §12):** `main.tsx` takes the token out of the fragment with
  `history.replaceState` before React or any request runs (`InvitePage` repeats it, idempotently,
  for in-app navigations), keeps it in this tab's `sessionStorage` (`wf.invite`,
  at most 1 h) through sign-in, and sends it only in the body of `acceptMemberInvite`. It is never
  logged or put in a URL. Outcomes (UX.md §6.16): 404 (and any other non-retryable 4xx) shows the
  same "this invite can't be used" screen for every cause (D-26), with the signed-in email and
  "Sign out and use another account"; 429 says to wait; both delete the token. A network error or
  5xx shows "Try again" and keeps it. A 401 on the accept (the session ended after `getMe`) shows
  the sign-in prompt, keeps the token and sends nothing more until the user signs in. A malformed
  fragment is rejected at once, signed in or not, without a request.

### Guests, households, tags, import and export (slice 7.3)
- **Guest list** (`pages/guests/GuestListPage.tsx`, UX.md §6.5): facet filters (RSVP, seating, age
  group, origin, tags), sort and page live in the query string (enum values and ids only); the name
  search is sent in the body of `searchGuests` and is kept only in memory (G-4, §12), never in a URL
  or storage. 50 per page, polling every 15 s while visible and no dialog is open. EDITOR+ get Add
  household, Import, and the bulk bar (add/remove tag with inline create, move with each guest's
  `version` and `fromHouseholdId`, delete with a named `alertdialog`); 409 `stale-version` on a move
  highlights `staleIds` and drops them from the selection. Selection is per page and filter set.
- **Export** (`api/guests.ts`): `exportGuests` through `apiFetch` (so 401/429/503 get the normal
  handling), then a Blob download through a temporary `<a download>`. `Response.text()` drops the
  server's UTF-8 BOM, so the Blob adds it back (D-72). EDITOR+ on every status, including read-only
  weddings (D-42, D-37).
- **Households** (`HouseholdPage.tsx`, `NewHouseholdPage.tsx`, §6.6): details with `version` and the
  §8.1 merge (`versionedForm.tsx`, shared with the guest panel), `ALLOWANCE_BELOW_PLUS_ONES` on its
  field; members with RSVP and seat joined from `listGuests?householdId=`; a side panel to add, edit,
  erase (EDITOR+, every status) or delete a member; "Delete household…". A new household is one
  `createHousehold` with up to 20 inline members; `/guests/<i>/<field>` pointers map to member `i`.
- **Tags** are the third settings tab (`settings/TagsSection.tsx`): add, rename, delete with the
  guest count; `;` and control characters are refused before sending (D-73).
- **Import** (`pages/import/`, §6.7, §10.2): the client checks `.csv` and ≤ 1 MB, then uploads; the
  preview lists errors (always excluded), duplicate warnings (G-8 names) and household-value
  warnings (D-74), with All / Errors / Duplicates tabs. Excluded row numbers and the commit's
  `Idempotency-Key` are kept in `sessionStorage` per import (numbers and ids only); the key is reused
  for the same body (a reload, or "Try again" after an unanswered commit) and replaced for a different
  one. Network errors and 503 are retried up to three times with the same key ("Still working…
  (attempt 2 of 3)"). A committed batch shows its result; a cancelled or expired one says to upload
  again.

### Invitations (slice 7.4)
- **List** (`pages/invitations/InvitationsPage.tsx`, UX.md §6.9): the INV-3 display state as a badge
  (text and symbol), the translated `lastFailureCode` (PROBLEM_TYPES §6) on failed rows, "No email"
  with "Add email", state filters and sort in the query string, the household-name search in the
  body of `searchInvitations` (memory only, G-4), 50 per page, polling every 15 s while no dialog is
  open. EDITOR+ get selection and a row menu; a VIEWER gets text only.
- **Send** (`InvitationActions.tsx`, `api/invitations.ts`, §10.3): a preflight from the selected rows
  (sent: not sent and failed; already sent only when "Also send again" is ticked; no email, sending
  and revoked are listed), then `sendInvitations` with an `Idempotency-Key` per confirmation, kept in
  `sessionStorage` as `wf.send.<weddingId>` (key, ids, time; no names) until a terminal outcome.
  Network errors and 503 are retried up to three times with the same key, then "Try again" replays
  it. After a reload a pending key younger than 23 h offers "Check again", which re-reads the stored
  entry at the click and replays exactly that key and those ids (a finished send is replayed, never
  repeated); if the entry is gone or 23 h old by then, nothing is sent and the list is refetched. An
  unconfirmed key is never overwritten: another selection's send is blocked with "Check the last
  send" until the first one is confirmed (one pending send per wedding and tab). The 202 result
  itemizes skipped households by reason.
- **Copy link** (INV-5): `revealInvitationLink` is called directly (not a mutation hook, so the URL
  never enters the query cache), then the Clipboard API, with the URL also in a read-only `dir="ltr"`
  field and a polite announcement. The URL lives only in the open dialog's state: never in a toast,
  storage or a log. `invitation-revoked` offers "Regenerate link".
- **Regenerate and revoke** (INV-6): `alertdialog` confirmations; regenerate then offers "Copy new
  link" / "Send email". 409 `conflict`/`ANONYMIZED` says the data was erased and offers no retry.
- **INV-7:** on a `COMPLETED` wedding send, copy and regenerate are hidden with a notice; revoke
  stays. 409 `wedding-not-planning` is shown in the dialog and refetches the wedding.
- **Household editor:** an Invitation section (`HouseholdInvitation.tsx`, §6.6) with the state, its
  dates in the wedding's zone, the link version and the same actions; none for an erased household.

### Orval
`orval.config.ts` reads `../contracts/openapi.yaml` (added by backend slice 7.1) and writes
`src/api/generated/` (tags-split, `react-query` + `fetch`, v5 hooks, mutator `apiFetch`, plain body
return types). Header parameters in the spec, such as `X-XSRF-TOKEN`, are not part of the generated
signatures; the mutator sets them. Generated code is excluded from ESLint but type-checked.

## i18n

`src/i18n/en.json` is the source catalog; keys are semantic (`shell.nav.guests`), messages are ICU
MessageFormat, formatted by **react-intl** (D-60). `useI18n()` gives `t(key, values)` for plain
text (titles, `aria-label`s) and `rich(key, values)` for messages with rich-text tags: user values
are wrapped in the catalog as `<bdi>{guest}</bdi>` (ACCESSIBILITY_AND_I18N §3.4) and become React
elements, never HTML. `t()` always passes plain-text versions of the tags (`<bdi>` → Unicode
FSI…PDI isolates), so a tagged message never shows its raw ICU source.

react-intl renders the message source when formatting fails (a missing argument, a tag without a
value). Such errors are logged in development and **fail any test** that causes them (`setup.ts`).
`i18n.test.tsx` formats every catalog message through both `t()` and `rich()` with sample values and
asserts no ICU syntax reaches the output; a new argument name needs a sample there.

`I18nProvider` takes the account locale as a prop (`App` reads it from the cached `getMe`), so it
doesn't depend on TanStack Query: the separate RSVP entry (D-63) can use it without the portal's
data layer.

Locale (D-55): the browser-local override (`localStorage` `wf.locale`, account menu) wins over the
account's locale (`Me.user.locale` from `getMe`), then the browser's languages, then
English. `<html lang dir>` follows the active locale, and React Aria gets it through its
`I18nProvider`.

## Tests

Vitest + Testing Library on jsdom. `src/test/api.ts` is a mocked BFF installed before every test
(`setup.ts`): `fetch` routes `"<METHOD> <path>"` to handlers (default: `getMe` answers a synthetic
signed-in user with no weddings and sets the CSRF cookie in a fake cookie jar). A request with no
route fails the test. `topLevelNavigation.assign` is a spy (jsdom can't navigate), so tests assert
the sign-in redirect on it. `renderApp(path)` renders the real routes and providers, with read
retries kept but their delay removed.

### E2E (D-70)
`e2e/` holds Playwright tests (`@playwright/test`, Chromium only, config in `e2e/playwright.config.ts`).
They run the **built** SPA under `vite preview`, so the production CSP applies, with a fixed clock,
`en-US` and `Europe/Lisbon`. `e2e/fakeBff.ts` is an in-memory BFF behind `page.route`: it keeps
weddings, members, invites and meal options, checks the CSRF header and versions, and answers like
the slice 7.2 backend (Problem Details codes, 201 + `Location` on creates, role checks). Request
bodies are checked against tables typed from the generated contract models (exact: a contract
change fails the e2e typecheck until the table follows), so an unknown property or a missing
`version` fails the test. Signing in is simulated by answering the login start with a redirect to
`/app`. A request the fake doesn't model, an uncaught exception or a CSP violation fails the test. `weddings.spec.ts` covers creating a wedding, a 409 merge, inviting
and revoking a co-owner, accepting an invite from `/invite#<token>` through sign-in (the token
leaves the URL and only travels in the accept body), meal options, and the role-based UI.
`e2e/fakeGuests.ts` adds the slice 7.3 guest module to the fake (households, guests, tags, bulk
actions, a simple CSV import with commit keys, the export with a BOM); `guests.spec.ts` covers adding
a household with members, bulk tag and move, the export download (checks the BOM), the import wizard
(exclude, reload, commit) and what a VIEWER sees.
`e2e/fakeInvitations.ts` adds the slice 7.4 invitation module (one invitation per household, send with
keys and skips, reveal, revoke, regenerate, `wedding-not-planning`, test-driven delivery outcomes);
`invitations.spec.ts` covers a send with its result and the delivery states, copy link through the
clipboard, revoke and regenerate, the household editor's section, a VIEWER and a `COMPLETED` wedding.
`a11y.spec.ts` runs `@axe-core/playwright` (WCAG 2.2 A/AA tags, contrast included) on every slice
7.2, 7.3 and 7.4 route and on its notable states (create step 2, a 409 conflict, an open dialog, archived and
ownerless banners; the bulk bar, the move dialog, the guest panel and the import preview; the
invitation selection, the send dialog, and a VIEWER on a completed wedding) in the
light and the dark theme. `rtl.spec.ts` uses the `en-XB` pseudo-locale,
which only development builds offer, so it runs against the Vite dev server (a second Playwright
project): `dir="rtl"`, no horizontal overflow, the side navigation on the start side, axe clean.
`resilience.spec.ts` holds back getMe and every lazy chunk to prove the invite token leaves the URL
first, and aborts a lazy chunk to check the friendly error page (axe, light and dark; Reload).

## Accessibility

Skip link first, landmarks, one `<h1>` per page, `document.title` per page, focus moved to the `<h1>`
with a polite announcement after client-side navigation, two app-level live regions from the first
render (ACCESSIBILITY_AND_I18N §1, §2.6). `src/test/shell.a11y.test.tsx` runs axe-core on the shell,
signed out and signed in, on `/app` while loading and with the error panel, and with the
session-expired dialog open, `src/test/weddings.a11y.test.tsx` on the slice 7.2 screens and `src/test/guests.a11y.test.tsx` on
the slice 7.3 ones. Contrast
is excluded in jsdom; `e2e/a11y.spec.ts` checks it in Chromium, in both themes.
