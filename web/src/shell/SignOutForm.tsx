import { forwardRef } from 'react';
import { CSRF_COOKIE, readCookie } from '../api/http/fetcher';
import { LOGOUT_PATH, prepareSignOut } from '../api/session';

/**
 * Sign-out is a top-level form POST with the CSRF token in `_csrf` (API.md §A10): its 302 goes to
 * Keycloak's end-session endpoint on another origin, which an XHR couldn't follow. The token is
 * read at submit time, because Spring rotates it.
 */
export const SignOutForm = forwardRef<HTMLFormElement>(function SignOutForm(_props, ref) {
  return (
    <form
      ref={ref}
      method="post"
      action={LOGOUT_PATH}
      hidden
      onSubmit={(event) => {
        const input = event.currentTarget.elements.namedItem('_csrf');
        if (input instanceof HTMLInputElement) input.value = readCookie(CSRF_COOKIE) ?? '';
        prepareSignOut();
      }}
    >
      <input type="hidden" name="_csrf" defaultValue="" />
    </form>
  );
});
