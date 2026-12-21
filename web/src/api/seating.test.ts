import { describe, expect, it } from 'vitest';
import type { SeatingGuest, SeatingPlan, SeatingTable } from './generated/model';
import { ApiProblemError } from './http/problem';
import { applyPlacement, fits, nextGridSpot, normalizeSearch, placementRejection, sortTables, takesSeat } from './seating';

const guest = (guestId: string, overrides: Partial<SeatingGuest> = {}): SeatingGuest => ({
  guestId,
  firstName: guestId,
  lastName: null,
  householdId: 'h',
  householdName: 'H',
  ageGroup: 'ADULT',
  needsSeat: true,
  rsvpStatus: 'ATTENDING',
  tableId: null,
  tableNumber: null,
  tags: [],
  ...overrides,
});
const table = (id: string, overrides: Partial<SeatingTable> = {}): SeatingTable => ({
  id,
  number: 1,
  name: id,
  nameSource: 'CUSTOM',
  nameGroups: [],
  coupleTable: false,
  capacity: 2,
  shape: 'ROUND',
  posX: 0,
  posY: 0,
  seatsTaken: 0,
  version: 0,
  assignments: [],
  ...overrides,
});
const conflict = (code: string, extensions: Record<string, unknown> = {}) =>
  new ApiProblemError({ type: 'x', status: 409, code, extensions });

describe('seating helpers', () => {
  it('counts seats per D-19: infants only with needsSeat', () => {
    expect(takesSeat(guest('a'))).toBe(true);
    expect(takesSeat(guest('b', { ageGroup: 'INFANT', needsSeat: false }))).toBe(false);
    expect(takesSeat(guest('c', { ageGroup: 'INFANT', needsSeat: true }))).toBe(true);
    const full = table('t', { capacity: 2, seatsTaken: 2 });
    expect(fits(full, [guest('a')])).toBe(false);
    expect(fits(full, [guest('b', { ageGroup: 'INFANT', needsSeat: false })])).toBe(true);
  });

  it('sorts tables numerically and searches without case or accents', () => {
    expect(sortTables([table('Table 10'), table('Table 9'), table('table 1')], 'en').map((t) => t.name)).toEqual(['table 1', 'Table 9', 'Table 10']);
    expect(normalizeSearch('  Zoë ', 'en')).toBe('zoe');
  });

  it('puts a new table on the first free grid spot', () => {
    expect(nextGridSpot([])).toEqual({ posX: 0, posY: 0 });
    expect(nextGridSpot([{ posX: 0, posY: 0 }, { posX: 400, posY: 0 }])).toEqual({ posX: 200, posY: 0 });
  });

  it('applies a placement optimistically: assign, move and unseat', () => {
    const plan: SeatingPlan = { planId: 'p', defaultTableCapacity: 10, planVersion: 0, venueItems: [], tables: [table('t1'), table('t2')], guests: [guest('a'), guest('i', { ageGroup: 'INFANT', needsSeat: false })] };
    const seated = applyPlacement(plan, 'a', 't1');
    expect(seated.tables[0]).toMatchObject({ seatsTaken: 1, assignments: [{ guestId: 'a', takesSeat: true }] });
    const moved = applyPlacement(seated, 'a', 't2');
    expect(moved.tables.map((t) => t.seatsTaken)).toEqual([0, 1]);
    expect(moved.guests[0]?.tableId).toBe('t2');
    expect(applyPlacement(moved, 'a', null).tables.map((t) => t.seatsTaken)).toEqual([0, 0]);
    expect(applyPlacement(plan, 'i', 't1').tables[0]?.seatsTaken).toBe(0);
  });

  it('explains the seating 409s; a move whose guest is gone reads as a changed seat', () => {
    const names = (id: string) => (id === 't4' ? 'Table 4' : undefined);
    expect(placementRejection(conflict('CAPACITY_EXCEEDED', { tableId: 't4', capacity: 10, seatsTaken: 10 }), 'Ruth', names)).toEqual({
      key: 'seating.error.full',
      values: { guest: 'Ruth', table: 'Table 4', taken: 10, capacity: 10 },
    });
    expect(placementRejection(conflict('GUEST_NOT_ATTENDING'), 'Ruth', names)?.key).toBe('seating.error.notAttending');
    expect(placementRejection(conflict('SEAT_CHANGED'), 'Ruth', names)?.key).toBe('seating.error.seatChanged');
    const gone = new ApiProblemError({ type: 'x', status: 404, code: 'NOT_FOUND', extensions: {} });
    expect(placementRejection(gone, 'Ruth', names, true)?.key).toBe('seating.error.seatChanged');
    expect(placementRejection(gone, 'Ruth', names, false)).toBeUndefined();
  });
});
