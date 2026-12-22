// D-106 in the portal: the household's "Each adult answers separately" switch with each adult's own
// link, the personal rows of the invitations list and their send, the revoke wording, the member
// panel's own plus-one allowance, and the "Dana Levi +1" caption.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { beforeEach, describe, expect, it } from 'vitest';
import { LOCALE_STORAGE_KEY } from '../i18n/locale';
import type { GuestListItem, HouseholdDetail, HouseholdMemberDetail, Invitation, PersonalInvitation } from '../api/generated/model';
import { api, callsTo, json, problem, WEDDING_ID } from './api';
import { renderApp } from './renderApp';
import { isolated, plain } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const I1 = '0190a1b2-0000-7000-8000-0000000000i1';
const H1 = '0190a1b2-0000-7000-8000-0000000000h1';
const DANA = '0190a1b2-0000-7000-8000-0000000000g1';
const ALEX = '0190a1b2-0000-7000-8000-0000000000g2';
const NOA = '0190a1b2-0000-7000-8000-0000000000g3';
const GIL = '0190a1b2-0000-7000-8000-0000000000g4';
const LINK = 'https://app.weddingflow.test/rsvp#PersonalLinkToken0123456789-_AbCdEfGhIjKlMnOp';
const HOUSEHOLD_PATH = `/weddings/${WEDDING_ID}/households/${H1}`;
const LIST_PATH = `/weddings/${WEDDING_ID}/invitations`;

function requestsTo(key: string): { url: URL; init: RequestInit }[] {
  return api.fetch.mock.calls
    .map(([input, init]) => ({ url: new URL(input as string, window.location.href), init: init ?? {} }))
    .filter(({ url, init }) => `${(init.method ?? 'GET').toUpperCase()} ${url.pathname}` === key);
}

function bodyOf(key: string, index = 0): unknown {
  const body = requestsTo(key)[index]?.init.body;
  return typeof body === 'string' ? (JSON.parse(body) as unknown) : body;
}

function person(guestId: string, firstName: string, overrides: Partial<PersonalInvitation> = {}): PersonalInvitation {
  return {
    id: null,
    guestId,
    firstName,
    lastName: 'Levi',
    hasEmail: true,
    plusOneAllowance: 0,
    displayState: 'NOT_SENT',
    deliveryStatus: 'NOT_SENT',
    lastSentAt: null,
    lastFailureCode: null,
    firstOpenedAt: null,
    lastRespondedAt: null,
    revokedAt: null,
    tokenGeneration: 0,
    anonymized: false,
    attending: null,
    ...overrides,
  };
}

function invitation(overrides: Partial<Invitation> = {}): Invitation {
  return {
    id: I1,
    householdId: H1,
    householdName: 'The Levi family',
    hasContactEmail: true,
    displayState: 'SENT',
    deliveryStatus: 'SENT',
    lastSentAt: '2027-06-03T09:00:00Z',
    lastFailureCode: null,
    firstOpenedAt: null,
    lastRespondedAt: null,
    revokedAt: null,
    tokenGeneration: 1,
    memberCount: 4,
    attendingCount: 0,
    anonymized: false,
    personalLinks: false,
    personalInvitations: [],
    ...overrides,
  };
}

const withPeople = (overrides: Partial<Invitation> = {}) =>
  invitation({
    personalLinks: true,
    personalInvitations: [person(DANA, 'Dana', { plusOneAllowance: 1 }), person(ALEX, 'Alex', { hasEmail: false })],
    ...overrides,
  });

function member(id: string, firstName: string, overrides: Partial<HouseholdMemberDetail> = {}): HouseholdMemberDetail {
  return {
    id,
    householdId: H1,
    firstName,
    lastName: 'Levi',
    ageGroup: 'ADULT',
    side: null,
    relation: null,
    relationTypeId: null,
    relationTypeName: null,
    closeness: null,
    needsSeat: true,
    email: null,
    phone: null,
    notes: null,
    origin: 'MANUAL',
    tags: [],
    anonymized: false,
    plusOneAllowance: 0,
    broughtByGuestId: null,
    broughtByName: null,
    version: 1,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    rsvp: null,
    ...overrides,
  };
}

function household(overrides: Partial<HouseholdDetail> = {}): HouseholdDetail {
  return {
    id: H1,
    displayName: 'The Levi family',
    contactEmail: 'levi@example.test',
    contactPhone: null,
    plusOneAllowance: 0,
    notes: null,
    memberCount: 4,
    anonymized: false,
    version: 1,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    members: [
      member(DANA, 'Dana', { plusOneAllowance: 1 }),
      member(ALEX, 'Alex'),
      member(NOA, 'Noa', { ageGroup: 'CHILD' }),
      member(GIL, 'Gil', { origin: 'PLUS_ONE', broughtByGuestId: DANA, broughtByName: 'Dana Levi' }),
    ],
    ...overrides,
  };
}

function listItem(m: HouseholdMemberDetail): GuestListItem {
  return {
    ...m,
    householdName: 'The Levi family',
    householdMemberCount: 4,
    rsvpStatus: 'NO_ANSWER',
    seating: 'UNSEATED',
    mealOptionId: null,
    tableId: null,
    tableName: null,
    tableNumber: null,
  };
}

function withHousehold(current: () => Invitation) {
  api.routes.set(`GET ${BASE}/households/${H1}`, () => json(household()));
  const members = household().members.map(listItem);
  api.routes.set(`GET ${BASE}/guests`, () => json({ items: members, page: 0, size: 100, totalItems: members.length }));
  api.routes.set(`GET ${BASE}/tags`, () => json([]));
  api.routes.set(`GET ${BASE}/invitations`, () => json({ items: [current()], page: 0, size: 1, totalItems: 1 }));
}

beforeEach(() => {
  api.setCsrfCookie();
});

describe('household page: each adult answers separately (D-106, UX.md §6.6)', () => {
  it('turns the switch on, lists the adults with their own links, and copies one', async () => {
    const user = userEvent.setup();
    let current = invitation();
    withHousehold(() => current);
    api.routes.set(`PUT ${BASE}/invitations/${I1}/personal-links`, () => {
      current = withPeople();
      return json(current);
    });
    api.routes.set(`POST ${BASE}/invitations/${I1}/personal/${DANA}/link`, () => json({ url: LINK, tokenGeneration: 1 }));
    renderApp(HOUSEHOLD_PATH);

    const section = await screen.findByRole('region', { name: 'Invitation' });
    const toggle = await within(section).findByRole('switch', { name: 'Each adult answers separately' });
    expect(toggle).not.toBeChecked();
    expect(toggle).toHaveAccessibleDescription(/Every adult gets their own link/);
    await user.click(toggle);
    expect(bodyOf(`PUT ${BASE}/invitations/${I1}/personal-links`)).toEqual({ enabled: true });

    const adults = await within(section).findByRole('list', { name: 'Adults with their own link' });
    const dana = within(adults).getAllByRole('listitem')[0];
    if (dana === undefined) throw new Error('no row');
    expect(within(dana).getByText('Not sent')).toBeInTheDocument();
    expect(within(dana).getByText('May bring 1 guest')).toBeInTheDocument();
    const alex = within(adults).getAllByRole('listitem')[1];
    if (alex === undefined) throw new Error('no row');
    expect(within(alex).getByText('No email: copy the link instead')).toBeInTheDocument();
    expect(within(alex).getByRole('button', { name: isolated('Send email to Alex Levi') })).toBeDisabled();
    // A child and a plus-one answer through the household link only.
    expect(within(section).getByText('Answer through the household link:')).toBeInTheDocument();
    expect(within(section).getByText(plain('Noa Levi'))).toBeInTheDocument();
    expect(within(section).getByText(plain('Gil Levi'))).toBeInTheDocument();

    await user.click(within(dana).getByRole('button', { name: isolated('Copy link for Dana Levi') }));
    const dialog = await screen.findByRole('dialog', { name: isolated('Link for Dana Levi') });
    expect(await within(dialog).findByRole('textbox', { name: 'Invitation link' })).toHaveValue(LINK);
    expect(within(dialog).getByText('Anyone with this link can answer for this guest.')).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/invitations/${I1}/personal/${DANA}/link`)).toBe(1);
  });

  it('asks before turning the switch off', async () => {
    const user = userEvent.setup();
    let current = withPeople();
    withHousehold(() => current);
    api.routes.set(`PUT ${BASE}/invitations/${I1}/personal-links`, () => {
      current = invitation();
      return json(current);
    });
    renderApp(HOUSEHOLD_PATH);

    const toggle = await screen.findByRole('switch', { name: 'Each adult answers separately' });
    expect(toggle).toBeChecked();
    await user.click(toggle);
    const confirm = await screen.findByRole('alertdialog', { name: 'Turn off personal links?' });
    expect(within(confirm).getByText(/Personal links stop working at once\. Answers stay\./)).toBeInTheDocument();
    expect(callsTo(`PUT ${BASE}/invitations/${I1}/personal-links`)).toBe(0);
    await user.click(within(confirm).getByRole('button', { name: 'Turn off' }));
    await waitFor(() => {
      expect(bodyOf(`PUT ${BASE}/invitations/${I1}/personal-links`)).toEqual({ enabled: false });
    });
    await waitFor(() => {
      expect(screen.queryByRole('list', { name: 'Adults with their own link' })).not.toBeInTheDocument();
    });
  });

  it('revokes a personal link with its own wording, through the personal endpoint', async () => {
    const user = userEvent.setup();
    const issued = withPeople({ personalInvitations: [person(DANA, 'Dana', { id: 'p1', tokenGeneration: 1, displayState: 'SENT', deliveryStatus: 'SENT' })] });
    withHousehold(() => issued);
    api.routes.set(`POST ${BASE}/invitations/${I1}/personal/${DANA}/revoke`, () => json(person(DANA, 'Dana', { id: 'p1', displayState: 'REVOKED' })));
    renderApp(HOUSEHOLD_PATH);

    await user.click(await screen.findByRole('button', { name: isolated('Revoke the link of Dana Levi') }));
    const confirm = await screen.findByRole('alertdialog', { name: isolated('Revoke the link for Dana Levi?') });
    expect(within(confirm).getByText("This personal link stops working until you regenerate it. The household link isn't affected.")).toBeInTheDocument();
    await user.click(within(confirm).getByRole('button', { name: 'Revoke link' }));
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/invitations/${I1}/personal/${DANA}/revoke`)).toBe(1);
    });
    expect(callsTo(`POST ${BASE}/invitations/${I1}/revoke`)).toBe(0);
  });

  it('says the personal links keep working when the household link is revoked', async () => {
    const user = userEvent.setup();
    withHousehold(() => withPeople());
    renderApp(HOUSEHOLD_PATH);
    const section = await screen.findByRole('region', { name: 'Invitation' });
    await user.click(await within(section).findByRole('button', { name: 'Revoke link…' }));
    const confirm = await screen.findByRole('alertdialog', { name: isolated('Revoke the link for The Levi family?') });
    expect(within(confirm).getByText(/The adults' personal links keep working/)).toBeInTheDocument();
  });

  it('shows "Dana Levi +1" under a plus-one Dana brought', async () => {
    withHousehold(() => invitation());
    renderApp(HOUSEHOLD_PATH);
    const gil = await screen.findByRole('rowheader', { name: isolated('Gil Levi') });
    expect(within(gil).getByText(plain('Dana Levi +1'))).toBeInTheDocument();
  });
});

describe('member panel: guests this person may bring (D-106)', () => {
  it('edits an adult’s own allowance and shows "remove them first" on the field', async () => {
    const user = userEvent.setup();
    withHousehold(() => invitation());
    api.routes.set(`PATCH ${BASE}/guests/${DANA}`, () => problem(409, 'CONFLICT', { code: 'ALLOWANCE_BELOW_PLUS_ONES' }));
    renderApp(HOUSEHOLD_PATH);

    await user.click(await screen.findByRole('button', { name: isolated('Edit Dana Levi') }));
    const panel = await screen.findByRole('dialog');
    const field = within(panel).getByRole('spinbutton', { name: /^Guests this person may bring/ });
    expect(field).toHaveValue(1);
    await user.clear(field);
    await user.type(field, '0');
    await user.click(within(panel).getByRole('button', { name: 'Save changes' }));
    expect(await within(panel).findByRole('link', { name: isolated('Guests this person may bring: Dana already named 1 guest. Remove them first.') })).toBeInTheDocument();
    expect(bodyOf(`PATCH ${BASE}/guests/${DANA}`)).toEqual({ version: 1, plusOneAllowance: 0 });
  });

  it('hides the field for a child and for a plus-one', async () => {
    const user = userEvent.setup();
    withHousehold(() => invitation());
    renderApp(HOUSEHOLD_PATH);
    await user.click(await screen.findByRole('button', { name: isolated('Edit Noa Levi') }));
    let panel = await screen.findByRole('dialog');
    expect(within(panel).queryByRole('spinbutton', { name: /^Guests this person may bring/ })).toBeNull();
    await user.click(within(panel).getByRole('button', { name: 'Cancel' }));
    await user.click(await screen.findByRole('button', { name: isolated('Edit Gil Levi') }));
    panel = await screen.findByRole('dialog');
    expect(within(panel).queryByRole('spinbutton', { name: /^Guests this person may bring/ })).toBeNull();
  });
});

describe('invitations list: personal rows (D-106, UX.md §6.9)', () => {
  function withList(items: Invitation[]) {
    const page = { items, page: 0, size: 50, totalItems: items.length };
    api.routes.set(`GET ${BASE}/invitations`, () => json(page));
    api.routes.set(`POST ${BASE}/invitations/search`, () => json(page));
  }

  it("a personal sub-row's Guests cell shows the person's answer, and nothing before one", async () => {
    withList([
      withPeople({
        personalInvitations: [
          person(DANA, 'Dana', { displayState: 'RESPONDED', attending: true }),
          person(ALEX, 'Alex', { displayState: 'RESPONDED', attending: null }),
        ],
      }),
    ]);
    renderApp(LIST_PATH);
    const dana = await screen.findByRole('row', { name: isolated('Dana Levi, personal link, The Levi family') });
    expect(within(dana).getByText('Attending')).toBeInTheDocument();
    // No answer recorded (null): never reported as a decline.
    const alex = screen.getByRole('row', { name: isolated('Alex Levi, personal link, The Levi family') });
    expect(within(alex).queryByText('Declined')).toBeNull();
    expect(within(alex).queryByText('Attending')).toBeNull();
  });

  it('shows a sub-row per adult and sends to people and households together', async () => {
    const user = userEvent.setup();
    withList([withPeople()]);
    api.routes.set(`POST ${BASE}/invitations/send`, () =>
      json({ requestId: 'r1', queued: [I1], queuedGuests: [DANA], skipped: [{ invitationId: I1, guestId: ALEX, reason: 'NOT_ELIGIBLE' }] }, 202),
    );
    renderApp(LIST_PATH);

    const household = (await screen.findAllByRole('row', { name: /The Levi family/ }))[0];
    if (household === undefined) throw new Error('no row');
    expect(within(household).getByText('Personal links')).toBeInTheDocument();
    const dana = screen.getByRole('row', { name: isolated('Dana Levi, personal link, The Levi family') });
    expect(within(dana).getByText('Not sent')).toBeInTheDocument();
    // The sub-row says what it is, so an adult named like the household isn't read as a duplicate.
    expect(within(dana).getByRole('rowheader')).toHaveTextContent(isolated('Personal link·Dana Levi'));
    expect(within(dana).getByRole('button', { name: isolated('Actions for Dana Levi') })).toBeInTheDocument();

    await user.click(within(household).getByRole('checkbox'));
    await user.click(within(dana).getByRole('checkbox', { name: isolated("Select Dana Levi's personal link") }));
    const alex = screen.getByRole('row', { name: isolated('Alex Levi, personal link, The Levi family') });
    await user.click(within(alex).getByRole('checkbox'));
    expect(screen.getByText('3 selected')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Send email…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Send invitation emails' });
    // Alex has no email: the preflight offers their link instead.
    expect(within(dialog).getByText('1 has no email. Add an email or copy their link.')).toBeInTheDocument();
    await user.click(within(dialog).getByRole('checkbox', { name: 'Also send again 1 invitation already sent' }));
    await user.click(within(dialog).getByRole('button', { name: 'Send 2 emails' }));

    const result = await screen.findByRole('dialog', { name: 'Invitations queued' });
    expect(within(result).getByText('2 emails queued.')).toBeInTheDocument();
    expect(within(result).getByText('1 no longer gets a personal link.')).toBeInTheDocument();
    expect(within(result).getByText(plain('Alex Levi'))).toBeInTheDocument();
    expect(bodyOf(`POST ${BASE}/invitations/send`)).toEqual({ invitationIds: [I1], guestIds: [DANA] });
  });

  it('names a skipped person in a send resumed after a reload (PR #98 review)', async () => {
    const user = userEvent.setup();
    withList([withPeople()]);
    sessionStorage.setItem(`wf.send.${WEDDING_ID}`, JSON.stringify({ key: 'stored-key', ids: [I1, `guest:${ALEX}`], createdAt: Date.now() - 60_000 }));
    api.routes.set(`POST ${BASE}/invitations/send`, () =>
      json({ requestId: 'r1', queued: [I1], queuedGuests: [], skipped: [{ invitationId: I1, guestId: ALEX, reason: 'NOT_ELIGIBLE' }] }, 202),
    );
    api.routes.set(`GET ${BASE}/guests/${ALEX}`, () =>
      json({
        id: ALEX,
        householdId: H1,
        firstName: 'Alex',
        lastName: 'Levi',
        ageGroup: 'ADULT',
        side: null,
        relation: null,
        relationTypeId: null,
        relationTypeName: null,
        closeness: null,
        anonymized: false,
        broughtByGuestId: null,
        broughtByName: null,
        createdAt: '2027-01-01T00:00:00Z',
        updatedAt: '2027-01-01T00:00:00Z',
        email: null,
        phone: null,
        notes: null,
        needsSeat: true,
        origin: 'MANUAL',
        plusOneAllowance: 0,
        tags: [],
        version: 1,
      }),
    );
    renderApp(LIST_PATH);
    await user.click(await screen.findByRole('button', { name: 'Check again' }));
    const result = await screen.findByRole('dialog', { name: 'Invitations queued' });
    expect(within(result).getByText('1 no longer gets a personal link.')).toBeInTheDocument();
    expect(await within(result).findByText(plain('Alex Levi'))).toBeInTheDocument();
  });

  it('regenerates a personal link from its menu', async () => {
    const user = userEvent.setup();
    withList([withPeople()]);
    api.routes.set(`POST ${BASE}/invitations/${I1}/personal/${DANA}/regenerate`, () => json(person(DANA, 'Dana', { id: 'p1', tokenGeneration: 2 })));
    renderApp(LIST_PATH);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for Dana Levi') }));
    expect(screen.queryByRole('menuitem', { name: 'History' })).toBeNull();
    await user.click(screen.getByRole('menuitem', { name: 'Regenerate link…' }));
    const confirm = await screen.findByRole('alertdialog', { name: isolated('Regenerate the link for Dana Levi?') });
    await user.click(within(confirm).getByRole('button', { name: 'Regenerate link' }));
    expect(await screen.findByRole('dialog', { name: isolated('New link for Dana Levi') })).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/invitations/${I1}/personal/${DANA}/regenerate`)).toBe(1);
  });
});

describe('guest list: whose plus-one (D-106)', () => {
  it('shows "Dana Levi +1" under the name', async () => {
    const items = household().members.map(listItem);
    const page = { items, page: 0, size: 50, totalItems: items.length };
    api.routes.set(`GET ${BASE}/guests`, () => json(page));
    api.routes.set(`POST ${BASE}/guests/search`, () => json(page));
    api.routes.set(`GET ${BASE}/tags`, () => json([]));
    renderApp(`/weddings/${WEDDING_ID}/guests`);
    const gil = await screen.findByRole('rowheader', { name: isolated('Levi, Gil') });
    expect(within(gil).getByText(plain('Dana Levi +1'))).toBeInTheDocument();
  });
});

describe('accessibility in English and Hebrew (D-106)', () => {
  it.each(['en', 'he'])('the household page with personal links on and the invitations list have no axe violations (%s)', async (locale) => {
    localStorage.setItem(LOCALE_STORAGE_KEY, locale);
    withHousehold(() => withPeople());
    // Each page's own container: earlier tests in this file may leave detached overlay nodes behind.
    const first = renderApp(HOUSEHOLD_PATH);
    await screen.findByRole('switch');
    await screen.findByRole('list', { name: locale === 'he' ? 'מבוגרים עם קישור משלהם' : 'Adults with their own link' });
    expect(document.documentElement).toHaveAttribute('dir', locale === 'he' ? 'rtl' : 'ltr');
    const rules = { rules: { 'color-contrast': { enabled: false } } };
    let results = await axe.run(first.container, rules);
    expect(results.violations.map((v) => v.id)).toEqual([]);
    first.unmount();

    const page = { items: [withPeople()], page: 0, size: 50, totalItems: 1 };
    api.routes.set(`GET ${BASE}/invitations`, () => json(page));
    const second = renderApp(LIST_PATH);
    await screen.findByRole('row', { name: /Dana/ });
    results = await axe.run(second.container, rules);
    expect(results.violations.map((v) => v.id)).toEqual([]);
  });
});
