// D-119: "Add from contacts" (the Contact Picker mocked and absent, a .vcf file, the review list,
// duplicates, the bulk request) and the "Add them to…" preset in the add flows. Synthetic data only.
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { GuestListItem, Tag } from '../api/generated/model';
import { api, callsTo, json, problem, WEDDING_ID } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const BULK = `POST ${BASE}/guests/bulk-create`;
const T1 = '0190a1b2-0000-7000-8000-0000000000t1';
const T2 = '0190a1b2-0000-7000-8000-0000000000t2';
const RT = '0190a1b2-0000-7000-8000-0000000000r1';

function requestsTo(key: string): { url: URL; init: RequestInit }[] {
  return api.fetch.mock.calls
    .map(([input, init]) => ({ url: new URL(input as string, window.location.href), init: init ?? {} }))
    .filter(({ url, init }) => `${(init.method ?? 'GET').toUpperCase()} ${url.pathname}` === key);
}

function bodyOf(key: string, index = 0): unknown {
  const body = requestsTo(key)[index]?.init.body;
  return typeof body === 'string' ? (JSON.parse(body) as unknown) : body;
}

function keyOf(key: string, index = 0): string | null {
  return new Headers(requestsTo(key)[index]?.init.headers).get('Idempotency-Key');
}

const tag = (id: string, name: string): Tag => ({ id, name, guestCount: 0, version: 1 });

function existingGuest(firstName: string, lastName: string, email: string | null, phone: string | null): GuestListItem {
  return {
    id: '0190a1b2-0000-7000-8000-0000000000g9',
    householdId: '0190a1b2-0000-7000-8000-0000000000h9',
    householdName: `${firstName} ${lastName}`,
    householdMemberCount: 1,
    firstName,
    lastName,
    ageGroup: 'ADULT',
    side: null,
    relation: null,
    relationTypeId: null,
    relationTypeName: null,
    closeness: null,
    needsSeat: true,
    email,
    phone,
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
  };
}

/** Three cards: Ruth is already a guest (same email, other case), Dana has two numbers, Noa's name is quoted-printable Hebrew. */
const VCF = [
  'BEGIN:VCARD',
  'VERSION:3.0',
  'N:Cohen;Ruth;;;',
  'FN:Ruth Cohen',
  'EMAIL:RUTH@example.test',
  'END:VCARD',
  'BEGIN:VCARD',
  'VERSION:3.0',
  'N:Levi;Dana;;;',
  'FN:Dana Levi',
  'TEL;TYPE=HOME:+1 555 0100',
  'TEL;TYPE=CELL:+1 555 0101',
  'EMAIL:dana@example.test',
  'END:VCARD',
  'BEGIN:VCARD',
  'VERSION:2.1',
  'N;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=D7=9B=D7=94=D7=9F;=D7=A0=D7=95=D7=A2=D7=94;;;',
  'TEL;CELL:+1 555 0102',
  'END:VCARD',
  '',
].join('\r\n');

function vcf(text: string, name = 'contacts.vcf'): File {
  return new File([text], name, { type: 'text/vcard' });
}

function setUp({ guests = [existingGuest('Ruth', 'Cohen', 'ruth@example.test', null)] }: { guests?: GuestListItem[] } = {}) {
  api.routes.set(`GET ${BASE}/guests`, () => json({ items: guests, page: 0, size: 100, totalItems: guests.length }));
  api.routes.set(`GET ${BASE}/tags`, () => json([tag(T1, 'Bride friends'), tag(T2, 'University')]));
  api.routes.set(`GET ${BASE}/relation-types`, () => json([{ id: RT, name: 'Army', category: 'FRIENDS', guestCount: 0, version: 1 }]));
}

const created = (count: number) => ({
  created: Array.from({ length: count }, (_, i) => ({ guestId: `0190a1b2-0000-7000-8000-00000000c${String(i).padStart(3, '0')}`, householdId: `0190a1b2-0000-7000-8000-00000000d${String(i).padStart(3, '0')}` })),
});

function installPicker(select: (properties: string[], options: { multiple: boolean }) => Promise<unknown[]>) {
  Object.defineProperty(window, 'ContactsManager', { value: {}, configurable: true });
  Object.defineProperty(navigator, 'contacts', { value: { select: vi.fn(select) }, configurable: true });
  return (navigator as unknown as { contacts: { select: ReturnType<typeof vi.fn> } }).contacts.select;
}

beforeEach(() => {
  api.setCsrfCookie();
});

afterEach(() => {
  Reflect.deleteProperty(window, 'ContactsManager');
  Reflect.deleteProperty(navigator, 'contacts');
});

describe('Add from contacts (D-119)', () => {
  it('without the Contact Picker: reads a .vcf file, flags the duplicate, and adds the checked contacts with the preset', async () => {
    const user = userEvent.setup();
    setUp();
    api.routes.set(BULK, () => json(created(2)));
    const { router } = renderApp(`/weddings/${WEDDING_ID}/guests`);
    await user.click(await screen.findByRole('link', { name: 'Add from contacts' }));
    await screen.findByRole('heading', { level: 1, name: 'Add from contacts' });
    expect(screen.queryByRole('button', { name: 'Choose from your contacts' })).toBeNull();
    expect(callsTo(BULK)).toBe(0);

    fireEvent.change(screen.getByLabelText('Choose a contacts file (.vcf)'), { target: { files: [vcf(VCF)] } });
    await screen.findByRole('heading', { name: 'Review 3 contacts' });
    expect(screen.getByText('2 of 3 selected')).toBeInTheDocument();

    const ruth = screen.getByRole('checkbox', { name: 'Ruth Cohen' });
    expect(ruth).not.toBeChecked();
    expect(screen.getByText(isolated('Already on your list: Ruth Cohen'))).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: 'Dana Levi' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'נועה כהן' })).toBeChecked();

    // Dana has two numbers: the mobile one is chosen first; the user picks the other.
    const dana = screen.getByRole('checkbox', { name: 'Dana Levi' }).closest('li') as HTMLElement;
    await user.click(within(dana).getByRole('button', { name: /Phone$/ }));
    await user.click(await screen.findByRole('option', { name: '+15550100' }));
    await user.clear(within(dana).getByRole('textbox', { name: /^First name/ }));
    await user.type(within(dana).getByRole('textbox', { name: /^First name/ }), 'Danielle');

    // The preset: the bride's side, the couple's "Army" relation and the "Bride friends" tag.
    await user.click(screen.getByRole('radio', { name: "Bride's side" }));
    await user.click(screen.getByRole('button', { name: /Relation$/ }));
    await user.click(await screen.findByRole('option', { name: 'Army' }));
    await user.click(screen.getByRole('checkbox', { name: 'Bride friends' }));
    expect(screen.getAllByText(isolated("Adding to: Bride's side · Army · Bride friends"))).toHaveLength(2);

    await user.click(screen.getByRole('button', { name: 'Add 2 guests' }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/guests`);
    });
    expect(bodyOf(BULK)).toEqual({
      guests: [
        { firstName: 'Danielle', lastName: 'Levi', email: 'dana@example.test', phone: '+15550100', side: 'BRIDE', relationTypeId: RT, tagIds: [T1] },
        { firstName: 'נועה', lastName: 'כהן', phone: '+15550102', side: 'BRIDE', relationTypeId: RT, tagIds: [T1] },
      ],
    });
    expect(keyOf(BULK)).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByText('2 guests added.')).toBeInTheDocument();
    // Nothing of the contacts was stored in the browser (THREAT_MODEL TM-I17).
    expect(sessionStorage.length + localStorage.length).toBe(0);
  });

  it('with the Contact Picker: asks for name, email and tel, maps a server field error to its row, and retries with the same key', async () => {
    const user = userEvent.setup();
    setUp({ guests: [] });
    const select = installPicker(() =>
      Promise.resolve([
        { name: ['Gil Peretz'], tel: ['+1 555 0103'], email: ['gil@example.test'] },
        { name: ['Maya'], tel: [], email: ['maya@example.test', 'maya@work.example.test'] },
      ]),
    );
    let calls = 0;
    api.routes.set(BULK, () => {
      calls++;
      if (calls === 1) return problem(503, 'TEMPORARILY_UNAVAILABLE');
      if (calls === 2) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/guests/1/email', code: 'INVALID_EMAIL' }] });
      return json(created(2));
    });
    renderApp(`/weddings/${WEDDING_ID}/guests/from-contacts`);
    await user.click(await screen.findByRole('button', { name: 'Choose from your contacts' }));
    expect(select).toHaveBeenCalledWith(['name', 'email', 'tel'], { multiple: true });
    await screen.findByRole('heading', { name: 'Review 2 contacts' });
    expect(screen.getByText('2 of 2 selected')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Add 2 guests' }));
    expect(await screen.findByRole('link', { name: isolated('Maya: Email: Enter an email address like name@example.com.') })).toBeInTheDocument();
    expect(calls).toBe(2);
    expect(keyOf(BULK, 1)).toBe(keyOf(BULK, 0));

    // Maya has two addresses: pick the work one; the 400 dropped the key, so this is a new one.
    const maya = screen.getByRole('checkbox', { name: 'Maya' }).closest('li') as HTMLElement;
    await user.click(within(maya).getByRole('button', { name: /Email$/ }));
    await user.click(await screen.findByRole('option', { name: 'maya@work.example.test' }));
    await user.click(screen.getByRole('button', { name: 'Add 2 guests' }));
    await screen.findByText('2 guests added.');
    expect(keyOf(BULK, 2)).not.toBe(keyOf(BULK, 0));
    expect(bodyOf(BULK, 2)).toEqual({
      guests: [
        { firstName: 'Gil', lastName: 'Peretz', email: 'gil@example.test', phone: '+15550103' },
        { firstName: 'Maya', email: 'maya@work.example.test' },
      ],
    });
  });

  it('explains a cancelled picker, a file that is not a vCard and a file without contacts', async () => {
    const user = userEvent.setup();
    setUp();
    installPicker(() => Promise.resolve([]));
    renderApp(`/weddings/${WEDDING_ID}/guests/from-contacts`);
    await user.click(await screen.findByRole('button', { name: 'Choose from your contacts' }));
    expect(await screen.findByText('No contacts were chosen.')).toBeInTheDocument();

    const input = screen.getByLabelText('Choose a contacts file (.vcf)');
    fireEvent.change(input, { target: { files: [vcf('first_name,last_name\nDana,Levi\n', 'guests.csv')] } });
    expect(await screen.findByText("That isn't a contacts file. Pick a .vcf (vCard) file.")).toBeInTheDocument();
    fireEvent.change(input, { target: { files: [vcf('BEGIN:VCARD\r\nVERSION:3.0\r\nNOTE:x\r\nEND:VCARD\r\n')] } });
    expect(await screen.findByText('That file has no contact with a name, phone number or email.')).toBeInTheDocument();
    expect(callsTo(`GET ${BASE}/guests`)).toBe(0);
    expect(callsTo(BULK)).toBe(0);
  });

  it('asks for a first name before sending, and select all / none work on the list', async () => {
    const user = userEvent.setup();
    setUp({ guests: [] });
    renderApp(`/weddings/${WEDDING_ID}/guests/from-contacts`);
    fireEvent.change(await screen.findByLabelText('Choose a contacts file (.vcf)'), {
      target: { files: [vcf('BEGIN:VCARD\r\nTEL:+15550104\r\nEND:VCARD\r\nBEGIN:VCARD\r\nFN:Omer\r\nEND:VCARD\r\n')] },
    });
    await screen.findByRole('heading', { name: 'Review 2 contacts' });
    expect(screen.getByRole('checkbox', { name: '(no name)' })).not.toBeChecked();
    await user.click(screen.getByRole('button', { name: 'Select all' }));
    expect(screen.getByText('2 of 2 selected')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Add 2 guests' }));
    expect(await screen.findByRole('link', { name: isolated('(no name): First name: Enter a value.') })).toBeInTheDocument();
    expect(callsTo(BULK)).toBe(0);
    await user.click(screen.getByRole('button', { name: 'Select none' }));
    expect(screen.getByRole('button', { name: 'Add 0 guests' })).toBeDisabled();
  });

  it('is offered from the Invitations page too', async () => {
    renderApp(`/weddings/${WEDDING_ID}/invitations`);
    expect(await screen.findByRole('link', { name: 'Add from contacts' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/guests/from-contacts`);
  });
});

describe('"Add them to…" preset in the add flows (D-119)', () => {
  it('Add guest applies it, "Save and add another" keeps it, and the household form gives it to each new member', async () => {
    const user = userEvent.setup();
    setUp({ guests: [] });
    api.routes.set(`POST ${BASE}/households`, (request) => {
      const body = JSON.parse(request.init.body as string) as { guests: { firstName: string }[] };
      const first = body.guests[0]?.firstName ?? '';
      return json({ id: '0190a1b2-0000-7000-8000-0000000000h7', displayName: first, contactEmail: null, contactPhone: null, plusOneAllowance: 0, notes: null, memberCount: 1, anonymized: false, version: 1, createdAt: '2026-12-01T10:00:00Z', updatedAt: '2026-12-01T10:00:00Z', members: [] }, 201);
    });
    api.routes.set(`GET ${BASE}/households/0190a1b2-0000-7000-8000-0000000000h7`, () =>
      json({ id: '0190a1b2-0000-7000-8000-0000000000h7', displayName: 'The Cohens', contactEmail: null, contactPhone: null, plusOneAllowance: 0, notes: null, memberCount: 0, anonymized: false, version: 1, createdAt: '2026-12-01T10:00:00Z', updatedAt: '2026-12-01T10:00:00Z', members: [] }),
    );
    const { router } = renderApp(`/weddings/${WEDDING_ID}/guests/new`);
    await screen.findByRole('heading', { level: 1, name: 'Add guest' });
    const preset = screen.getByRole('region', { name: 'Add them to…' });
    await user.click(await within(preset).findByRole('checkbox', { name: 'Bride friends' }));
    await user.click(within(preset).getByRole('radio', { name: "Bride's side" }));
    await user.click(within(preset).getByRole('button', { name: /Relation$/ }));
    await user.click(await screen.findByRole('option', { name: 'Friends' }));
    expect(screen.getAllByText(isolated("Adding to: Bride's side · Friends · Bride friends")).length).toBeGreaterThan(0);

    await user.type(screen.getByRole('textbox', { name: /^First name/ }), 'Dana');
    await user.click(screen.getByRole('button', { name: 'Save and add another' }));
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/households`)).toBe(1);
    });
    expect(bodyOf(`POST ${BASE}/households`)).toEqual({
      plusOneAllowance: 0,
      guests: [{ firstName: 'Dana', ageGroup: 'ADULT', needsSeat: true, side: 'BRIDE', relation: 'FRIENDS', tagIds: [T1] }],
    });
    // Still on the form, empty, with the preset kept.
    await waitFor(() => {
      expect(screen.getByRole('textbox', { name: /^First name/ })).toHaveValue('');
    });
    expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/guests/new`);
    await user.type(screen.getByRole('textbox', { name: /^First name/ }), 'Noa');
    await user.click(screen.getByRole('button', { name: 'Save and add another' }));
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/households`)).toBe(2);
    });
    expect(bodyOf(`POST ${BASE}/households`, 1)).toMatchObject({ guests: [{ firstName: 'Noa', side: 'BRIDE', relation: 'FRIENDS', tagIds: [T1] }] });

    // The household form remembers it for the session: each member gets it; a member can override the side.
    await router.navigate(`/weddings/${WEDDING_ID}/households/new`);
    await screen.findByRole('heading', { level: 1, name: /family/i });
    expect(screen.getAllByText(isolated("Adding to: Bride's side · Friends · Bride friends")).length).toBeGreaterThan(0);
    await user.type(screen.getByRole('textbox', { name: /^Display name/ }), 'The Cohens');
    await user.type(screen.getByRole('textbox', { name: /^First name/ }), 'Avi');
    await user.click(screen.getByRole('button', { name: 'Add another member' }));
    const second = screen.getAllByRole('textbox', { name: /^First name/ })[1];
    if (second === undefined) throw new Error('second member');
    await user.type(second, 'Shira');
    const member2 = second.closest('fieldset') as HTMLElement;
    await user.click(within(member2).getByRole('radio', { name: 'Both sides' }));
    await user.click(screen.getByRole('button', { name: 'Create household' }));
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/households`)).toBe(3);
    });
    expect(bodyOf(`POST ${BASE}/households`, 2)).toMatchObject({
      displayName: 'The Cohens',
      guests: [
        { firstName: 'Avi', side: 'BRIDE', relation: 'FRIENDS', tagIds: [T1] },
        { firstName: 'Shira', side: 'BOTH', relation: 'FRIENDS', tagIds: [T1] },
      ],
    });
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/households/0190a1b2-0000-7000-8000-0000000000h7`);
    });
  });

  it('"Clear" removes the preset', async () => {
    const user = userEvent.setup();
    setUp({ guests: [] });
    renderApp(`/weddings/${WEDDING_ID}/guests/new`);
    const preset = await screen.findByRole('region', { name: 'Add them to…' });
    await user.click(await within(preset).findByRole('checkbox', { name: 'University' }));
    expect(screen.getAllByText(isolated('Adding to: University')).length).toBeGreaterThan(0);
    await user.click(within(preset).getByRole('button', { name: 'Clear' }));
    expect(screen.queryByText(isolated('Adding to: University'))).toBeNull();
    expect(within(preset).getByRole('checkbox', { name: 'University' })).not.toBeChecked();
  });
});
