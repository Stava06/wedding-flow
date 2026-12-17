import { describe, expect, it } from 'vitest';
import {
  isLocalPath,
  rememberReturnTo,
  SIGN_IN_LOOP_WINDOW_MS,
  signInStartedRecently,
  signInSucceeded,
  takeReturnTo,
} from './session';

// THREAT_MODEL TM-E7: `/app` navigates to `wf.returnTo` after sign-in, so nothing but a same-origin
// path may come out of it, whether written by rememberReturnTo or tampered with in sessionStorage.
const REJECTED: [string, string][] = [
  ['protocol-relative', '//evil.example/x'],
  ['backslash host', '/\\evil.example'],
  ['backslash host with path', '/\\evil.example/x'],
  ['tab before the host', '/\t/evil.example'],
  ['newline before the host', '/\n/evil.example'],
  ['carriage return', '/weddings\r/x'],
  ['NUL', '/weddings\u0000'],
  ['DEL', '/weddings\u007f'],
  ['javascript: URL', 'javascript:alert(1)'],
  ['absolute https URL', 'https://evil.example/x'],
  ['absolute http URL on our host', 'http://localhost:3000/weddings'],
  ['relative path', 'weddings'],
  ['empty', ''],
  ['the entry itself', '/app'],
  ['the entry with a slash', '/app/'],
  ['the entry with slashes', '/app//'],
];

const ACCEPTED = ['/weddings', '/weddings/0190a1b2-0000-7000-8000-000000000001/guests', '/account', '/apple', '/app/x'];

describe('wf.returnTo validation (TM-E7)', () => {
  it.each(REJECTED)('rememberReturnTo ignores %s (%j)', (_label, path) => {
    rememberReturnTo(path);
    expect(sessionStorage.getItem('wf.returnTo')).toBeNull();
  });

  it.each(REJECTED)('takeReturnTo rejects a tampered %s (%j) and clears it', (_label, path) => {
    sessionStorage.setItem('wf.returnTo', path);
    expect(takeReturnTo()).toBeUndefined();
    expect(sessionStorage.getItem('wf.returnTo')).toBeNull();
  });

  it.each(ACCEPTED)('round-trips the same-origin path %j once', (path) => {
    rememberReturnTo(path);
    expect(takeReturnTo()).toBe(path);
    expect(takeReturnTo()).toBeUndefined();
  });

  it('isLocalPath accepts exactly the same-origin paths', () => {
    expect(REJECTED.filter(([, path]) => !path.startsWith('/app')).map(([, path]) => isLocalPath(path))).not.toContain(true);
    expect(ACCEPTED.map(isLocalPath)).not.toContain(false);
  });
});

describe('sign-in loop guard', () => {
  it('is recent only within the window after a sign-in start, and cleared on success', () => {
    expect(signInStartedRecently()).toBe(false);
    const now = Date.now();
    sessionStorage.setItem('wf.signInAt', String(now));
    expect(signInStartedRecently(now + SIGN_IN_LOOP_WINDOW_MS - 1)).toBe(true);
    expect(signInStartedRecently(now + SIGN_IN_LOOP_WINDOW_MS)).toBe(false);
    signInSucceeded();
    expect(signInStartedRecently(now)).toBe(false);
  });

  it('treats a garbage timestamp as no sign-in', () => {
    sessionStorage.setItem('wf.signInAt', 'not-a-number');
    expect(signInStartedRecently()).toBe(false);
  });
});
