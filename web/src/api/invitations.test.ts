import { beforeEach, describe, expect, it } from 'vitest';
import { api, json, problem, WEDDING_ID } from '../test/api';
import type { Invitation } from './generated/model';
import { ApiProblemError } from './http/problem';
import { ExpiredSendError, forgetSend, idsToSend, PENDING_SEND_MAX_AGE_MS, pendingSend, preflight, sendKeyFor, sendWithRetries, UnconfirmedSendError } from './invitations';

const SEND = `POST /api/v1/weddings/${WEDDING_ID}/invitations/send`;

function invitation(id: string, displayState: Invitation['displayState'], hasContactEmail = true): Invitation {
  return {
    id,
    householdId: `h-${id}`,
    householdName: `Household ${id}`,
    hasContactEmail,
    displayState,
    deliveryStatus: displayState === 'REVOKED' || displayState === 'OPENED' || displayState === 'RESPONDED' ? 'SENT' : displayState,
    lastSentAt: null,
    lastFailureCode: null,
    firstOpenedAt: null,
    lastRespondedAt: null,
    revokedAt: null,
    tokenGeneration: 1,
    memberCount: 2,
    attendingCount: 0,
    anonymized: false,
    personalLinks: false,
    personalInvitations: [],
  };
}

function keysSent(): (string | null)[] {
  return api.fetch.mock.calls.map(([, init]) => new Headers(init?.headers).get('Idempotency-Key'));
}

beforeEach(() => {
  sessionStorage.clear();
  api.setCsrfCookie();
});

describe('send preflight (UX.md §10.3)', () => {
  it('groups the selection: fresh, already sent, sending, no email, revoked', () => {
    const check = preflight([
      invitation('a', 'NOT_SENT'),
      invitation('b', 'FAILED'),
      invitation('c', 'SENT'),
      invitation('d', 'RESPONDED'),
      invitation('e', 'SENDING'),
      invitation('f', 'NOT_SENT', false),
      invitation('g', 'REVOKED', false),
    ]);
    expect(check.fresh.map((i) => i.id)).toEqual(['a', 'b']);
    expect(check.already.map((i) => i.id)).toEqual(['c', 'd']);
    expect(check.responded).toBe(1);
    expect(check.sending.map((i) => i.id)).toEqual(['e']);
    expect(check.noEmail.map((i) => i.id)).toEqual(['f']);
    expect(check.revoked.map((i) => i.id)).toEqual(['g']);
    expect(idsToSend(check, false)).toEqual(['a', 'b']);
    expect(idsToSend(check, true)).toEqual(['a', 'b', 'c', 'd']);
  });

  it('D-86: leaves out links that must be regenerated, whatever the email or display state', () => {
    const unreadable = (id: string, displayState: Invitation['displayState'], hasContactEmail = true): Invitation => ({
      ...invitation(id, displayState, hasContactEmail),
      deliveryStatus: 'FAILED',
      lastFailureCode: 'LINK_UNREADABLE',
    });
    const check = preflight([
      invitation('a', 'NOT_SENT'),
      unreadable('b', 'FAILED'),
      unreadable('c', 'RESPONDED'),
      unreadable('d', 'FAILED', false),
      { ...invitation('e', 'FAILED'), lastFailureCode: 'INVALID_RECIPIENT' },
      { ...unreadable('f', 'REVOKED'), revokedAt: '2027-06-04T09:00:00Z' },
    ]);
    expect(check.unreadable.map((i) => i.id)).toEqual(['b', 'c', 'd']);
    expect(check.fresh.map((i) => i.id)).toEqual(['a', 'e']);
    expect(check.noEmail).toEqual([]);
    expect(check.revoked.map((i) => i.id)).toEqual(['f']);
    expect(idsToSend(check, true)).toEqual(['a', 'e']);
  });
});

describe('the send Idempotency-Key in sessionStorage (§10.3, §12)', () => {
  it('reuses the key for the same ids, in any order, and never overwrites an unconfirmed key', () => {
    let n = 0;
    const newKey = () => `key-${String(++n)}`;
    expect(sendKeyFor(WEDDING_ID, ['b', 'a'], newKey, 1000)).toBe('key-1');
    expect(sendKeyFor(WEDDING_ID, ['a', 'b'], newKey, 2000)).toBe('key-1');
    // Another selection while key-1 is unconfirmed: refused, key-1 stays (D-33).
    expect(() => sendKeyFor(WEDDING_ID, ['a'], newKey, 3000)).toThrow(UnconfirmedSendError);
    expect(pendingSend(WEDDING_ID, 3000)).toMatchObject({ pending: { key: 'key-1', ids: ['a', 'b'] } });
    // After a terminal outcome the next send gets a new key.
    forgetSend(WEDDING_ID);
    expect(sendKeyFor(WEDDING_ID, ['a'], newKey, 3000)).toBe('key-2');
    // Ids and the time only: never names or links.
    expect(JSON.parse(sessionStorage.getItem(`wf.send.${WEDDING_ID}`) ?? '{}')).toEqual({ key: 'key-2', ids: ['a'], createdAt: 3000 });
    forgetSend(WEDDING_ID);
    expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).toBeNull();
  });

  it('offers a pending send younger than 23 h and discards an older one without a request', () => {
    sendKeyFor(WEDDING_ID, ['a'], () => 'k', 0);
    expect(pendingSend(WEDDING_ID, PENDING_SEND_MAX_AGE_MS - 1)).toEqual({ pending: { key: 'k', ids: ['a'], createdAt: 0 } });
    expect(pendingSend(WEDDING_ID, PENDING_SEND_MAX_AGE_MS)).toEqual({ expired: true });
    expect(pendingSend(WEDDING_ID, PENDING_SEND_MAX_AGE_MS)).toBeUndefined();
    expect(api.fetch).not.toHaveBeenCalled();
  });

  it('does not reuse a key of 23 h or older, for the same or other ids', () => {
    sendKeyFor(WEDDING_ID, ['a'], () => 'old', 0);
    expect(sendKeyFor(WEDDING_ID, ['a'], () => 'new', PENDING_SEND_MAX_AGE_MS)).toBe('new');
    sendKeyFor(WEDDING_ID, ['a'], () => 'x', PENDING_SEND_MAX_AGE_MS * 3);
    expect(sendKeyFor(WEDDING_ID, ['b'], () => 'other', PENDING_SEND_MAX_AGE_MS * 4)).toBe('other');
  });
});

describe('sendWithRetries', () => {
  it('retries network errors and 503 with the same key, then returns the 202 body', async () => {
    let calls = 0;
    api.routes.set(SEND, () => {
      calls += 1;
      if (calls === 1) throw new TypeError('Failed to fetch');
      if (calls === 2) return problem(503, 'TEMPORARILY_UNAVAILABLE');
      return json({ requestId: 'r', queued: ['a'], skipped: [] }, 202);
    });
    const attempts: number[] = [];
    const result = await sendWithRetries(WEDDING_ID, ['a'], { newKey: () => 'k1', onAttempt: (a) => attempts.push(a) });
    expect(result.queued).toEqual(['a']);
    expect(attempts).toEqual([2, 3]);
    expect(keysSent()).toEqual(['k1', 'k1', 'k1']);
  });

  it('keeps the key after three failed attempts, so "Try again" replays it', async () => {
    api.routes.set(SEND, () => problem(503, 'TEMPORARILY_UNAVAILABLE'));
    await expect(sendWithRetries(WEDDING_ID, ['a'], { newKey: () => 'k1' })).rejects.toBeInstanceOf(ApiProblemError);
    expect(keysSent()).toEqual(['k1', 'k1', 'k1']);
    expect(pendingSend(WEDDING_ID)).toMatchObject({ pending: { key: 'k1' } });
  });

  it('replays a resumed send with exactly its stored key, and makes no request when another send is unconfirmed', async () => {
    api.routes.set(SEND, () => json({ requestId: 'r', queued: ['a'], skipped: [] }, 202));
    sendKeyFor(WEDDING_ID, ['a'], () => 'stored');
    await expect(sendWithRetries(WEDDING_ID, ['b'], { newKey: () => 'k2' })).rejects.toBeInstanceOf(UnconfirmedSendError);
    expect(api.fetch).not.toHaveBeenCalled();
    let started = 0;
    await sendWithRetries(WEDDING_ID, ['a'], { resume: { key: 'stored', ids: ['a'], createdAt: Date.now() }, onStart: () => {
        started += 1;
      },
    });
    expect(keysSent()).toEqual(['stored']);
    expect(started).toBe(1);
  });

  it('refuses to replay a key of 23 h or older at the call, without a request, and drops the stored entry', async () => {
    api.routes.set(SEND, () => json({ requestId: 'r', queued: ['a'], skipped: [] }, 202));
    const createdAt = Date.now();
    sendKeyFor(WEDDING_ID, ['a'], () => 'stored', createdAt);
    const stored = { key: 'stored', ids: ['a'], createdAt };
    let started = 0;
    const later = () => createdAt + PENDING_SEND_MAX_AGE_MS;
    await expect(sendWithRetries(WEDDING_ID, ['a'], { resume: stored, now: later, onStart: () => (started += 1) })).rejects.toBeInstanceOf(ExpiredSendError);
    expect(api.fetch).not.toHaveBeenCalled();
    expect(started).toBe(0);
    expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).toBeNull();
    // Just under 23 h it is still replayed.
    await sendWithRetries(WEDDING_ID, ['a'], { resume: stored, now: () => later() - 1 });
    expect(keysSent()).toEqual(['stored']);
  });

  it('reports the send it used, so a retry can replay it', async () => {
    api.routes.set(SEND, () => problem(503, 'TEMPORARILY_UNAVAILABLE'));
    const used: unknown[] = [];
    await expect(sendWithRetries(WEDDING_ID, ['b', 'a'], { newKey: () => 'k1', onKey: (pending) => used.push(pending) })).rejects.toBeInstanceOf(ApiProblemError);
    expect(used).toEqual([expect.objectContaining({ key: 'k1', ids: ['a', 'b'] })]);
  });

  it('does not retry a terminal 4xx', async () => {
    api.routes.set(SEND, () => problem(409, 'WEDDING_NOT_PLANNING'));
    await expect(sendWithRetries(WEDDING_ID, ['a'], { newKey: () => 'k1' })).rejects.toMatchObject({ code: 'WEDDING_NOT_PLANNING' });
    expect(keysSent()).toEqual(['k1']);
  });
});
