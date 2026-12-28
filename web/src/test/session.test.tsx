import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { apiFetch, CSRF_COOKIE } from '../api/http/fetcher';
import { LOGIN_PATH, topLevelNavigation } from '../api/session';
import { useUnsavedChanges } from '../shell/unsavedChanges';
import { api, callsTo, CSRF_TOKEN, json, me, ME_PATH, problem, wedding, WEDDING_ID } from './api';
import { renderApp } from './renderApp';

const assign = () => vi.mocked(topLevelNavigation.assign);

function signedOut() {
  api.routes.set(ME_PATH, () => problem(401, 'UNAUTHENTICATED'));
}

/** The submitted sign-out form, captured after React's handler ran; jsdom can't navigate. */
function captureSubmit(): Promise<{ action: string; method: string; csrf: FormDataEntryValue | null }> {
  return new Promise((resolve) => {
    document.addEventListener(
      'submit',
      (event) => {
        event.preventDefault();
        const form = event.target as HTMLFormElement;
        resolve({ action: new URL(form.action).pathname, method: form.method, csrf: new FormData(form).get('_csrf') });
      },
      { once: true },
    );
  });
}

describe('/app entry (UX.md §6.2, API.md §A14)', () => {
  it('goes to the sign-in start on 401, without remembering /app', async () => {
    signedOut();
    renderApp('/app');

    await waitFor(() => {
      expect(assign()).toHaveBeenCalledWith(LOGIN_PATH);
    });
    expect(LOGIN_PATH).toBe('/oauth2/authorization/keycloak');
    expect(assign()).toHaveBeenCalledTimes(1);
    expect(sessionStorage.getItem('wf.returnTo')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Try again' })).not.toBeInTheDocument(); // no error panel
  });

  it('remembers a deep link before signing in, and /app restores it afterwards', async () => {
    signedOut();
    const first = renderApp(`/weddings/${WEDDING_ID}/guests`);
    await waitFor(() => {
      expect(assign()).toHaveBeenCalledWith(LOGIN_PATH);
    });
    expect(sessionStorage.getItem('wf.returnTo')).toBe(`/weddings/${WEDDING_ID}/guests`);
    first.unmount();

    // Back from Keycloak: the BFF redirects to the fixed /app.
    api.routes.set(ME_PATH, () => json(me({ weddings: [wedding(WEDDING_ID, 'Dana & Noa')] })));
    const { router } = renderApp('/app');
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/guests`);
    });
    expect(sessionStorage.getItem('wf.returnTo')).toBeNull();
  });

  it.each([
    ['//evil.example/x'],
    ['/\\evil.example'],
    ['/\t/evil.example'],
    ['javascript:alert(1)'],
    ['https://evil.example/x'],
    ['/app/'],
  ])('ignores a tampered wf.returnTo %j and routes by wedding count', async (tampered) => {
    sessionStorage.setItem('wf.returnTo', tampered);
    const { router } = renderApp('/app');
    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/weddings/new');
    });
    expect(await screen.findByRole('heading', { level: 1, name: 'Create a wedding' })).toBeInTheDocument();
    expect(assign()).not.toHaveBeenCalled();
    expect(sessionStorage.getItem('wf.returnTo')).toBeNull();
  });

  it('shows an error instead of redirecting again on a 401 within 30 s of a sign-in (loop guard)', async () => {
    signedOut();
    sessionStorage.setItem('wf.signInAt', String(Date.now() - 2_000)); // back from Keycloak, session didn't stick
    renderApp('/app');

    const message = await screen.findByText(
      "We couldn't keep you signed in. Check that this site may store cookies, then try again.",
    );
    expect(message).toHaveAttribute('role', 'alert');
    expect(assign()).not.toHaveBeenCalled();

    // "Try again" is a deliberate new attempt.
    await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }));
    expect(assign()).toHaveBeenCalledWith(LOGIN_PATH);
    expect(sessionStorage.getItem('wf.returnTo')).toBeNull();
  });

  it('redirects normally on a 401 when the last sign-in is older than 30 s', async () => {
    signedOut();
    sessionStorage.setItem('wf.signInAt', String(Date.now() - 31_000));
    renderApp('/app');
    await waitFor(() => {
      expect(assign()).toHaveBeenCalledWith(LOGIN_PATH);
    });
    expect(Number(sessionStorage.getItem('wf.signInAt'))).toBeGreaterThan(Date.now() - 1_000);
  });

  it('forgets the sign-in attempt once getMe succeeds', async () => {
    sessionStorage.setItem('wf.signInAt', String(Date.now()));
    const { router } = renderApp('/app');
    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/weddings/new');
    });
    expect(sessionStorage.getItem('wf.signInAt')).toBeNull();
  });

  it.each([
    ['no weddings', [], '/weddings/new'],
    ['one wedding', [wedding(WEDDING_ID, 'Dana & Noa')], `/weddings/${WEDDING_ID}`],
    [
      'several weddings',
      [wedding(WEDDING_ID, 'Dana & Noa'), wedding('0190a1b2-0000-7000-8000-000000000002', 'Ruth & Avi')],
      '/weddings',
    ],
  ])('routes by wedding count: %s', async (_label, weddings, target) => {
    api.routes.set(ME_PATH, () => json(me({ weddings })));
    const { router } = renderApp('/app');
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(target);
    });
    expect(assign()).not.toHaveBeenCalled();
  });

  it('shows the signed-in name in the shell, isolated in <bdi>', async () => {
    api.routes.set(ME_PATH, () => json(me({ user: { ...me().user, displayName: 'רות לוי' } })));
    renderApp('/app');

    const banner = await screen.findByRole('banner');
    const name = await within(banner).findByText('רות לוי');
    expect(name.tagName).toBe('BDI');
    expect(name.parentElement).toHaveTextContent('Signed in as רות לוי');
    expect(within(banner).getByRole('button', { name: 'Account menu' })).toBeInTheDocument();
    await screen.findByRole('heading', { level: 1, name: 'Create a wedding' });
  });

  it('falls back to the email when Keycloak has no display name', async () => {
    api.routes.set(ME_PATH, () => json(me({ user: { ...me().user, displayName: null } })));
    renderApp('/weddings');
    expect(await within(await screen.findByRole('banner')).findByText('dana@example.test')).toBeInTheDocument();
  });

  it('shows the error panel with the trace id when getMe fails, and Try again refetches', async () => {
    api.routes.set(ME_PATH, () => problem(500, 'INTERNAL_ERROR', { traceId: '4bf92f3577b34da6' }));
    const { router } = renderApp('/app');

    const message = await screen.findByText('Something went wrong on our side.');
    // Only the message is the alert; the button and the reference aren't announced with it.
    expect(message).toHaveAttribute('role', 'alert');
    const panel = message.parentElement;
    if (panel === null) throw new Error('the error panel is missing');
    expect(within(message).queryByRole('button')).not.toBeInTheDocument();
    expect(panel).toHaveTextContent('Something went wrong on our side.');
    expect(panel).toHaveTextContent('Reference: 4bf92f3577b34da6');
    expect(callsTo(ME_PATH)).toBe(4); // the first call and 3 read retries (queryClient.ts)

    api.routes.set(ME_PATH, () => json(me()));
    await userEvent.setup().click(within(panel).getByRole('button', { name: 'Try again' }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/weddings/new');
    });
  });
});

describe('landing page probe (UX.md §2.2 `/`)', () => {
  it('sends a signed-in user to /app', async () => {
    const { router } = renderApp('/');
    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/weddings/new');
    });
  });

  it('stays on the landing page on 401, without retrying or redirecting', async () => {
    signedOut();
    renderApp('/');
    await screen.findByRole('heading', { level: 1, name: 'Wedding planning app for couples' });
    await waitFor(() => {
      expect(callsTo(ME_PATH)).toBe(1);
    });
    await act(() => new Promise((resolve) => setTimeout(resolve, 20)));
    expect(callsTo(ME_PATH)).toBe(1);
    expect(assign()).not.toHaveBeenCalled();
    const signIns = screen.getAllByRole('link', { name: 'Sign in' });
    expect(signIns.length).toBeGreaterThan(0);
    for (const link of signIns) expect(link).toHaveAttribute('href', LOGIN_PATH);
    for (const link of screen.getAllByRole('link', { name: 'Create your wedding' })) {
      expect(link).toHaveAttribute('href', LOGIN_PATH);
    }
  });
});

describe('sign-out (API.md §A10, D-62)', () => {
  async function signOut() {
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Account menu' }));
    const submitted = captureSubmit();
    await user.click(await screen.findByRole('menuitem', { name: 'Sign out' }));
    return submitted;
  }

  it('posts the __Host-XSRF-TOKEN value, as is, in _csrf to /logout', async () => {
    renderApp('/weddings');
    await within(await screen.findByRole('banner')).findByText('Dana Levi'); // getMe answered: cookie set

    const form = await signOut();

    expect(form).toEqual({ action: '/logout', method: 'post', csrf: CSRF_TOKEN });
    expect(callsTo(ME_PATH)).toBe(1);
    expect(localStorage.getItem('wf.signedOut')).not.toBeNull();
  });

  it('bootstraps the CSRF cookie through getMe first when it is missing', async () => {
    renderApp('/weddings');
    await within(await screen.findByRole('banner')).findByText('Dana Levi');
    api.cookies.delete(CSRF_COOKIE); // e.g. cleared by another tab's logout

    const form = await signOut();

    expect(form.csrf).toBe(CSRF_TOKEN);
    expect(callsTo(ME_PATH)).toBe(2);
  });

  it('shows an error when the CSRF bootstrap fails, instead of doing nothing', async () => {
    renderApp('/weddings');
    await within(await screen.findByRole('banner')).findByText('Dana Levi');
    api.cookies.delete(CSRF_COOKIE);
    api.routes.set(ME_PATH, () => problem(500, 'INTERNAL_ERROR'));
    const submitted = vi.fn();
    document.addEventListener('submit', submitted);

    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: 'Account menu' }));
    await user.click(await screen.findByRole('menuitem', { name: 'Sign out' }));

    expect(await screen.findByText("We couldn't sign you out. Check your connection and try again.")).toHaveAttribute(
      'role',
      'alert',
    );
    expect(submitted).not.toHaveBeenCalled();
    expect(assign()).not.toHaveBeenCalled();
    document.removeEventListener('submit', submitted);
  });

  it('clears the invite token before posting (API.md §B2 step 4)', async () => {
    sessionStorage.setItem('wf.invite', 'synthetic-invite-token');
    renderApp('/weddings');
    await within(await screen.findByRole('banner')).findByText('Dana Levi');
    await signOut();
    expect(sessionStorage.getItem('wf.invite')).toBeNull();
  });
});

describe('/signed-out (UX.md §2.2, D-68)', () => {
  it('confirms sign-out and offers "Sign in again", without redirecting even when a session exists', async () => {
    const { router } = renderApp('/signed-out'); // the default mock would answer getMe with 200

    expect(await screen.findByRole('heading', { level: 1, name: "You're signed out" })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Sign in again' })).toHaveAttribute('href', LOGIN_PATH);
    // Set by Page's effect, which may run after the commit findBy* saw (as in rsvp.test.tsx).
    await waitFor(() => {
      expect(document.title).toBe("You're signed out · WeddingFlow");
    });

    await act(() => new Promise((resolve) => setTimeout(resolve, 20)));
    expect(router.state.location.pathname).toBe('/signed-out');
    expect(callsTo(ME_PATH)).toBe(0);
    expect(assign()).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Account menu' })).not.toBeInTheDocument();
  });

  it('is where other tabs go when one tab signs out (wf.signedOut storage event)', async () => {
    const { router } = renderApp('/weddings');
    await within(await screen.findByRole('banner')).findByText('Dana Levi');

    act(() => {
      window.dispatchEvent(new StorageEvent('storage', { key: 'wf.signedOut', newValue: String(Date.now()) }));
    });

    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/signed-out');
    });
    expect(await screen.findByRole('heading', { level: 1, name: "You're signed out" })).toBeInTheDocument();
  });
});

function DirtyForm({ text }: { text: string }) {
  useUnsavedChanges(() => text);
  return null;
}

describe('session expired during a write (UX.md §8.3, D-53)', () => {
  it('shows the dialog on a write 401 instead of navigating away', async () => {
    api.routes.set('POST /api/v1/weddings', () => problem(401, 'UNAUTHENTICATED'));
    renderApp('/weddings/new');
    await within(await screen.findByRole('banner')).findByText('Dana Levi');

    await act(() => apiFetch('/api/v1/weddings', { method: 'POST', body: '{}' }).catch(() => undefined));

    const dialog = await screen.findByRole('alertdialog', { name: 'Your session has ended' });
    expect(assign()).not.toHaveBeenCalled();
    await waitFor(() => {
      expect(dialog).toContainElement(document.activeElement as HTMLElement); // focus moved into the dialog
    });
    expect(within(dialog).queryByRole('button', { name: 'Copy my changes' })).not.toBeInTheDocument();

    await userEvent.setup().click(within(dialog).getByRole('button', { name: 'Sign in again' }));
    expect(assign()).toHaveBeenCalledWith(LOGIN_PATH);
    expect(sessionStorage.getItem('wf.returnTo')).toBe('/weddings/new');
  });

  it('offers "Copy my changes" when a form is dirty, even for a read 401, and copies them as text', async () => {
    renderApp('/weddings/new');
    await within(await screen.findByRole('banner')).findByText('Dana Levi');
    render(<DirtyForm text={'Partner 1: Dana\nPartner 2: Noa'} />);
    const user = userEvent.setup();

    api.routes.set('GET /api/v1/weddings', () => problem(401, 'UNAUTHENTICATED'));
    await act(() => apiFetch('/api/v1/weddings').catch(() => undefined));

    const dialog = await screen.findByRole('alertdialog');
    expect(assign()).not.toHaveBeenCalled();
    await waitFor(() => {
      expect(dialog).toContainElement(document.activeElement as HTMLElement);
    });
    await user.click(within(dialog).getByRole('button', { name: 'Copy my changes' }));
    // Focus stays in the dialog, on the (relabelled) button, so "Sign in again" is one Tab away.
    expect(within(dialog).getByRole('button', { name: 'Copied' })).toHaveFocus();
    expect(await navigator.clipboard.readText()).toBe('Partner 1: Dana\nPartner 2: Noa');
    expect(within(dialog).getByRole('button', { name: 'Copied' })).toBeInTheDocument();
    expect(localStorage.length + sessionStorage.length).toBe(0); // no drafts stored
  });
});
