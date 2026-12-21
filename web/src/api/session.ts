// Session helpers shared by the app entry (API.md §A14), the 401 handling (UX.md §8.3) and
// sign-out (API.md §A10).

/**
 * BFF login start (API.md §A1; `SecurityConfiguration` `oauth2Login().loginPage(...)`, registration
 * id `keycloak`). A top-level navigation, never a fetch.
 */
export const LOGIN_PATH = '/oauth2/authorization/keycloak';
export const LOGOUT_PATH = '/logout';
/** The fixed post-login target (`LoginSuccessHandler.POST_LOGIN_TARGET`, API.md §A14). */
export const APP_ENTRY_PATH = '/app';

const RETURN_TO_KEY = 'wf.returnTo';
const SIGNED_OUT_KEY = 'wf.signedOut';
const INVITE_KEY = 'wf.invite';
const SIGN_IN_AT_KEY = 'wf.signInAt';

/**
 * A 401 on `/app` this soon after a sign-in redirect means the session didn't stick (cookie not
 * stored, proxy misconfigured): redirecting again would loop through Keycloak's SSO forever.
 */
export const SIGN_IN_LOOP_WINDOW_MS = 30_000;

/**
 * Top-level navigations that leave the SPA (the BFF login start). An object rather than a bare
 * function so tests can replace it (jsdom doesn't implement navigation).
 */
export const topLevelNavigation = {
  assign: (url: string): void => {
    window.location.assign(url);
  },
  /** Like `assign`, without a history entry (the landing page sending a signed-in user to `/app`). */
  replace: (url: string): void => {
    window.location.replace(url);
  },
};

/** C0 controls and DEL: URL parsers strip tabs and newlines, so `/\t/evil` could become `//evil`. */
// eslint-disable-next-line no-control-regex -- matching control characters is the point
const CONTROL_CHARACTERS = /[\u0000-\u001f\u007f]/;

/**
 * A same-origin path the SPA may navigate to after sign-in (THREAT_MODEL TM-E7: no open redirect).
 * Rejects anything with control characters, anything not starting with exactly one `/` (`//host`,
 * `/\host`, `javascript:`, `https://…`), and, as a final check, anything the URL parser resolves to
 * another origin.
 */
export function isLocalPath(path: string): boolean {
  if (CONTROL_CHARACTERS.test(path)) return false;
  if (!path.startsWith('/') || path.startsWith('//') || path.startsWith('/\\')) return false;
  try {
    return new URL(path, window.location.origin).origin === window.location.origin;
  } catch {
    return false;
  }
}

/** `/app`, `/app/`, `/app//`: the entry itself is never a return target (it would just route again). */
export function isAppEntry(path: string): boolean {
  return path.replace(/\/+$/, '') === APP_ENTRY_PATH;
}

function isReturnTarget(path: string): boolean {
  return isLocalPath(path) && !isAppEntry(path);
}

/**
 * Remembers where to come back after sign-in. Only the path: query strings could carry filter
 * values, and tokens live in fragments (UX.md §8.3, §12). `/app` itself isn't worth remembering.
 */
export function rememberReturnTo(pathname: string): void {
  if (isReturnTarget(pathname)) sessionStorage.setItem(RETURN_TO_KEY, pathname);
}

/**
 * Reads and clears the stored path (used by `/app`, API.md §A14). The value is validated again:
 * sessionStorage is writable by any script on the origin, and an invalid value means "no path".
 */
export function takeReturnTo(): string | undefined {
  const value = sessionStorage.getItem(RETURN_TO_KEY);
  sessionStorage.removeItem(RETURN_TO_KEY);
  return value !== null && isReturnTarget(value) ? value : undefined;
}

/**
 * Signs in (again): remembers `pathname` for `/app`, notes the time (the loop guard), and navigates
 * top-level to the BFF login start.
 */
export function signIn(pathname: string): void {
  rememberReturnTo(pathname);
  sessionStorage.setItem(SIGN_IN_AT_KEY, String(Date.now()));
  topLevelNavigation.assign(LOGIN_PATH);
}

/** True if this tab started a sign-in less than SIGN_IN_LOOP_WINDOW_MS ago. */
export function signInStartedRecently(now: number = Date.now()): boolean {
  const startedAt = Number(sessionStorage.getItem(SIGN_IN_AT_KEY));
  return Number.isFinite(startedAt) && startedAt > 0 && now - startedAt < SIGN_IN_LOOP_WINDOW_MS;
}

/** The session works (getMe answered): forget the sign-in attempt. */
export function signInSucceeded(): void {
  sessionStorage.removeItem(SIGN_IN_AT_KEY);
}

/** Before posting /logout: drop the invite token (API.md §B2 step 4) and tell other tabs (UX.md §8.3). */
export function prepareSignOut(): void {
  sessionStorage.removeItem(INVITE_KEY);
  localStorage.setItem(SIGNED_OUT_KEY, String(Date.now()));
}

export const SIGNED_OUT_STORAGE_KEY = SIGNED_OUT_KEY;
/** The co-owner invite token of this tab (api/invite.ts). */
export const INVITE_STORAGE_KEY = INVITE_KEY;
