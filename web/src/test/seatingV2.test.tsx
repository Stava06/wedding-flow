// Seating v2 (SEAT-11…17, D-95…D-99) against the mocked BFF (src/test/api.ts): table numbers and
// automatic names (D-97, D-98), the table dialog's number, couple flag and "Use automatic name",
// group tables with the one retry (D-96), the floor map's keyboard moves, rotation (D-108) and venue items (D-99),
// renumbering, the venue setup page (D-95), the printable map (SEAT-17), and the guest-list badge.
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
import type { SeatingGuest, SeatingPlan, SeatingTable, TableSuggestion, VenueItem } from '../api/generated/model';
import { I18nProvider } from '../i18n/I18nProvider';
import { SeatingBadge } from '../pages/guests/guestBadges';
import { api, callsTo, json, problem, WEDDING_ID } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const PAGE = `/weddings/${WEDDING_ID}/seating`;
const T1 = '0190a1b2-0000-7000-8000-0000000000a1';
const T2 = '0190a1b2-0000-7000-8000-0000000000a2';
const T3 = '0190a1b2-0000-7000-8000-0000000000a3';
const ITEM = '0190a1b2-0000-7000-8000-0000000000d1';
const RUTH = '0190a1b2-0000-7000-8000-0000000000b1';
const DAN = '0190a1b2-0000-7000-8000-0000000000b2';
const AVI = '0190a1b2-0000-7000-8000-0000000000b3';

function table(id: string, number: number, overrides: Partial<SeatingTable> = {}): SeatingTable {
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
    seatsTaken: 0,
    version: 3,
    assignments: [],
    ...overrides,
  };
}

function guest(guestId: string, firstName: string, lastName: string, householdId: string, householdName: string, extra: Partial<SeatingGuest> = {}): SeatingGuest {
  return { guestId, firstName, lastName, householdId, householdName, ageGroup: 'ADULT', needsSeat: true, rsvpStatus: 'ATTENDING', tableId: null, tableNumber: null, tags: [], broughtByGuestId: null, broughtByName: null, side: null, relation: null, relationType: null, ...extra };
}

function plan(tables: SeatingTable[], guests: SeatingGuest[] = [], venueItems: VenueItem[] = []): SeatingPlan {
  return { planId: 'p', defaultTableCapacity: 12, maxTables: null, planVersion: 5, tables, guests, venueItems };
}

const bodyOf = (init: RequestInit) => JSON.parse(typeof init.body === 'string' ? init.body : '{}') as Record<string, unknown>;
const statusRegion = () => document.querySelector('[role="status"][aria-live="polite"]');

let current: SeatingPlan;

beforeEach(() => {
  api.setCsrfCookie();
  current = plan([]);
  api.routes.set(`GET ${BASE}/seating`, () => json(current));
  api.routes.set(`GET ${BASE}/seating/attention`, () => json([]));
});

describe('table numbers and automatic names (D-97, D-98)', () => {
  it('shows the number as the main label, the automatic name under it, and "Table N · name" in menus by number', async () => {
    const user = userEvent.setup();
    current = plan(
      [
        table(T2, 7, { name: 'Cohen & Levi', nameSource: 'GROUPS', nameGroups: ['Cohen', 'Levi'] }),
        table(T1, 2, { name: 'Garden', nameSource: 'CUSTOM' }),
        table(T3, 12, { name: 'Cohen, Levi +2', nameSource: 'GROUPS', nameGroups: ['Cohen', 'Levi', 'Mizrahi', 'Peretz'], coupleTable: true }),
      ],
      [guest(RUTH, 'Ruth', 'Levi', 'h1', 'The Levi family')],
    );
    renderApp(PAGE);
    const seven = await screen.findByRole('region', { name: isolated('Table 7 · Cohen & Levi') });
    expect(within(seven).getByText('Table 7')).toHaveAttribute('data-table-number');
    expect(screen.getByRole('region', { name: isolated('Table 12 · Cohen, Levi +2') })).toHaveTextContent("Couple's table");
    // The tables are in number order (D-98), also in the focus order.
    const order = screen.getAllByRole('heading', { level: 3 }).map((heading) => heading.textContent);
    expect(order.filter((text) => text.startsWith('Table'))).toEqual(['Table 2 · Garden', 'Table 7 · Cohen & Levi', 'Table 12 · Cohen, Levi +2'].map((text) => expect.stringMatching(isolated(text)) as unknown as string));

    await user.click(screen.getByRole('button', { name: isolated('Ruth Levi') }));
    const menu = await screen.findByRole('menu', { name: isolated('Seat Ruth Levi at…') });
    expect(within(menu).getAllByRole('menuitem').map((item) => item.textContent)).toEqual(
      ['Table 2 · Garden · 10 of 10 free', 'Table 7 · Cohen & Levi · 10 of 10 free', 'Table 12 · Cohen, Levi +2 · 10 of 10 free'].map(
        (text) => expect.stringMatching(isolated(text)) as unknown as string,
      ),
    );
  });

  it('names the table in the needs-attention line by number', async () => {
    current = plan([table(T1, 4, { name: 'Cohen', nameSource: 'GROUPS', nameGroups: ['Cohen'], seatsTaken: 1 })], [guest(DAN, 'Dan', 'Levi', 'h1', 'The Levi family', { rsvpStatus: 'DECLINED', tableId: T1, tableNumber: 4 })]);
    api.routes.set(`GET ${BASE}/seating/attention`, () =>
      json([{ guestId: DAN, guestName: { firstName: 'Dan', lastName: 'Levi' }, reason: 'DECLINED', since: '2027-06-05T09:00:00Z', tableId: T1, tableName: 'Cohen', tableNumber: 4, tableNameSource: 'GROUPS', tableNameGroups: ['Cohen'] }]),
    );
    renderApp(PAGE);
    const section = await screen.findByRole('region', { name: /Needs attention/ });
    expect(section).toHaveTextContent(isolated('Dan Levi declined on Jun 5, 2027 but is still seated at Table 4 · Cohen.'));
  });

  it('labels the guest list seat badge with the number, localizing a table named by number only', () => {
    render(
      <I18nProvider>
        <SeatingBadge seating="SEATED" tableName="Cohen & Levi" tableNumber={4} />
        <SeatingBadge seating="SEATED" tableName="Table 9" tableNumber={9} />
        <SeatingBadge seating="UNSEATED" tableName={null} tableNumber={null} />
      </I18nProvider>,
    );
    expect(screen.getByText(isolated('Seated · Table 4 · Cohen & Levi'))).toBeInTheDocument();
    expect(screen.getByText(isolated('Seated · Table 9'))).toBeInTheDocument();
    expect(screen.getByText('Unseated')).toBeInTheDocument();
  });
});

describe('the table dialog (SEAT-13, SEAT-14, SEAT-16)', () => {
  it('resets a custom name to automatic with name: null, and changes the number and the couple flag', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 4, { name: 'Garden', nameSource: 'CUSTOM' })]);
    let sent: Record<string, unknown> | undefined;
    api.routes.set(`PATCH ${BASE}/seating/tables/${T1}`, ({ init }) => {
      sent = bodyOf(init);
      return json(table(T1, 5, { coupleTable: true }));
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for Table 4 · Garden') }));
    await user.click(await screen.findByRole('menuitem', { name: 'Edit table…' }));
    const dialog = await screen.findByRole('dialog', { name: isolated('Edit Table 4 · Garden') });
    expect(within(dialog).getByRole('textbox', { name: /^Table name/ })).toHaveValue('Garden');
    await user.click(within(dialog).getByRole('button', { name: 'Use automatic name' }));
    expect(within(dialog).getByRole('textbox', { name: /^Table name/ })).toHaveValue('');
    const number = within(dialog).getByRole('spinbutton', { name: /^Table number/ });
    await user.clear(number);
    await user.type(number, '5');
    await user.click(within(dialog).getByRole('checkbox', { name: "This is the couple's table" }));
    await user.click(within(dialog).getByRole('button', { name: 'Save table' }));
    await waitFor(() => {
      expect(sent).toEqual({ version: 3, name: null, number: 5, coupleTable: true });
    });
  });

  it('shows an automatic name as help, and maps table-number-taken and couple-table-exists', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1, { coupleTable: true }), table(T2, 2, { name: 'Cohen', nameSource: 'GROUPS', nameGroups: ['Cohen'] })]);
    api.routes.set(`PATCH ${BASE}/seating/tables/${T2}`, ({ init }) =>
      'number' in bodyOf(init) ? problem(409, 'TABLE_NUMBER_TAKEN', { number: 1 }) : problem(409, 'COUPLE_TABLE_EXISTS'),
    );
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for Table 2 · Cohen') }));
    await user.click(await screen.findByRole('menuitem', { name: 'Edit table…' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByRole('textbox', { name: /^Table name/ })).toHaveValue('');
    expect(dialog).toHaveTextContent(isolated('Named automatically after who sits here: Cohen. Type a name to fix it.'));
    const number = within(dialog).getByRole('spinbutton', { name: /^Table number/ });
    await user.clear(number);
    await user.type(number, '1');
    await user.click(within(dialog).getByRole('button', { name: 'Save table' }));
    expect(await within(dialog).findByText('Table 1 already exists. Pick another number, or renumber by position.')).toBeInTheDocument();

    await user.clear(number);
    await user.type(number, '2');
    await user.click(within(dialog).getByRole('checkbox', { name: "This is the couple's table" }));
    await user.click(within(dialog).getByRole('button', { name: 'Save table' }));
    expect(await within(dialog).findByText(isolated("Table 1 is already the couple's table. Clear it there first."))).toBeInTheDocument();
  });

  it('creates a table without a name or number at the plan default size', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)]);
    let sent: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/tables`, ({ init }) => {
      sent = bodyOf(init);
      return json(table(T2, 2), 201);
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Add table' }));
    const dialog = await screen.findByRole('dialog', { name: 'Add a table' });
    expect(within(dialog).getByRole('spinbutton', { name: /^Seats/ })).toHaveValue(12);
    await user.click(within(dialog).getByRole('button', { name: 'Add table' }));
    await waitFor(() => {
      expect(sent).toEqual({ capacity: 12, shape: 'ROUND', posX: 200, posY: 0 });
    });
  });
});

describe('a table from a group (D-96)', () => {
  const levi = [guest(RUTH, 'Ruth', 'Levi', 'h1', 'The Levi family', { tags: [{ id: 'tag-school', name: 'School friends' }] }), guest(DAN, 'Dan', 'Levi', 'h1', 'The Levi family')];
  const created = (number: number) => table(`0190a1b2-0000-7000-8000-00000000c00${String(number)}`, number, { name: 'The Levi family', nameSource: 'GROUPS', nameGroups: ['The Levi family'] });

  it('previews, creates and reports the result for a household, retrying once when a guest was taken meanwhile', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)], levi);
    let attempts = 0;
    let sent: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/tables/from-households`, ({ init }) => {
      attempts += 1;
      sent = bodyOf(init);
      if (attempts === 1) return problem(409, 'GUEST_ALREADY_SEATED', { guestId: DAN });
      return json({ tables: [created(2)], seatedGuestIds: [RUTH], skippedNotAttending: 1, skippedAlreadySeated: 1 });
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for The Levi family') }));
    await user.click(await screen.findByRole('menuitem', { name: 'New table…' }));
    const dialog = await screen.findByRole('dialog', { name: isolated('New table for The Levi family') });
    expect(dialog).toHaveTextContent(isolated('Seats 2 attending guests of The Levi family at 1 new table of 12. A household is never split.'));
    await user.click(within(dialog).getByRole('button', { name: 'Create table' }));
    const result = await screen.findByText(
      isolated("1 table created (Table 2 · The Levi family), 1 guest seated. 1 guest who hasn't said yes wasn't seated. 1 guest already had a seat."),
    );
    expect(result.closest('[role="status"]')).not.toBeNull();
    expect(attempts).toBe(2);
    expect(sent).toEqual({ householdIds: ['h1'], capacity: 12, shape: 'ROUND' });
  });

  it('gives up after the one retry, and explains no-guests-to-seat and household-too-large', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)], levi);
    const answers = [problem(409, 'GUEST_ALREADY_SEATED'), problem(409, 'GUEST_ALREADY_SEATED'), problem(409, 'NO_GUESTS_TO_SEAT', { notAttending: 2, alreadySeated: 0 }), problem(409, 'HOUSEHOLD_TOO_LARGE', { householdId: 'h1', seatsNeeded: 31, maxCapacity: 30 })];
    api.routes.set(`POST ${BASE}/seating/tables/from-households`, () => answers.shift() ?? problem(500, 'INTERNAL'));
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: isolated('Actions for The Levi family') }));
    await user.click(await screen.findByRole('menuitem', { name: 'New table…' }));
    const dialog = await screen.findByRole('dialog');
    const reads = callsTo(`GET ${BASE}/seating`);
    await user.click(within(dialog).getByRole('button', { name: 'Create table' }));
    expect(await within(dialog).findByText(isolated('Someone just seated a guest of The Levi family. Try again.'))).toBeInTheDocument();
    // One refetch before the retry; a retry rejected the same way doesn't fetch the plan again.
    expect(callsTo(`GET ${BASE}/seating`)).toBe(reads + 1);
    await user.click(within(dialog).getByRole('button', { name: 'Create table' }));
    expect(await within(dialog).findByText(isolated('Nobody in The Levi family is attending and unseated.'))).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Create table' }));
    expect(
      await within(dialog).findByText(isolated('The Levi family need 31 seats, more than any table (30). Seat them by hand across two tables.')),
    ).toBeInTheDocument();
  });

  it('creates tables for several selected households, and for a tag', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)], [...levi, guest(AVI, 'Avi', 'Cohen', 'h2', 'The Cohens')]);
    let households: unknown;
    let tag: unknown;
    api.routes.set(`POST ${BASE}/seating/tables/from-households`, ({ init }) => {
      households = bodyOf(init).householdIds;
      return json({ tables: [created(2)], seatedGuestIds: [RUTH, DAN, AVI], skippedNotAttending: 0, skippedAlreadySeated: 0 });
    });
    api.routes.set(`POST ${BASE}/seating/tables/from-tag`, ({ init }) => {
      tag = bodyOf(init).tagId;
      return json({ tables: [created(3)], seatedGuestIds: [RUTH], skippedNotAttending: 0, skippedAlreadySeated: 0 });
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('checkbox', { name: isolated('Select The Levi family') }));
    await user.click(screen.getByRole('checkbox', { name: isolated('Select The Cohens') }));
    // The selection bar appears at the bottom of the panel only while something is selected.
    const panel = screen.getByRole('region', { name: /^Unseated/ });
    expect(within(panel).getByText('2 selected')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'New table for the selected invitations (2)' }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent(isolated('Seats 3 attending guests of The Levi family and The Cohens'));
    await user.click(within(dialog).getByRole('button', { name: 'Create table' }));
    await waitFor(() => {
      expect(households).toEqual(['h1', 'h2']);
    });
    await screen.findByText(isolated('1 table created (Table 2 · The Levi family), 3 guests seated.'));

    await user.selectOptions(screen.getByRole('combobox', { name: 'Tag' }), 'tag-school');
    await user.click(screen.getByRole('button', { name: isolated('New table(s) for School friends') }));
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Create table' }));
    await waitFor(() => {
      expect(tag).toBe('tag-school');
    });
  });
});

describe('the unseated panel (household cards)', () => {
  const levi = [guest(RUTH, 'Ruth', 'Levi', 'h1', 'The Levi family'), guest(DAN, 'Dan', 'Levi', 'h1', 'The Levi family', { ageGroup: 'CHILD' })];

  it('shows the selection bar only while households are selected, and clears it', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)], [...levi, guest(AVI, 'Avi', 'Cohen', 'h2', 'The Cohens')]);
    renderApp(PAGE);
    const panel = await screen.findByRole('region', { name: /^Unseated/ });
    await within(panel).findByRole('heading', { name: isolated('The Levi family') });
    expect(within(panel).queryByRole('button', { name: /^New table for the selected invitations/ })).toBeNull();

    await user.click(within(panel).getByRole('checkbox', { name: isolated('Select The Levi family') }));
    expect(within(panel).getByText('1 selected')).toBeInTheDocument();
    expect(within(panel).getByRole('button', { name: 'New table for the selected invitations (1)' })).toBeInTheDocument();
    await user.click(within(panel).getByRole('checkbox', { name: isolated('Select The Cohens') }));
    expect(within(panel).getByText('2 selected')).toBeInTheDocument();

    await user.click(within(panel).getByRole('button', { name: 'Clear selection' }));
    expect(within(panel).queryByText('2 selected')).toBeNull();
    expect(within(panel).queryByRole('button', { name: /^New table for the selected invitations/ })).toBeNull();
    expect(within(panel).getByRole('checkbox', { name: isolated('Select The Levi family') })).not.toBeChecked();
  });

  it('lists the members as rows with their badges, and opens the household actions from the keyboard', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)], levi);
    const seated: string[] = [];
    // D-123: the household is seated with one request.
    api.routes.set(`POST ${BASE}/seating/households/h1/seat`, ({ init }) => {
      const body = bodyOf(init) as unknown as { tableId: string; guests: { guestId: string; fromTableId: string | null }[] };
      seated.push(...body.guests.map((g) => g.guestId));
      return json({ tableId: body.tableId, moved: body.guests, skippedNotAttending: 0, skippedInfantsWithoutFamily: 0 });
    });
    renderApp(PAGE);
    const members = await screen.findByRole('list', { name: isolated('Unseated in The Levi family') });
    // Each member is one row: the guest's menu button, named with the details.
    expect(within(members).getAllByRole('listitem')).toHaveLength(2);
    expect(within(members).getByRole('button', { name: isolated('Dan Levi (child)') })).toBeInTheDocument();
    expect(within(members).getByText('child')).toBeInTheDocument();
    expect(screen.getByText('2 guests')).toBeInTheDocument();

    // The "⋯" menu: Enter opens it, "New table…" first, then the tables to seat the household at.
    screen.getByRole('button', { name: isolated('Actions for The Levi family') }).focus();
    await user.keyboard('{Enter}');
    const menu = await screen.findByRole('menu', { name: isolated('Actions for The Levi family') });
    const items = within(menu).getAllByRole('menuitem');
    expect(items[0]).toHaveTextContent('New table…');
    expect(within(menu).getByText(isolated('Seat The Levi family (2 guests) at…'))).toBeInTheDocument();
    await user.keyboard('{ArrowDown}{Enter}');
    await waitFor(() => {
      expect(seated.sort()).toEqual([DAN, RUTH].sort());
    });
  });
});

describe('the floor map (D-99, SEAT-15, SEAT-16)', () => {
  const stage: VenueItem = { id: ITEM, kind: 'STAGE', label: null, posX: 0, posY: 400, width: 400, height: 150, rotation: 0, version: 2 };

  it('moves a table with the arrow keys, announces each step, saves on Enter and cancels on Escape', async () => {
    current = plan([table(T1, 1), table(T2, 2)], [], [stage]);
    const sent: Record<string, unknown>[] = [];
    api.routes.set(`PATCH ${BASE}/seating/tables/${T1}`, ({ init }) => {
      sent.push(bodyOf(init));
      return json(table(T1, 1, { posX: 40, posY: 200, version: 4 }));
    });
    renderApp(`${PAGE}?view=map`);
    const map = await screen.findByRole('region', { name: 'Floor map' });
    expect(map).toHaveAttribute('dir', 'ltr');
    const node = within(map).getByRole('button', { name: isolated('Table 1, 0 of 10 seats taken') });
    expect(within(map).getByRole('button', { name: isolated('Stage (venue item)') })).toBeInTheDocument();
    node.focus();
    fireEvent.keyDown(node, { key: 'ArrowRight' });
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Table 1 moved to row 1, column 2.'));
    });
    fireEvent.keyDown(node, { key: 'ArrowRight' });
    fireEvent.keyDown(node, { key: 'ArrowDown', shiftKey: true });
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Table 1 moved to row 11, column 3.'));
    });
    expect(node).toHaveStyle({ left: `${String(Math.round((40 + 40) * 0.6))}px` });
    fireEvent.keyDown(node, { key: 'Enter' });
    await waitFor(() => {
      expect(sent).toEqual([{ version: 3, posX: 40, posY: 200 }]);
    });

    // Escape cancels an unsaved move: nothing is sent.
    const other = within(map).getByRole('button', { name: isolated('Table 2, 0 of 10 seats taken') });
    other.focus();
    fireEvent.keyDown(other, { key: 'ArrowLeft' });
    fireEvent.keyDown(other, { key: 'Escape' });
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Move of Table 2 cancelled.'));
    });
    act(() => {
      other.blur();
    });
    expect(callsTo(`PATCH ${BASE}/seating/tables/${T2}`)).toBe(0);
  });

  it('moves the arrow keys physically in Hebrew too: the map is not mirrored', async () => {
    localStorage.setItem('wf.locale', 'he');
    try {
      current = plan([table(T1, 1, { posX: 200 })]);
      let sent: Record<string, unknown> | undefined;
      api.routes.set(`PATCH ${BASE}/seating/tables/${T1}`, ({ init }) => {
        sent = bodyOf(init);
        return json(table(T1, 1));
      });
      renderApp(`${PAGE}?view=map`);
      const map = await screen.findByRole('region', { name: 'מפת האולם' });
      expect(map).toHaveAttribute('dir', 'ltr');
      const node = within(map).getByRole('button');
      node.focus();
      fireEvent.keyDown(node, { key: 'ArrowLeft' });
      fireEvent.keyDown(node, { key: 'Enter' });
      await waitFor(() => {
        expect(sent).toEqual({ version: 3, posX: 180, posY: 0 });
      });
    } finally {
      localStorage.removeItem('wf.locale');
    }
  });

  it('snaps back and explains a move rejected by stale-version', async () => {
    current = plan([table(T1, 1)]);
    api.routes.set(`PATCH ${BASE}/seating/tables/${T1}`, () => problem(409, 'STALE_VERSION', { currentVersion: 9 }));
    renderApp(`${PAGE}?view=map`);
    const node = within(await screen.findByRole('region', { name: 'Floor map' })).getByRole('button');
    node.focus();
    fireEvent.keyDown(node, { key: 'ArrowDown' });
    fireEvent.keyDown(node, { key: 'Enter' });
    expect(await screen.findByText(isolated('Table 1 was changed by someone else, so it went back to where it was. Try again.'))).toBeInTheDocument();
    await waitFor(() => {
      expect(node).toHaveStyle({ top: `${String(Math.round(40 * 0.6))}px` });
    });
  });

  it('saves quick moves one after another with the version each save returned (no self-inflicted stale-version)', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)]);
    let version = 3;
    const sent: Record<string, unknown>[] = [];
    api.routes.set(`PATCH ${BASE}/seating/tables/${T1}`, async ({ init }) => {
      const body = bodyOf(init);
      sent.push(body);
      await new Promise((resolve) => setTimeout(resolve, 20));
      if (body.version !== version) return problem(409, 'STALE_VERSION', { currentVersion: version });
      version += 1;
      current = plan([table(T1, 1, { posX: Number(body.posX), version })]);
      return json(current.tables[0]);
    });
    renderApp(`${PAGE}?view=map`);
    await user.click(within(await screen.findByRole('region', { name: 'Floor map' })).getByRole('button'));
    const right = screen.getByRole('button', { name: isolated('Move Table 1 right') });
    await user.click(right);
    await user.click(right);
    await user.click(right);
    await waitFor(() => {
      expect(sent).toEqual([
        { version: 3, posX: 20, posY: 0 },
        { version: 4, posX: 40, posY: 0 },
        { version: 5, posX: 60, posY: 0 },
      ]);
      expect(version).toBe(6);
    });
    expect(screen.queryByText(/changed by someone else/)).toBeNull();
  });

  it('refetches only once no node has a position save queued (a refetch must not undo another node\'s move)', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1), table(T2, 2, { posX: 400 })]);
    const replies: (() => void)[] = [];
    api.routes.set(`PATCH ${BASE}/seating/tables/${T1}`, async ({ init }) => {
      const body = bodyOf(init);
      await new Promise<void>((resolve) => replies.push(resolve));
      return json(table(T1, 1, { posX: Number(body.posX), version: 4 }));
    });
    api.routes.set(`PATCH ${BASE}/seating/tables/${T2}`, ({ init }) => json(table(T2, 2, { posX: Number(bodyOf(init).posX), version: 4 })));
    renderApp(`${PAGE}?view=map`);
    const map = await screen.findByRole('region', { name: 'Floor map' });
    const [one, two] = within(map).getAllByRole('button');
    await user.click(one as HTMLElement);
    await user.click(screen.getByRole('button', { name: isolated('Move Table 1 right') }));
    await waitFor(() => {
      expect(replies).toHaveLength(1);
    });
    const reads = callsTo(`GET ${BASE}/seating`);
    await user.click(two as HTMLElement);
    await user.click(screen.getByRole('button', { name: isolated('Move Table 2 right') }));
    await waitFor(() => {
      expect(callsTo(`PATCH ${BASE}/seating/tables/${T2}`)).toBe(1);
    });
    // Table 2's save is done, but Table 1's is still on the wire: no refetch yet.
    await act(() => new Promise((resolve) => setTimeout(resolve, 20)));
    expect(callsTo(`GET ${BASE}/seating`)).toBe(reads);
    replies.shift()?.();
    await waitFor(() => {
      expect(callsTo(`GET ${BASE}/seating`)).toBe(reads + 1);
    });
  });

  it('keeps queued moves when an earlier save returns (a click after it builds on the newest position)', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)]);
    let version = 3;
    const sent: Record<string, unknown>[] = [];
    const replies: (() => void)[] = [];
    api.routes.set(`PATCH ${BASE}/seating/tables/${T1}`, async ({ init }) => {
      const body = bodyOf(init);
      sent.push(body);
      // The server answers only when the test says so, so the order of events is fixed.
      await new Promise<void>((resolve) => replies.push(resolve));
      if (body.version !== version) return problem(409, 'STALE_VERSION', { currentVersion: version });
      version += 1;
      current = plan([table(T1, 1, { posX: Number(body.posX), version })]);
      return json(current.tables[0]);
    });
    renderApp(`${PAGE}?view=map`);
    await user.click(within(await screen.findByRole('region', { name: 'Floor map' })).getByRole('button'));
    const right = screen.getByRole('button', { name: isolated('Move Table 1 right') });
    // Two quick moves: the first save is on the wire, the second waits for it.
    await user.click(right);
    await user.click(right);
    await waitFor(() => {
      expect(replies).toHaveLength(1);
    });
    // The first save returns (posX 20) while the second (posX 40) is still queued; then a third move.
    replies.shift()?.();
    await waitFor(() => {
      expect(sent).toHaveLength(2);
    });
    await user.click(right);
    for (let answered = 0; answered < 2; answered += 1) {
      await waitFor(() => {
        expect(replies).toHaveLength(1);
      });
      replies.shift()?.();
    }
    await waitFor(() => {
      expect(sent).toEqual([
        { version: 3, posX: 20, posY: 0 },
        { version: 4, posX: 40, posY: 0 },
        { version: 5, posX: 60, posY: 0 },
      ]);
      expect(version).toBe(6);
    });
    expect(screen.queryByText(/changed by someone else/)).toBeNull();
  });

  it('adds, moves by button, edits and removes a venue item', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)], [], [stage]);
    let created: Record<string, unknown> | undefined;
    const patches: Record<string, unknown>[] = [];
    api.routes.set(`POST ${BASE}/seating/venue-items`, ({ init }) => {
      created = bodyOf(init);
      return json({ ...stage, id: 'new', kind: 'BAR' }, 201);
    });
    api.routes.set(`PATCH ${BASE}/seating/venue-items/${ITEM}`, ({ init }) => {
      patches.push(bodyOf(init));
      return json(stage);
    });
    api.routes.set(`DELETE ${BASE}/seating/venue-items/${ITEM}`, () => new Response(null, { status: 204 }));
    renderApp(`${PAGE}?view=map`);
    await user.click(await screen.findByRole('button', { name: 'Add venue item' }));
    await user.click(await screen.findByRole('menuitem', { name: 'Bar' }));
    await waitFor(() => {
      expect(created).toMatchObject({ kind: 'BAR' });
    });
    expect(created?.posX).toEqual(expect.any(Number));

    await waitFor(() => {
      expect(screen.queryByRole('menu')).toBeNull();
    });
    await user.click(await screen.findByRole('button', { name: isolated('Stage (venue item)') }));
    const panel = screen.getByRole('region', { name: 'Stage' });
    await user.click(within(panel).getByRole('button', { name: isolated('Move Stage right') }));
    await waitFor(() => {
      expect(patches[0]).toEqual({ version: 2, posX: 20, posY: 400 });
    });
    await user.click(within(panel).getByRole('button', { name: 'Edit item…' }));
    const dialog = await screen.findByRole('dialog', { name: isolated('Edit Stage') });
    await user.type(within(dialog).getByRole('textbox', { name: /^Label/ }), 'Band');
    await user.click(within(dialog).getByRole('button', { name: 'Save item' }));
    await waitFor(() => {
      expect(patches[1]).toEqual({ version: 2, label: 'Band' });
    });
    await user.click(within(screen.getByRole('region', { name: 'Stage' })).getByRole('button', { name: 'Remove item…' }));
    await user.click(within(await screen.findByRole('alertdialog', { name: isolated('Remove Stage?') })).getByRole('button', { name: 'Remove item' }));
    await waitFor(() => {
      expect(callsTo(`DELETE ${BASE}/seating/venue-items/${ITEM}`)).toBe(1);
    });
  });

  it('deletes a table from the floor map', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1), table(T2, 2)]);
    api.routes.set(`DELETE ${BASE}/seating/tables/${T1}`, () => new Response(null, { status: 204 }));
    renderApp(`${PAGE}?view=map`);
    const map = await screen.findByRole('region', { name: 'Floor map' });
    await user.click(within(map).getByRole('button', { name: isolated('Table 1, 0 of 10 seats taken') }));
    await user.click(within(screen.getByRole('region', { name: 'Table 1' })).getByRole('button', { name: 'Delete table…' }));
    await user.click(within(await screen.findByRole('alertdialog', { name: isolated('Delete Table 1?') })).getByRole('button', { name: 'Delete table' }));
    await waitFor(() => {
      expect(callsTo(`DELETE ${BASE}/seating/tables/${T1}`)).toBe(1);
    });
  });

  it('rotates a long table with [ and ] (D-108): saved at once, announced, label upright', async () => {
    current = plan([table(T1, 1, { shape: 'RECT' }), table(T2, 2)]);
    let version = 3;
    const sent: Record<string, unknown>[] = [];
    api.routes.set(`PATCH ${BASE}/seating/tables/${T1}`, ({ init }) => {
      const body = bodyOf(init);
      sent.push(body);
      if (body.version !== version) return problem(409, 'STALE_VERSION', { currentVersion: version });
      version += 1;
      current = plan([table(T1, 1, { shape: 'RECT', rotation: Number(body.rotation), version }), table(T2, 2)]);
      return json(current.tables[0]);
    });
    renderApp(`${PAGE}?view=map`);
    const map = await screen.findByRole('region', { name: 'Floor map' });
    const node = within(map).getByRole('button', { name: isolated('Table 1, 0 of 10 seats taken') });
    node.focus();
    fireEvent.keyDown(node, { key: ']' });
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Table 1 rotated to 15°.'));
    });
    await waitFor(() => {
      expect(sent).toEqual([{ version: 3, rotation: 15 }]);
    });
    await waitFor(() => {
      expect(node).toHaveAttribute('data-rotation', '15');
    });
    expect(node).toHaveStyle({ transform: 'rotate(15deg)' });
    // The shape turns, the number doesn't: its box is counter-rotated.
    const number = within(node).getByText('1');
    expect(number.closest('[aria-hidden="true"]')).toHaveStyle({ transform: 'translate(-50%, -50%) rotate(-15deg)' });

    fireEvent.keyDown(node, { key: '[' });
    fireEvent.keyDown(node, { key: '[' });
    await waitFor(() => {
      expect(sent).toEqual([{ version: 3, rotation: 15 }, { version: 4, rotation: 0 }, { version: 5, rotation: 345 }]);
    });
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Table 1 rotated to 345°.'));
    });

    // A round table doesn't turn: told so, nothing saved.
    const round = within(map).getByRole('button', { name: isolated('Table 2, 0 of 10 seats taken') });
    round.focus();
    fireEvent.keyDown(round, { key: ']' });
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated("Table 2 is round, so it doesn't rotate."));
    });
    expect(callsTo(`PATCH ${BASE}/seating/tables/${T2}`)).toBe(0);
    expect(round).toHaveAttribute('data-rotation', '0');
  });

  it("rotates a venue item from the panel by steps and by an exact angle, and refuses one out of range", async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)], [], [stage]);
    let item = stage;
    const patches: Record<string, unknown>[] = [];
    api.routes.set(`PATCH ${BASE}/seating/venue-items/${ITEM}`, ({ init }) => {
      const body = bodyOf(init);
      patches.push(body);
      item = { ...item, rotation: Number(body.rotation), version: item.version + 1 };
      current = plan([table(T1, 1)], [], [item]);
      return json(item);
    });
    renderApp(`${PAGE}?view=map`);
    await user.click(await screen.findByRole('button', { name: isolated('Stage (venue item)') }));
    const panel = screen.getByRole('region', { name: 'Stage' });
    await user.click(within(panel).getByRole('button', { name: isolated('Rotate Stage 15° left') }));
    await waitFor(() => {
      expect(patches).toEqual([{ version: 2, rotation: 345 }]);
    });
    await waitFor(() => {
      expect(within(screen.getByRole('region', { name: 'Stage' })).getByRole('spinbutton', { name: 'Angle (°)' })).toHaveValue(345);
    });
    await user.click(within(screen.getByRole('region', { name: 'Stage' })).getByRole('button', { name: isolated('Rotate Stage 15° right') }));
    await waitFor(() => {
      expect(patches[1]).toEqual({ version: 3, rotation: 0 });
    });
    await waitFor(() => {
      expect(screen.getByRole('spinbutton', { name: 'Angle (°)' })).toHaveValue(0);
    });

    const angle = screen.getByRole('spinbutton', { name: 'Angle (°)' });
    await user.clear(angle);
    await user.type(angle, '400{Enter}');
    expect(await screen.findByText('Enter a whole number from 0 to 359.')).toBeInTheDocument();
    expect(patches).toHaveLength(2);
    await user.clear(angle);
    await user.type(angle, '90{Enter}');
    await waitFor(() => {
      expect(patches[2]).toEqual({ version: 4, rotation: 90 });
    });
    await waitFor(() => {
      expect(screen.getByRole('button', { name: isolated('Stage (venue item)') })).toHaveStyle({ transform: 'rotate(90deg)' });
    });
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Stage rotated to 90°.'));
    });
  });

  it('offers no rotation for a round table', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1)]);
    renderApp(`${PAGE}?view=map`);
    await user.click(within(await screen.findByRole('region', { name: 'Floor map' })).getByRole('button'));
    const panel = screen.getByRole('region', { name: 'Table 1' });
    expect(within(panel).queryByRole('button', { name: /Rotate/ })).toBeNull();
    expect(within(panel).queryByRole('spinbutton')).toBeNull();
  });

  it('renumbers by position in the reading direction', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1), table(T2, 2)]);
    let sent: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/tables/renumber`, ({ init }) => {
      sent = bodyOf(init);
      return json({ tables: [] });
    });
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Renumber by position' }));
    const confirm = await screen.findByRole('alertdialog', { name: 'Renumber the tables?' });
    expect(confirm).toHaveTextContent('Number the tables 1–2 from the top, reading left to right?');
    await user.click(within(confirm).getByRole('button', { name: 'Renumber' }));
    await waitFor(() => {
      expect(sent).toEqual({ readingDirection: 'LTR' });
    });
  });
});

describe('venue setup (D-95, SEAT-11)', () => {
  const SETUP = `${PAGE}/setup`;
  const suggestion: TableSuggestion = {
    tableCapacity: 12,
    attendingGuests: 240,
    awaitingGuests: 50,
    expectedGuests: 290,
    suggestedTables: 25,
    suggestedTablesForAttending: 20,
    existingTables: 2,
    existingSeats: 24,
    seatsTaken: 1,
    additionalTablesNeeded: 23,
  };

  beforeEach(() => {
    api.routes.set(`GET ${BASE}/seating/suggestion`, () => json(suggestion));
  });

  it('shows the suggestion, creates the inventory rows and saves the default size', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1, { capacity: 12, seatsTaken: 1, assignments: [{ guestId: RUTH, tableId: T1, tableNumber: 1, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }] }), table(T2, 2, { capacity: 12 })]);
    let rows: unknown;
    let size: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/tables/bulk-create`, ({ init }) => {
      rows = bodyOf(init).rows;
      return json({ tables: [table(T3, 3)] });
    });
    api.routes.set(`PATCH ${BASE}/seating`, ({ init }) => {
      size = bodyOf(init);
      return json({ planId: 'p', defaultTableCapacity: 10, maxTables: null, version: 6 });
    });
    renderApp(SETUP);
    expect(await screen.findByText(isolated("You expect 290 guests (240 attending, 50 haven't answered). At 12 per table that's 25 tables."))).toBeInTheDocument();
    expect(screen.getByText('Seats available: 24 at 2 tables · attending guests: 240.')).toBeInTheDocument();
    expect(screen.getByText('266 seats short: add 23 tables of 12.')).toBeInTheDocument();
    expect(screen.getByText(/2 round tables of 12/)).toHaveTextContent('(1 empty)');

    await user.type(screen.getByRole('spinbutton', { name: /^Tables \(row 1\)/ }), '20');
    await user.click(screen.getByRole('button', { name: '+ Add row' }));
    await user.type(screen.getByRole('spinbutton', { name: /^Tables \(row 2\)/ }), '1');
    const capacity2 = screen.getByRole('spinbutton', { name: /^Seats each \(row 2\)/ });
    await user.clear(capacity2);
    await user.type(capacity2, '24');
    await user.selectOptions(screen.getByRole('combobox', { name: 'Shape (row 2)' }), 'RECT');
    expect(screen.getByText(/^21 tables · 264 seats\./)).toHaveTextContent('With these, still 2 seats short: add 1 table of 12.');
    await user.click(screen.getByRole('button', { name: 'Create 21 tables' }));
    await waitFor(() => {
      expect(rows).toEqual([
        { count: 20, capacity: 12, shape: 'ROUND' },
        { count: 1, capacity: 24, shape: 'RECT' },
      ]);
    });

    const sizeField = screen.getByRole('spinbutton', { name: /^Seats per table/ });
    await user.clear(sizeField);
    await user.type(sizeField, '10');
    await user.click(screen.getByRole('button', { name: 'Save size' }));
    await waitFor(() => {
      expect(size).toEqual({ defaultTableCapacity: 10, version: 5 });
    });
  });

  it("sets and clears the hall's table limit, never below the tables it has, and explains a full hall (D-118)", async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1, { capacity: 12 }), table(T2, 2, { capacity: 12 })]);
    const sent: Record<string, unknown>[] = [];
    api.routes.set(`PATCH ${BASE}/seating`, ({ init }) => {
      const body = bodyOf(init);
      sent.push(body);
      if (body.maxTables === 2) return problem(409, 'HALL_TABLE_LIMIT_BELOW_TABLES', { maxTables: 2, tables: 3 });
      return json({ planId: 'p', defaultTableCapacity: 12, maxTables: body.maxTables ?? null, version: 6 });
    });
    renderApp(SETUP);
    const field = await screen.findByRole('spinbutton', { name: /^Max tables this hall fits/ });
    expect(field).toHaveAccessibleDescription(/Optional, from 1 to 150\./);

    // Below the 2 tables the plan has: refused before any request.
    await user.type(field, '1');
    await user.click(screen.getByRole('button', { name: 'Save limit' }));
    expect(await screen.findByText(/The plan already has 2 tables\. Remove empty tables first, or set at least 2\./)).toBeInTheDocument();
    expect(sent).toEqual([]);

    // A partner added a table meanwhile: the server refuses with the count it has.
    await user.clear(field);
    await user.type(field, '2');
    await user.click(screen.getByRole('button', { name: 'Save limit' }));
    expect(await screen.findByText(/The plan already has 3 tables\./)).toBeInTheDocument();

    await user.clear(field);
    await user.type(field, '4');
    await user.click(screen.getByRole('button', { name: 'Save limit' }));
    await waitFor(() => {
      expect(sent.at(-1)).toEqual({ maxTables: 4, version: 5 });
    });

    await user.clear(screen.getByRole('spinbutton', { name: /^Max tables this hall fits/ }));
    await user.click(screen.getByRole('button', { name: 'Save limit' }));
    await waitFor(() => {
      expect(sent.at(-1)).toEqual({ maxTables: null, version: 5 });
    });
  });

  it("stops the inventory at the hall limit, and shows the server's hall-full answer (D-118)", async () => {
    const user = userEvent.setup();
    current = { ...plan([table(T1, 1, { capacity: 12 }), table(T2, 2, { capacity: 12 })]), maxTables: 3 };
    api.routes.set(`POST ${BASE}/seating/tables/bulk-create`, () => problem(409, 'HALL_TABLE_LIMIT_REACHED', { maxTables: 3, tables: 3, requested: 1 }));
    renderApp(SETUP);
    expect(await screen.findByText('2 of 3 tables used.')).toBeInTheDocument();
    await user.type(screen.getByRole('spinbutton', { name: /^Tables \(row 1\)/ }), '2');
    await user.click(screen.getByRole('button', { name: 'Create 2 tables' }));
    expect(await screen.findByText(/The hall holds at most 3 tables\. Raise its table limit in the venue setup/)).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/seating/tables/bulk-create`)).toBe(0);

    // One more fits by the cached plan, but a partner took the last spot: the server's 409.
    const rowCount = screen.getByRole('spinbutton', { name: /^Tables \(row 1\)/ });
    await user.clear(rowCount);
    await user.type(rowCount, '1');
    await user.click(screen.getByRole('button', { name: 'Create 1 table' }));
    await waitFor(() => {
      expect(callsTo(`POST ${BASE}/seating/tables/bulk-create`)).toBe(1);
    });
    expect((await screen.findAllByRole('alert')).some((alert) => alert.textContent.includes('The hall holds at most 3 tables.'))).toBe(true);
  });

  it('removes empty tables highest number first, and removes none when one filled up meanwhile', async () => {
    const user = userEvent.setup();
    current = plan([table(T1, 1, { capacity: 12 }), table(T2, 2, { capacity: 12 }), table(T3, 3, { capacity: 12 })]);
    const sent: unknown[] = [];
    api.routes.set(`POST ${BASE}/seating/tables/bulk-delete`, ({ init }) => {
      sent.push(bodyOf(init).tableIds);
      return sent.length === 1 ? new Response(null, { status: 204 }) : problem(409, 'TABLE_NOT_EMPTY', { tableIds: [T3] });
    });
    renderApp(SETUP);
    await user.click(await screen.findByRole('button', { name: 'Remove empty tables of 12 (Round, 3 in all)…' }));
    let confirm = await screen.findByRole('alertdialog');
    const count = within(confirm).getByRole('spinbutton', { name: /^How many/ });
    await user.clear(count);
    await user.type(count, '2');
    expect(confirm).toHaveTextContent('Removes: Table 3, Table 2.');
    await user.click(within(confirm).getByRole('button', { name: 'Remove 2 tables' }));
    await waitFor(() => {
      expect(sent[0]).toEqual([T3, T2]);
    });

    await user.click(screen.getByRole('button', { name: 'Remove empty tables of 12 (Round, 3 in all)…' }));
    confirm = await screen.findByRole('alertdialog');
    await user.click(within(confirm).getByRole('button', { name: 'Remove 3 tables' }));
    expect(await screen.findByText(isolated('A guest was just seated at Table 3, so no table was removed.'))).toHaveAttribute('role', 'alert');
  });
});

describe('the printable map (SEAT-17)', () => {
  it('draws every table with its number and name, and lists the guests by table', async () => {
    current = plan(
      [table(T1, 3, { name: 'Cohen', nameSource: 'GROUPS', nameGroups: ['Cohen'], seatsTaken: 1, assignments: [{ guestId: AVI, tableId: T1, tableNumber: 3, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null }] })],
      [guest(AVI, 'Avi', 'Cohen', 'h2', 'The Cohens', { tableId: T1, tableNumber: 3 })],
      [{ id: ITEM, kind: 'STAGE', label: null, posX: 0, posY: 300, width: 400, height: 150, rotation: 90, version: 0 }],
    );
    renderApp(`${PAGE}/print`);
    const map = await screen.findByRole('region', { name: 'Floor map' });
    expect(within(map).getByText('3')).toHaveAttribute('data-table-number');
    // D-108: the print shows the angle; the label stays upright.
    expect(map.querySelector(`[data-map-node="item:${ITEM}"]`)).toHaveAttribute('data-rotation', '90');
    expect(map).toHaveTextContent('Stage');
    expect(within(map).queryByRole('button')).toBeNull();
    const list = screen.getByRole('region', { name: 'Tables and guests' });
    expect(within(list).getByRole('heading', { name: isolated('Table 3 · Cohen') })).toBeInTheDocument();
    expect(list).toHaveTextContent(isolated('Avi Cohen'));
    expect(screen.getByRole('button', { name: 'Print' })).toBeInTheDocument();
  });
});
