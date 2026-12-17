// The signed-in user (`getMe`, API.md §B1): app entry routing, the shell's name, and the CSRF
// cookie bootstrap (API.md §A10: the response to getMe sets `__Host-XSRF-TOKEN`).
import { getMe, useGetMe } from './generated/endpoints/wedding/wedding';
import type { Me } from './generated/model';
import { CSRF_COOKIE, readCookie } from './http/fetcher';

/** `getMe` changes only on sign-in, wedding creation or membership changes, which invalidate it. */
const ME_STALE_TIME_MS = 60_000;

interface UseMeOptions {
  /** False for the landing page's probe: a 401 there is the expected answer. */
  retry?: boolean;
  /** False to only read the cache (the account locale in I18nProvider). */
  enabled?: boolean;
}

export function useMe({ retry, enabled }: UseMeOptions = {}) {
  return useGetMe({
    query: {
      staleTime: ME_STALE_TIME_MS,
      ...(retry === false ? { retry: false } : {}),
      ...(enabled === false ? { enabled: false } : {}),
    },
  });
}

/** The name the shell shows: the Keycloak display name, else the email, else nothing. */
export function displayNameOf(me: Me): string | undefined {
  const name = me.user.displayName?.trim();
  if (name) return name;
  return me.user.email ?? undefined;
}

/** Where `/app` goes without a remembered path (UX.md §2.2): 0 weddings → create, 1 → it, more → the picker. */
export function entryTarget(me: Me): string {
  const [first, ...rest] = me.weddings;
  if (first === undefined) return '/weddings/new';
  if (rest.length === 0) return `/weddings/${first.id}`;
  return '/weddings';
}

/**
 * Makes sure the `__Host-XSRF-TOKEN` cookie exists before a form POST that needs it (sign-out).
 * The cookie is set by any BFF response after `getMe` (spike S10); if it's missing (cleared, or the
 * shell's getMe hasn't answered yet), one getMe call bootstraps it. Rejects if getMe fails (a 401
 * there starts the session-expiry handling).
 */
export async function ensureCsrfCookie(): Promise<void> {
  if (readCookie(CSRF_COOKIE) !== undefined) return;
  await getMe();
}
