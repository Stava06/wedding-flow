// `/invite#<token>` (UX.md §6.16, §10.6; API.md §B2): the token leaves the URL at once, survives
// sign-in only in this tab's sessionStorage, is sent once in the accept body. A 404 shows the same
// "can't be used with this account" text for every cause (D-26); transient failures can be retried.
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { LOGIN_PATH, topLevelNavigation } from '../api/session';
import { api, callsTo, json, me, ME_PATH, problem, WEDDING_ID } from './api';
import { renderApp } from './renderApp';
import { paragraph, plain } from './text';

const TOKEN = 'AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_abcde';
const ACCEPT = 'POST /api/v1/member-invites/acceptance';

function openInviteLink(fragment = TOKEN) {
  // The memory router doesn't own window.location; the page reads the real fragment (as in a browser).
  window.history.replaceState(null, '', `/invite#${fragment}`);
  return renderApp('/invite');
}

afterEach(() => {
  window.history.replaceState(null, '', '/');
});

describe('co-owner invite acceptance', () => {
  it('signed out: removes the token from the URL, asks to sign in, and comes back to /invite', async () => {
    const user = userEvent.setup();
    api.routes.set(ME_PATH, () => problem(401, 'UNAUTHENTICATED'));
    openInviteLink();

    expect(await screen.findByText(/with the email address the invite was sent to/)).toBeInTheDocument();
    expect(window.location.hash).toBe('');
    expect(window.location.href).not.toContain(TOKEN);
    expect(callsTo(ACCEPT)).toBe(0);

    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(vi.mocked(topLevelNavigation.assign)).toHaveBeenCalledWith(LOGIN_PATH);
    expect(sessionStorage.getItem('wf.returnTo')).toBe('/invite');
    expect(sessionStorage.getItem('wf.returnTo')).not.toContain(TOKEN);
    expect(JSON.parse(sessionStorage.getItem('wf.invite') ?? '{}')).toMatchObject({ token: TOKEN });
    expect(localStorage.getItem('wf.invite')).toBeNull();
  });

  it('after sign-in: accepts once with the token in the body, clears it, and opens the wedding', async () => {
    api.routes.set(ACCEPT, () => json({ weddingId: WEDDING_ID, role: 'OWNER' }));
    const { router } = openInviteLink();

    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}`);
    });
    const accepts = api.fetch.mock.calls.filter(([input, init]) => init?.method === 'POST' && (input as string).endsWith('/acceptance'));
    expect(accepts).toHaveLength(1);
    expect(JSON.parse(accepts[0]?.[1]?.body as string)).toEqual({ token: TOKEN });
    // Never in a URL or a header (API.md §B2).
    for (const [input, init] of api.fetch.mock.calls) {
      expect(input as string).not.toContain(TOKEN);
      expect(JSON.stringify([...new Headers(init?.headers)])).not.toContain(TOKEN);
    }
    expect(sessionStorage.getItem('wf.invite')).toBeNull();
    expect(await screen.findByText(plain("You've joined Dana & Noa as Owner."), { selector: 'p' })).toBeInTheDocument();
  });

  it('a token stored before sign-in is used when /app brings the user back', async () => {
    api.routes.set(ACCEPT, () => json({ weddingId: WEDDING_ID, role: 'EDITOR' }));
    sessionStorage.setItem('wf.invite', JSON.stringify({ token: TOKEN, expiresAt: Date.now() + 60_000 }));
    sessionStorage.setItem('wf.returnTo', '/invite');
    const { router } = renderApp('/app');
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}`);
    });
    expect(callsTo(ACCEPT)).toBe(1);
  });

  it('shows the generic invalid text with the signed-in email on 404, and clears the token', async () => {
    api.routes.set(ACCEPT, () => problem(404, 'INVALID_INVITE'));
    openInviteLink();
    expect(await screen.findByText(paragraph("This invite can't be used with this account. You're signed in as dana@example.test."))).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sign out and use another account' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Go to my weddings' })).toHaveAttribute('href', '/weddings');
    expect(sessionStorage.getItem('wf.invite')).toBeNull();
  });

  it('treats a non-retryable 400 like the invalid case, token cleared', async () => {
    api.routes.set(ACCEPT, () => problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/token', code: 'INVALID_FORMAT' }] }));
    openInviteLink();
    expect(await screen.findByText(paragraph("This invite can't be used with this account. You're signed in as dana@example.test."))).toBeInTheDocument();
    expect(sessionStorage.getItem('wf.invite')).toBeNull();
  });

  it.each([
    ['a server error', () => problem(500, 'INTERNAL_ERROR', { traceId: 'abc123trace' })],
    ['a network error', () => Promise.reject(new TypeError('Failed to fetch'))],
  ])('on %s offers "Try again", keeps the token, and a retry accepts', async (_name, failure) => {
    const user = userEvent.setup();
    let calls = 0;
    api.routes.set(ACCEPT, () => {
      calls += 1;
      return calls === 1 ? failure() : json({ weddingId: WEDDING_ID, role: 'OWNER' });
    });
    const { router } = openInviteLink();

    const retry = await screen.findByRole('button', { name: 'Try again' });
    expect(screen.queryByText(/can't be used with this account/)).not.toBeInTheDocument();
    expect(JSON.parse(sessionStorage.getItem('wf.invite') ?? '{}')).toMatchObject({ token: TOKEN });
    expect(callsTo(ACCEPT)).toBe(1);

    await user.click(retry);
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}`);
    });
    expect(callsTo(ACCEPT)).toBe(2);
    expect(sessionStorage.getItem('wf.invite')).toBeNull();
  });

  it('on 401 from the accept (session ended after getMe) asks to sign in once, without looping, and keeps the token', async () => {
    let meCalls = 0;
    api.routes.set(ME_PATH, () => {
      meCalls += 1;
      if (meCalls > 1) return problem(401, 'UNAUTHENTICATED');
      api.setCsrfCookie();
      return json(me());
    });
    api.routes.set(ACCEPT, () => problem(401, 'UNAUTHENTICATED'));
    openInviteLink();

    expect(await screen.findByText(/with the email address the invite was sent to/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sign in' })).toBeInTheDocument();
    // Give a loop every chance to show itself.
    await new Promise((resolve) => setTimeout(resolve, 200));
    expect(callsTo(ACCEPT)).toBe(1);
    expect(meCalls).toBeLessThanOrEqual(2);
    expect(JSON.parse(sessionStorage.getItem('wf.invite') ?? '{}')).toMatchObject({ token: TOKEN });
  });

  it('says to wait on 429 and clears the token', async () => {
    api.routes.set(ACCEPT, () => problem(429, 'RATE_LIMITED'));
    openInviteLink();
    expect(await screen.findByText('Too many attempts. Try again in a few minutes.')).toBeInTheDocument();
    expect(sessionStorage.getItem('wf.invite')).toBeNull();
  });

  it.each([
    ['signed in', true],
    ['signed out', false],
  ])('%s: rejects a malformed fragment at once, without sending it or a sign-in detour', async (_name, signedIn) => {
    if (!signedIn) api.routes.set(ME_PATH, () => problem(401, 'UNAUTHENTICATED'));
    openInviteLink('not-a-token');
    expect(await screen.findByText(/This invite link isn't complete\./)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Sign in' })).not.toBeInTheDocument();
    expect(window.location.hash).toBe('');
    expect(callsTo(ACCEPT)).toBe(0);
    expect(sessionStorage.getItem('wf.invite')).toBeNull();
  });

  it('asks to open the link again in a tab without a stored token (verification in a new tab)', async () => {
    api.routes.set(ME_PATH, () => json(me()));
    window.history.replaceState(null, '', '/invite');
    renderApp('/invite');
    expect(await screen.findByText('Open your invite link again from the email to finish joining.')).toBeInTheDocument();
    expect(callsTo(ACCEPT)).toBe(0);
  });

  it('signing out from the invalid screen posts /logout after clearing the invite', async () => {
    const user = userEvent.setup();
    api.routes.set(ACCEPT, () => problem(404, 'INVALID_INVITE'));
    openInviteLink();
    const button = await screen.findByRole('button', { name: 'Sign out and use another account' });
    const submitted = new Promise<string>((resolve) => {
      document.addEventListener(
        'submit',
        (event) => {
          event.preventDefault();
          resolve(new URL((event.target as HTMLFormElement).action).pathname);
        },
        { once: true },
      );
    });
    sessionStorage.setItem('wf.invite', JSON.stringify({ token: TOKEN, expiresAt: Date.now() + 60_000 }));
    await user.click(button);
    expect(await submitted).toBe('/logout');
    expect(sessionStorage.getItem('wf.invite')).toBeNull();
  });
});
