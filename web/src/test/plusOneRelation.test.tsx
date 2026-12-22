// D-122 (GST-16): plus-ones share their host's relation. The guest panel says so on a guest who
// brought plus-ones, and on a plus-one names the host whose relation it follows.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
import type { HouseholdDetail, HouseholdMemberDetail } from '../api/generated/model';
import { api, json, problem, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { paragraph, plain } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const H1 = '0190a1b2-0000-7000-8000-0000000000h1';
const G1 = '0190a1b2-0000-7000-8000-0000000000g1';
const G2 = '0190a1b2-0000-7000-8000-0000000000g2';
const G3 = '0190a1b2-0000-7000-8000-0000000000g3';

function member(id: string, firstName: string, overrides: Partial<HouseholdMemberDetail> = {}): HouseholdMemberDetail {
  return {
    id,
    householdId: H1,
    firstName,
    lastName: 'Levi',
    ageGroup: 'ADULT',
    side: 'BOTH',
    relation: 'FRIENDS',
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

/** Stav brought Gil; Dan brought nobody. */
function household(dan: Partial<HouseholdMemberDetail> = {}): HouseholdDetail {
  return {
    id: H1,
    displayName: 'The Levi family',
    contactEmail: null,
    contactPhone: null,
    plusOneAllowance: 0,
    notes: null,
    memberCount: 3,
    anonymized: false,
    version: 3,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    members: [
      member(G1, 'Stav', { plusOneAllowance: 1 }),
      member(G2, 'Gil', { lastName: null, origin: 'PLUS_ONE', broughtByGuestId: G1, broughtByName: 'Stav Levi' }),
      member(G3, 'Dan', dan),
    ],
  };
}

beforeEach(() => {
  api.setCsrfCookie();
  api.routes.set(`GET ${BASE}/tags`, () => json([]));
  api.routes.set(`GET ${BASE}/relation-types`, () => json([]));
  api.routes.set(`GET ${BASE}/guests`, () => json({ items: [], page: 0, size: 100, totalItems: 0 }));
  api.routes.set(`GET ${BASE}/guest-links`, () => json([]));
  api.routes.set(`GET ${BASE}/households/${H1}`, () => json(household()));
});

describe('plus-ones share their host’s relation (D-122)', () => {
  it('tells the host that their plus-ones get the same relation, and no one else', async () => {
    const user = userEvent.setup();
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);

    await user.click(await screen.findByRole('button', { name: plain('Edit Stav Levi') }));
    const stav = await screen.findByRole('dialog', { name: plain('Edit Stav Levi') });
    expect(within(stav).getByText('Their plus-ones get the same relation.')).toBeInTheDocument();
    expect(within(stav).queryByText(/^Same as/)).not.toBeInTheDocument();
    await user.click(within(stav).getByRole('button', { name: 'Cancel' }));

    await user.click(await screen.findByRole('button', { name: plain('Edit Dan Levi') }));
    const dan = await screen.findByRole('dialog', { name: plain('Edit Dan Levi') });
    expect(within(dan).queryByText('Their plus-ones get the same relation.')).not.toBeInTheDocument();
  });

  it('tells a plus-one whose relation it follows', async () => {
    const user = userEvent.setup();
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);

    await user.click(await screen.findByRole('button', { name: plain('Edit Gil') }));
    const gil = await screen.findByRole('dialog', { name: plain('Edit Gil') });
    expect(within(gil).getByText(paragraph('Same as Stav Levi. It follows their changes.'))).toBeInTheDocument();
    expect(within(gil).queryByText('Their plus-ones get the same relation.')).not.toBeInTheDocument();
  });
});

function bulkBodies(): unknown[] {
  return api.fetch.mock.calls
    .filter(([input, init]) => (init?.method ?? 'GET').toUpperCase() === 'POST' && new URL(input as string, window.location.href).pathname === `${BASE}/guests/bulk-relations`)
    .map(([, init]) => JSON.parse(init?.body as string) as unknown);
}

describe('the household page’s Relation section (D-122 (b))', () => {
  it('shows the members’ common values and saves only the changed part for every member', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/guests/bulk-relations`, () => json({ guests: [] }));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Relation' });
    expect(within(section).getByRole('radio', { name: 'Both sides' })).toBeChecked();
    expect(within(section).queryByRole('radio', { name: 'Mixed' })).not.toBeInTheDocument();
    const save = within(section).getByRole('button', { name: 'Save relation' });
    expect(save).toBeDisabled();

    await user.click(within(section).getByRole('radio', { name: 'Immediate' }));
    await user.click(save);
    await waitFor(() => {
      expect(bulkBodies()).toEqual([{ guestIds: [G1, G2, G3], closeness: 'IMMEDIATE' }]);
    });
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
  });

  it('says "Mixed" when the members differ, and confirms before replacing it', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/households/${H1}`, () => json(household({ side: 'GROOM' })));
    api.routes.set(`POST ${BASE}/guests/bulk-relations`, () => json({ guests: [] }));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Relation' });
    expect(within(section).getByRole('radio', { name: 'Mixed' })).toBeChecked();

    await user.click(within(section).getByRole('radio', { name: "Bride's side" }));
    await user.click(within(section).getByRole('button', { name: 'Save relation' }));
    const confirm = await screen.findByRole('alertdialog', { name: "Replace the members' relation?" });
    expect(within(confirm).getByText('This replaces the relation of 3 members.')).toBeInTheDocument();
    expect(bulkBodies()).toEqual([]);
    await user.click(within(confirm).getByRole('button', { name: 'Save relation' }));
    await waitFor(() => {
      expect(bulkBodies()).toEqual([{ guestIds: [G1, G2, G3], side: 'BRIDE' }]);
    });
  });

  it('reads the household again when the "Mixed" confirmation is accepted, and sends nothing if it changed', async () => {
    const user = userEvent.setup();
    let reads = 0;
    api.routes.set(`GET ${BASE}/households/${H1}`, () => {
      reads += 1;
      // Loaded, then read again before the dialog opens; a co-owner changes Dan while it is open.
      return json(household(reads <= 2 ? { side: 'GROOM' } : { side: 'GROOM', closeness: 'IMMEDIATE' }));
    });
    api.routes.set(`POST ${BASE}/guests/bulk-relations`, () => json({ guests: [] }));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Relation' });
    await user.click(within(section).getByRole('radio', { name: "Bride's side" }));
    await user.click(within(section).getByRole('button', { name: 'Save relation' }));
    const confirm = await screen.findByRole('alertdialog', { name: "Replace the members' relation?" });
    await user.click(within(confirm).getByRole('button', { name: 'Save relation' }));
    expect(await within(section).findByRole('alert')).toHaveTextContent('The members changed meanwhile.');
    expect(bulkBodies()).toEqual([]);
  });

  it('on a 404 (a member deleted or moved meanwhile) says the members changed and reloads them', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/guests/bulk-relations`, () => problem(404, 'NOT_FOUND'));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Relation' });
    await user.click(within(section).getByRole('radio', { name: 'Extended' }));
    await user.click(within(section).getByRole('button', { name: 'Save relation' }));
    expect(await within(section).findByRole('alert')).toHaveTextContent('The members changed meanwhile.');
  });

  it('reads the household again before saving, and sends nothing when a member changed meanwhile', async () => {
    const user = userEvent.setup();
    let reads = 0;
    api.routes.set(`GET ${BASE}/households/${H1}`, () => {
      reads += 1;
      // A co-owner moved Dan to the groom's side after the page loaded.
      return json(reads === 1 ? household() : household({ side: 'GROOM' }));
    });
    api.routes.set(`POST ${BASE}/guests/bulk-relations`, () => json({ guests: [] }));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Relation' });
    await user.click(within(section).getByRole('radio', { name: 'Extended' }));
    await user.click(within(section).getByRole('button', { name: 'Save relation' }));
    expect(await within(section).findByRole('alert')).toHaveTextContent('The members changed meanwhile.');
    expect(bulkBodies()).toEqual([]);
    expect(await within(section).findByRole('radio', { name: 'Mixed' })).toBeChecked();
  });

  it('shows a VIEWER the values as text', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    api.routes.set(`GET ${BASE}/households/${H1}`, () => json(household({ relation: 'WORK' })));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Relation' });
    expect(within(section).queryByRole('radio')).not.toBeInTheDocument();
    expect(within(section).queryByRole('button', { name: 'Save relation' })).not.toBeInTheDocument();
    expect(within(section).getByText('Both sides')).toBeInTheDocument();
    expect(within(section).getByText('Mixed')).toBeInTheDocument();
  });
});
