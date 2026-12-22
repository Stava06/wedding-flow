// The seating page's undo/redo history and resets (D-110; UX.md §6.10) against the mocked BFF
// (src/test/api.ts): Back and Forward with step names, the keyboard shortcuts, a conflict during
// undo, "Reset all…" with both choices and its undo, "Reset by tag…", and "Undo this session's
// changes…".
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
import type { SeatingGuest, SeatingPlan, SeatingResetResult, SeatingTable } from '../api/generated/model';
import { api, callsTo, json, problem, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const PAGE = `/weddings/${WEDDING_ID}/seating?view=list`;
const T1 = '0190a1b2-0000-7000-8000-0000000000a1';
const T2 = '0190a1b2-0000-7000-8000-0000000000a2';
const RUTH = '0190a1b2-0000-7000-8000-0000000000b1';
const DAN = '0190a1b2-0000-7000-8000-0000000000b2';
const WORK = { id: '0190a1b2-0000-7000-8000-0000000000c1', name: 'Work' };

function table(id: string, number: number, seated: string[] = []): SeatingTable {
  return {
    id,
    number,
    name: `Table ${String(number)}`,
    nameSource: 'NUMBER',
    nameGroups: [],
    coupleTable: false,
    capacity: 10,
    shape: 'ROUND',
    posX: (number - 1) * 200,
    posY: 0,
    rotation: 0,
    seatsTaken: seated.length,
    version: 3,
    assignments: seated.map((guestId) => ({ guestId, tableId: id, tableNumber: number, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null })),
  };
}

function guest(guestId: string, firstName: string, tableId: string | null, extra: Partial<SeatingGuest> = {}): SeatingGuest {
  const number = tableId === T1 ? 1 : tableId === T2 ? 2 : null;
  return { guestId, firstName, lastName: 'Levi', householdId: `h-${guestId}`, householdName: 'The Levis', ageGroup: 'ADULT', needsSeat: true, rsvpStatus: 'ATTENDING', tableId, tableNumber: number, tags: [], broughtByGuestId: null, broughtByName: null, side: null, relation: null, relationType: null, ...extra };
}

/** Ruth and Dan, seated where `seats` says. Dan has the tag "Work". */
function plan(seats: { ruth: string | null; dan: string | null }, tables = true): SeatingPlan {
  const at = (id: string) => [seats.ruth === id ? RUTH : null, seats.dan === id ? DAN : null].filter((value): value is string => value !== null);
  return {
    planId: 'p',
    defaultTableCapacity: 10,
    maxTables: null,
    planVersion: 1,
    tables: tables ? [table(T1, 1, at(T1)), table(T2, 2, at(T2))] : [],
    guests: [guest(RUTH, 'Ruth', seats.ruth), guest(DAN, 'Dan', seats.dan, { tags: [WORK] })],
    venueItems: [],
  };
}

const bodyOf = (init: RequestInit) => JSON.parse(typeof init.body === 'string' ? init.body : '{}') as Record<string, unknown>;
const assignment = (guestId: string, tableId: string) => json({ guestId, tableId, tableNumber: 1, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }, 201);
/** The URLs (with query) the page fetched with this method. */
const urls = (method: string) =>
  api.fetch.mock.calls.filter(([, init]) => (init?.method ?? 'GET').toUpperCase() === method).map(([input]) => (input instanceof Request ? input.url : input instanceof URL ? input.href : input));

let current: SeatingPlan;

beforeEach(() => {
  api.setCsrfCookie();
  current = plan({ ruth: null, dan: T1 });
  api.routes.set(`GET ${BASE}/seating`, () => json(current));
  api.routes.set(`GET ${BASE}/seating/attention`, () => json([]));
});

async function seatRuthAtTable2(user: ReturnType<typeof userEvent.setup>) {
  api.routes.set(`POST ${BASE}/seating/assignments`, () => {
    current = plan({ ruth: T2, dan: T1 });
    return assignment(RUTH, T2);
  });
  await user.click(await screen.findByRole('button', { name: isolated('Ruth Levi') }));
  const menu = await screen.findByRole('menu', { name: isolated('Seat Ruth Levi at…') });
  await user.click(within(menu).getByRole('menuitem', { name: /Table 2/ }));
  await screen.findByRole('button', { name: isolated('Back (undo: seat Ruth Levi at Table 2)') });
}

describe('Back and Forward (D-110)', () => {
  it('names the step, undoes a seat with a conditional unassign, and redoes it', async () => {
    const user = userEvent.setup();
    renderApp(PAGE);
    const toolbar = await screen.findByRole('toolbar', { name: 'Undo, redo and resets' });
    expect(within(toolbar).getByRole('button', { name: 'Back (nothing to undo)' })).toBeDisabled();
    expect(within(toolbar).getByRole('button', { name: 'Forward (nothing to redo)' })).toBeDisabled();

    await seatRuthAtTable2(user);
    api.routes.set(`DELETE ${BASE}/seating/assignments/${RUTH}`, () => {
      current = plan({ ruth: null, dan: T1 });
      return new Response(null, { status: 204 });
    });
    await user.click(screen.getByRole('button', { name: isolated('Back (undo: seat Ruth Levi at Table 2)') }));
    await waitFor(() => {
      expect(urls('DELETE')).toContain(`${BASE}/seating/assignments/${RUTH}?fromTableId=${T2}`);
    });
    await waitFor(() => {
      expect(screen.getByText(isolated('Undone: seat Ruth Levi at Table 2.'))).toBeInTheDocument();
    });

    await user.click(await screen.findByRole('button', { name: isolated('Forward (redo: seat Ruth Levi at Table 2)') }));
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/seating/assignments`)).toBe(2);
    });
    expect(await screen.findByRole('button', { name: isolated('Back (undo: seat Ruth Levi at Table 2)') })).toBeEnabled();
  });

  it('undoes with Ctrl+Z and redoes with Ctrl+Shift+Z and Ctrl+Y, but not inside a text field', async () => {
    const user = userEvent.setup();
    renderApp(PAGE);
    await seatRuthAtTable2(user);
    api.routes.set(`DELETE ${BASE}/seating/assignments/${RUTH}`, () => {
      current = plan({ ruth: null, dan: T1 });
      return new Response(null, { status: 204 });
    });
    // The unseated panel's search field keeps the browser's own undo.
    const search = document.getElementById('seating-search') ?? screen.getAllByRole('textbox')[0];
    if (search === undefined) throw new Error('no search field');
    await user.click(search);
    await user.keyboard('{Control>}z{/Control}');
    expect(callsTo(`DELETE ${BASE}/seating/assignments/${RUTH}`)).toBe(0);

    search.blur();
    await user.keyboard('{Control>}z{/Control}');
    await waitFor(() => {
      expect(callsTo(`DELETE ${BASE}/seating/assignments/${RUTH}`)).toBe(1);
    });
    await screen.findByRole('button', { name: isolated('Forward (redo: seat Ruth Levi at Table 2)') });
    await user.keyboard('{Control>}{Shift>}z{/Shift}{/Control}');
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/seating/assignments`)).toBe(2);
    });
    await user.keyboard('{Control>}z{/Control}');
    await screen.findByRole('button', { name: isolated('Forward (redo: seat Ruth Levi at Table 2)') });
    await user.keyboard('{Control>}y{/Control}');
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/seating/assignments`)).toBe(3);
    });
  });

  it('explains a conflict during undo, drops the step and reloads the plan', async () => {
    const user = userEvent.setup();
    renderApp(PAGE);
    await seatRuthAtTable2(user);
    // The partner moved Ruth to Table 1 meanwhile.
    api.routes.set(`DELETE ${BASE}/seating/assignments/${RUTH}`, () => {
      current = plan({ ruth: T1, dan: T1 });
      return problem(409, 'SEAT_CHANGED', { guestId: RUTH });
    });
    const polls = callsTo(`GET ${BASE}/seating`);
    await user.click(screen.getByRole('button', { name: isolated('Back (undo: seat Ruth Levi at Table 2)') }));
    const message = await screen.findByText(isolated('Couldn\'t undo “seat Ruth Levi at Table 2”: someone else changed the same table or guest meanwhile. That step was removed from the history and the plan was reloaded.'));
    expect(message.closest('[role="alert"]')).not.toBeNull();
    expect(screen.getByRole('button', { name: 'Back (nothing to undo)' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Forward (nothing to redo)' })).toBeDisabled();
    await waitFor(() => {
      expect(callsTo(`GET ${BASE}/seating`)).toBeGreaterThan(polls);
    });
  });
});

describe('the Reset menu (D-110)', () => {
  it('"Reset all…" states the counts for both choices, deletes the tables and undoes it with a restore', async () => {
    const user = userEvent.setup();
    current = plan({ ruth: T2, dan: T1 });
    const result: SeatingResetResult = {
      guestsUnseated: 2,
      tablesDeleted: 2,
      unseated: [{ guestId: DAN, tableId: T1 }, { guestId: RUTH, tableId: T2 }],
      deletedTables: [T1, T2].map((id, index) => ({ id, number: index + 1, name: null, capacity: 10, shape: 'ROUND' as const, posX: index * 200, posY: 0, rotation: 0, coupleTable: false, groupTagId: null, groupIndex: null })),
    };
    let resetBody: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/reset`, ({ init }) => {
      resetBody = bodyOf(init);
      current = plan({ ruth: null, dan: null }, false);
      return json(result);
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Reset…' }));
    await user.click(await screen.findByRole('menuitem', { name: 'Reset all…' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Reset all seating' });
    expect(dialog).toHaveTextContent('2 guests become unseated. Tables, names, numbers and map positions stay.');
    await user.click(within(dialog).getByRole('radio', { name: 'Unseat everyone and delete all tables' }));
    expect(dialog).toHaveTextContent('2 guests become unseated and 2 tables are deleted.');
    expect(dialog).toHaveTextContent('Venue items (dance floor, stage, bar, entrance) always stay.');
    await user.click(within(dialog).getByRole('button', { name: 'Reset' }));
    await waitFor(() => {
      expect(resetBody).toEqual({ deleteTables: true });
    });
    await waitFor(() => {
      expect(screen.getAllByText('2 guests unseated, 2 tables deleted.').length).toBeGreaterThan(0);
    });

    let restoreBody: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/restore`, ({ init }) => {
      restoreBody = bodyOf(init);
      current = plan({ ruth: T2, dan: T1 });
      return json({ tables: current.tables, tableIds: [{ ref: T1, id: T1 }, { ref: T2, id: T2 }], seatedGuestIds: [DAN, RUTH], skipped: [], renumbered: [], coupleTableDropped: false });
    });
    await user.click(await screen.findByRole('button', { name: 'Back (undo: unseat everyone and delete all tables)' }));
    await waitFor(() => {
      expect(restoreBody).toEqual({ tables: result.deletedTables, assignments: result.unseated });
    });
    await waitFor(() => {
      expect(screen.getByText('Undone: unseat everyone and delete all tables.')).toBeInTheDocument();
    });
  });

  it('"Reset by tag…" lists the tags of seated guests with the count and unseats only them', async () => {
    const user = userEvent.setup();
    current = plan({ ruth: T2, dan: T1 });
    let body: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/reset-by-tag`, ({ init }) => {
      body = bodyOf(init);
      current = plan({ ruth: T2, dan: null });
      return json({ guestsUnseated: 1, tablesDeleted: 0, unseated: [{ guestId: DAN, tableId: T1 }], deletedTables: [] });
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Reset…' }));
    await user.click(await screen.findByRole('menuitem', { name: 'Reset by tag…' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Reset by tag' });
    expect(within(dialog).getByRole('radio', { name: 'Work' })).toBeChecked();
    expect(dialog).toHaveTextContent('1 seated guest has this tag and becomes unseated.');
    expect(dialog).toHaveTextContent('Their tables stay, even if one ends up empty.');
    await user.click(within(dialog).getByRole('button', { name: 'Reset' }));
    await waitFor(() => {
      expect(body).toEqual({ tagId: WORK.id });
    });
    await waitFor(() => {
      expect(screen.getAllByText(isolated('1 guest tagged Work unseated.')).length).toBeGreaterThan(0);
    });
    expect(await screen.findByRole('button', { name: isolated('Back (undo: unseat the guests tagged Work)') })).toBeEnabled();
  });

  it('"Undo this session\'s changes…" is disabled with no history, then undoes every step newest first', async () => {
    const user = userEvent.setup();
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Reset…' }));
    expect(await screen.findByRole('menuitem', { name: 'Undo this session\'s changes…' })).toHaveAttribute('aria-disabled', 'true');
    await user.keyboard('{Escape}');

    await seatRuthAtTable2(user);
    api.routes.set(`PUT ${BASE}/seating/assignments/${DAN}`, () => {
      current = plan({ ruth: T2, dan: T2 });
      return assignment(DAN, T2);
    });
    await user.click(screen.getByRole('button', { name: isolated('Dan Levi') }));
    const menu = await screen.findByRole('menu');
    await user.click(within(menu).getByRole('menuitem', { name: /Table 2/ }));
    await screen.findByRole('button', { name: isolated('Back (undo: move Dan Levi to Table 2)') });

    const order: string[] = [];
    api.routes.set(`PUT ${BASE}/seating/assignments/${DAN}`, ({ init }) => {
      order.push(`move Dan to ${String(bodyOf(init).tableId)}`);
      current = plan({ ruth: T2, dan: T1 });
      return assignment(DAN, T1);
    });
    api.routes.set(`DELETE ${BASE}/seating/assignments/${RUTH}`, () => {
      order.push('unseat Ruth');
      current = plan({ ruth: null, dan: T1 });
      return new Response(null, { status: 204 });
    });
    await user.click(screen.getByRole('button', { name: 'Reset…' }));
    await user.click(await screen.findByRole('menuitem', { name: 'Undo this session\'s changes…' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Undo this session\'s changes' });
    expect(dialog).toHaveTextContent('This undoes the 2 changes you made since you opened this page, newest first.');
    await user.click(within(dialog).getByRole('button', { name: 'Undo 2 changes' }));
    await waitFor(() => {
      expect(order).toEqual([`move Dan to ${T1}`, 'unseat Ruth']);
    });
    await waitFor(() => {
      expect(screen.getAllByText('2 changes undone.').length).toBeGreaterThan(0);
    });
  });
});

describe('an infant sits with their family (D-111)', () => {
  const NOA = '0190a1b2-0000-7000-8000-0000000000b3';
  /** Dan and his baby Noa share a household; both sit where `at` says. */
  const family = (at: string | null): SeatingPlan => {
    const base = plan({ ruth: null, dan: at });
    const noa = guest(NOA, 'Noa', at, { householdId: `h-${DAN}`, ageGroup: 'INFANT', needsSeat: false });
    return {
      ...base,
      guests: [...base.guests, noa],
      tables: base.tables.map((t) => (t.id === at ? { ...t, assignments: [...t.assignments, { ...t.assignments[0], guestId: NOA, takesSeat: false }] } : t)),
    } as SeatingPlan;
  };

  async function unseatDan(user: ReturnType<typeof userEvent.setup>) {
    api.routes.set(`DELETE ${BASE}/seating/assignments/${DAN}`, () => {
      current = family(null);
      return new Response(null, { status: 204 });
    });
    await user.click(await screen.findByRole('button', { name: isolated('Dan Levi') }));
    await user.click(within(await screen.findByRole('menu')).getByRole('menuitem', { name: 'Unseat' }));
    await screen.findByRole('button', { name: isolated('Back (undo: unseat Dan Levi)') });
  }

  it('undoing an unseat seats the parent back first, then the infant who left with them', async () => {
    current = family(T1);
    const user = userEvent.setup();
    renderApp(PAGE);
    await unseatDan(user);
    const order: string[] = [];
    api.routes.set(`POST ${BASE}/seating/assignments`, ({ init }) => {
      const { guestId, tableId } = bodyOf(init) as { guestId: string; tableId: string };
      order.push(guestId === DAN ? 'Dan' : 'Noa');
      return assignment(guestId, tableId);
    });
    await user.click(screen.getByRole('button', { name: isolated('Back (undo: unseat Dan Levi)') }));
    await waitFor(() => {
      expect(order).toEqual(['Dan', 'Noa']);
    });
  });

  it('explains an undo refused because the baby would sit without their family', async () => {
    current = family(T1);
    const user = userEvent.setup();
    renderApp(PAGE);
    await unseatDan(user);
    api.routes.set(`POST ${BASE}/seating/assignments`, () => problem(409, 'INFANT_WITHOUT_FAMILY', { guestId: NOA, householdId: `h-${DAN}`, tableId: T1 }));
    await user.click(screen.getByRole('button', { name: isolated('Back (undo: unseat Dan Levi)') }));
    const message = await screen.findByText(
      isolated('Couldn\'t undo “unseat Dan Levi”: a baby sits only at a table where someone from their household sits, and nobody from the household is there now. That step was removed from the history and the plan was reloaded.'),
    );
    expect(message.closest('[role="alert"]')).not.toBeNull();
    expect(screen.getByRole('button', { name: 'Back (nothing to undo)' })).toBeDisabled();
  });
});

describe('read-only seating', () => {
  it('has no history toolbar for a viewer', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    renderApp(PAGE);
    await screen.findByRole('heading', { name: /Tables/ });
    expect(screen.queryByRole('toolbar', { name: 'Undo, redo and resets' })).toBeNull();
  });
});
