// Invitation helpers (UX.md §6.9, §10.3; API.md §B6; INV-3…INV-7; D-33): the send's
// Idempotency-Key kept per wedding in sessionStorage until a terminal outcome (ids only, never names
// or links, UX.md §12), the send with its retries, the preflight grouping and the clipboard write.
import { sendInvitations } from './generated/endpoints/invitation/invitation';
import type { Invitation, PersonalInvitation, SendInvitationsResponse } from './generated/model';
import { isRetryableCommitError } from './imports';

/**
 * D-106: a person's own link, shaped as an invitation so the send, copy, regenerate and revoke
 * dialogs serve both. `id` is `guest:<guestId>` (never a real invitation id), so a send's stored ids
 * can mix households and people; `personal` holds the ids the personal endpoints take.
 */
export type LinkTarget = Invitation & { personal?: { invitationId: string; guestId: string } };

const PERSON_PREFIX = 'guest:';

/** The full name of a person on a personal link. */
export function personName(person: Pick<PersonalInvitation, 'firstName' | 'lastName'>): string {
  return [person.firstName, person.lastName ?? ''].filter((part) => part !== '').join(' ');
}

/** A personal link as a `LinkTarget` of its household's invitation. */
export function personalTarget(household: Pick<Invitation, 'id' | 'householdId'>, person: PersonalInvitation): LinkTarget {
  return {
    id: `${PERSON_PREFIX}${person.guestId}`,
    householdId: household.householdId,
    householdName: personName(person),
    hasContactEmail: person.hasEmail,
    displayState: person.displayState,
    deliveryStatus: person.deliveryStatus,
    lastFailureCode: person.lastFailureCode,
    lastSentAt: person.lastSentAt,
    firstOpenedAt: person.firstOpenedAt,
    lastRespondedAt: person.lastRespondedAt,
    revokedAt: person.revokedAt,
    tokenGeneration: person.tokenGeneration,
    anonymized: person.anonymized,
    memberCount: 1,
    attendingCount: person.attending === true ? 1 : 0,
    personalLinks: false,
    personalInvitations: [],
    personal: { invitationId: household.id, guestId: person.guestId },
  };
}

/** The send body for ids that may mix household invitations and `guest:` people. */
export function sendBody(ids: readonly string[]): { invitationIds?: string[]; guestIds?: string[] } {
  const invitationIds = ids.filter((id) => !id.startsWith(PERSON_PREFIX));
  const guestIds = ids.filter((id) => id.startsWith(PERSON_PREFIX)).map((id) => id.slice(PERSON_PREFIX.length));
  return { ...(invitationIds.length > 0 ? { invitationIds } : {}), ...(guestIds.length > 0 ? { guestIds } : {}) };
}

/** The dialog id of a skipped send entry: the person's for a personal link, else the household's. */
export function skippedId(skip: { invitationId: string; guestId: string | null }): string {
  return skip.guestId === null ? skip.invitationId : `${PERSON_PREFIX}${skip.guestId}`;
}

export function isPersonId(id: string): boolean {
  return id.startsWith(PERSON_PREFIX);
}

/** The guest id of a `guest:` person id. */
export function personGuestId(id: string): string {
  return id.slice(PERSON_PREFIX.length);
}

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
export const FAILURE_CODES = ['INVALID_RECIPIENT', 'REJECTED', 'PROVIDER_ERROR', 'MAX_ATTEMPTS', 'BOUNCED', 'LINK_UNREADABLE'] as const;

/**
 * D-86: the stored link can't be decrypted, so the email was cancelled. Resending can't help; only
 * Regenerate does. Checked on `deliveryStatus`, so it shows even when OPENED or RESPONDED hide the
 * FAILED display state. A revoked link has its own remedy.
 */
export function linkUnreadable(invitation: Invitation): boolean {
  return invitation.deliveryStatus === 'FAILED' && invitation.lastFailureCode === 'LINK_UNREADABLE' && invitation.displayState !== 'REVOKED';
}

/** Regenerate is offered unless the link was removed for good (erasure, deletion, retention; D-86). */
export function canRegenerate(invitation: Invitation): boolean {
  return !invitation.anonymized;
}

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
  /** D-86: the stored link can't be read; the server skips them (LINK_UNREADABLE) until a regenerate. */
  unreadable: Invitation[];
}

export function preflight(invitations: readonly Invitation[]): SendPreflight {
  const result: SendPreflight = { fresh: [], already: [], responded: 0, sending: [], noEmail: [], revoked: [], unreadable: [] };
  for (const invitation of invitations) {
    const state = invitation.displayState;
    if (state === 'REVOKED') result.revoked.push(invitation);
    // Before the email check, as on the server: neither sending nor copying the link can help.
    else if (linkUnreadable(invitation)) result.unreadable.push(invitation);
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
  if (!isFresh(stored, now)) {
    forgetSend(weddingId);
    return { expired: true };
  }
  return { pending: stored };
}

/** Younger than 23 h (and not from the future, a clock moved backwards): the server still knows the key. */
function isFresh(pending: PendingSend, now: number): boolean {
  return now - pending.createdAt < PENDING_SEND_MAX_AGE_MS && pending.createdAt <= now;
}

/** Same ids, ignoring order. */
export function sameIds(a: readonly string[], b: readonly string[]): boolean {
  const left = [...a].sort();
  const right = [...b].sort();
  return left.length === right.length && left.every((value, index) => value === right[index]);
}

/**
 * A replay was asked for a key that is 23 h old or more (a dialog left open for hours). The server
 * may have purged it and would really send again, so nothing is sent (UX.md §10.3): the user checks
 * the states first.
 */
export class ExpiredSendError extends Error {
  constructor() {
    super('The unconfirmed invitation send is too old to replay');
  }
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
  return claimSend(weddingId, ids, newKey, now).key;
}

function claimSend(weddingId: string, ids: readonly string[], newKey: () => string, now: number): PendingSend {
  const stored = readPending(weddingId);
  if (stored !== undefined && isFresh(stored, now)) {
    if (sameIds(stored.ids, ids)) return stored;
    throw new UnconfirmedSendError(stored);
  }
  const claimed = { key: newKey(), ids: [...ids].sort(), createdAt: now };
  writePending(weddingId, claimed);
  return claimed;
}

/**
 * `sendInvitations` with up to three attempts under one key (network errors and 503, UX.md §10.3).
 * `onAttempt` reports attempts 2 and 3. The last error is thrown; the key stays stored unless the
 * caller sees a terminal outcome and calls `forgetSend`. `resume` replays exactly a known send
 * ("Check again", "Try again", "Check the last send"): its own key, never a new one. Its age is checked
 * at the call, not when it was read: 23 h or older throws `ExpiredSendError` before any request (and
 * the stored entry, if it is that key, is dropped). `onKey` gets the send that was used, so the caller
 * can replay it later.
 */
export async function sendWithRetries(
  weddingId: string,
  ids: readonly string[],
  {
    onAttempt,
    onStart,
    onKey,
    newKey = () => crypto.randomUUID(),
    resume,
    now = Date.now,
  }: {
    onAttempt?: (attempt: number) => void;
    onStart?: (() => void) | undefined;
    onKey?: (used: PendingSend) => void;
    newKey?: () => string;
    resume?: PendingSend | undefined;
    now?: () => number;
  } = {},
): Promise<SendInvitationsResponse> {
  let used: PendingSend;
  if (resume === undefined) {
    used = claimSend(weddingId, ids, newKey, now());
  } else {
    if (!isFresh(resume, now())) {
      if (readPending(weddingId)?.key === resume.key) forgetSend(weddingId);
      throw new ExpiredSendError();
    }
    used = resume;
  }
  const key = used.key;
  onKey?.(used);
  onStart?.();
  let lastError: unknown;
  for (let attempt = 1; attempt <= SEND_ATTEMPTS; attempt++) {
    if (attempt > 1) onAttempt?.(attempt);
    try {
      return await sendInvitations(weddingId, sendBody(ids), { headers: { 'Idempotency-Key': key } });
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
