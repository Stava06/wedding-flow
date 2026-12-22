// The AI seating assistant (UX.md §6.10a; API.md §B9a; SEAT-18…22, D-101…D-104, D-114) against the
// mocked BFF (src/test/api.ts): the toolbar entry, its disabled state and its fallback link; the
// three steps (step 1 closed with a summary, the default mode, step 3 with focus and
// aria-current); rule and pin CRUD with their conflicts, the instructions with the privacy hint and
// a stale save, create → poll → ready → apply with skipped seats, a failed run, a START_OVER apply
// refused as outdated, discard, the daily limit, the AI-off state, the read-only view, and no
// "ready" announcement for a past draft opened during a run.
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
    await pick(user, dialog, /^Keep/, 'The Levi family (household)');
    await pick(user, dialog, /^And/, 'Avi Cohen (guest)');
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

  it('explains an existing rule and the same subject twice, without a request for the latter', async () => {
    const user = userEvent.setup();
    api.routes.set(`POST ${BASE}/seating/rules`, () => problem(409, 'SEATING_RULE_EXISTS'));
    renderApp(PAGE);
    await openPreferences(user);
    await user.click(await screen.findByRole('button', { name: 'Add rule' }));
    const dialog = await screen.findByRole('dialog', { name: 'Add a rule' });
    await user.click(within(dialog).getByRole('radio', { name: 'Apart' }));
    await pick(user, dialog, /^Keep/, 'Ruth Levi (guest)');
    await pick(user, dialog, /^And/, 'Ruth Levi (guest)');
    await user.click(within(dialog).getByRole('button', { name: 'Add rule' }));
    expect(await within(dialog).findByText('Pick two different guests or groups.')).toBeInTheDocument();
    expect(callsTo(`POST ${BASE}/seating/rules`)).toBe(0);
    await pick(user, dialog, /^And/, 'Dan Levi (guest)');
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
    await pick(user, dialog, /^Seat/, 'Ruth Levi (guest)');
    await pick(user, dialog, /^At a table/, 'Table 1');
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
    api.routes.set(`POST ${BASE}/seating/suggestions/${S1}/apply`, () => json({ suggestionId: S1, seated: 1, unseated: 0, skipped: [{ guestId: DAN, reason: 'NO_ROOM' }], planChanged: true, addedTables: [], removedTables: [], capacityChanges: [] }));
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
