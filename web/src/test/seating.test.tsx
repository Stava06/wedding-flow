// Slice 7.8 seating screen against the mocked BFF (src/test/api.ts): the keyboard "Seat at…" menu,
// a 409 shown inline with a refetch, SEAT-8 on the capacity field, and the VIEWER's read-only plan.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
import type { SeatingPlan } from '../api/generated/model';
import { api, callsTo, json, problem, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const PAGE = `/weddings/${WEDDING_ID}/seating`;
const T2 = '0190a1b2-0000-7000-8000-0000000000t2';
const RUTH = '0190a1b2-0000-7000-8000-0000000000g1';

function plan(seated: boolean, seatsTaken = seated ? 1 : 0): SeatingPlan {
  return {
    planId: 'p',
    tables: [
      {
        id: T2,
        name: 'Table 2',
        capacity: 2,
        shape: 'ROUND',
        posX: 0,
        posY: 0,
        seatsTaken,
        version: 4,
        assignments: seated ? [{ guestId: RUTH, tableId: T2, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }] : [],
      },
    ],
    guests: [
      {
        guestId: RUTH,
        firstName: 'Ruth',
        lastName: 'Levi',
        householdId: 'h1',
        householdName: 'The Levi family',
        ageGroup: 'ADULT',
        needsSeat: true,
        rsvpStatus: 'ATTENDING',
        tableId: seated ? T2 : null,
        tags: [],
      },
    ],
  };
}

let current: SeatingPlan;

beforeEach(() => {
  api.setCsrfCookie();
  current = plan(false);
  api.routes.set(`GET ${BASE}/seating`, () => json(current));
  api.routes.set(`GET ${BASE}/seating/attention`, () => json([]));
});

describe('seating /seating (UX.md §6.10)', () => {
  it('seats a guest from the keyboard menu and announces it', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/seating/assignments`, () => {
      current = plan(true);
      return json({ guestId: RUTH, tableId: T2, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }, 201);
    });
    renderApp(PAGE);
    const chip = await screen.findByRole('button', { name: isolated('Ruth Levi') });
    expect(screen.getByText('0 of 1 attending guests seated · 0 / 2 seats')).toBeInTheDocument();
    chip.focus();
    await user.keyboard('{Enter}');
    const menu = await screen.findByRole('menu', { name: isolated('Seat Ruth Levi at…') });
    await user.click(within(menu).getByRole('menuitem', { name: isolated('Table 2 · 2 of 2 free') }));
    const table = await screen.findByRole('region', { name: isolated('Table 2') });
    await waitFor(() => {
      expect(within(table).getByRole('button', { name: isolated('Ruth Levi') })).toBeInTheDocument();
    });
    expect(callsTo(`POST ${BASE}/seating/assignments`)).toBe(1);
    await waitFor(() => {
      expect(screen.getByText(isolated('Ruth Levi seated at Table 2. 1 of 2 seats taken.'))).toBeInTheDocument();
    });
  });

  it('shows a capacity rejection inline, snaps back and refetches the plan', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/seating/assignments`, () => {
      current = { ...plan(false, 2) };
      return problem(409, 'CAPACITY_EXCEEDED', { tableId: T2, capacity: 2, seatsTaken: 2 });
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Ruth Levi') }));
    await user.click(await screen.findByRole('menuitem', { name: isolated('Table 2 · 2 of 2 free') }));
    const alert = await screen.findByText(isolated('Table 2 is full (2 of 2). Ruth Levi was not seated.'));
    expect(alert.closest('[role="alert"]')).not.toBeNull();
    await waitFor(() => {
      expect(screen.getByRole('region', { name: isolated('Table 2') })).toHaveTextContent('Full');
    });
    expect(screen.getByRole('heading', { name: 'Unseated (1)' })).toBeInTheDocument();
    expect(callsTo(`GET ${BASE}/seating`)).toBeGreaterThanOrEqual(2);
  });

  it('maps capacity-below-assigned to the capacity field (SEAT-8)', async () => {
    const user = userEvent.setup();
    current = plan(true);
    api.routes.set(`PATCH ${BASE}/seating/tables/${T2}`, () => problem(409, 'CAPACITY_BELOW_ASSIGNED', { tableId: T2, seatsTaken: 1 }));
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for Table 2') }));
    await user.click(await screen.findByRole('menuitem', { name: 'Edit table…' }));
    const dialog = await screen.findByRole('dialog', { name: isolated('Edit Table 2') });
    const seats = within(dialog).getByRole('spinbutton', { name: /^Seats/ });
    await user.clear(seats);
    await user.type(seats, '0');
    await user.click(within(dialog).getByRole('button', { name: 'Save table' }));
    expect(await within(dialog).findByText('Enter a whole number from 1 to 30.')).toBeInTheDocument();
    expect(callsTo(`PATCH ${BASE}/seating/tables/${T2}`)).toBe(0);
    // Valid client-side; the server still refuses (a guest was seated meanwhile, as far as this test goes).
    await user.clear(seats);
    await user.type(seats, '1');
    await user.click(within(dialog).getByRole('button', { name: 'Save table' }));
    expect(await within(dialog).findByText('1 guest is seated here. Move some first or keep the seats at 1 or more.')).toBeInTheDocument();
    const body = JSON.parse(api.fetch.mock.calls.at(-1)?.[1]?.body as string) as unknown;
    expect(body).toEqual({ version: 4, capacity: 1 });
  });

  it('is read-only for a VIEWER', async () => {
    current = plan(true);
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    renderApp(PAGE);
    const table = await screen.findByRole('region', { name: isolated('Table 2') });
    expect(within(table).getByText(isolated('Ruth Levi'))).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: isolated('Ruth Levi') })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Add table' })).toBeNull();
    expect(screen.queryByRole('button', { name: isolated('Actions for Table 2') })).toBeNull();
  });
});
