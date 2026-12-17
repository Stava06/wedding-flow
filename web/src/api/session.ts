// Session helpers shared by the 401 handling (UX.md §8.3) and sign-out (API.md §A10).

/** BFF login start (API.md §A1). A top-level navigation, never a fetch. */
export const LOGIN_PATH = '/oauth2/authorization/keycloak';
export const LOGOUT_PATH = '/logout';

const RETURN_TO_KEY = 'wf.returnTo';
const SIGNED_OUT_KEY = 'wf.signedOut';
const INVITE_KEY = 'wf.invite';

/**
 * Remembers where to come back after sign-in. Only the path: query strings could carry filter
 * values, and tokens live in fragments (UX.md §8.3, §12).
 */
export function rememberReturnTo(pathname: string): void {
  if (pathname.startsWith('/') && !pathname.startsWith('//')) {
    sessionStorage.setItem(RETURN_TO_KEY, pathname);
  }
}

/** Reads and clears the stored path (used by `/app`, API.md §A14). */
export function takeReturnTo(): string | undefined {
  const value = sessionStorage.getItem(RETURN_TO_KEY);
  sessionStorage.removeItem(RETURN_TO_KEY);
  return value !== null && value.startsWith('/') && !value.startsWith('//') ? value : undefined;
}

/** Before posting /logout: drop the invite token (API.md §B2 step 4) and tell other tabs (UX.md §8.3). */
export function prepareSignOut(): void {
  sessionStorage.removeItem(INVITE_KEY);
  localStorage.setItem(SIGNED_OUT_KEY, String(Date.now()));
}

export const SIGNED_OUT_STORAGE_KEY = SIGNED_OUT_KEY;
