// The co-owner invite token on its way through sign-in (API.md §B2 "SPA handling", UX.md §12).
// The token arrives in the URL fragment, is removed from the address bar at once, and is kept in
// this tab's sessionStorage for at most an hour, because the fragment doesn't survive the OIDC
// round trip. It is sent only in the body of acceptMemberInvite; never logged, never in a URL,
// never in localStorage. Every terminal outcome deletes it, and so does sign-out (session.ts).
import { INVITE_STORAGE_KEY } from './session';

/** `AcceptMemberInviteRequest.token`: 32 random bytes, base64url without padding. */
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;
export const INVITE_TTL_MS = 60 * 60 * 1000;

type StoredInvite = { token: string; expiresAt: number } | { malformed: true; expiresAt: number };

export type InviteState = { kind: 'token'; token: string } | { kind: 'malformed' } | { kind: 'none' };

function read(now: number): StoredInvite | undefined {
  const raw = sessionStorage.getItem(INVITE_STORAGE_KEY);
  if (raw === null) return undefined;
  try {
    const value = JSON.parse(raw) as Partial<{ token: unknown; malformed: unknown; expiresAt: unknown }>;
    if (typeof value.expiresAt !== 'number' || value.expiresAt <= now) throw new Error('expired');
    if (value.malformed === true) return { malformed: true, expiresAt: value.expiresAt };
    if (typeof value.token === 'string' && TOKEN_PATTERN.test(value.token)) {
      return { token: value.token, expiresAt: value.expiresAt };
    }
    throw new Error('invalid');
  } catch {
    // Expired, tampered or unreadable: ignore and delete it (§B2 step 2).
    sessionStorage.removeItem(INVITE_STORAGE_KEY);
    return undefined;
  }
}

/**
 * Takes the token out of the URL fragment, if there is one: stores it (a new link replaces an older
 * one) and removes the fragment with `history.replaceState` before anything else happens (§B2
 * step 1). A malformed fragment is removed too, and only a marker is kept, so the page can say the
 * invite isn't valid without sending anything. Idempotent: a second call finds no fragment.
 */
export function captureInviteFragment(now: number = Date.now()): void {
  const { hash, pathname, search } = window.location;
  if (hash === '' || hash === '#') return;
  window.history.replaceState(window.history.state, '', pathname + search);
  const candidate = hash.slice(1);
  const expiresAt = now + INVITE_TTL_MS;
  const entry: StoredInvite = TOKEN_PATTERN.test(candidate) ? { token: candidate, expiresAt } : { malformed: true, expiresAt };
  sessionStorage.setItem(INVITE_STORAGE_KEY, JSON.stringify(entry));
}

/** The stored invite of this tab, if it hasn't expired. */
export function storedInvite(now: number = Date.now()): InviteState {
  const entry = read(now);
  if (entry === undefined) return { kind: 'none' };
  return 'token' in entry ? { kind: 'token', token: entry.token } : { kind: 'malformed' };
}

/**
 * Every terminal outcome (accepted, invalid, rate-limited, another non-retryable 4xx) deletes the
 * entry (§B2 step 4). A 5xx or network error isn't terminal: the entry stays for "Try again" (D-71).
 */
export function clearInvite(): void {
  sessionStorage.removeItem(INVITE_STORAGE_KEY);
}
