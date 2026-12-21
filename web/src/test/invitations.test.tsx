// Slice 7.4 screens against the mocked BFF (src/test/api.ts): the invitations list (state badge,
// filters, search, sort), bulk send with its preflight, Idempotency-Key and result, copy link,
// regenerate and revoke, the household editor's invitation section, VIEWER and COMPLETED.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { HouseholdDetail, Invitation } from '../api/generated/model';
import { api, callsTo, dashboard, json, problem, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { isolated, plain } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const I1 = '0190a1b2-0000-7000-8000-0000000000i1';
const I2 = '0190a1b2-0000-7000-8000-0000000000i2';
const I3 = '0190a1b2-0000-7000-8000-0000000000i3';
const I4 = '0190a1b2-0000-7000-8000-0000000000i4';
const H1 = '0190a1b2-0000-7000-8000-0000000000h1';
const LINK = 'https://app.weddingflow.test/rsvp#AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCd';
const PAGE_PATH = `/weddings/${WEDDING_ID}/invitations`;

function invitation(id: string, householdName: string, overrides: Partial<Invitation> = {}): Invitation {
  return {
    id,
    householdId: `${id.slice(0, -2)}h${id.slice(-1)}`,
    householdName,
    hasContactEmail: true,
    displayState: 'NOT_SENT',
    deliveryStatus: 'NOT_SENT',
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
    ...overrides,
  };
}

function requestsTo(key: string): { url: URL; init: RequestInit }[] {
  return api.fetch.mock.calls
    .map(([input, init]) => ({ url: new URL(input as string, window.location.href), init: init ?? {} }))
    .filter(({ url, init }) => `${(init.method ?? 'GET').toUpperCase()} ${url.pathname}` === key);
}

function withInvitations(items: Invitation[]) {
  const page = { items, page: 0, size: 50, totalItems: items.length };
  api.routes.set(`GET ${BASE}/invitations`, () => json(page));
  api.routes.set(`POST ${BASE}/invitations/search`, () => json(page));
}

const levi = () => invitation(I1, 'The Levi family');
const cohens = () => invitation(I2, 'The Cohens', { displayState: 'FAILED', deliveryStatus: 'FAILED', lastFailureCode: 'INVALID_RECIPIENT', lastSentAt: '2027-06-03T09:00:00Z' });
const smiths = () => invitation(I3, 'The Smiths', { hasContactEmail: false });
const esther = () => invitation(I4, 'Grandma Esther', { displayState: 'REVOKED', deliveryStatus: 'SENT', revokedAt: '2027-06-04T09:00:00Z' });

beforeEach(() => {
  api.setCsrfCookie();
});

describe('invitations list /invitations (UX.md §6.9)', () => {
  it('shows a state badge per household, the failure reason, and filters, sorts and searches', async () => {
    const user = userEvent.setup();
    withInvitations([levi(), cohens(), smiths(), esther()]);
    api.routes.set(`GET ${BASE}/dashboard`, () =>
      json(dashboard({ invitations: { NOT_SENT: 2, SENDING: 0, SENT: 0, OPENED: 0, RESPONDED: 0, FAILED: 1, REVOKED: 1 } })),
    );
    const { router } = renderApp(PAGE_PATH);

    const levis = await screen.findByRole('row', { name: isolated('The Levi family') });
    expect(within(levis).getByText('Not sent')).toBeInTheDocument();
    expect(within(levis).getByText('2 guests')).toBeInTheDocument();
    const failed = screen.getByRole('row', { name: isolated('The Cohens') });
    expect(within(failed).getByText('Failed')).toBeInTheDocument();
    expect(within(failed).getByText(/The address doesn't exist or can't receive mail/)).toBeInTheDocument();
    expect(within(failed).getByText('Jun 3, 2027')).toBeInTheDocument();
    const noEmail = screen.getByRole('row', { name: isolated('The Smiths') });
    expect(within(noEmail).getByText('No email')).toBeInTheDocument();
    expect(within(noEmail).getByRole('link', { name: 'Add email' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/households/${smiths().householdId}`);
    expect(within(screen.getByRole('row', { name: isolated('Grandma Esther') })).getByText('Revoked')).toBeInTheDocument();
    expect(screen.getByText('4 invitations')).toBeInTheDocument();

    // The chip counts come from the dashboard's `invitations` (UX.md §6.9, API.md §B8).
    expect(await screen.findByRole('checkbox', { name: isolated('Not sent 2') })).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: isolated('Sending 0') })).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: isolated('Revoked 1') })).toBeInTheDocument();
    await user.click(screen.getByRole('checkbox', { name: isolated('Failed 1') }));
    expect(router.state.location.search).toBe('?state=FAILED');
    await waitFor(() => {
      expect(requestsTo(`GET ${BASE}/invitations`).some(({ url }) => url.searchParams.getAll('state').includes('FAILED'))).toBe(true);
    });

    await user.selectOptions(screen.getByRole('combobox', { name: 'Sort by' }), 'Last sent');
    await waitFor(() => {
      expect(requestsTo(`GET ${BASE}/invitations`).some(({ url }) => url.searchParams.get('sort') === 'lastSentAt,desc')).toBe(true);
    });

    await user.type(screen.getByRole('textbox', { name: 'Search by name' }), 'Le');
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/invitations/search`)).toBe(1);
    });
    const [search] = requestsTo(`POST ${BASE}/invitations/search`);
    expect(JSON.parse(search?.init.body as string)).toEqual({ q: 'Le' });
    // The name never reaches a URL (G-4, §12).
    expect(search?.url.search).not.toContain('Le');
    expect(router.state.location.search).not.toContain('Le');
  });

  it('sends to the selection: preflight, one Idempotency-Key reused on 503, and the 202 result with skips', async () => {
    const user = userEvent.setup();
    withInvitations([levi(), cohens(), smiths(), esther(), invitation('0190a1b2-0000-7000-8000-0000000000i5', 'The Golds', { displayState: 'SENT', deliveryStatus: 'SENT' })]);
    let calls = 0;
    api.routes.set(`POST ${BASE}/invitations/send`, () => {
      calls += 1;
      if (calls === 1) return problem(503, 'TEMPORARILY_UNAVAILABLE');
      return json({ requestId: 'r1', queued: [I1], queuedGuests: [], skipped: [{ invitationId: I2, guestId: null, reason: 'ALREADY_SENDING' }] }, 202);
    });
    renderApp(PAGE_PATH);

    await user.click(await screen.findByRole('checkbox', { name: 'Select all 5 on this page' }));
    expect(screen.getByText('5 selected')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Send email…' }));

    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    expect(within(dialog).getByText('2 invitations will be emailed.')).toBeInTheDocument();
    expect(within(dialog).getByText('1 has no email. Add an email or copy their link.')).toBeInTheDocument();
    expect(within(dialog).getByText('1 has a revoked link. Regenerate their link first.')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: isolated('Copy link for The Smiths') })).toBeInTheDocument();
    await user.click(within(dialog).getByRole('checkbox', { name: 'Also send again 1 invitation already sent' }));
    await user.click(within(dialog).getByRole('button', { name: 'Send 3 emails' }));

    const result = await screen.findByRole('dialog', { name: 'Invitations queued' });
    expect(within(result).getByText('1 email queued.')).toBeInTheDocument();
    expect(within(result).getByText('1 was already being sent.')).toBeInTheDocument();
    expect(within(result).getByText(plain('The Cohens'))).toBeInTheDocument();
    const sends = requestsTo(`POST ${BASE}/invitations/send`);
    expect(sends).toHaveLength(2);
    const keys = sends.map(({ init }) => new Headers(init.headers).get('Idempotency-Key'));
    expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/);
    expect(keys[1]).toBe(keys[0]);
    expect(JSON.parse(sends[0]?.init.body as string)).toEqual({ invitationIds: [I1, I2, '0190a1b2-0000-7000-8000-0000000000i5'] });
    // A terminal outcome forgets the key.
    expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).toBeNull();
    await user.click(within(result).getByRole('button', { name: 'Close' }));
    expect(screen.queryByText('5 selected')).not.toBeInTheDocument();
  });

  it('keeps the key after three unconfirmed attempts and replays it on "Try again"', async () => {
    const user = userEvent.setup();
    withInvitations([levi()]);
    let calls = 0;
    api.routes.set(`POST ${BASE}/invitations/send`, () => {
      calls += 1;
      if (calls <= 3) throw new TypeError('Failed to fetch');
      return json({ requestId: 'r1', queued: [I1], queuedGuests: [], skipped: [] }, 202);
    });
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('checkbox', { name: isolated('Select The Levi family') }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));
    expect(await within(dialog).findByText(/We couldn't confirm the send/)).toBeInTheDocument();
    expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).not.toBeNull();
    await user.click(within(dialog).getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('dialog', { name: 'Invitations queued' })).toBeInTheDocument();
    const keys = requestsTo(`POST ${BASE}/invitations/send`).map(({ init }) => new Headers(init.headers).get('Idempotency-Key'));
    expect(keys).toHaveLength(4);
    expect(new Set(keys).size).toBe(1);
  });

  it('offers "Check again" for a send left unfinished before a reload, with the stored key', async () => {
    const user = userEvent.setup();
    withInvitations([levi()]);
    sessionStorage.setItem(`wf.send.${WEDDING_ID}`, JSON.stringify({ key: 'stored-key', ids: [I1], createdAt: Date.now() - 60_000 }));
    api.routes.set(`POST ${BASE}/invitations/send`, () => json({ requestId: 'r1', queued: [I1], queuedGuests: [], skipped: [] }, 202));
    renderApp(PAGE_PATH);
    expect(await screen.findByText('Your last send may not have finished.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Check again' }));
    expect(await screen.findByRole('dialog', { name: 'Invitations queued' })).toBeInTheDocument();
    const [send] = requestsTo(`POST ${BASE}/invitations/send`);
    expect(new Headers(send?.init.headers).get('Idempotency-Key')).toBe('stored-key');
    expect(JSON.parse(send?.init.body as string)).toEqual({ invitationIds: [I1] });
  });

  it('blocks another send while one is unconfirmed, then checks the stored one with its own key', async () => {
    const user = userEvent.setup();
    withInvitations([levi(), cohens()]);
    sessionStorage.setItem(`wf.send.${WEDDING_ID}`, JSON.stringify({ key: 'stored-key', ids: [I1], createdAt: Date.now() - 60_000 }));
    api.routes.set(`POST ${BASE}/invitations/send`, () => json({ requestId: 'r1', queued: [I1], queuedGuests: [], skipped: [] }, 202));
    renderApp(PAGE_PATH);
    expect(await screen.findByText('Your last send may not have finished.')).toBeInTheDocument();

    await user.click(await screen.findByRole('checkbox', { name: isolated('Select The Cohens') }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));
    expect(await within(dialog).findByText(/Your last send of 1 invitation isn't confirmed yet/)).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Send 1 email' })).toBeDisabled();
    expect(callsTo(`POST ${BASE}/invitations/send`)).toBe(0);
    expect(JSON.parse(sessionStorage.getItem(`wf.send.${WEDDING_ID}`) ?? '{}')).toMatchObject({ key: 'stored-key', ids: [I1] });

    await user.click(within(dialog).getByRole('button', { name: 'Check the last send' }));
    expect(await screen.findByRole('dialog', { name: 'Invitations queued' })).toBeInTheDocument();
    const sends = requestsTo(`POST ${BASE}/invitations/send`);
    expect(sends).toHaveLength(1);
    expect(new Headers(sends[0]?.init.headers).get('Idempotency-Key')).toBe('stored-key');
    expect(JSON.parse(sends[0]?.init.body as string)).toEqual({ invitationIds: [I1] });
    // The send started: the "Check again" offer is gone.
    expect(screen.queryByText('Your last send may not have finished.')).not.toBeInTheDocument();
  });

  it('keeps an unconfirmed key when another selection is sent from the same tab', async () => {
    const user = userEvent.setup();
    withInvitations([levi(), cohens()]);
    api.routes.set(`POST ${BASE}/invitations/send`, () => {
      throw new TypeError('Failed to fetch');
    });
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('checkbox', { name: isolated('Select The Levi family') }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    let dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));
    expect(await within(dialog).findByText(/We couldn't confirm the send/)).toBeInTheDocument();
    const stored = sessionStorage.getItem(`wf.send.${WEDDING_ID}`);
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    await user.click(screen.getByRole('checkbox', { name: isolated('Select The Levi family') }));
    await user.click(screen.getByRole('checkbox', { name: isolated('Select The Cohens') }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));
    expect(await within(dialog).findByText(/isn't confirmed yet/)).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/invitations/send`)).toBe(3);
    expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).toBe(stored);
  });

  it.each([
    ['gone', false, () => { sessionStorage.removeItem(`wf.send.${WEDDING_ID}`); }],
    ['aged past 23 h', true, () => { sessionStorage.setItem(`wf.send.${WEDDING_ID}`, JSON.stringify({ key: 'stored-key', ids: [I1], createdAt: Date.now() - 23 * 3600_000 })); }],
  ])('sends nothing on "Check again" when the stored key is %s since the page loaded; refreshes the list', async (_case, expired, change) => {
    const user = userEvent.setup();
    withInvitations([levi()]);
    sessionStorage.setItem(`wf.send.${WEDDING_ID}`, JSON.stringify({ key: 'stored-key', ids: [I1], createdAt: Date.now() - 60_000 }));
    renderApp(PAGE_PATH);
    expect(await screen.findByText('Your last send may not have finished.')).toBeInTheDocument();
    const lists = callsTo(`GET ${BASE}/invitations`);
    change();
    await user.click(screen.getByRole('button', { name: 'Check again' }));
    expect(screen.queryByText('Your last send may not have finished.')).not.toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    await waitFor(() => {
      expect(callsTo(`GET ${BASE}/invitations`)).toBeGreaterThan(lists);
    });
    expect(callsTo(`POST ${BASE}/invitations/send`)).toBe(0);
    expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).toBeNull();
    // UX.md §10.3: an expired key is never replayed, and the user is told to check the states.
    if (expired) expect(screen.getByText(/Check the states below; send again only where needed/)).toBeInTheDocument();
    else expect(screen.queryByText(/Check the states below/)).not.toBeInTheDocument();
  });

  it('does not replay a key that aged past 23 h while the dialog was open; "Try again" sends nothing', async () => {
    const user = userEvent.setup();
    withInvitations([levi()]);
    api.routes.set(`POST ${BASE}/invitations/send`, () => {
      throw new TypeError('Failed to fetch');
    });
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('checkbox', { name: isolated('Select The Levi family') }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));
    expect(await within(dialog).findByText(/We couldn't confirm the send/)).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/invitations/send`)).toBe(3);

    const later = Date.now() + 23 * 3600_000;
    const clock = vi.spyOn(Date, 'now').mockReturnValue(later);
    try {
      await user.click(within(dialog).getByRole('button', { name: 'Try again' }));
      expect(await within(dialog).findByText(/Check the states below; send again only where needed/)).toBeInTheDocument();
      expect(callsTo(`POST ${BASE}/invitations/send`)).toBe(3);
      expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).toBeNull();
      expect(within(dialog).getByRole('button', { name: 'Send 1 email' })).toBeDisabled();
      // PR #58 review: the disabled Send says what to do instead.
      expect(within(dialog).getByRole('button', { name: 'Send 1 email' })).toHaveAccessibleDescription(
        'Close this dialog and check the states in the list. Then send again only where needed.',
      );
    } finally {
      clock.mockRestore();
    }
  });

  it('names the skipped households of a checked send even when they are not in the selection', async () => {
    const user = userEvent.setup();
    withInvitations([levi(), cohens()]);
    sessionStorage.setItem(`wf.send.${WEDDING_ID}`, JSON.stringify({ key: 'stored-key', ids: [I1, I3], createdAt: Date.now() - 60_000 }));
    api.routes.set(`POST ${BASE}/invitations/send`, () =>
      json({ requestId: 'r1', queued: [], queuedGuests: [], skipped: [{ invitationId: I1, guestId: null, reason: 'ALREADY_SENDING' }, { invitationId: I3, guestId: null, reason: 'NO_CONTACT_EMAIL' }] }, 202),
    );
    api.routes.set(`GET ${BASE}/invitations/${I1}`, () => json(levi()));
    api.routes.set(`GET ${BASE}/invitations/${I3}`, () => problem(404, 'NOT_FOUND'));
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('checkbox', { name: isolated('Select The Cohens') }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));
    await user.click(await within(dialog).findByRole('button', { name: 'Check the last send' }));
    const result = await screen.findByRole('dialog', { name: 'Invitations queued' });
    expect(within(result).getByText('1 was already being sent.')).toBeInTheDocument();
    expect(await within(result).findByText('The Levi family')).toBeInTheDocument();
    // A name that can't be loaded still counts.
    expect(within(result).getByText(/1 has no email/)).toBeInTheDocument();
    expect(await within(result).findByText('and 1 more')).toBeInTheDocument();
  });

  it('keeps "and N more" steady while skipped names are still loading (PR #58 review)', async () => {
    const user = userEvent.setup();
    withInvitations([cohens()]);
    sessionStorage.setItem(`wf.send.${WEDDING_ID}`, JSON.stringify({ key: 'stored-key', ids: [I1, I3], createdAt: Date.now() - 60_000 }));
    api.routes.set(`POST ${BASE}/invitations/send`, () =>
      json({ requestId: 'r1', queued: [], queuedGuests: [], skipped: [{ invitationId: I1, guestId: null, reason: 'NO_CONTACT_EMAIL' }, { invitationId: I3, guestId: null, reason: 'NO_CONTACT_EMAIL' }] }, 202),
    );
    let release: (response: Response) => void = () => undefined;
    api.routes.set(`GET ${BASE}/invitations/${I1}`, () => new Promise<Response>((resolve) => { release = resolve; }));
    api.routes.set(`GET ${BASE}/invitations/${I3}`, () => json(smiths()));
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('checkbox', { name: isolated('Select The Cohens') }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));
    await user.click(await within(dialog).findByRole('button', { name: 'Check the last send' }));
    const result = await screen.findByRole('dialog', { name: 'Invitations queued' });
    expect(await within(result).findByText('Loading names…')).toBeInTheDocument();
    expect(within(result).queryByText(/and \d+ more/)).not.toBeInTheDocument();
    release(json(levi()));
    expect(await within(result).findByText('The Levi family')).toBeInTheDocument();
    expect(within(result).getByText('The Smiths')).toBeInTheDocument();
    expect(within(result).queryByText('Loading names…')).not.toBeInTheDocument();
    expect(within(result).queryByText(/and \d+ more/)).not.toBeInTheDocument();
  });

  it('D-86: "Failed: link needs regenerating" offers Regenerate, not Send; an anonymized link offers neither', async () => {
    const user = userEvent.setup();
    const unreadable = invitation(I1, 'The Levi family', { displayState: 'FAILED', deliveryStatus: 'FAILED', lastFailureCode: 'LINK_UNREADABLE', lastSentAt: '2027-06-03T09:00:00Z' });
    const erased = invitation(I4, 'Grandma Esther', { displayState: 'REVOKED', deliveryStatus: 'SENT', revokedAt: '2027-06-04T09:00:00Z', anonymized: true });
    withInvitations([unreadable, erased]);
    renderApp(PAGE_PATH);
    const row = await screen.findByRole('row', { name: isolated('The Levi family') });
    expect(within(row).getByText(/Failed: link needs regenerating/)).toBeInTheDocument();
    await user.click(within(row).getByRole('button', { name: isolated('Regenerate link for The Levi family') }));
    expect(await screen.findByRole('alertdialog', { name: isolated('Regenerate the link for The Levi family?') })).toBeInTheDocument();
    await user.keyboard('{Escape}');

    await user.click(within(row).getByRole('button', { name: isolated('Actions for The Levi family') }));
    expect(screen.queryByRole('menuitem', { name: 'Send email…' })).not.toBeInTheDocument();
    expect(screen.getByRole('menuitem', { name: 'Regenerate link…' })).toBeInTheDocument();
    await user.keyboard('{Escape}');

    await user.click(screen.getByRole('button', { name: isolated('Actions for Grandma Esther') }));
    expect(screen.queryByRole('menuitem', { name: 'Regenerate link…' })).not.toBeInTheDocument();
    expect(screen.getByRole('menuitem', { name: 'RSVP history' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/invitations/${I4}`);
  });

  it('D-86: the bulk send leaves out links that must be regenerated and says why', async () => {
    const user = userEvent.setup();
    const unreadable = invitation(I2, 'The Cohens', { displayState: 'FAILED', deliveryStatus: 'FAILED', lastFailureCode: 'LINK_UNREADABLE', lastSentAt: '2027-06-03T09:00:00Z' });
    withInvitations([levi(), unreadable]);
    api.routes.set(`POST ${BASE}/invitations/send`, () => json({ requestId: 'r1', queued: [I1], queuedGuests: [], skipped: [{ invitationId: I2, guestId: null, reason: 'LINK_UNREADABLE' }] }, 202));
    renderApp(PAGE_PATH);

    await user.click(await screen.findByRole('checkbox', { name: 'Select all 2 on this page' }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    expect(within(dialog).getByText('1 invitation will be emailed.')).toBeInTheDocument();
    expect(within(dialog).getByText(/^1 skipped: its link must be regenerated\./)).toBeInTheDocument();
    expect(within(dialog).getByText(plain('The Cohens'))).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));

    const result = await screen.findByRole('dialog', { name: 'Invitations queued' });
    expect(within(result).getByText(/^1 skipped: its link must be regenerated\./)).toBeInTheDocument();
    const sends = requestsTo(`POST ${BASE}/invitations/send`);
    expect(JSON.parse(sends[0]?.init.body as string)).toEqual({ invitationIds: [I1] });
  });

  it('discards a pending send of 23 h or older without a request', async () => {
    withInvitations([levi()]);
    sessionStorage.setItem(`wf.send.${WEDDING_ID}`, JSON.stringify({ key: 'old', ids: [I1], createdAt: Date.now() - 23 * 3600_000 }));
    renderApp(PAGE_PATH);
    expect(await screen.findByText(/Check the states below; send again only where needed/)).toBeInTheDocument();
    expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).toBeNull();
    expect(callsTo(`POST ${BASE}/invitations/send`)).toBe(0);
  });

  it('shows wedding-not-planning in the send dialog and forgets the key', async () => {
    const user = userEvent.setup();
    withInvitations([levi()]);
    api.routes.set(`POST ${BASE}/invitations/send`, () => problem(409, 'WEDDING_NOT_PLANNING', { weddingStatus: 'COMPLETED' }));
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('checkbox', { name: isolated('Select The Levi family') }));
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    await user.click(within(dialog).getByRole('button', { name: 'Send 1 email' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('The wedding has taken place, so links no longer work.');
    expect(sessionStorage.getItem(`wf.send.${WEDDING_ID}`)).toBeNull();
  });

  it('copies a link to the clipboard, announces it, and keeps it only while the dialog is open', async () => {
    const user = userEvent.setup();
    const log = vi.spyOn(console, 'log');
    withInvitations([levi()]);
    api.routes.set(`POST ${BASE}/invitations/${I1}/link`, () => json({ url: LINK, tokenGeneration: 1 }));
    renderApp(PAGE_PATH);

    await user.click(await screen.findByRole('button', { name: isolated('Actions for The Levi family') }));
    await user.click(screen.getByRole('menuitem', { name: 'Copy link' }));
    const dialog = await screen.findByRole('dialog', { name: isolated('Link for The Levi family') });
    expect(await within(dialog).findByRole('textbox', { name: 'Invitation link' })).toHaveValue(LINK);
    expect(within(dialog).getByRole('textbox', { name: 'Invitation link' })).toHaveAttribute('dir', 'ltr');
    expect(within(dialog).getByText('Anyone with this link can answer for this household.')).toBeInTheDocument();
    expect(await navigator.clipboard.readText()).toBe(LINK);
    await waitFor(() => {
      expect(screen.getAllByRole('status', { hidden: true }).some((region) => region.textContent === 'Link copied to the clipboard.')).toBe(true);
    });
    expect(callsTo(`POST ${BASE}/invitations/${I1}/link`)).toBe(1);

    await user.click(within(dialog).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(document.body.innerHTML).not.toContain(LINK);
    const stored = (storage: Storage) => Array.from({ length: storage.length }, (_, i) => storage.getItem(storage.key(i) ?? '') ?? '').join(' ');
    expect(stored(sessionStorage)).not.toContain(LINK);
    expect(stored(localStorage)).not.toContain(LINK);
    expect(log.mock.calls.flat().join(' ')).not.toContain(LINK);
  });

  it('on invitation-revoked, says so and offers Regenerate link', async () => {
    const user = userEvent.setup();
    withInvitations([levi()]);
    api.routes.set(`POST ${BASE}/invitations/${I1}/link`, () => problem(409, 'INVITATION_REVOKED'));
    api.routes.set(`POST ${BASE}/invitations/${I1}/regenerate`, () => json(levi()));
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for The Levi family') }));
    await user.click(screen.getByRole('menuitem', { name: 'Copy link' }));
    const dialog = await screen.findByRole('dialog', { name: isolated('Link for The Levi family') });
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('This link was revoked.');
    await user.click(within(dialog).getByRole('button', { name: 'Regenerate link' }));
    const confirm = await screen.findByRole('alertdialog', { name: isolated('Regenerate the link for The Levi family?') });
    await user.click(within(confirm).getByRole('button', { name: 'Regenerate link' }));
    const done = await screen.findByRole('dialog', { name: isolated('New link for The Levi family') });
    expect(within(done).getByRole('button', { name: 'Copy new link' })).toBeInTheDocument();
    expect(within(done).getByRole('button', { name: 'Send email' })).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/invitations/${I1}/regenerate`)).toBe(1);
  });

  it('does not offer regenerate again for an anonymized link (409 conflict ANONYMIZED)', async () => {
    const user = userEvent.setup();
    withInvitations([esther()]);
    api.routes.set(`POST ${BASE}/invitations/${I4}/regenerate`, () => problem(409, 'ANONYMIZED', { type: 'https://weddingflow.test/problems/conflict' }));
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for Grandma Esther') }));
    expect(screen.queryByRole('menuitem', { name: 'Copy link' })).not.toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: 'Revoke link…' })).not.toBeInTheDocument();
    await user.click(screen.getByRole('menuitem', { name: 'Regenerate link…' }));
    const confirm = await screen.findByRole('alertdialog', { name: isolated('Regenerate the link for Grandma Esther?') });
    await user.click(within(confirm).getByRole('button', { name: 'Regenerate link' }));
    expect(await within(confirm).findByRole('alert')).toHaveTextContent("This invitation's data was erased, so its link can't be replaced.");
    expect(within(confirm).queryByRole('button', { name: 'Regenerate link' })).not.toBeInTheDocument();
    expect(within(confirm).getByRole('button', { name: 'Close' })).toBeInTheDocument();
  });

  it('revokes a link after confirmation', async () => {
    const user = userEvent.setup();
    withInvitations([levi()]);
    api.routes.set(`POST ${BASE}/invitations/${I1}/revoke`, () => json(esther()));
    renderApp(PAGE_PATH);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for The Levi family') }));
    await user.click(screen.getByRole('menuitem', { name: 'Revoke link…' }));
    const confirm = await screen.findByRole('alertdialog', { name: isolated('Revoke the link for The Levi family?') });
    expect(within(confirm).getByText(/Nobody can answer this invitation until you regenerate a link/)).toBeInTheDocument();
    await user.click(within(confirm).getByRole('button', { name: 'Revoke link' }));
    // The toast, and its announcement in the polite live region.
    expect((await screen.findAllByText(plain('The link for The Levi family was revoked.'))).length).toBeGreaterThan(0);
    expect(callsTo(`POST ${BASE}/invitations/${I1}/revoke`)).toBe(1);
  });

  it('shows a VIEWER the list without selection or actions', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    withInvitations([levi()]);
    renderApp(PAGE_PATH);
    const row = await screen.findByRole('row', { name: isolated('The Levi family') });
    expect(within(row).getByText('Not sent')).toBeInTheDocument();
    expect(screen.queryByRole('checkbox', { name: /Select/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Actions for/ })).not.toBeInTheDocument();
  });

  it('on a COMPLETED wedding says links no longer work and keeps only revoke', async () => {
    const user = userEvent.setup();
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ status: 'COMPLETED', completedAt: '2027-06-21T00:00:00Z' })));
    withInvitations([levi()]);
    renderApp(PAGE_PATH);
    expect(await screen.findByText('The wedding has taken place. Invitation links no longer work.')).toBeInTheDocument();
    expect(screen.queryByRole('checkbox', { name: /Select/ })).not.toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: isolated('Actions for The Levi family') }));
    expect(screen.getByRole('menuitem', { name: 'Revoke link…' })).toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: 'Copy link' })).not.toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: 'Send email…' })).not.toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: 'Regenerate link…' })).not.toBeInTheDocument();
  });
});

describe('household editor invitation section (UX.md §6.6)', () => {
  function withHousehold(overrides: Partial<HouseholdDetail> = {}) {
    api.routes.set(`GET ${BASE}/households/${H1}`, () =>
      json({
        id: H1,
        displayName: 'The Levi family',
        contactEmail: 'ruth@example.test',
        contactPhone: null,
        plusOneAllowance: 0,
        notes: null,
        memberCount: 0,
        anonymized: false,
        version: 1,
        createdAt: '2026-12-01T10:00:00Z',
        updatedAt: '2026-12-01T10:00:00Z',
        members: [],
        ...overrides,
      }),
    );
    api.routes.set(`GET ${BASE}/guests`, () => json({ items: [], page: 0, size: 100, totalItems: 0 }));
  }

  it('shows the state and offers the actions, querying by household id', async () => {
    const user = userEvent.setup();
    withHousehold();
    api.routes.set(`GET ${BASE}/invitations`, () =>
      json({ items: [invitation(I1, 'The Levi family', { householdId: H1, displayState: 'SENT', deliveryStatus: 'SENT', lastSentAt: '2027-06-03T09:00:00Z', tokenGeneration: 2 })], page: 0, size: 1, totalItems: 1 }),
    );
    api.routes.set(`POST ${BASE}/invitations/${I1}/revoke`, () => json(esther()));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Invitation' });
    expect(await within(section).findByText('Sent')).toBeInTheDocument();
    expect(within(section).getByText('Jun 3, 2027')).toBeInTheDocument();
    expect(within(section).getByText('2')).toBeInTheDocument();
    expect(requestsTo(`GET ${BASE}/invitations`)[0]?.url.searchParams.get('householdId')).toBe(H1);
    for (const name of ['Copy link', 'Send email…', 'Regenerate link…']) expect(within(section).getByRole('button', { name })).toBeInTheDocument();
    await user.click(within(section).getByRole('button', { name: 'Revoke link…' }));
    const confirm = await screen.findByRole('alertdialog', { name: isolated('Revoke the link for The Levi family?') });
    await user.click(within(confirm).getByRole('button', { name: 'Revoke link' }));
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/invitations/${I1}/revoke`)).toBe(1);
    });
  });

  it('gives a VIEWER text only, and an erased household no link actions', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    withHousehold();
    api.routes.set(`GET ${BASE}/invitations`, () => json({ items: [invitation(I1, 'The Levi family', { householdId: H1 })], page: 0, size: 1, totalItems: 1 }));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Invitation' });
    expect(await within(section).findByText('Not sent')).toBeInTheDocument();
    expect(within(section).queryByRole('button')).not.toBeInTheDocument();
  });

  it('gives an erased household no link actions', async () => {
    withHousehold({ anonymized: true });
    api.routes.set(`GET ${BASE}/invitations`, () => json({ items: [esther()], page: 0, size: 1, totalItems: 1 }));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Invitation' });
    expect(await within(section).findByText('Revoked')).toBeInTheDocument();
    expect(within(section).queryByRole('button')).not.toBeInTheDocument();
  });
});
