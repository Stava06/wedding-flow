// The AI seating assistant (UX.md §6.10a; API.md §B9a; SEAT-18…22, D-101…D-104, D-114) against the
// mocked BFF (src/test/api.ts): the toolbar entry, its disabled state and its fallback link; the
// three steps (step 1 closed with a summary, the default mode, step 3 with focus and
// aria-current); rule and pin CRUD with their conflicts, the instructions with the privacy hint and
// a stale save, create → poll → ready → apply with skipped seats, a failed run, a START_OVER apply
// refused as outdated, discard, the daily limit, the AI-off state, the read-only view, and no
// "ready" announcement for a past draft opened during a run; the D-115 table changes (added tables
// with no plan table at all, removed and enlarged ones, the map, the confirm text) and the undo of
// an apply, on the page and through the seating page's shared history; Fix warnings (SEAT-23): its
// card only while the plan has warnings, the warnings and moves in the review, the confirm, the
// result, and NOTHING_TO_FIX without a retry.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { SeatingGuest, SeatingPlan, SeatingPreferences, SeatingSuggestion, SeatingTable } from '../api/generated/model';
import { api, callsTo, json, problem, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const PAGE = `/weddings/${WEDDING_ID}/seating/suggest`;
const T1 = '0190a1b2-0000-7000-8000-0000000000a1';
const T2 = '0190a1b2-0000-7000-8000-0000000000a2';
const RUTH = '0190a1b2-0000-7000-8000-0000000000b1';
const DAN = '0190a1b2-0000-7000-8000-0000000000b2';
const AVI = '0190a1b2-0000-7000-8000-0000000000b3';
const S1 = '0190a1b2-0000-7000-8000-0000000000c1';
const RULE = '0190a1b2-0000-7000-8000-0000000000d1';
const PIN = '0190a1b2-0000-7000-8000-0000000000d2';

function table(id: string, number: number, overrides: Partial<SeatingTable> = {}): SeatingTable {
  return { id, number, name: `Table ${String(number)}`, nameSource: 'NUMBER', nameGroups: [], coupleTable: false, capacity: 10, shape: 'ROUND', posX: 0, posY: 0, rotation: 0, seatsTaken: 0, version: 1, assignments: [], ...overrides };
}

function guest(guestId: string, firstName: string, lastName: string, householdId: string, householdName: string, extra: Partial<SeatingGuest> = {}): SeatingGuest {
  return { guestId, firstName, lastName, householdId, householdName, ageGroup: 'ADULT', needsSeat: true, rsvpStatus: 'ATTENDING', tableId: null, tableNumber: null, tags: [], broughtByGuestId: null, broughtByName: null, side: null, relation: null, relationType: null, ...extra };
}

/** Ruth and Dan Levi (one household) unseated; Avi Cohen seated at Table 2. */
function seatingPlan(): SeatingPlan {
  const seat = { guestId: AVI, tableId: T2, tableNumber: 2, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null };
  return {
    planId: 'p',
    defaultTableCapacity: 10,
    maxTables: null,
    planVersion: 4,
    tables: [table(T1, 1), table(T2, 2, { seatsTaken: 1, assignments: [seat] })],
    guests: [guest(RUTH, 'Ruth', 'Levi', 'h-levi', 'The Levi family'), guest(DAN, 'Dan', 'Levi', 'h-levi', 'The Levi family'), guest(AVI, 'Avi', 'Cohen', 'h-cohen', 'The Cohens', { tableId: T2, tableNumber: 2 })],
    venueItems: [],
  };
}

function suggestion(overrides: Partial<SeatingSuggestion> = {}): SeatingSuggestion {
  return {
    id: S1,
    status: 'READY',
    mode: 'FILL_EMPTY',
    errorCode: null,
    summary: 'The Levi family sits together at Table 1.',
    planChanged: false,
    assignments: [
      { guestId: RUTH, tableId: T1, tableNumber: 1, currentTableId: null },
      { guestId: DAN, tableId: T1, tableNumber: 1, currentTableId: null },
    ],
    unplaced: [],
    tableNotes: [{ tableId: T1, tableNumber: 1, note: 'A family table.' }],
    repaired: 1,
    addedTables: [],
    removedTableIds: [],
    capacityChanges: [],
    tableNames: [],
    moves: [],
    warnings: [],
    createdAt: new Date().toISOString(),
    finishedAt: new Date().toISOString(),
    appliedAt: null,
    ...overrides,
  };
}

const bodyOf = (init: RequestInit) => JSON.parse(typeof init.body === 'string' ? init.body : '{}') as Record<string, unknown>;

let prefs: SeatingPreferences;

beforeEach(() => {
  api.setCsrfCookie();
  prefs = { instructions: null, version: 4, rules: [], pins: [], aiSuggestionsAvailable: true };
  api.routes.set(`GET ${BASE}/seating`, () => json(seatingPlan()));
  api.routes.set(`GET ${BASE}/seating/preferences`, () => json(prefs));
  api.routes.set(`GET ${BASE}/seating/suggestions`, () => json({ aiSuggestionsAvailable: true, items: [] }));
});

/** Opens step 1, "Tell it what matters" (closed by default). */
async function openPreferences(user: ReturnType<typeof userEvent.setup>) {
  const step = (await screen.findByRole('heading', { name: /Tell it what matters/ })).closest('li') as HTMLElement;
  await user.click(within(step).getByRole('button', { name: 'Add or edit' }));
  return step;
}

/** Picks an option in one blank of a rule or table-choice dialog: search, then the option in its group. */
async function pick(user: ReturnType<typeof userEvent.setup>, scope: HTMLElement, label: string, option: string) {
  const blank = within(scope).getByRole('group', { name: label });
  const box = within(blank).getByRole('searchbox');
  await user.clear(box);
  await user.type(box, option.slice(0, 3));
  await user.click(within(blank).getByRole('option', { name: isolated(option) }));
  // The pick becomes a chip with "Change", which takes focus.
  expect(within(scope).getByRole('group', { name: label })).toHaveTextContent(isolated(option));
}

describe('the toolbar entry (owner: "I dont see any option for AI assistent yet")', () => {
  it('links to the assistant when the server has AI suggestions', async () => {
    renderApp(`/weddings/${WEDDING_ID}/seating`);
    const link = await screen.findByRole('link', { name: /AI seating assistant/ });
    expect(link).toHaveAttribute('href', PAGE);
  });

  it('stays visible but disabled, with the reason, when the server has no API key', async () => {
    prefs = { ...prefs, aiSuggestionsAvailable: false };
    renderApp(`/weddings/${WEDDING_ID}/seating`);
    const button = await screen.findByRole('button', { name: /AI seating assistant/ });
    expect(button).toHaveAttribute('aria-disabled', 'true');
    expect(button).toHaveAccessibleDescription('AI suggestions are off on this server.');
    expect(screen.queryByRole('link', { name: /AI seating assistant/ })).not.toBeInTheDocument();
  });

  it('falls back to a plain link when the preferences fail to load', async () => {
    api.routes.set(`GET ${BASE}/seating/preferences`, () => problem(500, 'INTERNAL_ERROR'));
    renderApp(`/weddings/${WEDDING_ID}/seating`);
    const link = await screen.findByRole('link', { name: /AI seating assistant/ }, { timeout: 4000 });
    expect(link).toHaveAttribute('href', PAGE);
  });

  it('says how to turn AI drafts on, and keeps rules usable, when the server has none', async () => {
    const user = userEvent.setup();
    prefs = { ...prefs, aiSuggestionsAvailable: false };
    renderApp(PAGE);
    expect(await screen.findByText('AI drafts are turned off on this server.')).toBeInTheDocument();
    expect(screen.getByText(/WF_SEATING_AI_PROVIDER/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Create a seating draft' })).not.toBeInTheDocument();
    await openPreferences(user);
    expect(screen.getByRole('button', { name: 'Add rule' })).toBeInTheDocument();
  });
});

describe('preferences (D-104)', () => {
  it('adds a keep-together rule between a household and a guest, and removes it', async () => {
    const user = userEvent.setup();
    let sent: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/rules`, ({ init }) => {
      sent = bodyOf(init);
      prefs = {
        ...prefs,
        rules: [{ id: RULE, kind: 'TOGETHER', a: { type: 'HOUSEHOLD', id: 'h-levi', label: 'The Levi family' }, b: { type: 'GUEST', id: AVI, label: 'Avi Cohen' }, createdAt: '2026-12-21T10:00:00Z' }],
      };
      return json(prefs.rules[0], 201);
    });
    api.routes.set(`DELETE ${BASE}/seating/rules/${RULE}`, () => {
      prefs = { ...prefs, rules: [] };
      return new Response(null, { status: 204 });
    });
    renderApp(PAGE);
    await openPreferences(user);
    await user.click(await screen.findByRole('button', { name: 'Add rule' }));
    const dialog = await screen.findByRole('dialog', { name: 'Add a rule' });
    // A sentence filled in from the top: together or apart, who, with whom (one each).
    expect(within(dialog).getByRole('radio', { name: 'Keep together' })).toBeChecked();
    expect(within(dialog).getByText('For example, a couple, or best friends.')).toBeInTheDocument();
    const who = within(dialog).getByRole('group', { name: 'Who' });
    const list = within(who).getByRole('listbox');
    expect(within(list).getByText('Households (2)')).toBeInTheDocument();
    expect(within(list).getByText('Guests (3)')).toBeInTheDocument();
    expect(within(list).queryByText(/\(guest\)|\(household\)/)).toBeNull();
    await user.type(within(who).getByRole('searchbox'), 'levi');
    expect(within(list).getByText('Households (1)')).toBeInTheDocument();
    expect(within(list).getByText('Guests (2)')).toBeInTheDocument();
    await user.click(within(list).getByRole('option', { name: isolated('The Levi family') }));
    expect(within(dialog).getByRole('button', { name: isolated('Change The Levi family') })).toHaveFocus();
    await pick(user, dialog, 'With whom', 'Avi Cohen');
    expect(within(dialog).getByText(isolated('Keep The Levi family and Avi Cohen together'))).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Add rule' }));
    await waitFor(() => {
      expect(sent).toEqual({ kind: 'TOGETHER', a: { type: 'HOUSEHOLD', id: 'h-levi' }, b: { type: 'GUEST', id: AVI } });
    });
    const line = await screen.findByText(isolated('Keep The Levi family and Avi Cohen together'));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: isolated('Remove rule: Keep The Levi family and Avi Cohen together') }));
    await waitFor(() => {
      expect(line).not.toBeInTheDocument();
    });
    expect(callsTo(`DELETE ${BASE}/seating/rules/${RULE}`)).toBe(1);
  });

  it('asks for both blanks, never offers the same subject twice, changes a pick, and explains an existing rule', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/seating/rules`, () => problem(409, 'SEATING_RULE_EXISTS'));
    renderApp(PAGE);
    await openPreferences(user);
    await user.click(await screen.findByRole('button', { name: 'Add rule' }));
    const dialog = await screen.findByRole('dialog', { name: 'Add a rule' });
    // Nothing picked: each blank says so, and nothing is sent.
    await user.click(within(dialog).getByRole('button', { name: 'Add rule' }));
    expect(within(within(dialog).getByRole('group', { name: 'Who' })).getByText('Choose one from the list.')).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/seating/rules`)).toBe(0);
    await user.click(within(dialog).getByRole('radio', { name: 'Keep apart' }));
    await pick(user, dialog, 'Who', 'Ruth Levi');
    // The second blank (now "Away from whom") doesn't offer the guest picked in the first.
    const second = within(dialog).getByRole('group', { name: 'Away from whom' });
    expect(within(second).queryByRole('option', { name: isolated('Ruth Levi') })).toBeNull();
    await pick(user, dialog, 'Away from whom', 'Dan Levi');
    expect(within(dialog).getByText(isolated('Keep Ruth Levi and Dan Levi apart'))).toBeInTheDocument();
    // "Change" empties the blank again and puts focus in its search field.
    await user.click(within(dialog).getByRole('button', { name: isolated('Change Dan Levi') }));
    expect(within(within(dialog).getByRole('group', { name: 'Away from whom' })).getByRole('searchbox')).toHaveFocus();
    await pick(user, dialog, 'Away from whom', 'Dan Levi');
    await user.click(within(dialog).getByRole('button', { name: 'Add rule' }));
    expect(await within(dialog).findByText('These two already have a rule.')).toBeInTheDocument();
  });

  it('pins a guest to a table, shows a deleted subject as such, and removes the pin', async () => {
    const user = userEvent.setup();
    let sent: Record<string, unknown> | undefined;
    prefs = {
      ...prefs,
      rules: [{ id: RULE, kind: 'APART', a: { type: 'TAG', id: 'tag-x', label: null }, b: { type: 'GUEST', id: AVI, label: 'Avi Cohen' }, createdAt: '2026-12-21T10:00:00Z' }],
    };
    api.routes.set(`POST ${BASE}/seating/pins`, ({ init }) => {
      sent = bodyOf(init);
      prefs = {
        ...prefs,
        pins: [{ id: PIN, subject: { type: 'GUEST', id: RUTH, label: 'Ruth Levi' }, tableId: T1, tableNumber: 1, venueItemId: null, venueItemKind: null, venueItemLabel: null, createdAt: '2026-12-21T10:00:00Z' }],
      };
      return json(prefs.pins[0], 201);
    });
    api.routes.set(`DELETE ${BASE}/seating/pins/${PIN}`, () => {
      prefs = { ...prefs, pins: [] };
      return new Response(null, { status: 204 });
    });
    renderApp(PAGE);
    expect(await screen.findByText('1 rule')).toBeInTheDocument();
    await openPreferences(user);
    expect(await screen.findByText('Its guest or group was deleted, so this does nothing.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Add table choice' }));
    const dialog = await screen.findByRole('dialog', { name: 'Choose where someone sits' });
    await pick(user, dialog, 'Who', 'Ruth Levi');
    const where = within(dialog).getByRole('group', { name: 'Where' });
    expect(within(where).getByText('Tables (2)')).toBeInTheDocument();
    await pick(user, dialog, 'Where', 'Table 1');
    expect(within(dialog).getByText(isolated('Seat Ruth Levi at Table 1'))).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Add' }));
    await waitFor(() => {
      expect(sent).toEqual({ subject: { type: 'GUEST', id: RUTH }, tableId: T1 });
    });
    expect(await screen.findByText(isolated('Seat Ruth Levi at Table 1'))).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: isolated('Remove table choice: Seat Ruth Levi at Table 1') }));
    expect(await screen.findByText(/^None yet\. For example: “Seat Grandma Rivka/)).toBeInTheDocument();
  });

  it('saves the instructions with the plan version, under an always-visible privacy hint, and reloads after a stale save', async () => {
    const user = userEvent.setup();
    const sent: Record<string, unknown>[] = [];
    let stale = false;
    api.routes.set(`PATCH ${BASE}/seating/preferences`, ({ init }) => {
      sent.push(bodyOf(init));
      if (stale) {
        prefs = { ...prefs, instructions: 'Kids near the parents', version: 6 };
        return problem(409, 'STALE_VERSION', { currentVersion: 6 });
      }
      prefs = { ...prefs, instructions: 'Older guests away from the speakers', version: 5 };
      return json(prefs);
    });
    renderApp(PAGE);
    await openPreferences(user);
    const box = await screen.findByRole('textbox', { name: 'Instructions for the AI' });
    expect(box).toHaveAccessibleDescription(/sent to our AI provider, as written/);
    await user.type(box, 'Older guests away from the speakers');
    expect(screen.getByText('Not saved yet. The next draft uses the saved text.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Save instructions' }));
    await waitFor(() => {
      expect(sent[0]).toEqual({ instructions: 'Older guests away from the speakers', version: 4 });
    });
    stale = true;
    const saved = await screen.findByDisplayValue('Older guests away from the speakers');
    await user.type(saved, '!');
    await user.click(screen.getByRole('button', { name: 'Save instructions' }));
    expect(await screen.findByText('Someone else changed the instructions. Their version is shown now.')).toBeInTheDocument();
    expect(await screen.findByDisplayValue('Kids near the parents')).toBeInTheDocument();
    expect(sent[1]).toMatchObject({ version: 5 });
  });

  it('is read-only for a VIEWER', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    prefs = { ...prefs, instructions: 'Kids near the parents' };
    const user = userEvent.setup();
    renderApp(PAGE);
    const step = (await screen.findByRole('heading', { name: /Tell it what matters/ })).closest('li') as HTMLElement;
    await user.click(within(step).getByRole('button', { name: 'Show' }));
    expect(await screen.findByText('Kids near the parents')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add rule' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Create a seating draft' })).not.toBeInTheDocument();
    expect(screen.getByText('Only owners and editors can create a draft.')).toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: 'Instructions for the AI' })).not.toBeInTheDocument();
  });
});

describe('suggest, review and apply (D-103)', () => {
  it('generates, polls until ready, shows the draft against the plan, and applies it with the skipped seats listed', async () => {
    const user = userEvent.setup();
    let polls = 0;
    let sent: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/suggestions`, ({ init }) => {
      sent = bodyOf(init);
      return json(suggestion({ status: 'PENDING', summary: null, assignments: [], tableNotes: [], repaired: 0, finishedAt: null }), 202);
    });
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => {
      polls += 1;
      if (polls === 1) return json(suggestion({ status: 'RUNNING', summary: null, assignments: [], tableNotes: [], repaired: 0, finishedAt: null }));
      return json(
        suggestion({
          assignments: [
            { guestId: RUTH, tableId: T1, tableNumber: 1, currentTableId: null },
            { guestId: DAN, tableId: T1, tableNumber: 1, currentTableId: null },
          ],
          unplaced: [],
        }),
      );
    });
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () => json({ suggestionId: S1, seated: 1, unseated: 0, skipped: [{ guestId: DAN, reason: 'NO_ROOM' }], planChanged: true, addedTables: [], removedTables: [], capacityChanges: [], seatChanges: [{ guestId: RUTH, fromTableId: null, toTableId: T1 }] }));
    const { router } = renderApp(PAGE);
    expect(await screen.findByRole('radio', { name: 'Fill empty seats' })).toBeChecked();
    expect(screen.getByRole('heading', { name: /Create a draft/ }).closest('li')).toHaveAttribute('aria-current', 'step');
    await user.click(screen.getByRole('button', { name: 'Create a seating draft' }));
    await waitFor(() => {
      expect(sent).toEqual({ mode: 'FILL_EMPTY' });
    });
    expect(await screen.findByText('Creating your draft…')).toBeInTheDocument();
    expect(screen.getByText(/up to about a minute, or longer with a local AI model/)).toBeInTheDocument();
    expect(router.state.location.search).toBe(`?suggestion=${S1}`);
    expect(screen.queryByRole('button', { name: 'Create a seating draft' })).not.toBeInTheDocument();

    const draft = await screen.findByRole('region', { name: /Review and apply/ });
    await waitFor(
      () => {
        expect(draft).toHaveTextContent('Seats 3 of 3 guests');
      },
      { timeout: 4000 },
    );
    // Step 3 is current now, and has focus.
    const heading = within(draft).getByRole('heading', { level: 2 });
    expect(heading.closest('li')).toHaveAttribute('aria-current', 'step');
    expect(heading).toHaveFocus();
    expect(draft).toHaveTextContent(isolated('“Fill empty seats” · 2 newly seated · 0 moves'));
    expect(draft).toHaveTextContent('The rule checker changed 1 seat so that every rule is kept.');
    expect(draft).toHaveTextContent('The Levi family sits together at Table 1.');
    const one = within(draft).getByRole('region', { name: isolated('Table 1') });
    expect(one).toHaveTextContent('+2 new');
    expect(one).toHaveTextContent('A family table.');
    expect(within(one).getByText(isolated('Ruth Levi')).closest('li')).toHaveAttribute('data-change', 'new');
    // Avi stays at Table 2: FILL_EMPTY keeps every current seat.
    const two = within(draft).getByRole('region', { name: isolated('Table 2') });
    expect(within(two).getByText(isolated('Avi Cohen')).closest('li')).toHaveAttribute('data-change', 'kept');

    const before = callsTo(`GET ${BASE}/seating`);
    await user.click(within(draft).getByRole('button', { name: 'Apply draft' }));
    const result = await screen.findByText(isolated("1 guest seated. 1 couldn't be seated because the plan changed."), { selector: 'p' });
    expect(result.closest('[role="status"]')).toHaveTextContent(isolated('Dan Levi (No table had room)'));
    await waitFor(() => {
      expect(callsTo(`GET ${BASE}/seating`)).toBeGreaterThan(before);
    });
    await waitFor(() => {
      expect(document.querySelector('[role="status"][aria-live="polite"]')).toHaveTextContent(/1 guest seated/);
    });
    expect(screen.getByRole('heading', { name: /Seating applied/ })).toHaveFocus();
    expect(screen.getByRole('link', { name: 'Go to the seating plan' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/seating`);
  }, 10_000);

  it('shows a failed run in plain words and tries again in the same mode', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion({ status: 'FAILED', mode: 'START_OVER', errorCode: 'AI_UNAVAILABLE', assignments: [], tableNotes: [], summary: null })));
    let sent: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/suggestions`, ({ init }) => {
      sent = bodyOf(init);
      return json(suggestion({ id: '0190a1b2-0000-7000-8000-0000000000c2', status: 'PENDING' }), 202);
    });
    api.routes.set(`GET ${BASE}/seating/suggestions/0190a1b2-0000-7000-8000-0000000000c2`, () => json(suggestion({ id: '0190a1b2-0000-7000-8000-0000000000c2', status: 'RUNNING' })));
    renderApp(`${PAGE}?suggestion=${S1}`);
    expect(await screen.findByText("The AI service didn't answer. Try again in a few minutes.")).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Try “Start over” again' }));
    await waitFor(() => {
      expect(sent).toEqual({ mode: 'START_OVER' });
    });
  });

  it('refuses a START_OVER draft after the plan changed: confirm, 409 suggestion-outdated, Apply disabled, Suggest again offered', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion({ mode: 'START_OVER' })));
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () => problem(409, 'SUGGESTION_OUTDATED'));
    renderApp(`${PAGE}?suggestion=${S1}`);
    const draft = await screen.findByRole('region', { name: /Review and apply/ });
    await user.click(await within(draft).findByRole('button', { name: 'Apply draft' }));
    const confirm = await screen.findByRole('alertdialog', { name: 'Replace the current seating?' });
    expect(confirm).toHaveTextContent('This replaces the current seats of 1 guest.');
    await user.click(within(confirm).getByRole('button', { name: 'Apply draft' }));
    expect(await within(draft).findByText('The seating changed since this was made. Suggest again to include your changes.')).toBeInTheDocument();
    expect(within(draft).getByRole('button', { name: 'Apply draft' })).toHaveAttribute('aria-disabled', 'true');
    expect(within(draft).getByRole('button', { name: 'Create a new draft' })).toBeInTheDocument();
  });

  it('says an already applied or discarded suggestion is gone (suggestion-not-ready)', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion()));
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () => problem(409, 'SUGGESTION_NOT_READY', { suggestionStatus: 'APPLIED' }));
    renderApp(`${PAGE}?suggestion=${S1}`);
    await user.click(await screen.findByRole('button', { name: 'Apply draft' }));
    expect(await screen.findByText('This suggestion was already applied or discarded.', { selector: 'p' })).toBeInTheDocument();
  });

  it('discards a draft', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion()));
    api.routes.set(`DELETE ${BASE}/seating/suggestions/${S1}`, () => new Response(null, { status: 204 }));
    const { router } = renderApp(`${PAGE}?suggestion=${S1}`);
    await user.click(await screen.findByRole('button', { name: 'Discard' }));
    await waitFor(() => {
      expect(document.querySelector('[data-draft]')).toBeNull();
    });
    // Back to step 2, which takes focus.
    expect(screen.getByRole('heading', { name: /Create a draft/ })).toHaveFocus();
    expect(callsTo(`DELETE ${BASE}/seating/suggestions/${S1}`)).toBe(1);
    expect(router.state.location.search).toBe('');
  });

  it('says when the daily limit is used up, with the wait from Retry-After', async () => {
    const user = userEvent.setup();
    api.routes.set(
      `POST ${BASE}/seating/suggestions`,
      () =>
        new Response(JSON.stringify({ type: 'https://weddingflow.test/problems/rate-limited', title: 'x', status: 429, code: 'RATE_LIMITED' }), {
          status: 429,
          headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '600' },
        }),
    );
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Create a seating draft' }));
    expect(await screen.findByText(isolated("You've asked for 10 suggestions today. You can ask again in about 10 minutes."))).toBeInTheDocument();
  });

  it('opens the running suggestion on suggestion-in-progress', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/seating/suggestions`, () => problem(409, 'SUGGESTION_IN_PROGRESS', { suggestionId: S1 }));
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion({ status: 'RUNNING' })));
    const { router } = renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Create a seating draft' }));
    expect(await screen.findByText('Creating your draft…')).toBeInTheDocument();
    expect(router.state.location.search).toBe(`?suggestion=${S1}`);
  });

  it('does not announce "ready" when a past draft is opened while another run is in progress', async () => {
    const user = userEvent.setup();
    const PAST = '0190a1b2-0000-7000-8000-0000000000c0';
    api.routes.set(`GET ${BASE}/seating/suggestions`, () =>
      json({
        aiSuggestionsAvailable: true,
        items: [
          { id: S1, status: 'RUNNING', mode: 'FILL_EMPTY', errorCode: null, createdAt: new Date().toISOString(), finishedAt: null, appliedAt: null },
          { id: PAST, status: 'READY', mode: 'START_OVER', errorCode: null, createdAt: '2026-12-20T10:00:00Z', finishedAt: '2026-12-20T10:01:00Z', appliedAt: null },
        ],
      }),
    );
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion({ status: 'RUNNING' })));
    api.routes.set(`GET ${BASE}/seating/suggestions/${PAST}`, () => json(suggestion({ id: PAST, mode: 'START_OVER' })));
    renderApp(`${PAGE}?suggestion=${S1}`);
    expect(await screen.findByText('Creating your draft…')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'History (2)' }));
    await user.click(screen.getByRole('button', { name: /^Open draft: .*Start over/ }));
    expect(await screen.findByText('Seats 2 of 3 guests')).toBeInTheDocument();
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(document.querySelector('[role="status"][aria-live="polite"]')).not.toHaveTextContent('Your draft is ready');
  });
});

describe('the guided steps (D-114)', () => {
  it('starts with step 1 closed and a summary, and picks Start over when nobody is seated yet', async () => {
    const user = userEvent.setup();
    const plan = seatingPlan();
    api.routes.set(`GET ${BASE}/seating`, () =>
      json({ ...plan, tables: plan.tables.map((one) => ({ ...one, seatsTaken: 0, assignments: [] })), guests: plan.guests.map((one) => ({ ...one, tableId: null, tableNumber: null })) }),
    );
    renderApp(PAGE);
    expect(await screen.findByRole('radio', { name: 'Start over' })).toBeChecked();
    expect(screen.getByText('Nothing yet. You can skip this step.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add rule' })).not.toBeInTheDocument();
    const toggle = screen.getByRole('button', { name: 'Add or edit' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    await user.click(toggle);
    expect(screen.getByRole('button', { name: 'Close' })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('heading', { name: /Tell it what matters/ }).closest('li')).toHaveAttribute('aria-current', 'step');
    expect(screen.getByText(/^None yet\. For example: “Keep Dana and Avi apart”/)).toBeInTheDocument();
  });

  it('sums up what step 1 holds while it is closed', async () => {
    prefs = {
      ...prefs,
      instructions: 'Kids near the parents',
      rules: [{ id: RULE, kind: 'APART', a: { type: 'GUEST', id: RUTH, label: 'Ruth Levi' }, b: { type: 'GUEST', id: AVI, label: 'Avi Cohen' }, createdAt: '2026-12-21T10:00:00Z' }],
      pins: [{ id: PIN, subject: { type: 'GUEST', id: RUTH, label: 'Ruth Levi' }, tableId: T1, tableNumber: 1, venueItemId: null, venueItemKind: null, venueItemLabel: null, createdAt: '2026-12-21T10:00:00Z' }],
    };
    renderApp(PAGE);
    expect(await screen.findByText('1 rule · 1 table choice · other wishes written')).toBeInTheDocument();
  });
});

describe('table changes in the draft (D-115)', () => {
  const NOA = '0190a1b2-0000-7000-8000-0000000000b4';
  const N1 = '0190a1b2-0000-7000-8000-0000000000e1';
  const showMaps = () => {
    vi.stubGlobal('matchMedia', (query: string) => ({ matches: true, media: query, addEventListener: () => undefined, removeEventListener: () => undefined }));
  };
  const added = (tableId: string, number: number, capacity = 10) => ({
    tableId,
    number,
    name: `Table ${String(number)}`,
    nameSource: 'NUMBER' as const,
    nameGroups: [],
    capacity,
    shape: 'ROUND' as const,
    posX: (number - 1) * 200,
    posY: 0,
  });

  it('seats everyone at added tables when the plan has none (owner: "it didnt created anything")', async () => {
    showMaps();
    const user = userEvent.setup();
    // The owner's case: no table at all, 18 attending guests, a START_OVER draft on 4 new tables.
    const people = Array.from({ length: 18 }, (_, index) => {
      const id = `0190a1b2-0000-7000-8000-0000000001${String(index).padStart(2, '0')}`;
      return guest(id, `Guest${String(index)}`, 'Test', `h-${String(index % 6)}`, `House ${String(index % 6)}`);
    });
    const ids = ['0190a1b2-0000-7000-8000-0000000000f1', '0190a1b2-0000-7000-8000-0000000000f2', '0190a1b2-0000-7000-8000-0000000000f3', '0190a1b2-0000-7000-8000-0000000000f4'];
    api.routes.set(`GET ${BASE}/seating`, () => json({ ...seatingPlan(), tables: [], guests: people }));
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () =>
      json(
        suggestion({
          mode: 'START_OVER',
          summary: 'Four tables for everyone.',
          assignments: people.map((person, index) => ({ guestId: person.guestId, tableId: ids[Math.floor(index / 5)] ?? '', tableNumber: Math.floor(index / 5) + 1, currentTableId: null })),
          tableNotes: [{ tableId: ids[0] ?? '', tableNumber: 1, note: 'Guest0 Test and House 0 at Table 1.' }],
          addedTables: ids.map((id, index) => added(id, index + 1)),
        }),
      ),
    );
    renderApp(`${PAGE}?suggestion=${S1}`);
    const draft = await screen.findByRole('region', { name: /Review and apply/ });
    await waitFor(() => {
      expect(draft).toHaveTextContent('Seats 18 of 18 guests');
    });
    expect(draft).toHaveTextContent(isolated('“Start over” · 18 newly seated · 0 moves · adds 4 tables'));
    const one = within(draft).getByRole('region', { name: isolated('Table 1, new table') });
    expect(one).toHaveTextContent('New');
    expect(one).toHaveTextContent('+5 new');
    expect(within(one).getByText(isolated('Guest0 Test'), { selector: 'bdi' }).closest('li')).toHaveAttribute('data-change', 'new');
    expect(one).toHaveTextContent('Guest0 Test and House 0 at Table 1.');
    expect(within(draft).getByRole('region', { name: isolated('Table 4, new table') })).toHaveTextContent('+3 new');
    expect(within(draft).getByText('A table the draft adds')).toBeInTheDocument();
    // The floor map draws the four new tables, each marked in text.
    await user.click(within(draft).getByRole('button', { name: 'Show on the floor map' }));
    const map = within(draft).getByRole('region', { name: 'Floor map of the draft' });
    expect(map.querySelectorAll('[data-mark="new"]')).toHaveLength(4);
    expect(map).toHaveTextContent(isolated('Table 1, 5 of 10 seats taken (New)'));
  });

  it('names each table as the draft leaves it, and shows a rectangle the draft adds as one (D-120)', async () => {
    showMaps();
    const user = userEvent.setup();
    const base = seatingPlan();
    const cohens = { name: 'The Cohens', nameSource: 'GROUPS' as const, nameGroups: ['The Cohens'] };
    api.routes.set(`GET ${BASE}/seating`, () => json({ ...base, tables: [base.tables[0], { ...base.tables[1], ...cohens }] }));
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () =>
      json(
        suggestion({
          mode: 'START_OVER',
          assignments: [
            { guestId: RUTH, tableId: T2, tableNumber: 2, currentTableId: null },
            { guestId: DAN, tableId: T2, tableNumber: 2, currentTableId: null },
            { guestId: AVI, tableId: N1, tableNumber: 3, currentTableId: T2 },
          ],
          tableNotes: [],
          addedTables: [{ ...added(N1, 3, 5), ...cohens, shape: 'RECT' }],
          tableNames: [
            { tableId: T1, name: 'Table 1', nameSource: 'NUMBER', nameGroups: [] },
            { tableId: T2, name: 'The Levi family', nameSource: 'GROUPS', nameGroups: ['The Levi family'] },
            { tableId: N1, ...cohens },
          ],
        }),
      ),
    );
    renderApp(`${PAGE}?suggestion=${S1}`);
    const draft = await screen.findByRole('region', { name: /Review and apply/ });
    const two = await within(draft).findByRole('region', { name: isolated('Table 2 · The Levi family') });
    expect(two.querySelector('[data-table-name]')).toHaveTextContent(isolated('Named The Levi family'));
    expect(two).not.toHaveTextContent('The Cohens');
    const three = within(draft).getByRole('region', { name: isolated('Table 3 · The Cohens, new table') });
    expect(three).toHaveTextContent('1 / 5');
    expect(three).toHaveTextContent('A rectangular table');
    await user.click(within(draft).getByRole('button', { name: 'Show on the floor map' }));
    const map = within(draft).getByRole('region', { name: 'Floor map of the draft' });
    expect(map.querySelector(`[data-map-node="table:${N1}"]`)).toHaveAttribute('data-shape', 'RECT');
    expect(map.querySelector(`[data-map-node="table:${T2}"]`)).toHaveAttribute('data-shape', 'ROUND');
    expect(map).toHaveTextContent('The Levi family');
  });

  it('lists removed and enlarged tables, states them before applying, and undoes the apply', async () => {
    showMaps();
    const user = userEvent.setup();
    const base = seatingPlan();
    const planNow: SeatingPlan = { ...base, guests: [...base.guests, guest(NOA, 'Noa', 'Peretz', 'h-peretz', 'The Peretz family')] };
    api.routes.set(`GET ${BASE}/seating`, () => json(planNow));
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () =>
      json(
        suggestion({
          mode: 'START_OVER',
          assignments: [
            { guestId: RUTH, tableId: T2, tableNumber: 2, currentTableId: null },
            { guestId: DAN, tableId: T2, tableNumber: 2, currentTableId: null },
            { guestId: AVI, tableId: T2, tableNumber: 2, currentTableId: T2 },
            { guestId: NOA, tableId: N1, tableNumber: 3, currentTableId: null },
          ],
          tableNotes: [],
          addedTables: [added(N1, 3, 8)],
          removedTableIds: [T1],
          capacityChanges: [{ tableId: T2, tableNumber: 2, from: 10, to: 12, reason: 'HOUSEHOLD_TOGETHER' }],
        }),
      ),
    );
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () =>
      json({
        suggestionId: S1,
        seated: 3,
        unseated: 0,
        skipped: [],
        planChanged: true,
        addedTables: [{ tableId: N1, number: 3, capacity: 8, shape: 'ROUND', posX: 400, posY: 0 }],
        removedTables: [{ id: T1, number: 1, capacity: 10, shape: 'ROUND', posX: 0, posY: 0, rotation: 0, groupTagId: null, groupIndex: null }],
        capacityChanges: [{ tableId: T2, from: 10, to: 12, version: 2 }],
        seatChanges: [
          { guestId: RUTH, fromTableId: null, toTableId: T2 },
          { guestId: DAN, fromTableId: null, toTableId: T2 },
          { guestId: NOA, fromTableId: null, toTableId: N1 },
        ],
      }),
    );
    renderApp(`${PAGE}?suggestion=${S1}`);
    const draft = await screen.findByRole('region', { name: /Review and apply/ });
    await waitFor(() => {
      expect(draft).toHaveTextContent(isolated('“Start over” · 3 newly seated · 0 moves · adds 1 table · removes 1 table · enlarges 1 table'));
    });
    expect(within(draft).getByRole('region', { name: isolated('Table 3, new table') })).toHaveTextContent(isolated('Noa Peretz'));
    const two = within(draft).getByRole('region', { name: isolated('Table 2') });
    expect(two).toHaveTextContent(isolated('10 → 12 seats'));
    expect(two).toHaveTextContent('More seats so a family can sit together');
    expect(within(draft).getByRole('heading', { name: 'The table this draft removes' })).toBeInTheDocument();
    expect(within(draft).getByLabelText(isolated('Table 1, will be removed'))).toHaveTextContent('Will be removed');
    expect(within(draft).queryByRole('region', { name: isolated('Table 1') })).toBeNull();
    for (const legend of ['A table the draft adds', "Will be removed (it's empty)", 'Gets more seats']) expect(within(draft).getByText(legend)).toBeInTheDocument();
    expect(draft).toHaveTextContent('Applying adds and removes these tables');
    await user.click(within(draft).getByRole('button', { name: 'Show on the floor map' }));
    const map = within(draft).getByRole('region', { name: 'Floor map of the draft' });
    expect([...map.querySelectorAll('[data-mark]')].map((node) => node.getAttribute('data-mark')).sort()).toEqual(['enlarged', 'new', 'removed']);

    await user.click(within(draft).getByRole('button', { name: 'Apply draft' }));
    const confirm = await screen.findByRole('alertdialog', { name: 'Replace the current seating?' });
    expect(confirm).toHaveTextContent(isolated('Adds 1 table: Table 3.'));
    expect(confirm).toHaveTextContent(isolated('Removes 1 empty table: Table 1.'));
    expect(confirm).toHaveTextContent(isolated('Gives more seats to Table 2 (10 → 12).'));
    expect(confirm).toHaveTextContent('You can undo it afterwards.');
    await user.click(within(confirm).getByRole('button', { name: 'Apply draft' }));
    expect(await screen.findByText(isolated('3 guests seated. 1 table added. 1 table removed. 1 table enlarged.'), { selector: 'p' })).toBeInTheDocument();

    // Undo: unseat what the apply wrote, delete the new table, put the removed one back, lower the raise.
    const order: string[] = [];
    for (const guestId of [RUTH, DAN, NOA]) {
      api.routes.set(`DELETE ${BASE}/seating/assignments/${guestId}`, () => {
        order.push('unassign');
        return new Response(null, { status: 204 });
      });
    }
    let deleted: unknown;
    api.routes.set(`POST ${BASE}/seating/tables/bulk-delete`, ({ init }) => {
      order.push('bulk-delete');
      deleted = bodyOf(init).tableIds;
      return new Response(null, { status: 204 });
    });
    let restored: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/restore`, ({ init }) => {
      order.push('restore');
      restored = bodyOf(init);
      return json({ tables: [table(T1, 1)], tableIds: [{ ref: T1, id: T1 }], seatedGuestIds: [], skipped: [], renumbered: [], coupleTableDropped: false });
    });
    let patched: Record<string, unknown> | undefined;
    api.routes.set(`PATCH ${BASE}/seating/tables/${T2}`, ({ init }) => {
      order.push('patch');
      patched = bodyOf(init);
      return json(table(T2, 2, { version: 3 }));
    });
    await user.click(screen.getByRole('button', { name: 'Undo this apply' }));
    expect(await screen.findByText('The apply was undone. The seating and the tables are back as they were.', { selector: 'p' })).toBeInTheDocument();
    expect(order).toEqual(['unassign', 'unassign', 'unassign', 'bulk-delete', 'restore', 'patch']);
    const unassigned = api.fetch.mock.calls.filter(([, init]) => init?.method === 'DELETE').map(([input]) => (typeof input === 'string' ? input : input instanceof URL ? input.href : input.url));
    expect(unassigned).toEqual([
      expect.stringContaining(`/assignments/${RUTH}?fromTableId=${T2}`),
      expect.stringContaining(`/assignments/${DAN}?fromTableId=${T2}`),
      expect.stringContaining(`/assignments/${NOA}?fromTableId=${N1}`),
    ]);
    expect(deleted).toEqual([N1]);
    expect(restored).toEqual({ tables: [{ id: T1, number: 1, name: null, capacity: 10, shape: 'ROUND', posX: 0, posY: 0, rotation: 0, coupleTable: false, groupTagId: null, groupIndex: null }], assignments: [] });
    // The apply's own version of the raised table (2), not a stale one.
    expect(patched).toEqual({ capacity: 10, version: 2 });
    expect(screen.queryByRole('button', { name: 'Undo this apply' })).toBeNull();
  }, 10_000);

  it('makes the apply one step of the seating page\'s history, so Back undoes it there', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion()));
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () =>
      json({ suggestionId: S1, seated: 1, unseated: 0, skipped: [], planChanged: true, addedTables: [], removedTables: [], capacityChanges: [], seatChanges: [{ guestId: RUTH, fromTableId: null, toTableId: T1 }] }),
    );
    renderApp(`${PAGE}?suggestion=${S1}`);
    await user.click(await screen.findByRole('button', { name: 'Apply draft' }));
    expect(await screen.findByRole('button', { name: 'Undo this apply' })).toBeInTheDocument();
    await user.click(screen.getByRole('link', { name: 'Go to the seating plan' }));
    expect(await screen.findByRole('button', { name: 'Back (undo: apply the AI draft)' })).toBeEnabled();
  });
});

describe('fix warnings (SEAT-23)', () => {
  const ELI = '0190a1b2-0000-7000-8000-0000000000b5';
  const attention = (guestId: string, tableId: string, tableNumber: number, needsAttention = false) => ({ guestId, tableId, tableNumber, takesSeat: true, needsAttention, attentionReason: needsAttention ? 'DECLINED' : null, attentionSince: null });

  /** Table 1 (2 seats) holds Avi, Ruth and Dan after late replies; Eli declined but still sits at Table 2. */
  function warnedPlan(): SeatingPlan {
    const base = seatingPlan();
    return {
      ...base,
      tables: [
        table(T1, 1, { capacity: 2, seatsTaken: 3, assignments: [attention(AVI, T1, 1), attention(RUTH, T1, 1), attention(DAN, T1, 1)] }),
        table(T2, 2, { seatsTaken: 1, assignments: [attention(ELI, T2, 2, true)] }),
      ],
      guests: [
        guest(RUTH, 'Ruth', 'Levi', 'h-levi', 'The Levi family', { tableId: T1, tableNumber: 1 }),
        guest(DAN, 'Dan', 'Levi', 'h-levi', 'The Levi family', { tableId: T1, tableNumber: 1 }),
        guest(AVI, 'Avi', 'Cohen', 'h-cohen', 'The Cohens', { tableId: T1, tableNumber: 1 }),
        guest(ELI, 'Eli', 'Mor', 'h-mor', 'The Mors', { tableId: T2, tableNumber: 2, rsvpStatus: 'DECLINED' }),
      ],
    };
  }

  function fixDraft(): SeatingSuggestion {
    return suggestion({
      mode: 'FIX_WARNINGS',
      summary: null,
      repaired: 0,
      tableNotes: [],
      assignments: [
        { guestId: RUTH, tableId: T2, tableNumber: 2, currentTableId: T1 },
        { guestId: DAN, tableId: T2, tableNumber: 2, currentTableId: T1 },
      ],
      moves: [
        { guestId: ELI, fromTableId: T2, fromTableNumber: 2, toTableId: null, toTableNumber: null, reason: 'DECLINED', note: null },
        { guestId: RUTH, fromTableId: T1, fromTableNumber: 1, toTableId: T2, toTableNumber: 2, reason: 'OVER_CAPACITY', note: 'The Levi family moves together.' },
        { guestId: DAN, fromTableId: T1, fromTableNumber: 1, toTableId: T2, toTableNumber: 2, reason: 'OVER_CAPACITY', note: null },
      ],
      warnings: [
        { kind: 'OVER_CAPACITY', tableId: T1, tableNumber: 1, guestId: null, seats: 3, capacity: 2, fixed: true },
        { kind: 'DECLINED', tableId: T2, tableNumber: 2, guestId: ELI, seats: 1, capacity: 10, fixed: true },
      ],
    });
  }

  it('is offered only while the plan has warnings, and creates a FIX_WARNINGS draft', async () => {
    const user = userEvent.setup();
    const { unmount } = renderApp(PAGE);
    expect(await screen.findByRole('radio', { name: 'Fill empty seats' })).toBeInTheDocument();
    expect(screen.queryByRole('radio', { name: 'Fix warnings' })).toBeNull();
    unmount();

    api.routes.set(`GET ${BASE}/seating`, () => json(warnedPlan()));
    let sent: Record<string, unknown> | undefined;
    api.routes.set(`POST ${BASE}/seating/suggestions`, ({ init }) => {
      sent = bodyOf(init);
      return json(suggestion({ mode: 'FIX_WARNINGS', status: 'PENDING' }), 202);
    });
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion({ mode: 'FIX_WARNINGS', status: 'RUNNING' })));
    renderApp(PAGE);
    const fix = await screen.findByRole('radio', { name: 'Fix warnings' });
    expect(fix).toHaveAccessibleDescription(/Moves as few guests as it can/);
    await user.click(fix);
    await user.click(screen.getByRole('button', { name: 'Create a seating draft' }));
    await waitFor(() => {
      expect(sent).toEqual({ mode: 'FIX_WARNINGS' });
    });
  });

  it('lists the warnings and every change with its reason, confirms, applies and reports the moves', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating`, () => json(warnedPlan()));
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(fixDraft()));
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () =>
      json({
        suggestionId: S1,
        seated: 2,
        unseated: 1,
        skipped: [],
        planChanged: false,
        addedTables: [],
        removedTables: [],
        capacityChanges: [],
        seatChanges: [
          { guestId: ELI, fromTableId: T2, toTableId: null },
          { guestId: RUTH, fromTableId: T1, toTableId: T2 },
          { guestId: DAN, fromTableId: T1, toTableId: T2 },
        ],
      }),
    );
    renderApp(`${PAGE}?suggestion=${S1}`);
    const draft = await screen.findByRole('region', { name: /Review and apply/ });
    await waitFor(() => {
      expect(draft).toHaveTextContent('Fixes 2 of 2 warnings');
    });
    expect(draft).toHaveTextContent(isolated('“Fix warnings” · 2 moves · frees 1 seat'));
    const warnings = within(draft).getByRole('region', { name: 'Warnings on the plan (2)' });
    expect(warnings).toHaveTextContent(isolated('Fixed: Table 1 has 3 guests for 2 seats'));
    expect(warnings).toHaveTextContent(isolated("Fixed: Eli Mor isn't coming but still has a seat at Table 2"));
    const changes = within(draft).getByRole('region', { name: 'The changes (3)' });
    expect(changes).toHaveTextContent(isolated('Ruth Levi: Table 1 → Table 2'));
    expect(changes).toHaveTextContent('Off a table that was over capacity');
    expect(changes).toHaveTextContent('The Levi family moves together.');
    expect(changes).toHaveTextContent(isolated('Eli Mor: No seat (was at Table 2)'));
    expect(changes).toHaveTextContent("Isn't coming, so the seat is freed");
    // The draft's tables: Ruth and Dan moved to Table 2, Avi stays at Table 1, Eli is gone.
    const two = within(draft).getByRole('region', { name: isolated('Table 2') });
    expect(within(two).getByText(isolated('Ruth Levi')).closest('li')).toHaveAttribute('data-change', 'moved');
    expect(within(two).queryByText(isolated('Eli Mor'))).toBeNull();
    const one = within(draft).getByRole('region', { name: isolated('Table 1') });
    expect(within(one).getByText(isolated('Avi Cohen')).closest('li')).toHaveAttribute('data-change', 'kept');

    await user.click(within(draft).getByRole('button', { name: 'Apply draft' }));
    const confirm = await screen.findByRole('alertdialog', { name: 'Apply these fixes?' });
    expect(confirm).toHaveTextContent('Moves 2 guests to other tables.');
    expect(confirm).toHaveTextContent("Frees the seat of 1 guest who isn't coming.");
    expect(confirm).toHaveTextContent('You can undo it afterwards.');
    await user.click(within(confirm).getByRole('button', { name: 'Apply draft' }));
    expect(await screen.findByText(isolated('2 guests moved. 1 seat freed.'), { selector: 'p' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Undo this apply' })).toBeInTheDocument();
  });

  it('refuses the draft after the plan changed, like Start over', async () => {
    api.routes.set(`GET ${BASE}/seating`, () => json(warnedPlan()));
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json({ ...fixDraft(), planChanged: true }));
    renderApp(`${PAGE}?suggestion=${S1}`);
    const draft = await screen.findByRole('region', { name: /Review and apply/ });
    expect(await within(draft).findByText('The seating changed since this was made. Suggest again to include your changes.')).toBeInTheDocument();
    expect(within(draft).getByRole('button', { name: 'Apply draft' })).toHaveAttribute('aria-disabled', 'true');
  });

  it('says there is nothing to fix, without a retry', async () => {
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion({ status: 'FAILED', mode: 'FIX_WARNINGS', errorCode: 'NOTHING_TO_FIX', assignments: [], tableNotes: [], summary: null })));
    renderApp(`${PAGE}?suggestion=${S1}`);
    expect(await screen.findByText('The seating plan has no warnings to fix.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Try “Fix warnings” again/ })).toBeNull();
  });
});
