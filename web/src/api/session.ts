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

/**
 * Top-level navigations that leave the SPA (the BFF login start). An object rather than a bare
 * function so tests can replace it (jsdom doesn't implement navigation).
 */
export const topLevelNavigation = {
  assign: (url: string): void => {
    window.location.assign(url);
  },
};

function isLocalPath(path: string): boolean {
  return path.startsWith('/') && !path.startsWith('//') && !path.startsWith('/\\');
}

/**
 * Remembers where to come back after sign-in. Only the path: query strings could carry filter
 * values, and tokens live in fragments (UX.md §8.3, §12). `/app` itself isn't worth remembering.
 */
export function rememberReturnTo(pathname: string): void {
  if (isLocalPath(pathname) && pathname !== APP_ENTRY_PATH) {
    sessionStorage.setItem(RETURN_TO_KEY, pathname);
  }
}

/** Reads and clears the stored path (used by `/app`, API.md §A14). */
export function takeReturnTo(): string | undefined {
  const value = sessionStorage.getItem(RETURN_TO_KEY);
  sessionStorage.removeItem(RETURN_TO_KEY);
  return value !== null && isLocalPath(value) && value !== APP_ENTRY_PATH ? value : undefined;
}

/** Signs in (again): remembers `pathname` for `/app` and navigates top-level to the BFF login start. */
export function signIn(pathname: string): void {
  rememberReturnTo(pathname);
  topLevelNavigation.assign(LOGIN_PATH);
}

/** Before posting /logout: drop the invite token (API.md §B2 step 4) and tell other tabs (UX.md §8.3). */
export function prepareSignOut(): void {
  sessionStorage.removeItem(INVITE_KEY);
  localStorage.setItem(SIGNED_OUT_KEY, String(Date.now()));
}

export const SIGNED_OUT_STORAGE_KEY = SIGNED_OUT_KEY;
