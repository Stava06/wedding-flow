// The AI seating assistant (UX.md §6.10a; API.md §B9a; SEAT-18…22, D-101…D-104) against the mocked
// BFF (src/test/api.ts): the toolbar entry and its disabled state, rule and pin CRUD with their
// conflicts, the instructions with the privacy hint and a stale save, generate → poll → ready →
// apply with skipped seats, a failed run, a START_OVER apply refused as outdated, discard, the daily
// limit, and the read-only view.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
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
  return { guestId, firstName, lastName, householdId, householdName, ageGroup: 'ADULT', needsSeat: true, rsvpStatus: 'ATTENDING', tableId: null, tableNumber: null, tags: [], broughtByGuestId: null, broughtByName: null, ...extra };
}

/** Ruth and Dan Levi (one household) unseated; Avi Cohen seated at Table 2. */
function seatingPlan(): SeatingPlan {
  const seat = { guestId: AVI, tableId: T2, tableNumber: 2, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null };
  return {
    planId: 'p',
    defaultTableCapacity: 10,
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

/** Picks an option in one of the subject or place comboboxes. */
async function pick(user: ReturnType<typeof userEvent.setup>, scope: HTMLElement, label: RegExp, option: string) {
  const box = within(scope).getByRole('combobox', { name: label });
  await user.clear(box);
  await user.type(box, option.slice(0, 3));
  await user.click(await screen.findByRole('option', { name: isolated(option) }));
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

  it('keeps rules and instructions usable on the page but offers no Suggest when off', async () => {
    prefs = { ...prefs, aiSuggestionsAvailable: false };
    renderApp(PAGE);
    expect(await screen.findByText(/AI suggestions are turned off on this server/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Add rule' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Suggest seating' })).not.toBeInTheDocument();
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
    await user.click(await screen.findByRole('button', { name: 'Add rule' }));
    const dialog = await screen.findByRole('dialog', { name: 'Add a seating rule' });
    await pick(user, dialog, /^First guest or group/, 'The Levi family (household)');
    await pick(user, dialog, /^Second guest or group/, 'Avi Cohen (guest)');
    await user.click(within(dialog).getByRole('button', { name: 'Add rule' }));
    await waitFor(() => {
      expect(sent).toEqual({ kind: 'TOGETHER', a: { type: 'HOUSEHOLD', id: 'h-levi' }, b: { type: 'GUEST', id: AVI } });
    });
    const line = await screen.findByText(isolated('Keep The Levi family (household) and Avi Cohen (guest) together'));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: isolated('Remove rule: Keep The Levi family (household) and Avi Cohen (guest) together') }));
    await waitFor(() => {
      expect(line).not.toBeInTheDocument();
    });
    expect(callsTo(`DELETE ${BASE}/seating/rules/${RULE}`)).toBe(1);
  });

  it('explains an existing rule and the same subject twice, without a request for the latter', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/seating/rules`, () => problem(409, 'SEATING_RULE_EXISTS'));
    renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Add rule' }));
    const dialog = await screen.findByRole('dialog', { name: 'Add a seating rule' });
    await user.click(within(dialog).getByRole('radio', { name: 'Keep apart' }));
    await pick(user, dialog, /^First guest or group/, 'Ruth Levi (guest)');
    await pick(user, dialog, /^Second guest or group/, 'Ruth Levi (guest)');
    await user.click(within(dialog).getByRole('button', { name: 'Add rule' }));
    expect(await within(dialog).findByText('Pick two different guests or groups.')).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/seating/rules`)).toBe(0);
    await pick(user, dialog, /^Second guest or group/, 'Dan Levi (guest)');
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
    expect(await screen.findByText('Its guest or group was deleted, so this does nothing.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Add table preference' }));
    const dialog = await screen.findByRole('dialog', { name: 'Seat a guest or group at a table' });
    await pick(user, dialog, /^Guest or group/, 'Ruth Levi (guest)');
    await pick(user, dialog, /^Table or venue item/, 'Table 1');
    await user.click(within(dialog).getByRole('button', { name: 'Add' }));
    await waitFor(() => {
      expect(sent).toEqual({ subject: { type: 'GUEST', id: RUTH }, tableId: T1 });
    });
    expect(await screen.findByText(isolated('Ruth Levi (guest) at Table 1'))).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: isolated('Remove table preference: Ruth Levi (guest) at Table 1') }));
    expect(await screen.findByText('No table preferences yet.')).toBeInTheDocument();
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
    const box = await screen.findByRole('textbox', { name: 'Instructions' });
    expect(box).toHaveAccessibleDescription(/sent to our AI provider, as written/);
    await user.type(box, 'Older guests away from the speakers');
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
    renderApp(PAGE);
    expect(await screen.findByText('Kids near the parents')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add rule' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Suggest seating' })).not.toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: 'Instructions' })).not.toBeInTheDocument();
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
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () => json({ suggestionId: S1, seated: 1, unseated: 0, skipped: [{ guestId: DAN, reason: 'NO_ROOM' }], planChanged: true, addedTables: [], removedTables: [], capacityChanges: [] }));
    const { router } = renderApp(PAGE);
    expect(await screen.findByRole('radio', { name: 'Fill empty seats' })).toBeChecked();
    await user.click(screen.getByRole('button', { name: 'Suggest seating' }));
    await waitFor(() => {
      expect(sent).toEqual({ mode: 'FILL_EMPTY' });
    });
    expect(await screen.findByText('Planning your seating…')).toBeInTheDocument();
    expect(router.state.location.search).toBe(`?suggestion=${S1}`);
    expect(screen.queryByRole('button', { name: 'Suggest seating' })).not.toBeInTheDocument();

    const draft = await screen.findByRole('region', { name: 'Draft: Fill empty seats' }, { timeout: 4000 });
    expect(draft).toHaveTextContent(isolated('Seats 2 guests (2 new, 0 moved) · 0 not seated · the rule checker adjusted 1 seat'));
    expect(draft).toHaveTextContent('The Levi family sits together at Table 1.');
    const one = within(draft).getByRole('region', { name: isolated('Table 1') });
    expect(one).toHaveTextContent('+2 new');
    expect(one).toHaveTextContent('A family table.');
    expect(within(one).getByText(isolated('Ruth Levi')).closest('li')).toHaveAttribute('data-change', 'new');
    // Avi stays at Table 2: FILL_EMPTY keeps every current seat.
    const two = within(draft).getByRole('region', { name: isolated('Table 2') });
    expect(within(two).getByText(isolated('Avi Cohen')).closest('li')).toHaveAttribute('data-change', 'kept');

    const before = callsTo(`GET ${BASE}/seating`);
    await user.click(within(draft).getByRole('button', { name: 'Apply' }));
    const result = await screen.findByText(isolated("1 guest seated. 1 couldn't be seated because the plan changed."), { selector: 'p' });
    expect(result.closest('[role="status"]')).toHaveTextContent(isolated('Dan Levi (No room left)'));
    await waitFor(() => {
      expect(callsTo(`GET ${BASE}/seating`)).toBeGreaterThan(before);
    });
    await waitFor(() => {
      expect(document.querySelector('[role="status"][aria-live="polite"]')).toHaveTextContent(/1 guest seated/);
    });
    expect(screen.getByRole('link', { name: 'Open the seating plan' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/seating`);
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
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    await waitFor(() => {
      expect(sent).toEqual({ mode: 'START_OVER' });
    });
  });

  it('refuses a START_OVER draft after the plan changed: confirm, 409 suggestion-outdated, Apply disabled, Suggest again offered', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion({ mode: 'START_OVER' })));
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () => problem(409, 'SUGGESTION_OUTDATED'));
    renderApp(`${PAGE}?suggestion=${S1}`);
    const draft = await screen.findByRole('region', { name: 'Draft: Start over' });
    await user.click(within(draft).getByRole('button', { name: 'Apply' }));
    const confirm = await screen.findByRole('alertdialog', { name: 'Replace the current seating?' });
    expect(confirm).toHaveTextContent('This replaces the current seats of 1 guest.');
    await user.click(within(confirm).getByRole('button', { name: 'Apply' }));
    expect(await within(draft).findByText('The seating changed since this was made. Suggest again to include your changes.')).toBeInTheDocument();
    expect(within(draft).getByRole('button', { name: 'Apply' })).toHaveAttribute('aria-disabled', 'true');
    expect(within(draft).getByRole('button', { name: 'Suggest again' })).toBeInTheDocument();
  });

  it('says an already applied or discarded suggestion is gone (suggestion-not-ready)', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion()));
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () => problem(409, 'SUGGESTION_NOT_READY', { suggestionStatus: 'APPLIED' }));
    renderApp(`${PAGE}?suggestion=${S1}`);
    await user.click(await screen.findByRole('button', { name: 'Apply' }));
    expect(await screen.findByText('This suggestion was already applied or discarded.', { selector: 'p' })).toBeInTheDocument();
  });

  it('discards a draft', async () => {
    const user = userEvent.setup();
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion()));
    api.routes.set(`DELETE ${BASE}/seating/suggestions/${S1}`, () => new Response(null, { status: 204 }));
    const { router } = renderApp(`${PAGE}?suggestion=${S1}`);
    await user.click(await screen.findByRole('button', { name: 'Discard' }));
    await waitFor(() => {
      expect(screen.queryByRole('region', { name: /^Draft/ })).not.toBeInTheDocument();
    });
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
    await user.click(await screen.findByRole('button', { name: 'Suggest seating' }));
    expect(await screen.findByText(isolated("You've asked for 10 suggestions today. You can ask again in about 10 minutes."))).toBeInTheDocument();
  });

  it('opens the running suggestion on suggestion-in-progress', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/seating/suggestions`, () => problem(409, 'SUGGESTION_IN_PROGRESS', { suggestionId: S1 }));
    api.routes.set(`GET ${BASE}/seating/suggestions/${S1}`, () => json(suggestion({ status: 'RUNNING' })));
    const { router } = renderApp(PAGE);
    await user.click(await screen.findByRole('button', { name: 'Suggest seating' }));
    expect(await screen.findByText('Planning your seating…')).toBeInTheDocument();
    expect(router.state.location.search).toBe(`?suggestion=${S1}`);
  });
});
