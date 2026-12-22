import { describe, expect, it } from 'vitest';
import type { SeatingGuest, SeatingPlan, SeatingSuggestion, SeatingTable } from './generated/model';
import { draftPreview, failureKey, parseSubjectKey, planHasWarnings, pollInterval, retryable, subjectChoices, subjectKey } from './seatingAi';

function table(id: string, number: number, extra: Partial<SeatingTable> = {}): SeatingTable {
  return { id, number, name: `Table ${String(number)}`, nameSource: 'NUMBER', nameGroups: [], coupleTable: false, capacity: 4, shape: 'ROUND', posX: 0, posY: 0, rotation: 0, seatsTaken: 0, version: 1, assignments: [], ...extra };
}

function guest(guestId: string, householdId: string, extra: Partial<SeatingGuest> = {}): SeatingGuest {
  return { guestId, firstName: guestId, lastName: null, householdId, householdName: `House ${householdId}`, ageGroup: 'ADULT', needsSeat: true, rsvpStatus: 'ATTENDING', tableId: null, tableNumber: null, tags: [], broughtByGuestId: null, broughtByName: null, side: null, relation: null, relationType: null, ...extra };
}

const seat = (guestId: string, tableId: string, needsAttention = false) => ({ guestId, tableId, tableNumber: 1, takesSeat: true, needsAttention, attentionReason: null, attentionSince: null });

function suggestion(mode: SeatingSuggestion['mode'], assignments: SeatingSuggestion['assignments']): SeatingSuggestion {
  return { id: 's', status: 'READY', mode, errorCode: null, summary: null, planChanged: false, assignments, unplaced: [], tableNotes: [{ tableId: 't1', tableNumber: 1, note: 'Family' }], repaired: 0, addedTables: [], removedTableIds: [], capacityChanges: [], tableNames: [], moves: [], warnings: [], createdAt: '', finishedAt: null, appliedAt: null };
}

/** a seated at t1, b seated at t2 (flagged: declined after seating), c and an infant d unseated, e declined at t2. */
function plan(): SeatingPlan {
  return {
    planId: 'p',
    defaultTableCapacity: 4,
    maxTables: null,
    planVersion: 1,
    tables: [table('t1', 1, { seatsTaken: 1, assignments: [seat('a', 't1')] }), table('t2', 2, { seatsTaken: 2, assignments: [seat('b', 't2', true), seat('e', 't2')] })],
    guests: [
      guest('a', 'h1', { tableId: 't1' }),
      guest('b', 'h2', { tableId: 't2', rsvpStatus: 'ATTENDING' }),
      guest('c', 'h1'),
      guest('d', 'h1', { ageGroup: 'INFANT', needsSeat: false }),
      guest('e', 'h3', { tableId: 't2', rsvpStatus: 'DECLINED' }),
    ],
    venueItems: [],
  };
}

describe('draftPreview (API.md §B9a modes)', () => {
  it('FILL_EMPTY keeps every seat and adds the draft: new seats counted, infants without a seat not counted', () => {
    const current = plan();
    const preview = draftPreview(current, current.tables, suggestion('FILL_EMPTY', [
      { guestId: 'c', tableId: 't1', tableNumber: 1, currentTableId: null },
      { guestId: 'd', tableId: 't1', tableNumber: 1, currentTableId: null },
    ]));
    const [one, two] = preview.tables;
    expect(one?.seats.map((entry) => [entry.guestId, entry.change])).toEqual([['a', 'kept'], ['c', 'new'], ['d', 'new']]);
    expect(one?.table.seatsTaken).toBe(2);
    expect(one?.newCount).toBe(2);
    expect(one?.note).toBe('Family');
    expect(two?.seats.map((entry) => entry.guestId)).toEqual(['b', 'e']);
    expect(preview).toMatchObject({ newSeats: 2, moves: 0, unseated: [], seatedAfter: 5 });
  });

  it('START_OVER keeps flagged and non-attending seats, moves the rest, and lists who loses a seat', () => {
    const current = plan();
    const preview = draftPreview(current, current.tables, suggestion('START_OVER', [{ guestId: 'c', tableId: 't2', tableNumber: 2, currentTableId: null }]));
    expect(preview.tables[0]?.seats).toEqual([]);
    expect(preview.tables[1]?.seats.map((entry) => [entry.guestId, entry.change])).toEqual([['b', 'kept'], ['e', 'kept'], ['c', 'new']]);
    expect(preview.unseated).toEqual(['a']);

    const moved = draftPreview(current, current.tables, suggestion('START_OVER', [{ guestId: 'a', tableId: 't2', tableNumber: 2, currentTableId: 't1' }]));
    expect(moved.tables[1]?.seats.find((entry) => entry.guestId === 'a')).toMatchObject({ change: 'moved', fromTableId: 't1' });
    expect(moved.moves).toBe(1);
    expect(moved.unseated).toEqual([]);
  });

  it('counts the seats at tables the draft adds, with no plan table at all (owner: "it didnt created anything")', () => {
    const people = ['g1', 'g2', 'g3', 'g4'].map((id) => guest(id, `h-${id}`));
    const empty: SeatingPlan = { planId: 'p', defaultTableCapacity: 10, maxTables: null, planVersion: 1, tables: [], guests: people, venueItems: [] };
    const draft: SeatingSuggestion = {
      ...suggestion('START_OVER', [
        { guestId: 'g1', tableId: 'n1', tableNumber: 1, currentTableId: null },
        { guestId: 'g2', tableId: 'n1', tableNumber: 1, currentTableId: null },
        { guestId: 'g3', tableId: 'n2', tableNumber: 2, currentTableId: null },
        { guestId: 'g4', tableId: 'n2', tableNumber: 2, currentTableId: null },
      ]),
      tableNotes: [],
      addedTables: [
        { tableId: 'n2', number: 2, name: 'Table 2', nameSource: 'NUMBER', nameGroups: [], capacity: 10, shape: 'ROUND', posX: 200, posY: 0 },
        { tableId: 'n1', number: 1, name: 'Table 1', nameSource: 'NUMBER', nameGroups: [], capacity: 10, shape: 'RECT', posX: 0, posY: 0 },
      ],
    };
    const preview = draftPreview(empty, empty.tables, draft);
    expect(preview.tables.map((entry) => [entry.table.id, entry.change, entry.table.seatsTaken])).toEqual([['n1', 'added', 2], ['n2', 'added', 2]]);
    expect(preview.tables[0]?.table).toMatchObject({ number: 1, shape: 'RECT', capacity: 10 });
    expect(preview).toMatchObject({ newSeats: 4, moves: 0, seatedAfter: 4, added: 2, removed: [], enlarged: 0 });
  });

  it('names each kept table as the draft leaves it (D-120), but keeps a name the couple typed', () => {
    const current = plan();
    current.tables = [
      table('t1', 1, { name: 'House h1', nameSource: 'GROUPS', nameGroups: ['House h1'], seatsTaken: 1, assignments: [seat('a', 't1')] }),
      table('t2', 2, { name: 'Head table', nameSource: 'CUSTOM' }),
    ];
    const draft: SeatingSuggestion = {
      ...suggestion('START_OVER', [{ guestId: 'a', tableId: 't2', tableNumber: 2, currentTableId: 't1' }, { guestId: 'c', tableId: 't1', tableNumber: 1, currentTableId: null }]),
      tableNames: [
        { tableId: 't1', name: 'House h3 & House h1', nameSource: 'GROUPS', nameGroups: ['House h3', 'House h1'] },
        { tableId: 't2', name: 'House h1', nameSource: 'GROUPS', nameGroups: ['House h1'] },
      ],
    };
    const preview = draftPreview(current, current.tables, draft);
    expect(preview.tables[0]?.table).toMatchObject({ name: 'House h3 & House h1', nameSource: 'GROUPS', nameGroups: ['House h3', 'House h1'] });
    expect(preview.tables[1]?.table).toMatchObject({ name: 'Head table', nameSource: 'CUSTOM' });
    expect(current.tables[0]?.name).toBe('House h1');
  });

  it('FIX_WARNINGS keeps every seat but the declined ones it frees, and moves the guests it lists (SEAT-23)', () => {
    const current = plan();
    const draft = {
      ...suggestion('FIX_WARNINGS', [{ guestId: 'a', tableId: 't2', tableNumber: 2, currentTableId: 't1' }]),
      moves: [
        { guestId: 'e', fromTableId: 't2', fromTableNumber: 2, toTableId: null, toTableNumber: null, reason: 'DECLINED' as const, note: null },
        { guestId: 'a', fromTableId: 't1', fromTableNumber: 1, toTableId: 't2', toTableNumber: 2, reason: 'OVER_CAPACITY' as const, note: null },
      ],
    };
    const preview = draftPreview(current, current.tables, draft);
    expect(preview.moves).toBe(1);
    expect(preview.newSeats).toBe(0);
    expect(preview.unseated).toEqual(['e']);
    const two = preview.tables.find((entry) => entry.table.id === 't2');
    expect(two?.seats.map((seat) => [seat.guestId, seat.change])).toEqual([
      ['a', 'moved'],
      ['b', 'kept'],
    ]);
  });

  it('sees a warning in a table over capacity or a seat that needs attention', () => {
    const current = plan();
    expect(planHasWarnings(current)).toBe(true);
    const calm = { ...current, tables: current.tables.map((entry) => ({ ...entry, assignments: entry.assignments.map((a) => ({ ...a, needsAttention: false })) })) };
    expect(planHasWarnings(calm)).toBe(false);
    expect(planHasWarnings({ ...calm, tables: [table('t9', 9, { capacity: 1, seatsTaken: 2 })] })).toBe(true);
  });

  it('lists a removed plan table apart, and raises a kept table with the reason', () => {
    const current = plan();
    const draft: SeatingSuggestion = {
      ...suggestion('START_OVER', [
        { guestId: 'a', tableId: 't2', tableNumber: 2, currentTableId: 't1' },
        { guestId: 'c', tableId: 't2', tableNumber: 2, currentTableId: null },
      ]),
      removedTableIds: ['t1'],
      capacityChanges: [{ tableId: 't2', tableNumber: 2, from: 4, to: 6, reason: 'HOUSEHOLD_TOGETHER' }],
    };
    const preview = draftPreview(current, current.tables, draft);
    expect(preview.tables.map((entry) => entry.table.id)).toEqual(['t2']);
    expect(preview.tables[0]?.table.capacity).toBe(6);
    expect(preview.tables[0]?.raise).toEqual({ from: 4, to: 6, reason: 'HOUSEHOLD_TOGETHER' });
    expect(preview.removed.map((entry) => [entry.table.id, entry.change, entry.raise])).toEqual([['t1', 'removed', null]]);
    expect(preview).toMatchObject({ added: 0, enlarged: 1, moves: 1, newSeats: 1 });
  });
});

describe('the picker and the job', () => {
  it('lists households, then tags, then guests, each by name, with typed keys that parse back', () => {
    const current = plan();
    const choices = subjectChoices(current, [{ id: 'tag1', name: 'Army', guestCount: 1, version: 1 }], (g) => g.firstName, 'en');
    expect(choices.map((choice) => choice.id)).toEqual(['HOUSEHOLD:h1', 'HOUSEHOLD:h2', 'HOUSEHOLD:h3', 'TAG:tag1', 'GUEST:a', 'GUEST:b', 'GUEST:c', 'GUEST:d', 'GUEST:e']);
    expect(parseSubjectKey(subjectKey({ type: 'TAG', id: 'tag1' }))).toEqual({ type: 'TAG', id: 'tag1' });
    expect(parseSubjectKey('')).toBeUndefined();
    expect(parseSubjectKey('TABLE:x')).toBeUndefined();
  });

  it('polls every 2 s, then every 3 s after 30 s (UX.md §6.10a)', () => {
    expect(pollInterval(0)).toBe(2000);
    expect(pollInterval(29_999)).toBe(2000);
    expect(pollInterval(30_000)).toBe(3000);
  });

  it('maps the failure codes of PROBLEM_TYPES §6a to plain texts', () => {
    expect(failureKey('NO_TABLES')).toBe('seatingAi.failed.NO_TABLES');
    expect(failureKey('AI_REFUSED')).toBe('seatingAi.failed.aiOutput');
    expect(failureKey('TIMED_OUT')).toBe('seatingAi.failed.aiUnavailable');
    expect(failureKey('SOMETHING_NEW')).toBe('seatingAi.failed.internal');
    expect(failureKey('NOTHING_TO_FIX')).toBe('seatingAi.failed.NOTHING_TO_FIX');
    expect(retryable('NOTHING_TO_FIX')).toBe(false);
    expect(retryable('AI_UNAVAILABLE')).toBe(true);
  });
});
