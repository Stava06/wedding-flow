import { afterEach, describe, expect, it } from 'vitest';
import { captureInviteFragment, clearInvite, INVITE_TTL_MS, storedInvite } from './invite';
import { prepareSignOut } from './session';

const TOKEN = 'AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_abcde'; // 43 base64url characters

afterEach(() => {
  window.history.replaceState(null, '', '/');
});

describe('co-owner invite token handling (API.md §B2, UX.md §12)', () => {
  it('moves the token from the fragment to sessionStorage and strips the fragment', () => {
    window.history.replaceState(null, '', `/invite#${TOKEN}`);

    captureInviteFragment(1_000);

    expect(window.location.hash).toBe('');
    expect(window.location.href).not.toContain(TOKEN);
    expect(window.location.pathname).toBe('/invite');
    expect(storedInvite(1_000)).toEqual({ kind: 'token', token: TOKEN });
    expect(JSON.parse(sessionStorage.getItem('wf.invite') ?? '{}')).toEqual({ token: TOKEN, expiresAt: 1_000 + INVITE_TTL_MS });
    expect(localStorage.length).toBe(0);
  });

  it('is idempotent: a second call keeps the stored token', () => {
    window.history.replaceState(null, '', `/invite#${TOKEN}`);
    captureInviteFragment();
    captureInviteFragment();
    expect(storedInvite()).toEqual({ kind: 'token', token: TOKEN });
  });

  it('a new link replaces an older stored token', () => {
    window.history.replaceState(null, '', `/invite#${TOKEN}`);
    captureInviteFragment();
    const other = `${'x'.repeat(42)}Z`;
    window.history.replaceState(null, '', `/invite#${other}`);
    captureInviteFragment();
    expect(storedInvite()).toEqual({ kind: 'token', token: other });
  });

  it('strips a malformed fragment and keeps only a marker, never the value', () => {
    window.history.replaceState(null, '', '/invite#not-a-token');
    captureInviteFragment();
    expect(window.location.hash).toBe('');
    expect(storedInvite()).toEqual({ kind: 'malformed' });
    expect(sessionStorage.getItem('wf.invite')).not.toContain('not-a-token');
  });

  it('ignores and deletes an expired or tampered entry', () => {
    window.history.replaceState(null, '', `/invite#${TOKEN}`);
    captureInviteFragment(0);
    expect(storedInvite(INVITE_TTL_MS + 1)).toEqual({ kind: 'none' });
    expect(sessionStorage.getItem('wf.invite')).toBeNull();

    sessionStorage.setItem('wf.invite', JSON.stringify({ token: '<script>', expiresAt: Date.now() + 1000 }));
    expect(storedInvite()).toEqual({ kind: 'none' });
    sessionStorage.setItem('wf.invite', '{not json');
    expect(storedInvite()).toEqual({ kind: 'none' });
  });

  it('is deleted by clearInvite and by sign-out', () => {
    window.history.replaceState(null, '', `/invite#${TOKEN}`);
    captureInviteFragment();
    clearInvite();
    expect(storedInvite()).toEqual({ kind: 'none' });

    window.history.replaceState(null, '', `/invite#${TOKEN}`);
    captureInviteFragment();
    prepareSignOut();
    expect(storedInvite()).toEqual({ kind: 'none' });
  });

  it('does nothing without a fragment', () => {
    window.history.replaceState(null, '', '/invite');
    captureInviteFragment();
    expect(storedInvite()).toEqual({ kind: 'none' });
  });
});
