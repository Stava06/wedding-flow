# WeddingFlow web (SPA)

The couple portal and the public RSVP page, served as one bundle (HLD §3). React 19 + TypeScript
(strict) + Vite 8, React Aria Components + Tailwind 4 on the design tokens (D-59), TanStack Query 5,
React Router 8 (D-64), react-intl (D-60), and an Orval-generated API client (D-51).

This is the **scaffold**: app shell, routing, theming, i18n and the API layer. Every screen is a
placeholder until its slice.

## Commands

Node 26 and pnpm 9 (`packageManager` in `package.json`).

| Command | What it does |
|---|---|
| `pnpm install` | Install the exact pinned versions from `pnpm-lock.yaml` |
| `pnpm dev` | Dev server on http://localhost:5173. `/api`, `/oauth2`, `/login`, `/logout` are proxied to the BFF on `localhost:8080` |
| `pnpm lint` | ESLint (flat config, `typescript-eslint` strict type-checked, React Hooks, RTL class rule) |
| `pnpm typecheck` | `tsc --noEmit` for the app and the config files |
| `pnpm test` | Vitest + Testing Library + axe-core (jsdom) |
| `pnpm build` | Production build into `dist/` |
| `pnpm preview` | Serves `dist/` on http://localhost:4173 **with the production CSP** and `Referrer-Policy: no-referrer` |
| `pnpm check:csp` | Static check of `dist/`: no inline scripts/styles/handlers, no `eval` |
| `pnpm check:csp:browser` | Loads the build in headless Chrome under the production CSP, as desktop Chrome and as emulated iOS WebKit; exercises the shell; fails on any violation or a `<style>` the CSP doesn't allow by hash |
| `pnpm api:generate` | Orval: `../contracts/openapi.yaml` → `src/api/generated/` (not committed). No-op until the spec exists |

CI (`.github/workflows/web.yml`) runs install (frozen lockfile), `api:generate`, lint, typecheck,
test, build and both CSP checks.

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
  shell/                layouts (public, portal, wedding), account menu, skip link, live regions,
                        Page (title + focus on navigation), 401 handling
  api/http/             fetch wrapper = Orval mutator; RFC 9457 types
  api/queryClient.ts    TanStack Query defaults (retries, polling only while visible)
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
| `color.bg.canvas/surface/sunken/selected` | `bg-canvas`, `bg-surface`, `bg-sunken`, `bg-selected` |
| `color.text.primary/secondary/accent` | `text-fg`, `text-fg-muted`, `text-fg-accent` |
| `color.text.on-accent/on-danger` | `text-on-accent`, `text-on-danger` |
| `color.action.primary/primary-hover/danger` | `bg-accent`, `bg-accent-hover`, `bg-danger` |
| `color.status.*.text` / `.subtle` | `text-success-fg` … / `bg-success-subtle` … |
| `color.border.subtle/strong`, `color.focus.ring` | `border-line-subtle`, `border-line-strong`, `outline-focus` |
| `color.readonly.banner.text/bg` | `text-readonly-fg`, `bg-readonly-bg` |
| `space.0…16` | `p-4`, `gap-2`, `ms-3`, … (only the token steps) |
| `size.target.min/comfortable`, `size.control.md`, `size.sidebar`, topbar | `min-h-target-min`, `min-h-target`, `size-control`, `w-sidebar`, `h-topbar` |
| `size.content.max/narrow` | `max-w-content`, `max-w-narrow` |
| `font.size.xs…3xl` | `text-xs` … `text-3xl` (with their line heights) |
| `radius.*`, `elevation.1…3` | `rounded-sm/md/lg/full`, `shadow-1/2/3` |
| `z.*` | `z-(--wf-z-nav)` etc. |
| `bp.sm/md/lg/xl` (600/768/1024/1440 px) | `sm:`, `md:`, `lg:`, `xl:` |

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
  either text, update the hash in `csp.ts` and API.md §A12 together.

## API layer

`src/api/http/fetcher.ts` (`apiFetch`) is the only way the SPA talks HTTP, and the Orval mutator:
- `credentials: 'same-origin'`; nothing cross-origin.
- **CSRF (D-45):** on `POST/PUT/PATCH/DELETE` to our own origin, the `__Host-XSRF-TOKEN` cookie is
  echoed in `X-XSRF-TOKEN`, read at send time (Spring rotates it after login and logout). A malformed
  cookie counts as absent. Sign-out posts the same raw value as `_csrf` (D-62).
- **Problem Details:** every non-2xx rejects with `ApiProblemError` (`status`, `code`, `traceId`,
  `errors[]`, type-specific `extensions`). Non-Problem bodies (a proxy's 502) get `code = HTTP_<status>`.
  The UI switches on `code`, never on `title`/`detail`. Network failures reject with `ApiNetworkError`.
- **D-36:** a 503 with `Retry-After` ≤ 10 s is retried **once** after the delay. A longer
  `Retry-After` isn't waited out: the error is thrown with `retryAfterSeconds`. Longer policies (the
  `Idempotency-Key` endpoints: up to 3) belong to the mutation that needs them.
- `ErrorType` (exported for Orval) makes the generated hooks' error type `ApiProblemError | ApiNetworkError`.
- **401:** `setUnauthenticatedHandler` registers the reaction; the shell's `useSessionExpiry`
  (UX.md §8.3) signs in again at once for reads (remembering the path in `wf.returnTo`) and shows a
  "session ended" dialog for writes.

TanStack Query defaults (`api/queryClient.ts`): reads retry up to 3 times on network errors, 408
and 5xx except 501/503 (so nothing stacks on the D-36 retry); mutations are not retried; polling
stops while the tab is hidden.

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
elements, never HTML. Missing messages or arguments are logged in development. A test formats every
catalog message.

Locale (D-55): the browser-local override (`localStorage` `wf.locale`, account menu) wins over the
account's locale (`Me.user.locale`, once `getMe` exists), then the browser's languages, then
English. `<html lang dir>` follows the active locale, and React Aria gets it through its
`I18nProvider`.

## Accessibility

Skip link first, landmarks, one `<h1>` per page, `document.title` per page, focus moved to the `<h1>`
with a polite announcement after client-side navigation, two app-level live regions from the first
render (ACCESSIBILITY_AND_I18N §1, §2.6). `src/test/shell.a11y.test.tsx` runs axe-core on the shell
(contrast is excluded in jsdom; it's covered by the token table and, later, Playwright).
