// The guest's RSVP token (D-22, RSVP-8). It arrives in the URL fragment, which browsers never send
// to a server or in a Referer. It leaves the address bar at once (`history.replaceState`, before
// React renders), and lives only in this module's memory: never in a URL, never in storage, never
// logged. It is sent only as `Authorization: Invitation <token>`. A reload therefore asks the guest
// to open the link again; the trade-off is that a shared or borrowed device keeps nothing.

/** 32 random bytes, base64url without padding (API.md §B6 `revealInvitationLink`). */
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;

export type RsvpToken = { kind: 'token'; token: string } | { kind: 'malformed' } | { kind: 'none' };

let captured: RsvpToken | undefined;

/**
 * Takes the token out of the fragment and the address bar. The first call decides; later calls
 * return the same answer (React's StrictMode, a second render). A malformed fragment is removed too.
 */
export function captureRsvpToken(): RsvpToken {
  if (captured !== undefined) return captured;
  const { hash, pathname, search } = window.location;
  if (hash === '' || hash === '#') {
    captured = { kind: 'none' };
    return captured;
  }
  window.history.replaceState(window.history.state, '', pathname + search);
  const candidate = hash.slice(1);
  captured = TOKEN_PATTERN.test(candidate) ? { kind: 'token', token: candidate } : { kind: 'malformed' };
  return captured;
}

/** For tests only: forget the captured token. */
export function resetRsvpTokenForTests(): void {
  captured = undefined;
}
