// D-119 part c: "Add several guests", a list typed by hand (rows, Enter, a pasted list, duplicate
// warnings), each row its own solo guest with the "Add them to…" preset, including a relation type
// created inline. Synthetic data only.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
import type { RelationType } from '../api/generated/model';
import { api, callsTo, json, WEDDING_ID } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const BULK = `POST ${BASE}/guests/bulk-create`;
const T1 = '0190a1b2-0000-7000-8000-0000000000t1';
const SCHOOL = '0190a1b2-0000-7000-8000-0000000000r2';

function bodyOf(key: string, index = 0): unknown {
  const call = api.fetch.mock.calls
    .map(([input, init]) => ({ url: new URL(input as string, window.location.href), init: init ?? {} }))
    .filter(({ url, init }) => `${(init.method ?? 'GET').toUpperCase()} ${url.pathname}` === key)[index];
  const body = call?.init.body;
  return typeof body === 'string' ? (JSON.parse(body) as unknown) : body;
}

const created = (count: number) => ({
  created: Array.from({ length: count }, (_, i) => ({ guestId: `0190a1b2-0000-7000-8000-00000000c${String(i).padStart(3, '0')}`, householdId: `0190a1b2-0000-7000-8000-00000000d${String(i).padStart(3, '0')}` })),
});

function setUp() {
  const types: RelationType[] = [];
  api.routes.set(`GET ${BASE}/guests`, () =>
    json({
      items: [
        {
          id: '0190a1b2-0000-7000-8000-0000000000g9',
          householdId: '0190a1b2-0000-7000-8000-0000000000h9',
          householdName: 'Ruth Cohen',
          householdMemberCount: 1,
          firstName: 'Ruth',
          lastName: 'Cohen',
          ageGroup: 'ADULT',
          side: null,
          relation: null,
          relationTypeId: null,
          relationTypeName: null,
          closeness: null,
          needsSeat: true,
          email: 'ruth@example.test',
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
        },
      ],
      page: 0,
      size: 100,
      totalItems: 1,
    }),
  );
  api.routes.set(`GET ${BASE}/tags`, () => json([{ id: T1, name: 'Bride friends', guestCount: 0, version: 1 }]));
  api.routes.set(`GET ${BASE}/relation-types`, () => json(types));
  api.routes.set(`POST ${BASE}/relation-types`, (request) => {
    const body = JSON.parse(request.init.body as string) as { name: string; category: RelationType['category'] };
    const type: RelationType = { id: SCHOOL, name: body.name, category: body.category, guestCount: 0, version: 0 };
    types.push(type);
    return json(type, 201);
  });
}

const firstNames = () => screen.getAllByRole('textbox', { name: /^First name/ });

beforeEach(() => {
  api.setCsrfCookie();
});

describe('Add several guests (D-119 part c)', () => {
  it('adds a row a person (Enter, "Add another row", a pasted list), with a relation type created inline, one guest each', async () => {
    const user = userEvent.setup();
    setUp();
    api.routes.set(BULK, () => json(created(4)));
    const { router } = renderApp(`/weddings/${WEDDING_ID}/guests`);
    await user.click(await screen.findByRole('link', { name: 'Add several guests' }));
    await screen.findByRole('heading', { level: 1, name: 'Add several guests' });
    expect(firstNames()).toHaveLength(3);

    // Enter goes to the next row; after the last row it adds one.
    await user.type(firstNames()[0] as HTMLElement, 'Dana{Enter}');
    await waitFor(() => {
      expect(firstNames()[1]).toHaveFocus();
    });
    await user.click(firstNames()[2] as HTMLElement);
    await user.keyboard('{Enter}');
    await waitFor(() => {
      expect(firstNames()).toHaveLength(4);
    });
    await waitFor(() => {
      expect(firstNames()[3]).toHaveFocus();
    });
    await user.click(screen.getByRole('button', { name: 'Add another row' }));
    expect(firstNames()).toHaveLength(5);

    // A list pasted into a first name fills that row and the next.
    await user.click(firstNames()[1] as HTMLElement);
    await user.paste('Noa Bar\nYael Katz\nRuth');
    expect(firstNames().map((input) => (input as HTMLInputElement).value)).toEqual(['Dana', 'Noa', 'Yael', 'Ruth', '']);
    expect(screen.getAllByRole('textbox', { name: /^Last name/ }).map((input) => (input as HTMLInputElement).value)).toEqual(['', 'Bar', 'Katz', '', '']);
    expect(screen.getByText('4 people to add')).toBeInTheDocument();

    // Ruth's email matches a guest: a warning only.
    const ruth = screen.getByRole('heading', { name: 'Guest 4' }).closest('li') as HTMLElement;
    await user.type(within(ruth).getByRole('textbox', { name: /^Email/ }), 'RUTH@example.test');
    expect(within(ruth).getByText(isolated('Already on your list: Ruth Cohen'))).toBeInTheDocument();

    // "Friends from school" as a new relation type, chosen at once, and a tag.
    const preset = screen.getByRole('region', { name: 'Add them to…' });
    await user.click(within(preset).getByRole('button', { name: '+ New relation' }));
    await user.type(within(preset).getByRole('textbox', { name: /^New relation/ }), 'Friends from school{Enter}');
    await waitFor(() => {
      expect(screen.getAllByText(isolated('Adding to: Friends from school')).length).toBeGreaterThan(0);
    });
    expect(callsTo(BULK)).toBe(0);
    expect(bodyOf(`POST ${BASE}/relation-types`)).toEqual({ name: 'Friends from school', category: 'OTHER' });
    await user.click(within(preset).getByRole('checkbox', { name: 'Bride friends' }));

    await user.click(screen.getByRole('button', { name: 'Add 4 guests' }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe(`/weddings/${WEDDING_ID}/guests`);
    });
    const shared = { relationTypeId: SCHOOL, tagIds: [T1] };
    expect(bodyOf(BULK)).toEqual({
      guests: [
        { firstName: 'Dana', ...shared },
        { firstName: 'Noa', lastName: 'Bar', ...shared },
        { firstName: 'Yael', lastName: 'Katz', ...shared },
        { firstName: 'Ruth', email: 'RUTH@example.test', ...shared },
      ],
    });
    expect(await screen.findByText('4 guests added.')).toBeInTheDocument();
  });

  it('checks the rows before sending and removes a row', async () => {
    const user = userEvent.setup();
    setUp();
    renderApp(`/weddings/${WEDDING_ID}/guests/add-several`);
    await screen.findByRole('heading', { level: 1, name: 'Add several guests' });
    expect(screen.getByRole('button', { name: 'Add 0 guests' })).toBeDisabled();
    const second = screen.getByRole('heading', { name: 'Guest 2' }).closest('li') as HTMLElement;
    await user.type(within(second).getByRole('textbox', { name: /^Last name/ }), 'Levi');
    await user.type(within(second).getByRole('textbox', { name: /^Email/ }), 'not-an-email');
    await user.click(screen.getByRole('button', { name: 'Add 1 guest' }));
    const summary = await screen.findByRole('heading', { name: /problem/i });
    expect(summary).toBeInTheDocument();
    expect(within(second).getByText('Enter a value.')).toBeInTheDocument();
    expect(within(second).getByText('Enter an email address like name@example.com.')).toBeInTheDocument();
    expect(callsTo(BULK)).toBe(0);

    await user.click(screen.getByRole('button', { name: 'Remove guest 2' }));
    expect(firstNames()).toHaveLength(2);
    expect(screen.getByRole('button', { name: 'Add 0 guests' })).toBeDisabled();
  });
});
