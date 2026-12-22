// Slice 7.3 screens against the mocked BFF (src/test/api.ts): guest list (search, filters, bulk
// actions, export), new household, household editor (409 merge), tags, and the CSV import wizard.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { GuestListItem, HouseholdDetail, ImportBatch, ImportRow, Tag } from '../api/generated/model';
import { api, callsTo, json, problem, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { isolated, paragraph, plain } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const H1 = '0190a1b2-0000-7000-8000-0000000000h1';
const H2 = '0190a1b2-0000-7000-8000-0000000000h2';
const G1 = '0190a1b2-0000-7000-8000-0000000000g1';
const G2 = '0190a1b2-0000-7000-8000-0000000000g2';
const T1 = '0190a1b2-0000-7000-8000-0000000000t1';
const IMPORT_ID = '0190a1b2-0000-7000-8000-0000000000f1';

function requestsTo(key: string): { url: URL; init: RequestInit }[] {
  return api.fetch.mock.calls
    .map(([input, init]) => ({ url: new URL(input as string, window.location.href), init: init ?? {} }))
    .filter(({ url, init }) => `${(init.method ?? 'GET').toUpperCase()} ${url.pathname}` === key);
}

function bodyOf(key: string, index = 0): unknown {
  const body = requestsTo(key)[index]?.init.body;
  return typeof body === 'string' ? (JSON.parse(body) as unknown) : body;
}

function guest(id: string, firstName: string, overrides: Partial<GuestListItem> = {}): GuestListItem {
  return {
    id,
    householdId: H1,
    householdName: 'The Levi family',
    householdMemberCount: 2,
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
    origin: 'MANUAL',
    tags: [],
    anonymized: false,
    plusOneAllowance: 0,
    broughtByGuestId: null,
    broughtByName: null,
    version: 1,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    rsvpStatus: 'NO_ANSWER',
    seating: 'UNSEATED',
    mealOptionId: null,
    tableId: null,
    tableName: null,
    tableNumber: null,
    ...overrides,
  };
}

const tag = (overrides: Partial<Tag> = {}): Tag => ({ id: T1, name: 'Family', guestCount: 2, version: 1, ...overrides });

function household(overrides: Partial<HouseholdDetail> = {}): HouseholdDetail {
  return {
    id: H1,
    displayName: 'The Levi family',
    contactEmail: 'ruth@example.test',
    contactPhone: null,
    plusOneAllowance: 1,
    notes: null,
    memberCount: 1,
    anonymized: false,
    version: 3,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    members: [
      {
        id: G1,
        householdId: H1,
        firstName: 'Ruth',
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
        rsvp: { attending: true, mealOptionId: null, answeredAt: '2026-12-02T10:00:00Z', dietaryNotes: null, dietaryNotesRedacted: false },
      },
    ],
    ...overrides,
  };
}

/** A household of two: an ordinary family (D-112 applies to one person only). */
function family(): HouseholdDetail {
  const base = household();
  const [ruth] = base.members;
  if (ruth === undefined) throw new Error('fixture');
  return { ...base, memberCount: 2, members: [ruth, { ...ruth, id: G2, firstName: 'Dan', rsvp: null }] };
}

function withGuests(items: GuestListItem[], tags: Tag[] = [tag()]) {
  const page = { items, page: 0, size: 50, totalItems: items.length };
  api.routes.set(`GET ${BASE}/guests`, () => json(page));
  api.routes.set(`POST ${BASE}/guests/search`, () => json(page));
  api.routes.set(`GET ${BASE}/tags`, () => json(tags));
}

beforeEach(() => {
  api.setCsrfCookie();
});

describe('guest list /guests (UX.md §6.5)', () => {
  it('lists guests with badges and tags, searches by POST body and filters in the query string', async () => {
    const user = userEvent.setup();
    withGuests([
      guest(G1, 'Ruth', { rsvpStatus: 'ATTENDING', seating: 'SEATED', tableName: 'Table 4', tags: [{ id: T1, name: 'Family' }] }),
      guest(G2, 'Dan', { seating: 'NEEDS_ATTENTION', tableName: 'Table 4' }),
    ]);
    const { router } = renderApp(`/weddings/${WEDDING_ID}/guests`);

    const ruth = await screen.findByRole('row', { name: isolated('Levi, Ruth') });
    expect(within(ruth).getByText('Attending')).toBeInTheDocument();
    expect(within(ruth).getByText(plain('Seated · Table 4'))).toBeInTheDocument();
    expect(within(ruth).getByText('Family')).toBeInTheDocument();
    expect(within(ruth).getByRole('link', { name: 'The Levi family' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/households/${H1}`);
    expect(screen.getByText('2 guests')).toBeInTheDocument();
    // The list is grouped by invitation by default, so the request asks for that order (owner, 2026-12-22).
    expect(requestsTo(`GET ${BASE}/guests`)[0]?.url.searchParams.get('sort')).toBe('householdName,asc');

    await user.type(screen.getByRole('textbox', { name: 'Search by name' }), 'L');
    expect(screen.getByText('Type at least 2 letters.')).toBeInTheDocument();
    await user.type(screen.getByRole('textbox', { name: 'Search by name' }), 'e');
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/guests/search`)).toBe(1);
    });
    expect(bodyOf(`POST ${BASE}/guests/search`)).toEqual({ q: 'Le' });
    // The name never reaches a URL (G-4, §12).
    expect(router.state.location.search).not.toContain('Le');
    expect(requestsTo(`POST ${BASE}/guests/search`)[0]?.url.search).not.toContain('Le');

    await user.click(screen.getByRole('button', { name: 'Filters' }));
    await user.click(screen.getByRole('checkbox', { name: 'Declined' }));
    expect(router.state.location.search).toBe('?rsvpStatus=DECLINED');
    await waitFor(() => {
      expect(requestsTo(`POST ${BASE}/guests/search`).some(({ url }) => url.searchParams.getAll('rsvpStatus').includes('DECLINED'))).toBe(true);
    });
  });

  it('shows a VIEWER the list without add, import, export or selection', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    withGuests([guest(G1, 'Ruth')]);
    renderApp(`/weddings/${WEDDING_ID}/guests`);
    await screen.findByRole('row', { name: isolated('Levi, Ruth') });
    expect(screen.queryByRole('link', { name: 'Add family / group' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Import CSV' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Export CSV' })).toBeNull();
    expect(screen.queryByRole('checkbox', { name: /Select/ })).toBeNull();
  });

  it('keeps Export for an EDITOR on an archived wedding and downloads with a BOM (D-42, D-72)', async () => {
    const user = userEvent.setup();
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'EDITOR', status: 'ARCHIVED', archivedAt: '2027-07-21T00:00:00Z' })));
    withGuests([guest(G1, 'Ruth')]);
    api.routes.set(`GET ${BASE}/exports/guests.csv`, () => new Response('\uFEFFhousehold,first_name\r\nThe Levi family,Ruth\r\n', { headers: { 'Content-Type': 'text/csv;charset=UTF-8' } }));
    const blobs: Blob[] = [];
    vi.stubGlobal('URL', Object.assign(URL, { createObjectURL: vi.fn((blob: Blob) => (blobs.push(blob), 'blob:x')), revokeObjectURL: vi.fn() }));
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    renderApp(`/weddings/${WEDDING_ID}/guests`);
    await screen.findByRole('row', { name: isolated('Levi, Ruth') });
    expect(screen.queryByRole('link', { name: 'Add family / group' })).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Export CSV' }));
    await waitFor(() => {
      expect(click).toHaveBeenCalled();
    });
    expect(new Headers(requestsTo(`GET ${BASE}/exports/guests.csv`)[0]?.init.headers).get('Accept')).toContain('text/csv');
    const [blob] = blobs;
    if (blob === undefined) throw new Error('no download');
    const bytes = new Uint8Array(await blob.arrayBuffer());
    expect([...bytes.slice(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);
    expect((click.mock.contexts[0] as HTMLAnchorElement).download).toMatch(/^guests-\d{4}-\d{2}-\d{2}\.csv$/);
  });

  it('bulk-deletes the selected guests after a named confirmation', async () => {
    const user = userEvent.setup();
    withGuests([guest(G1, 'Ruth'), guest(G2, 'Dan')]);
    api.routes.set(`POST ${BASE}/guests/bulk-delete`, () => json({ deleted: 2 }));
    renderApp(`/weddings/${WEDDING_ID}/guests`);
    await screen.findByRole('row', { name: isolated('Levi, Ruth') });

    await user.click(screen.getByRole('checkbox', { name: 'Select all 2 on this page' }));
    expect(screen.getByText('2 selected')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Delete…' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Delete 2 guests?' });
    expect(within(dialog).getByText(plain('Ruth Levi, Dan Levi'))).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Delete 2 guests' }));
    await waitFor(() => {
      expect(bodyOf(`POST ${BASE}/guests/bulk-delete`)).toEqual({ guestIds: [G1, G2] });
    });
  });

  it('reuses an inline-created tag when tagging fails (400 keeps the dialog, 500 closes it)', async () => {
    const user = userEvent.setup();
    const T2 = '0190a1b2-0000-7000-8000-0000000000t2';
    const created = tag({ id: T2, name: 'Choir', guestCount: 0 });
    let tags = [tag()];
    withGuests([guest(G1, 'Ruth')], tags);
    api.routes.set(`GET ${BASE}/tags`, () => json(tags));
    api.routes.set(`POST ${BASE}/tags`, () => {
      tags = [tag(), created];
      return json(created, 201);
    });
    let bulkCalls = 0;
    api.routes.set(`POST ${BASE}/guests/bulk-tag`, () => {
      bulkCalls += 1;
      if (bulkCalls === 1) return problem(400, 'VALIDATION_FAILED', { errors: [] });
      if (bulkCalls === 2) return problem(500, 'INTERNAL_ERROR');
      return json({ updated: 1 });
    });
    renderApp(`/weddings/${WEDDING_ID}/guests`);
    await screen.findByRole('row', { name: isolated('Levi, Ruth') });
    await user.click(screen.getByRole('checkbox', { name: 'Select all 1 on this page' }));
    const tagsFetched = callsTo(`GET ${BASE}/tags`);

    // 400: the dialog stays open; the retry reuses the tag it created.
    await user.click(screen.getByRole('button', { name: 'Add tag' }));
    let dialog = await screen.findByRole('dialog', { name: 'Add a tag to 1 guest' });
    await user.type(within(dialog).getByRole('textbox', { name: /Or create a new tag/ }), 'Choir');
    await user.click(within(dialog).getByRole('button', { name: 'Add tag' }));
    expect(await within(dialog).findByText("Some information isn't valid. Check the highlighted fields.")).toBeInTheDocument();
    // The create refetched the tag list, so the new tag is known outside the dialog too.
    await waitFor(() => {
      expect(callsTo(`GET ${BASE}/tags`)).toBeGreaterThan(tagsFetched);
    });
    // 500: the dialog closes.
    await user.click(within(dialog).getByRole('button', { name: 'Add tag' }));
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: 'Add a tag to 1 guest' })).toBeNull();
    });

    // Reopened with the same name: no second create (which would answer NAME_TAKEN).
    await user.click(screen.getByRole('button', { name: 'Add tag' }));
    dialog = await screen.findByRole('dialog', { name: 'Add a tag to 1 guest' });
    await within(dialog).findByRole('checkbox', { name: 'Choir' });
    await user.type(within(dialog).getByRole('textbox', { name: /Or create a new tag/ }), 'choir');
    await user.click(within(dialog).getByRole('button', { name: 'Add tag' }));
    await waitFor(() => {
      expect(bulkCalls).toBe(3);
    });
    expect(callsTo(`POST ${BASE}/tags`)).toBe(1);
    for (const index of [0, 1, 2]) expect(bodyOf(`POST ${BASE}/guests/bulk-tag`, index)).toEqual({ guestIds: [G1], addTagIds: [T2] });
  });

  it('moves guests with their versions, and on stale-version highlights the changed ones', async () => {
    const user = userEvent.setup();
    withGuests([guest(G1, 'Ruth', { version: 4 }), guest(G2, 'Dan', { version: 2 })]);
    api.routes.set(`GET ${BASE}/households`, () =>
      json({ items: [{ ...household(), members: undefined }, { ...household({ id: H2, displayName: 'The Cohens' }), members: undefined }], page: 0, size: 50, totalItems: 2 }),
    );
    api.routes.set(`POST ${BASE}/guests/move`, () => problem(409, 'STALE_VERSION', { staleIds: [G2] }));
    renderApp(`/weddings/${WEDDING_ID}/guests`);
    await screen.findByRole('row', { name: isolated('Levi, Ruth') });

    await user.click(screen.getByRole('checkbox', { name: 'Select all 2 on this page' }));
    await user.click(screen.getByRole('button', { name: 'Move to household…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Move 2 guests to another household' });
    // The guests' own household isn't offered.
    expect(within(dialog).queryByRole('radio', { name: 'The Levi family' })).toBeNull();
    await user.click(await within(dialog).findByRole('radio', { name: 'The Cohens' }));
    await user.click(within(dialog).getByRole('button', { name: 'Move 2 guests' }));

    expect(await screen.findByText('Some guests changed since you selected them. Review and try again.')).toBeInTheDocument();
    expect(bodyOf(`POST ${BASE}/guests/move`)).toEqual({
      targetHouseholdId: H2,
      guests: [
        { id: G1, version: 4, fromHouseholdId: H1 },
        { id: G2, version: 2, fromHouseholdId: H1 },
      ],
    });
    expect(screen.getByText('1 selected')).toBeInTheDocument(); // Dan left the selection
  });
});

describe('new household /households/new (UX.md §6.6)', () => {
  it('validates members, maps a member pointer from the server, then creates and opens it', async () => {
    const user = userEvent.setup();
    let attempt = 0;
    api.routes.set(`POST ${BASE}/households`, () => {
      attempt += 1;
      if (attempt === 1) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/guests/0/phone', code: 'INVALID_PHONE' }] });
      return json(household({ id: H2, displayName: 'The Cohens', members: [] }), 201);
    });
    api.routes.set(`GET ${BASE}/households/${H2}`, () => json(household({ id: H2, displayName: 'The Cohens', members: [] })));
    api.routes.set(`GET ${BASE}/tags`, () => json([]));
    const { router } = renderApp(`/weddings/${WEDDING_ID}/households/new`);
    await screen.findByRole('heading', { level: 1, name: 'Add family / group' });

    await user.type(screen.getByRole('textbox', { name: /^Display name/ }), 'The Cohens');
    const member = screen.getByRole('group', { name: 'Member 1' });
    await user.type(within(member).getByRole('textbox', { name: /^Last name/ }), 'Cohen');
    await user.click(screen.getByRole('button', { name: 'Create household' }));
    expect(await screen.findByRole('link', { name: 'Member 1, First name: Enter a value.' })).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/households`)).toBe(0);

    await user.type(within(member).getByRole('textbox', { name: /^First name/ }), 'Avi');
    await user.click(screen.getByRole('button', { name: 'Create household' }));
    expect(await screen.findByRole('link', { name: /^Member 1, Phone: Enter a phone number in international format/ }, { timeout: 3000 })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Create household' }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/households/${H2}`);
    });
    expect(bodyOf(`POST ${BASE}/households`, 1)).toEqual({
      displayName: 'The Cohens',
      plusOneAllowance: 0,
      guests: [{ firstName: 'Avi', lastName: 'Cohen', ageGroup: 'ADULT', needsSeat: true }],
    });
  });
});

describe('solo guests (D-112)', () => {
  const dana = (): HouseholdDetail => {
    const base = household();
    const [ruth] = base.members;
    if (ruth === undefined) throw new Error('fixture');
    return { ...base, id: H2, displayName: 'Dana Levi', contactEmail: 'dana@example.test', plusOneAllowance: 1, members: [{ ...ruth, id: G2, householdId: H2, firstName: 'Dana', email: 'dana@example.test', rsvp: null }] };
  };

  it('"Add guest" adds one person in one createHousehold call, without a household name', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/households`, () => json(dana(), 201));
    api.routes.set(`GET ${BASE}/households/${H2}`, () => json(dana()));
    api.routes.set(`GET ${BASE}/tags`, () => json([]));
    withGuests([]);
    const { router } = renderApp(`/weddings/${WEDDING_ID}/guests/new`);
    await screen.findByRole('heading', { level: 1, name: 'Add guest' });
    expect(screen.queryByRole('textbox', { name: /Display name/ })).toBeNull();
    expect(screen.getByRole('main')).not.toHaveTextContent(/household/i);

    await user.click(screen.getByRole('button', { name: 'Add guest' }));
    expect(await screen.findByRole('link', { name: 'First name: Enter a value.' })).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/households`)).toBe(0);

    await user.type(screen.getByRole('textbox', { name: /^First name/ }), 'Dana');
    await user.type(screen.getByRole('textbox', { name: /^Last name/ }), 'Levi');
    await user.type(screen.getByRole('textbox', { name: /^Email/ }), 'dana@example.test');
    const allowance = screen.getByRole('spinbutton', { name: /^Guests they may bring/ });
    await user.clear(allowance);
    await user.type(allowance, '1');
    await user.click(screen.getByRole('button', { name: 'Add guest' }));
    await waitFor(
      () => {
        expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/households/${H2}`);
      },
      { timeout: 3000 },
    );
    expect(bodyOf(`POST ${BASE}/households`)).toEqual({
      plusOneAllowance: 1,
      contactEmail: 'dana@example.test',
      guests: [{ firstName: 'Dana', lastName: 'Levi', ageGroup: 'ADULT', needsSeat: true, email: 'dana@example.test' }],
    });
  });

  it('shows one person as the person, with "Add a family member" and no household wording', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/households/${H2}`, () => json(dana()));
    api.routes.set(`GET ${BASE}/tags`, () => json([]));
    api.routes.set(`GET ${BASE}/invitations`, () => json({ items: [], page: 0, size: 1, totalItems: 0 }));
    withGuests([guest(G2, 'Dana', { householdId: H2, householdName: 'Dana Levi', householdMemberCount: 1 })]);
    renderApp(`/weddings/${WEDDING_ID}/households/${H2}`);

    await screen.findByRole('heading', { level: 2, name: 'Invitation details' });
    expect(screen.getByRole('textbox', { name: /^Name on the invitation/ })).toHaveValue('Dana Levi');
    expect(screen.getByRole('heading', { level: 2, name: 'Guest' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Delete guest…' })).toBeInTheDocument();
    await screen.findByText("There's no invitation for this guest.");
    expect(screen.getByRole('main')).not.toHaveTextContent(/household/i);

    await user.click(screen.getByRole('button', { name: 'Add a family member' }));
    expect(await screen.findByRole('dialog', { name: 'Add a family member' })).toBeInTheDocument();
  });

  it('says "On their own" in the guest list instead of a solo guest\'s household name', async () => {
    withGuests([guest(G1, 'Ruth'), guest(G2, 'Dana', { householdId: H2, householdName: 'Dana Levi', householdMemberCount: 1 })]);
    renderApp(`/weddings/${WEDDING_ID}/guests`);
    const row = await screen.findByRole('row', { name: isolated('Levi, Dana') });
    expect(within(row).getByRole('link', { name: plain('On their own: open Levi, Dana') })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/households/${H2}`);
    expect(within(row).queryByText('Dana Levi')).toBeNull();
    const family = screen.getByRole('row', { name: isolated('Levi, Ruth') });
    expect(within(family).getByRole('link', { name: 'The Levi family' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Add guest' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/guests/new`);
  });
});

describe('household editor /households/:hid (UX.md §6.6)', () => {
  beforeEach(() => {
    api.routes.set(`GET ${BASE}/tags`, () => json([]));
    api.routes.set(`GET ${BASE}/guests`, () =>
      json({ items: [guest(G1, 'Ruth', { rsvpStatus: 'ATTENDING', seating: 'SEATED', tableName: 'Table 4' })], page: 0, size: 100, totalItems: 1 }),
    );
  });

  it('merges a 409 with a co-owner’s change and keeps mine on a conflict', async () => {
    const user = userEvent.setup();
    let current = family();
    api.routes.set(`GET ${BASE}/households/${H1}`, () => json(current));
    api.routes.set(`PATCH ${BASE}/households/${H1}`, ({ init }) => {
      const body = JSON.parse(init.body as string) as { version: number; displayName?: string };
      if (body.version !== current.version) return problem(409, 'STALE_VERSION');
      current = { ...current, ...body, version: current.version + 1 };
      return json(current);
    });
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const name = await screen.findByRole('textbox', { name: /^Display name/ });
    const row = screen.getByRole('row', { name: isolated('Ruth Levi') });
    expect(within(row).getByText(plain('Seated · Table 4'))).toBeInTheDocument();

    await user.clear(name);
    await user.type(name, 'Levi family');
    current = { ...current, displayName: 'The Levis', contactEmail: 'levis@example.test', version: 4 }; // the partner saved
    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText(/Someone else changed this household/)).toBeInTheDocument();
    expect(screen.getByText(paragraph('Their value: The Levis'))).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: /^Contact email/ })).toHaveValue('levis@example.test');
    await user.click(screen.getByRole('button', { name: 'Keep mine' }));
    await user.click(screen.getByRole('button', { name: 'Save changes' }));
    await waitFor(() => {
      expect(bodyOf(`PATCH ${BASE}/households/${H1}`, 1)).toEqual({ version: 4, displayName: 'Levi family' });
    });
  });

  it('shows the allowance conflict on its field', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/households/${H1}`, () => json(household()));
    api.routes.set(`PATCH ${BASE}/households/${H1}`, () => problem(409, 'CONFLICT', { code: 'ALLOWANCE_BELOW_PLUS_ONES' }));
    renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const allowance = await screen.findByRole('spinbutton', { name: /^Guests they may bring/ });
    await user.clear(allowance);
    await user.type(allowance, '0');
    await user.click(screen.getByRole('button', { name: 'Save changes' }));
    expect(await screen.findByRole('link', { name: /Guests they may bring: More plus-ones are already named/ })).toBeInTheDocument();
  });

  it('edits a member in the side panel and deletes the household', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/households/${H1}`, () => json(household()));
    api.routes.set(`PATCH ${BASE}/guests/${G1}`, () => json({ ...household().members[0], email: 'ruth@example.test', version: 2 }));
    api.routes.set(`DELETE ${BASE}/households/${H1}`, () => new Response(null, { status: 204 }));
    withGuests([]);
    const { router } = renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    await user.click(await screen.findByRole('button', { name: plain('Edit Ruth Levi') }));
    const panel = await screen.findByRole('dialog', { name: plain('Edit Ruth Levi') });
    await user.type(within(panel).getByRole('textbox', { name: /^Email/ }), 'ruth@example.test');
    await user.click(within(panel).getByRole('button', { name: 'Save changes' }));
    await waitFor(() => {
      expect(bodyOf(`PATCH ${BASE}/guests/${G1}`)).toEqual({ version: 1, email: 'ruth@example.test' });
    });

    // One member: a solo guest (D-112), so "Delete guest…", not "Delete household…".
    await user.click(screen.getByRole('button', { name: 'Delete guest…' }));
    const confirm = await screen.findByRole('alertdialog', { name: plain('Delete The Levi family?') });
    await user.click(within(confirm).getByRole('button', { name: 'Delete guest' }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/guests`);
    });
  });
});

describe('tags (Settings › Tags, UX.md §6.11)', () => {
  it('refuses ";" before sending and maps name-taken to the field', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/meal-options`, () => json([]));
    api.routes.set(`GET ${BASE}/tags`, () => json([tag()]));
    api.routes.set(`POST ${BASE}/tags`, () => problem(409, 'NAME_TAKEN', { field: 'name' }));
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await user.click(await screen.findByRole('tab', { name: 'Tags' }));
    expect(await screen.findByText('2 guests')).toBeInTheDocument();

    const input = screen.getByRole('textbox', { name: /^New tag/ });
    await user.type(input, 'A;B');
    await user.click(screen.getByRole('button', { name: 'Add tag' }));
    expect(await screen.findByText("Tag names can't contain ; or control characters.")).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/tags`)).toBe(0);

    await user.clear(input);
    await user.type(input, 'Family');
    await user.click(screen.getByRole('button', { name: 'Add tag' }));
    expect(await screen.findByText(plain('A tag called Family already exists.'))).toBeInTheDocument();
  });
});

describe('CSV import (UX.md §6.7, §10.2)', () => {
  const batch = (overrides: Partial<ImportBatch> = {}): ImportBatch => ({
    id: IMPORT_ID,
    status: 'PREVIEWED',
    version: 1,
    rowCount: 3,
    validCount: 2,
    errorCount: 1,
    duplicateCount: 1,
    expiresAt: '2026-12-21T14:05:00Z',
    createdAt: '2026-12-20T14:05:00Z',
    result: null as unknown as ImportBatch['result'],
    ...overrides,
  });
  const values = (first: string) => ({ household: 'The Levis', first_name: first, last_name: 'Levi', email: '', phone: '+4477', tags: '' });
  const rows: ImportRow[] = [
    { rowNo: 1, status: 'VALID', values: values('Ruth'), errors: [], duplicates: [], warnings: [] },
    {
      rowNo: 2,
      status: 'VALID',
      values: values('Dan'),
      errors: [],
      duplicates: [{ on: 'NAME', matchedGuestId: G1, matchedRowNo: null, matchedGuestName: { firstName: 'Dan', lastName: 'Levi' } }],
      warnings: [{ code: 'HOUSEHOLD_VALUE_CONFLICT', column: 'household_email', keptValue: 'a@example.test', keptRowNo: 1 }],
    },
    { rowNo: 3, status: 'ERROR', values: values('Noa'), errors: [{ column: 'phone', code: 'INVALID_PHONE' }], duplicates: [], warnings: [] },
  ];

  beforeEach(() => {
    sessionStorage.clear();
    api.routes.set(`GET ${BASE}/imports/${IMPORT_ID}`, () => json(batch()));
    api.routes.set(`GET ${BASE}/imports/${IMPORT_ID}/rows`, () => json({ items: rows, page: 0, size: 100, totalItems: 3 }));
  });

  it('uploads, previews errors and warnings, and commits with an Idempotency-Key and the excluded rows', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/imports`, () => json(batch(), 201));
    api.routes.set(`POST ${BASE}/imports/${IMPORT_ID}/commit`, () =>
      json({ householdsCreated: 1, guestsCreated: 1, tagsCreated: 0, rowsImported: 1, rowsExcluded: 2 }),
    );
    const { router } = renderApp(`/weddings/${WEDDING_ID}/import`);
    const input = await screen.findByLabelText('CSV file');

    fireEvent.change(input, { target: { files: [new File(['x'], 'guests.xlsx')] } });
    await user.click(screen.getByRole('button', { name: 'Upload and check' }));
    expect(await screen.findByText('Choose a .csv file.')).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/imports`)).toBe(0);

    fireEvent.change(input, { target: { files: [new File(['household,first_name\n'], 'guests.csv', { type: 'text/csv' })] } });
    await user.click(screen.getByRole('button', { name: 'Upload and check' }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/import/${IMPORT_ID}`);
    });
    expect(requestsTo(`POST ${BASE}/imports`)[0]?.init.body).toBeInstanceOf(FormData);

    expect(await screen.findByText(plain('3 rows · 2 ready · 1 with errors · 1 possible duplicate'))).toBeInTheDocument();
    expect(await screen.findByText(plain('Looks like Dan Levi (already in your list)'))).toBeInTheDocument();
    expect(screen.getByText(plain('household_email: the household keeps a@example.test from row 1'))).toBeInTheDocument();
    expect(screen.getByText(/^phone: /)).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: 'Row 3 excluded' })).toBeDisabled();

    await user.click(screen.getByRole('checkbox', { name: 'Exclude row 2' }));
    expect(sessionStorage.getItem(`wf.import.${IMPORT_ID}.excluded`)).toBe('[2]');
    expect(screen.getByText('2 rows will be skipped')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Import 1 row' }));

    expect(await screen.findByText(/Imported 1 guest in 1 invitation\./)).toBeInTheDocument();
    const [commit] = requestsTo(`POST ${BASE}/imports/${IMPORT_ID}/commit`);
    expect(new Headers(commit?.init.headers).get('Idempotency-Key')).toMatch(/^[0-9a-f-]{36}$/);
    expect(bodyOf(`POST ${BASE}/imports/${IMPORT_ID}/commit`)).toEqual({ version: 1, excludedRows: [2] });
    expect(sessionStorage.getItem(`wf.import.${IMPORT_ID}.commit`)).toBeNull();
  });

  it('retries a busy server three times, then "Try again" reuses the key', async () => {
    const user = userEvent.setup();
    let calls = 0;
    api.routes.set(`POST ${BASE}/imports/${IMPORT_ID}/commit`, () => {
      calls += 1;
      return calls <= 3 ? problem(503, 'TEMPORARILY_UNAVAILABLE') : json({ householdsCreated: 1, guestsCreated: 2, tagsCreated: 0, rowsImported: 2, rowsExcluded: 1 });
    });
    renderApp(`/weddings/${WEDDING_ID}/import/${IMPORT_ID}`);
    await user.click(await screen.findByRole('button', { name: 'Import 2 rows' }));
    expect(await screen.findByText(/We couldn't confirm the import finished/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText(/Imported 2 guests in 1 invitation\./)).toBeInTheDocument();
    const keys = requestsTo(`POST ${BASE}/imports/${IMPORT_ID}/commit`).map(({ init }) => new Headers(init.headers).get('Idempotency-Key'));
    expect(keys).toHaveLength(4);
    expect(new Set(keys).size).toBe(1);
  });

  it('drops the Idempotency-Key on a terminal 4xx but keeps the excluded rows', async () => {
    const user = userEvent.setup();
    sessionStorage.setItem(`wf.import.${IMPORT_ID}.excluded`, '[2]');
    let calls = 0;
    api.routes.set(`POST ${BASE}/imports/${IMPORT_ID}/commit`, () => {
      calls += 1;
      return calls === 1 ? problem(400, 'VALIDATION_FAILED', { errors: [] }) : json({ householdsCreated: 1, guestsCreated: 1, tagsCreated: 0, rowsImported: 1, rowsExcluded: 2 });
    });
    renderApp(`/weddings/${WEDDING_ID}/import/${IMPORT_ID}`);
    await user.click(await screen.findByRole('button', { name: 'Import 1 row' }));
    await waitFor(() => {
      expect(calls).toBe(1);
    });
    await waitFor(() => {
      expect(sessionStorage.getItem(`wf.import.${IMPORT_ID}.commit`)).toBeNull();
    });
    expect(sessionStorage.getItem(`wf.import.${IMPORT_ID}.excluded`)).toBe('[2]');

    await user.click(screen.getByRole('button', { name: 'Import 1 row' }));
    expect(await screen.findByText(/Imported 1 guest in 1 invitation\./)).toBeInTheDocument();
    const keys = requestsTo(`POST ${BASE}/imports/${IMPORT_ID}/commit`).map(({ init }) => new Headers(init.headers).get('Idempotency-Key'));
    expect(keys).toHaveLength(2);
    expect(keys[0]).not.toBe(keys[1]);
    expect(bodyOf(`POST ${BASE}/imports/${IMPORT_ID}/commit`, 1)).toEqual({ version: 1, excludedRows: [2] });
  });

  it('shows the result of a committed batch and "upload again" for an expired one', async () => {
    api.routes.set(`GET ${BASE}/imports/${IMPORT_ID}`, () =>
      json(batch({ status: 'COMMITTED', result: { householdsCreated: 4, guestsCreated: 9, tagsCreated: 3, rowsImported: 9, rowsExcluded: 0 } })),
    );
    const first = renderApp(`/weddings/${WEDDING_ID}/import/${IMPORT_ID}`);
    expect(await screen.findByText(/Imported 9 guests in 4 invitations\./)).toBeInTheDocument();
    first.unmount();

    api.routes.set(`GET ${BASE}/imports/${IMPORT_ID}`, () => json(batch({ status: 'EXPIRED' })));
    renderApp(`/weddings/${WEDDING_ID}/import/${IMPORT_ID}`);
    expect(await screen.findByText('This import has expired or was cancelled. Upload the file again.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Upload again' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/import`);
  });

  it('explains upload errors by code', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/imports`, () => problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/file', code: 'CSV_ENCODING' }] }));
    renderApp(`/weddings/${WEDDING_ID}/import`);
    fireEvent.change(await screen.findByLabelText('CSV file'), { target: { files: [new File(['x'], 'guests.csv')] } });
    await user.click(screen.getByRole('button', { name: 'Upload and check' }));
    expect(await screen.findByText(/Save the file as CSV UTF-8 and try again/)).toBeInTheDocument();
  });
});
