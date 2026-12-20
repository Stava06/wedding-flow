// Invitation helpers (UX.md §6.9, §10.3; API.md §B6; INV-3…INV-7; D-33): the send's
// Idempotency-Key kept per wedding in sessionStorage until a terminal outcome (ids only, never names
// or links, UX.md §12), the send with its retries, the preflight grouping and the clipboard write.
import { sendInvitations } from './generated/endpoints/invitation/invitation';
import type { Invitation, SendInvitationsResponse } from './generated/model';
import { isRetryableCommitError } from './imports';

/** Polling interval of the invitations screen (UX.md §4, A-11). */
export const INVITATION_POLL_MS = 15_000;
export const INVITATION_PAGE_SIZE = 50;
export const SEND_ATTEMPTS = 3;
/** API.md §B6: 1–500 distinct ids per send (a page holds at most 50). */
export const SEND_MAX = 500;
/** UX.md §10.3: a stored key older than this is discarded unused (the API keeps keys for 24 h). */
export const PENDING_SEND_MAX_AGE_MS = 23 * 60 * 60 * 1000;

/** The display states (INV-3), in the order of the filter chips. */
export const DISPLAY_STATES = ['NOT_SENT', 'SENDING', 'SENT', 'OPENED', 'RESPONDED', 'FAILED', 'REVOKED'] as const;
export type DisplayState = (typeof DISPLAY_STATES)[number];

/** The `lastFailureCode` values with their own text (PROBLEM_TYPES §6); others get the generic one. */
export const FAILURE_CODES = ['INVALID_RECIPIENT', 'REJECTED', 'PROVIDER_ERROR', 'MAX_ATTEMPTS', 'BOUNCED'] as const;

/** The send preflight (UX.md §10.3), computed from the list data the user is looking at. */
export interface SendPreflight {
  /** NOT_SENT and FAILED with an email: sent. */
  fresh: Invitation[];
  /** SENT, OPENED and RESPONDED with an email: sent only when "re-send" is ticked. */
  already: Invitation[];
  /** Of `already`, those that have answered. */
  responded: number;
  /** SENDING: the server would skip them (ALREADY_SENDING). */
  sending: Invitation[];
  /** No contact email (and not revoked): can't be emailed; offer Copy link. */
  noEmail: Invitation[];
  revoked: Invitation[];
}

export function preflight(invitations: readonly Invitation[]): SendPreflight {
  const result: SendPreflight = { fresh: [], already: [], responded: 0, sending: [], noEmail: [], revoked: [] };
  for (const invitation of invitations) {
    const state = invitation.displayState;
    if (state === 'REVOKED') result.revoked.push(invitation);
    else if (!invitation.hasContactEmail) result.noEmail.push(invitation);
    else if (state === 'SENDING') result.sending.push(invitation);
    else if (state === 'NOT_SENT' || state === 'FAILED') result.fresh.push(invitation);
    else {
      result.already.push(invitation);
      if (state === 'RESPONDED') result.responded += 1;
    }
  }
  return result;
}

/** The ids a confirmed send posts: the fresh ones, plus the already sent ones when re-send is ticked. */
export function idsToSend(check: SendPreflight, resend: boolean): string[] {
  return [...check.fresh, ...(resend ? check.already : [])].map((invitation) => invitation.id);
}

const pendingKey = (weddingId: string) => `wf.send.${weddingId}`;

export interface PendingSend {
  key: string;
  /** The body the key was used with, sorted (same key + other body → 422). */
  ids: string[];
  /** Epoch milliseconds of the first confirmation. */
  createdAt: number;
}

function readPending(weddingId: string): PendingSend | undefined {
  try {
    const raw = sessionStorage.getItem(pendingKey(weddingId));
    if (raw === null) return undefined;
    const value = JSON.parse(raw) as Partial<PendingSend>;
    if (typeof value.key !== 'string' || !Array.isArray(value.ids) || typeof value.createdAt !== 'number') return undefined;
    return { key: value.key, ids: value.ids.filter((id): id is string => typeof id === 'string'), createdAt: value.createdAt };
  } catch {
    return undefined;
  }
}

function writePending(weddingId: string, value: PendingSend | undefined): void {
  try {
    if (value === undefined) sessionStorage.removeItem(pendingKey(weddingId));
    else sessionStorage.setItem(pendingKey(weddingId), JSON.stringify(value));
  } catch {
    // Storage full or disabled: the key lasts only while the page is open.
  }
}

/** A terminal outcome (202, or a 4xx other than 401): the key is forgotten; the next send gets a new one. */
export function forgetSend(weddingId: string): void {
  writePending(weddingId, undefined);
}

/**
 * A send left unfinished in this tab (a reload during the request, UX.md §10.3). Younger than 23 h →
 * `pending` (re-send with the same key: the server replays a finished request). Older → discarded
 * without a request, `expired`, because the server may have purged the key and would really re-send.
 */
export function pendingSend(weddingId: string, now = Date.now()): { pending: PendingSend } | { expired: true } | undefined {
  const stored = readPending(weddingId);
  if (stored === undefined) return undefined;
  if (now - stored.createdAt >= PENDING_SEND_MAX_AGE_MS || stored.createdAt > now) {
    forgetSend(weddingId);
    return { expired: true };
  }
  return { pending: stored };
}

function sameIds(a: readonly string[], b: readonly string[]): boolean {
  return a.length === b.length && a.every((value, index) => value === b[index]);
}

/**
 * Another send is still unconfirmed (no 202 and no terminal error yet). Its key is the only proof
 * that a retry is a replay (D-33), so it is never overwritten: that send must be checked first.
 */
export class UnconfirmedSendError extends Error {
  constructor(readonly pending: PendingSend) {
    super('An earlier invitation send is not confirmed yet');
  }
}

/**
 * The Idempotency-Key of this confirmation: the stored one for the same ids (a retry, "Try again"),
 * else a new one, stored before the request is made. One unconfirmed send per wedding and tab: a
 * fresh stored key for other ids throws `UnconfirmedSendError` instead of being replaced.
 */
export function sendKeyFor(weddingId: string, ids: readonly string[], newKey: () => string = () => crypto.randomUUID(), now = Date.now()): string {
  const sorted = [...ids].sort();
  const stored = readPending(weddingId);
  if (stored !== undefined && now - stored.createdAt < PENDING_SEND_MAX_AGE_MS && stored.createdAt <= now) {
    if (sameIds([...stored.ids].sort(), sorted)) return stored.key;
    throw new UnconfirmedSendError(stored);
  }
  const key = newKey();
  writePending(weddingId, { key, ids: sorted, createdAt: now });
  return key;
}

/**
 * `sendInvitations` with up to three attempts under one key (network errors and 503, UX.md §10.3).
 * `onAttempt` reports attempts 2 and 3. The last error is thrown; the key stays stored unless the
 * caller sees a terminal outcome and calls `forgetSend`. `resume` replays exactly a stored send
 * ("Check again"): its own key and ids, never a new key.
 */
export async function sendWithRetries(
  weddingId: string,
  ids: readonly string[],
  {
    onAttempt,
    onStart,
    newKey,
    resume,
  }: { onAttempt?: (attempt: number) => void; onStart?: (() => void) | undefined; newKey?: () => string; resume?: PendingSend } = {},
): Promise<SendInvitationsResponse> {
  const key = resume?.key ?? sendKeyFor(weddingId, ids, newKey);
  onStart?.();
  let lastError: unknown;
  for (let attempt = 1; attempt <= SEND_ATTEMPTS; attempt++) {
    if (attempt > 1) onAttempt?.(attempt);
    try {
      return await sendInvitations(weddingId, { invitationIds: [...ids] }, { headers: { 'Idempotency-Key': key } });
    } catch (error) {
      lastError = error;
      if (!isRetryableCommitError(error)) break;
    }
  }
  throw lastError;
}

/**
 * Writes text to the clipboard. `false` when the browser refuses (no permission, no secure
 * context, no focus): the caller shows the text for manual copying (UX.md §6.9).
 */
export async function copyToClipboard(text: string): Promise<boolean> {
  try {
    // Missing outside a secure context (and in older browsers), whatever the DOM types say.
    const clipboard = navigator.clipboard as Clipboard | undefined;
    if (clipboard === undefined) return false;
    await clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}
