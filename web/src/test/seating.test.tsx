// Slice 7.8 seating screen against the mocked BFF (src/test/api.ts): the keyboard "Seat at…" menu,
// a 409 shown inline with a refetch, SEAT-8 on the capacity field, the VIEWER's read-only plan, and
// the follow-ups: polling pauses released on unmount, needs attention, the canvas and list views,
// and the announcement of a change by someone else.
import type { QueryClient } from '@tanstack/react-query';
import { act, renderHook, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getGetSeatingPlanQueryKey } from '../api/generated/endpoints/seating/seating';
import type { AttentionItem, SeatingGuest, SeatingPlan } from '../api/generated/model';
import { SEATING_POLL_MS } from '../api/seating';
import { usePauseTokens, type ReleasePause } from '../pages/seating/seatingContext';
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
    defaultTableCapacity: 10,
    maxTables: null,
    planVersion: 0,
    venueItems: [],
    tables: [
      {
        id: T2,
        number: 2,
        name: 'Table 2',
        nameSource: 'NUMBER',
        nameGroups: [],
        coupleTable: false,
        capacity: 2,
        shape: 'ROUND',
        posX: 0,
        posY: 0,
        rotation: 0,
        seatsTaken,
        version: 4,
        assignments: seated ? [{ guestId: RUTH, tableId: T2, tableNumber: 2, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }] : [],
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
        tableNumber: seated ? 2 : null,
        tags: [],
        broughtByGuestId: null,
        broughtByName: null,
        side: null,
        relation: null,
        relationType: null,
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
      return json({ guestId: RUTH, tableId: T2, tableNumber: 2, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }, 201);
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

// ---- Follow-ups (UX.md §6.10, §4) -------------------------------------------------------------

const T4 = '0190a1b2-0000-7000-8000-0000000000t4';
const DAN = '0190a1b2-0000-7000-8000-0000000000g2';

function guest(guestId: string, firstName: string, lastName: string, householdId: string, householdName: string, extra: Partial<SeatingGuest> = {}): SeatingGuest {
  return { guestId, firstName, lastName, householdId, householdName, ageGroup: 'ADULT', needsSeat: true, rsvpStatus: 'ATTENDING', tableId: null, tableNumber: null, tags: [], broughtByGuestId: null, broughtByName: null, side: null, relation: null, relationType: null, ...extra };
}

/** Table 2 (posX 0) and Table 4 (posX 200), with `guests`; a guest with a `tableId` is seated there. */
function twoTables(guests: SeatingGuest[], attention: readonly string[] = []): SeatingPlan {
  const table = (id: string, name: string, posX: number) => {
    const seated = guests.filter((candidate) => candidate.tableId === id);
    return {
      id,
      number: id === T2 ? 2 : 4,
      name,
      nameSource: 'NUMBER' as const,
      nameGroups: [],
      coupleTable: false,
      capacity: 10,
      shape: 'ROUND' as const,
      posX,
      posY: 0,
      rotation: 0,
      seatsTaken: seated.length,
      version: 1,
      assignments: seated.map((candidate) => ({
        guestId: candidate.guestId,
        tableId: id,
        tableNumber: id === T2 ? 2 : 4,
        takesSeat: true,
        needsAttention: attention.includes(candidate.guestId),
        attentionReason: attention.includes(candidate.guestId) ? 'DECLINED' : null,
        attentionSince: attention.includes(candidate.guestId) ? '2027-06-05T09:00:00Z' : null,
      })),
    };
  };
  return { planId: 'p', defaultTableCapacity: 10, maxTables: null, planVersion: 0, venueItems: [], tables: [table(T2, 'Table 2', 0), table(T4, 'Table 4', 200)], guests };
}

function pollInterval(queryClient: QueryClient) {
  return queryClient.getQueryCache().find({ queryKey: getGetSeatingPlanQueryKey(WEDDING_ID) })?.observers[0]?.options.refetchInterval;
}

const statusRegion = () => document.querySelector('[role="status"][aria-live="polite"]');

describe('seating follow-ups', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('counts polling pauses per token, so one release never ends another pause', () => {
    const { result } = renderHook(() => usePauseTokens());
    let first: ReleasePause = () => undefined;
    let second: ReleasePause = () => undefined;
    act(() => {
      first = result.current.pause();
      second = result.current.pause();
    });
    expect(result.current.paused).toBe(true);
    act(() => {
      first();
      first();
    });
    expect(result.current.paused).toBe(true);
    act(() => {
      second();
    });
    expect(result.current.paused).toBe(false);
  });

  it('resumes polling when a guest chip unmounts with its menu open', async () => {
    const user = userEvent.setup();
    const { queryClient } = renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Ruth Levi') }));
    await screen.findByRole('menu', { name: isolated('Seat Ruth Levi at…') });
    expect(pollInterval(queryClient)).toBe(false);
    // Someone else seats Ruth: her unseated chip (with the open menu) unmounts.
    current = plan(true);
    await act(() => queryClient.refetchQueries({ queryKey: getGetSeatingPlanQueryKey(WEDDING_ID) }));
    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'Unseated (0)' })).toBeInTheDocument();
    });
    expect(pollInterval(queryClient)).toBe(SEATING_POLL_MS);
  });

  it('seats the right household when two households share a name', async () => {
    const user = userEvent.setup();
    current = twoTables([
      guest('a1', 'Ruth', 'Cohen', 'ha', 'The Cohen family'),
      guest('a2', 'Avi', 'Cohen', 'ha', 'The Cohen family'),
      guest('b1', 'Tamar', 'Cohen', 'hb', 'The Cohen family'),
      guest('b2', 'Moshe', 'Cohen', 'hb', 'The Cohen family'),
    ]);
    const seated: string[] = [];
api.routes.set(`POST ${BASE}/seating/households/hb/seat`, ({ init }) => {
      const body = JSON.parse(init.body as string) as { tableId: string; guests: { guestId: string; fromTableId: string | null }[] };
      seated.push(...body.guests.map((g) => g.guestId));
      return json({ tableId: body.tableId, moved: body.guests, skippedNotAttending: 0, skippedInfantsWithoutFamily: 0 });
    });
    const { queryClient } = renderApp(PAGE);
    const triggers = await screen.findAllByRole('button', { name: isolated('Actions for The Cohen family') });
    expect(triggers).toHaveLength(2);
    const second = triggers[1];
    if (second === undefined) throw new Error('no second household');
    await user.click(second);
    expect(pollInterval(queryClient)).toBe(false);
    await user.click(await screen.findByRole('menuitem', { name: isolated('Table 4 · 10 of 10 free') }));
    await waitFor(() => {
      expect(seated).toHaveLength(2);
    });
    // Households keep their server order when names tie: the second is household hb.
    expect(seated.sort()).toEqual(['b1', 'b2']);
    await waitFor(() => {
      expect(pollInterval(queryClient)).toBe(SEATING_POLL_MS);
    });
  });

  it('shows household members waiting for an RSVP greyed, and seats only the attending ones (D-100)', async () => {
    const user = userEvent.setup();
    current = twoTables([
      guest('a1', 'Ruth', 'Cohen', 'ha', 'The Cohen family'),
      guest('a2', 'Avi', 'Cohen', 'ha', 'The Cohen family'),
      guest('a3', 'Noa', 'Cohen', 'ha', 'The Cohen family', { rsvpStatus: 'NO_ANSWER' }),
      guest('b1', 'Tamar', 'Levi', 'hb', 'The Levi family', { tableId: T2, tableNumber: 2 }),
      guest('b2', 'Moshe', 'Levi', 'hb', 'The Levi family', { rsvpStatus: 'NO_ANSWER' }),
    ]);
    const seated: string[] = [];
api.routes.set(`POST ${BASE}/seating/households/ha/seat`, ({ init }) => {
      const body = JSON.parse(init.body as string) as { tableId: string; guests: { guestId: string; fromTableId: string | null }[] };
      seated.push(...body.guests.map((g) => g.guestId));
      return json({ tableId: body.tableId, moved: body.guests, skippedNotAttending: 0, skippedInfantsWithoutFamily: 0 });
    });
    renderApp(PAGE);
    const panel = await screen.findByRole('region', { name: /^Unseated/ });
    // Only attending guests count as unseated; the waiting ones are listed with their household.
    expect(within(panel).getByRole('heading', { name: 'Unseated (2)' })).toBeInTheDocument();
    const cohens = within(panel).getByRole('list', { name: isolated('Unseated in The Cohen family') });
    expect(within(cohens).getByText(isolated('Noa Cohen'))).toBeInTheDocument();
    expect(cohens).toHaveTextContent(isolated('Noa Cohen · Waiting for RSVP'));
    expect(within(cohens).queryByRole('button', { name: isolated('Noa Cohen') })).toBeNull();
    // A household whose attending members are all seated still shows who is waiting, with no seat actions.
    const levis = within(panel).getByRole('list', { name: isolated('Unseated in The Levi family') });
    expect(levis).toHaveTextContent(isolated('Moshe Levi · Waiting for RSVP'));
    expect(within(panel).queryByRole('button', { name: isolated('Actions for The Levi family') })).toBeNull();
    expect(within(panel).queryByRole('checkbox', { name: isolated('Select The Levi family') })).toBeNull();

    // A search counts the guests to seat, like the heading: the waiting Noa is listed, not counted.
    const search = within(panel).getByRole('textbox', { name: 'Search guests' });
    await user.type(search, 'Cohen');
    expect(await within(panel).findByText('2 guests match')).toBeInTheDocument();
    await user.clear(search);

    // The card's header counts who can be seated and who is waiting.
    expect(within(panel).getByText('2 guests · 1 waiting')).toBeInTheDocument();
    await user.click(within(panel).getByRole('button', { name: isolated('Actions for The Cohen family') }));
    expect(await screen.findByText(isolated('Seat The Cohen family (2 guests; 1 waiting for RSVP) at…'))).toBeInTheDocument();
    await user.click(await screen.findByRole('menuitem', { name: isolated('Table 4 · 10 of 10 free') }));
    await waitFor(() => {
      expect(seated).toHaveLength(2);
    });
    expect(seated.sort()).toEqual(['a1', 'a2']);
  });

  it('lists guests whose family is seated first, under "Waiting for a seat", with the family\'s table (D-124)', async () => {
    current = twoTables([
      guest('a1', 'Ruth', 'Cohen', 'ha', 'The Cohen family', { tableId: T4, tableNumber: 4 }),
      guest('a2', 'Avi', 'Cohen', 'ha', 'The Cohen family'),
      guest('b1', 'Tamar', 'Levi', 'hb', 'The Levi family'),
      // Only an infant of the Mizrahis is seated: no family to join, so not waiting (D-111).
      guest('c1', 'Baby', 'Mizrahi', 'hc', 'The Mizrahi family', { ageGroup: 'INFANT', needsSeat: false, tableId: T2, tableNumber: 2 }),
      guest('c2', 'Gil', 'Mizrahi', 'hc', 'The Mizrahi family'),
    ]);
    renderApp(PAGE);
    const panel = await screen.findByRole('region', { name: /^Unseated/ });
    expect(within(panel).getByRole('heading', { name: 'Unseated (3)' })).toBeInTheDocument();
    const late = within(panel).getByRole('region', { name: 'Waiting for a seat (1)' });
    expect(late).toHaveTextContent('Their family already has seats');
    const cohens = within(late).getByRole('list', { name: isolated('Unseated in The Cohen family') });
    expect(within(cohens).getByRole('button', { name: isolated('Avi Cohen') })).toBeInTheDocument();
    expect(late).toHaveTextContent(isolated('Family at Table 4'));
    // The others stay in the main list, after the waiting group.
    const rest = within(panel).getByRole('list', { name: 'Unseated guests by invitation' });
    expect(within(rest).getByRole('list', { name: isolated('Unseated in The Levi family') })).toBeInTheDocument();
    expect(within(rest).getByRole('list', { name: isolated('Unseated in The Mizrahi family') })).toBeInTheDocument();
    expect(within(rest).queryByRole('list', { name: isolated('Unseated in The Cohen family') })).toBeNull();
    expect(late.compareDocumentPosition(rest) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(within(panel).queryByText(isolated('Family at Table 2'))).toBeNull();
  });

  it('shows no "Waiting for a seat" group when nobody\'s family is seated (D-124)', async () => {
    current = twoTables([guest('a1', 'Ruth', 'Cohen', 'ha', 'The Cohen family'), guest('a2', 'Avi', 'Cohen', 'ha', 'The Cohen family')]);
    renderApp(PAGE);
    const panel = await screen.findByRole('region', { name: /^Unseated/ });
    expect(within(panel).getByRole('heading', { name: 'Unseated (2)' })).toBeInTheDocument();
    expect(within(panel).queryByRole('region', { name: /Waiting for a seat/ })).toBeNull();
  });

  it('lists a solo guest as just the person, without a group heading or "Seat together" (D-112)', async () => {
    const user = userEvent.setup();
    current = twoTables([guest('s1', 'Dana', 'Levi', 'hs', 'Dana Levi'), guest('a1', 'Ruth', 'Cohen', 'ha', 'The Cohen family'), guest('a2', 'Avi', 'Cohen', 'ha', 'The Cohen family')]);
    renderApp(PAGE);
    const panel = await screen.findByRole('region', { name: /^Unseated/ });
    await within(panel).findByRole('heading', { name: isolated('The Cohen family') });
    expect(within(panel).queryByRole('heading', { name: isolated('Dana Levi') })).toBeNull();
    expect(within(panel).queryByRole('list', { name: isolated('Unseated in Dana Levi') })).toBeNull();
    // The person's own row, and the actions menu with "New table…" but no "Seat … at…" section.
    expect(within(panel).getAllByRole('button', { name: isolated('Dana Levi') })).toHaveLength(2);
    await user.click(within(panel).getByRole('button', { name: isolated('Actions for Dana Levi') }));
    const menu = await screen.findByRole('menu', { name: isolated('Actions for Dana Levi') });
    expect(within(menu).getAllByRole('menuitem').map((item) => item.textContent)).toEqual(['New table…']);
    expect(within(menu).queryByText(/^Seat /)).toBeNull();
  });

  it('does not list a declined guest as unseated after "Unseat" in needs attention', async () => {
    const user = userEvent.setup();
    current = twoTables([guest(DAN, 'Dan', 'Levi', 'h1', 'The Levi family', { rsvpStatus: 'DECLINED', tableId: T2 })], [DAN]);
    const flag: AttentionItem = { guestId: DAN, guestName: { firstName: 'Dan', lastName: 'Levi' }, reason: 'DECLINED', since: '2027-06-05T09:00:00Z', tableId: T2, tableName: 'Table 2', tableNumber: 2, tableNameSource: 'NUMBER', tableNameGroups: [] };
    api.routes.set(`GET ${BASE}/seating/attention`, () => json([flag]));
    // The unassign stays pending: the optimistic plan (Dan without a table) is what's on screen.
    api.routes.set(`DELETE ${BASE}/seating/assignments/${DAN}`, () => new Promise<Response>(() => undefined));
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Unseat Dan Levi') }));
    await waitFor(() => {
      expect(screen.getByRole('region', { name: isolated('Table 2') })).toHaveTextContent('0 / 10');
    });
    expect(screen.getByRole('heading', { name: 'Unseated (0)' })).toBeInTheDocument();
    expect(within(screen.getByRole('region', { name: /^Unseated/ })).queryByText(isolated('Dan Levi'))).toBeNull();
  });

  it('shows a kept needs-attention line again when the guest declines again', async () => {
    const user = userEvent.setup();
    const ruth = guest(RUTH, 'Ruth', 'Levi', 'h1', 'The Levi family');
    current = twoTables([ruth, guest(DAN, 'Dan', 'Levi', 'h1', 'The Levi family', { rsvpStatus: 'DECLINED', tableId: T2 })], [DAN]);
    let flag: AttentionItem = { guestId: DAN, guestName: { firstName: 'Dan', lastName: 'Levi' }, reason: 'DECLINED', since: '2027-06-05T09:00:00Z', tableId: T2, tableName: 'Table 2', tableNumber: 2, tableNameSource: 'NUMBER', tableNameGroups: [] };
    api.routes.set(`GET ${BASE}/seating/attention`, () => json([flag]));
    api.routes.set(`POST ${BASE}/seating/assignments`, () => json({ guestId: RUTH, tableId: T4, tableNumber: 4, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }, 201));
    const { queryClient } = renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Keep Dan Levi seated for now') }));
    expect(screen.queryByRole('region', { name: /Needs attention/ })).toBeNull();
    // The same flag after a refetch stays hidden.
    await act(() => queryClient.refetchQueries());
    expect(screen.queryByRole('region', { name: /Needs attention/ })).toBeNull();
    // Dan said yes, then declined again: a new flag.
    flag = { ...flag, since: '2027-06-08T09:00:00Z' };
    await act(() => queryClient.refetchQueries());
    const section = await screen.findByRole('region', { name: /Needs attention/ });
    expect(section).toHaveTextContent(isolated('Dan Levi declined on Jun 8, 2027 but is still seated at Table 2.'));
  });

  it('shows an infant seated without family and moves it to its family\'s table (D-111)', async () => {
    const user = userEvent.setup();
    const ruth = guest(RUTH, 'Ruth', 'Levi', 'h1', 'The Levi family', { tableId: T4 });
    const baby = guest(DAN, 'Noa', 'Levi', 'h1', 'The Levi family', { ageGroup: 'INFANT', needsSeat: false, tableId: T2 });
    current = twoTables([ruth, baby], [DAN]);
    const seat = current.tables[0]?.assignments[0];
    if (seat !== undefined) seat.attentionReason = 'INFANT_WITHOUT_FAMILY';
    const flag: AttentionItem = { guestId: DAN, guestName: { firstName: 'Noa', lastName: 'Levi' }, reason: 'INFANT_WITHOUT_FAMILY', since: '2027-06-05T09:00:00Z', tableId: T2, tableName: 'Table 2', tableNumber: 2, tableNameSource: 'NUMBER', tableNameGroups: [] };
    api.routes.set(`GET ${BASE}/seating/attention`, () => json([flag]));
    let moved: unknown = null;
    api.routes.set(`PUT ${BASE}/seating/assignments/${DAN}`, ({ init }) => {
      moved = JSON.parse(init.body as string);
      return json({ guestId: DAN, tableId: T4, tableNumber: 4, takesSeat: false, needsAttention: false, attentionReason: null, attentionSince: null });
    });
    renderApp(PAGE);
    const section = await screen.findByRole('region', { name: /Needs attention/ });
    expect(section).toHaveTextContent(isolated('Infant seated without family: Noa Levi is at Table 2, but no one from The Levi family who is coming sits there.'));
    expect(section).toHaveTextContent('An infant sits with their family.');
    expect(within(section).queryByText(/says yes again/)).toBeNull();
    expect(within(screen.getByRole('region', { name: isolated('Table 2') })).getByRole('button', { name: /Noa.*Levi.*without family/ })).toBeInTheDocument();
    await user.click(within(section).getByRole('button', { name: isolated('Move Noa Levi to Table 4, where their family sits') }));
    await waitFor(() => {
      expect(moved).toEqual({ tableId: T4, fromTableId: T2 });
    });
  });

  it('offers no move when the infant\'s family is not seated elsewhere', async () => {
    const baby = guest(DAN, 'Noa', 'Levi', 'h1', 'The Levi family', { ageGroup: 'INFANT', needsSeat: false, tableId: T2 });
    current = twoTables([guest(RUTH, 'Ruth', 'Levi', 'h1', 'The Levi family', { rsvpStatus: 'DECLINED', tableId: T4 }), baby], [DAN]);
    const flag: AttentionItem = { guestId: DAN, guestName: { firstName: 'Noa', lastName: 'Levi' }, reason: 'INFANT_WITHOUT_FAMILY', since: '2027-06-05T09:00:00Z', tableId: T2, tableName: 'Table 2', tableNumber: 2, tableNameSource: 'NUMBER', tableNameGroups: [] };
    api.routes.set(`GET ${BASE}/seating/attention`, () => json([flag]));
    renderApp(PAGE);
    const section = await screen.findByRole('region', { name: /Needs attention/ });
    expect(within(section).getByRole('button', { name: isolated('Unseat Noa Levi') })).toBeInTheDocument();
    expect(within(section).queryByRole('button', { name: /where their family sits/ })).toBeNull();
  });

  it('switches between the canvas and list views with ?view=', async () => {
    const user = userEvent.setup();
    current = twoTables([guest(RUTH, 'Ruth', 'Levi', 'h1', 'The Levi family', { tableId: T4 })]);
    const { router } = renderApp(PAGE);
    const canvas = await screen.findByRole('region', { name: 'Seating canvas' });
    // The canvas lists the table cards in number order and wraps them; positions are the floor map's (D-109).
    expect(canvas).not.toHaveAttribute('dir');
    expect(within(canvas).getAllByRole('region').map((region) => region.getAttribute('aria-label'))).toEqual(['Table 2', 'Table 4']);
    const views = screen.getByRole('radiogroup', { name: 'View' });
    expect(within(views).getByRole('radio', { name: 'Canvas' })).toBeChecked();
    await user.click(within(views).getByRole('radio', { name: 'List' }));
    expect(router.state.location.search).toBe('?view=list');
    expect(screen.queryByRole('region', { name: 'Seating canvas' })).toBeNull();
    expect(screen.getByRole('region', { name: isolated('Table 4') }).closest('[data-view]')).toHaveAttribute('data-view', 'list');
    await user.click(within(views).getByRole('radio', { name: 'Canvas' }));
    expect(router.state.location.search).toBe('?view=canvas');
    expect(await screen.findByRole('region', { name: 'Seating canvas' })).toBeInTheDocument();
  });

  it('opens the list view from the URL and is list-only below 1024 px', async () => {
    current = twoTables([]);
    const first = renderApp(`${PAGE}?view=list`);
    expect(await screen.findByRole('region', { name: isolated('Table 2') })).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Seating canvas' })).toBeNull();
    first.unmount();

    // 900 px: editing allowed (768 px and wider), no canvas (1024 px), no view switch.
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query.includes('48rem'),
      media: query,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
    }));
    renderApp(`${PAGE}?view=canvas`);
    expect(await screen.findByRole('region', { name: isolated('Table 2') })).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Seating canvas' })).toBeNull();
    expect(screen.queryByRole('radiogroup', { name: 'View' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Add table' })).toBeInTheDocument();
  });

  it('announces a change by someone else to the focused table, not its own changes', async () => {
    const user = userEvent.setup();
    const ruth = guest(RUTH, 'Ruth', 'Levi', 'h1', 'The Levi family');
    // Another household: a placement of Ruth moves only her (D-123 moves households as one).
    const dan = guest(DAN, 'Dan', 'Levi', 'h2', 'The Dan Levi family');
    current = twoTables([ruth, dan]);
    api.routes.set(`POST ${BASE}/seating/assignments`, () => {
      current = twoTables([{ ...ruth, tableId: T2 }, dan]);
      return json({ guestId: RUTH, tableId: T2, tableNumber: 2, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }, 201);
    });
    const { queryClient } = renderApp(PAGE);
    const tableActions = await screen.findByRole('button', { name: isolated('Actions for Table 2') });

    // Its own change, with Table 2 focused: announced as a placement only.
    tableActions.focus();
    await user.click(screen.getByRole('button', { name: isolated('Ruth Levi') }));
    await user.click(await screen.findByRole('menuitem', { name: isolated('Table 2 · 10 of 10 free') }));
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Ruth Levi seated at Table 2. 1 of 10 seats taken.'));
    });
    await waitFor(() => {
      expect(pollInterval(queryClient)).toBe(SEATING_POLL_MS);
    });
    screen.getByRole('button', { name: isolated('Actions for Table 2') }).focus();
    await act(() => queryClient.refetchQueries({ queryKey: getGetSeatingPlanQueryKey(WEDDING_ID) }));
    expect(statusRegion()).not.toHaveTextContent(/someone else/);

    // Someone else seats Dan at Table 2; the next poll brings it.
    current = twoTables([{ ...ruth, tableId: T2 }, { ...dan, tableId: T2 }]);
    await act(() => queryClient.refetchQueries({ queryKey: getGetSeatingPlanQueryKey(WEDDING_ID) }));
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Table 2 was updated by someone else.'));
    });

    // A change to a table without focus is not announced.
    screen.getByRole('button', { name: isolated('Actions for Table 4') }).focus();
    screen.getByRole('button', { name: isolated('Actions for Table 4') }).blur();
    current = twoTables([{ ...ruth, tableId: T2 }, { ...dan, tableId: T4 }]);
    await act(() => queryClient.refetchQueries({ queryKey: getGetSeatingPlanQueryKey(WEDDING_ID) }));
    await waitFor(() => {
      expect(screen.getByRole('region', { name: isolated('Table 4') })).toHaveTextContent('1 / 10');
    });
    expect(statusRegion()).toHaveTextContent(isolated('Table 2 was updated by someone else.'));
  });
});

describe('a household moves as one (D-123)', () => {
  const riveras = () => [
    guest(RUTH, 'Maria', 'Rivera', 'hr', 'The Riveras', { tableId: T2, tableNumber: 2 }),
    guest(DAN, 'Tomas', 'Rivera', 'hr', 'The Riveras'),
  ];

  it('the keyboard menu moves the household by default, with "Move only…" for one guest', async () => {
    const user = userEvent.setup();
    current = twoTables(riveras());
    const requests: unknown[] = [];
    api.routes.set(`POST ${BASE}/seating/households/hr/seat`, ({ init }) => {
      requests.push(JSON.parse(init.body as string));
      current = twoTables(riveras().map((g) => ({ ...g, tableId: T4, tableNumber: 4 })));
      return json({ tableId: T4, moved: [{ guestId: RUTH, fromTableId: T2 }, { guestId: DAN, fromTableId: null }], skippedNotAttending: 0, skippedInfantsWithoutFamily: 0 });
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Maria Rivera') }));
    const menu = await screen.findByRole('menu', { name: isolated('Move The Riveras (2 guests) to…') });
    expect(within(menu).getByRole('menuitem', { name: isolated('Move only Maria Rivera to…') })).toBeInTheDocument();
    await user.click(within(menu).getByRole('menuitem', { name: isolated('Table 4 · 10 of 10 free') }));
    await waitFor(() => {
      expect(requests).toEqual([{ tableId: T4 }]);
    });
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('The Riveras moved to Table 4 (2 guests). 2 of 10 seats taken.'));
    });
    // One step in the history.
    expect(await screen.findByRole('button', { name: isolated('Back (undo: move The Riveras to Table 4)') })).toBeEnabled();
  });

  it('a table without room refuses the move at the table; "Enlarge" raises it and moves them', async () => {
    const user = userEvent.setup();
    current = twoTables(riveras());
    let calls = 0;
    api.routes.set(`POST ${BASE}/seating/households/hr/seat`, () => {
      calls += 1;
      if (calls === 1) return problem(409, 'NOT_ENOUGH_SEATS', { tableId: T4, householdId: 'hr', capacity: 10, freeSeats: 1, needed: 2 });
      return json({ tableId: T4, moved: [{ guestId: RUTH, fromTableId: T2 }, { guestId: DAN, fromTableId: null }], skippedNotAttending: 0, skippedInfantsWithoutFamily: 0 });
    });
    const patches: unknown[] = [];
    api.routes.set(`PATCH ${BASE}/seating/tables/${T4}`, ({ init }) => {
      patches.push(JSON.parse(init.body as string));
      const table = twoTables([]).tables[1];
      return json({ ...table, capacity: 11, version: 2 });
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Maria Rivera') }));
    await user.click(await screen.findByRole('menuitem', { name: isolated('Table 4 · 10 of 10 free') }));
    const tableFour = screen.getByRole('region', { name: isolated('Table 4') });
    const alert = await within(tableFour).findByRole('alert');
    expect(alert).toHaveTextContent(isolated('Table 4 has 1 free seat; The Riveras are 2.'));
    expect(within(alert).getByRole('button', { name: 'Move only some…' })).toBeInTheDocument();
    await user.click(within(alert).getByRole('button', { name: isolated('Enlarge Table 4 to 11') }));
    await waitFor(() => {
      expect(calls).toBe(2);
    });
    expect(patches).toEqual([{ capacity: 11, version: 1 }]);
    expect(within(tableFour).queryByRole('alert')).toBeNull();
  });

  it('"Enlarge" after "Seat … at…" moves only the members that were chosen, not the seated ones', async () => {
    const user = userEvent.setup();
    const ANA = '0190a1b2-0000-7000-8000-0000000000g3';
    current = twoTables([...riveras(), guest(ANA, 'Ana', 'Rivera', 'hr', 'The Riveras')]);
    const requests: unknown[] = [];
    api.routes.set(`POST ${BASE}/seating/households/hr/seat`, ({ init }) => {
      requests.push(JSON.parse(init.body as string));
      if (requests.length === 1) return problem(409, 'NOT_ENOUGH_SEATS', { tableId: T4, householdId: 'hr', capacity: 10, freeSeats: 1, needed: 2 });
      return json({ tableId: T4, moved: [{ guestId: DAN, fromTableId: null }, { guestId: ANA, fromTableId: null }], skippedNotAttending: 0, skippedInfantsWithoutFamily: 0 });
    });
    api.routes.set(`PATCH ${BASE}/seating/tables/${T4}`, () => json({ ...twoTables([]).tables[1], capacity: 11, version: 2 }));
    renderApp(PAGE);
    const panel = await screen.findByRole('region', { name: /^Unseated/ });
    await user.click(within(panel).getByRole('button', { name: isolated('Actions for The Riveras') }));
    await user.click(await screen.findByRole('menuitem', { name: isolated('Table 4 · 10 of 10 free') }));
    const alert = await within(screen.getByRole('region', { name: isolated('Table 4') })).findByRole('alert');
    await user.click(within(alert).getByRole('button', { name: isolated('Enlarge Table 4 to 11') }));
    await waitFor(() => {
      expect(requests).toHaveLength(2);
    });
    // Maria, already seated at Table 2, stays there: both requests name only Tomas and Ana.
    const chosen = { tableId: T4, guests: [{ guestId: DAN, fromTableId: null }, { guestId: ANA, fromTableId: null }] };
    expect(requests).toEqual([chosen, chosen]);
  });
});
