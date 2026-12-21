import { describe, expect, it } from 'vitest';
import type { SeatingGuest, SeatingPlan, SeatingTable } from './generated/model';
import { ApiProblemError } from './http/problem';
import {
  applyPlacement,
  canRotate,
  drawnRotation,
  fits,
  gridCell,
  inventoryGroups,
  nextGridSpot,
  normalizeAngle,
  normalizeSearch,
  nudge,
  packedTableCount,
  parseAngle,
  placementRejection,
  rotatedBounds,
  rotateStep,
  snap,
  sortTables,
  tableFootprint,
  tableSizeStep,
  takesSeat,
  uprightLabelBox,
} from './seating';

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
  rotation: 0,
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
    // By number first (D-98): the number is the table's identity.
    expect(sortTables([table('A', { number: 10 }), table('B', { number: 9 }), table('C', { number: 1 })], 'en').map((t) => t.name)).toEqual(['C', 'B', 'A']);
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

  it('moves on the floor map by grid steps, ten with Shift, snapped and clamped (D-99)', () => {
    expect(nudge({ posX: 0, posY: 0 }, 'ArrowRight', false)).toEqual({ posX: 20, posY: 0 });
    expect(nudge({ posX: 0, posY: 0 }, 'ArrowLeft', false)).toEqual({ posX: -20, posY: 0 });
    expect(nudge({ posX: 7, posY: 0 }, 'ArrowDown', true)).toEqual({ posX: 0, posY: 200 });
    expect(nudge({ posX: 0, posY: 99_990 }, 'ArrowDown', true)).toEqual({ posX: 0, posY: 100_000 });
    expect(snap(29)).toBe(20);
    expect(snap(31)).toBe(40);
    expect(gridCell({ posX: 80, posY: 40 })).toEqual({ row: 3, column: 5 });
  });

  it('groups the inventory by capacity and shape, empty tables highest number first (D-95)', () => {
    const seated = { guestId: 'g', tableId: 't', tableNumber: 1, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null };
    const groups = inventoryGroups([
      table('t1', { number: 1, capacity: 12, assignments: [seated] }),
      table('t2', { number: 2, capacity: 12 }),
      table('t3', { number: 3, capacity: 12 }),
      table('t4', { number: 4, capacity: 24, shape: 'RECT' }),
    ]);
    expect(groups.map((group) => [group.capacity, group.shape, group.tables.length, group.empty.map((t) => t.number)])).toEqual([
      [24, 'RECT', 1, [4]],
      [12, 'ROUND', 3, [3, 2]],
    ]);
  });

  it('previews how many tables a group needs, never splitting a household (D-96)', () => {
    expect(packedTableCount([], 10)).toBe(0);
    expect(packedTableCount([4, 3, 3], 10)).toBe(1);
    expect(packedTableCount([6, 6, 6], 10)).toBe(3);
    expect(packedTableCount([5, 5, 4, 4, 2], 10)).toBe(2);
    // A household larger than the table size gets a table of its own.
    expect(packedTableCount([14, 2], 10)).toBe(2);
    expect(packedTableCount([0, 3], 10)).toBe(1);
  });
});

describe('the floor-map table size (steps of 5 seats)', () => {
  it('grows one step per 5 seats, from 1 to 6', () => {
    expect([1, 5, 6, 10, 11, 15, 16, 30].map(tableSizeStep)).toEqual([1, 1, 2, 2, 3, 3, 4, 6]);
  });

  it('keeps a 10-seat table at its earlier size and draws a 15-seat table bigger', () => {
    expect(tableFootprint('ROUND', 10)).toEqual({ width: 150, height: 150 });
    expect(tableFootprint('RECT', 10)).toEqual({ width: 180, height: 120 });
    expect(tableFootprint('ROUND', 15).width).toBeGreaterThan(tableFootprint('ROUND', 10).width);
    expect(tableFootprint('RECT', 15).width).toBeGreaterThan(tableFootprint('RECT', 10).width);
    expect(tableFootprint('ROUND', 12)).toEqual(tableFootprint('ROUND', 15));
  });
});

describe('rotation on the floor map (D-108)', () => {
  it('normalizes any whole angle to 0–359', () => {
    expect(normalizeAngle(0)).toBe(0);
    expect(normalizeAngle(360)).toBe(0);
    expect(normalizeAngle(-15)).toBe(345);
    expect(normalizeAngle(725)).toBe(5);
    expect(normalizeAngle(89.6)).toBe(90);
  });

  it('steps 15° left or right, wrapping, and lands an angle between steps on the next step', () => {
    expect(rotateStep(0, 'right')).toBe(15);
    expect(rotateStep(0, 'left')).toBe(345);
    expect(rotateStep(345, 'right')).toBe(0);
    expect(rotateStep(90, 'left')).toBe(75);
    expect(rotateStep(50, 'right')).toBe(60);
    expect(rotateStep(50, 'left')).toBe(45);
    expect(rotateStep(359, 'right')).toBe(0);
  });

  it('draws round tables unrotated and turns long tables and venue items', () => {
    expect(drawnRotation('ROUND', 90)).toBe(0);
    expect(drawnRotation('RECT', 90)).toBe(90);
    expect(drawnRotation('ITEM', 450)).toBe(90);
    expect(canRotate('ROUND')).toBe(false);
    expect(canRotate('RECT')).toBe(true);
    expect(canRotate('ITEM')).toBe(true);
  });

  it('parses the angle field: whole numbers 0–359 only', () => {
    expect(parseAngle(' 90 ')).toBe(90);
    expect(parseAngle('0')).toBe(0);
    expect(parseAngle('359')).toBe(359);
    expect(parseAngle('360')).toBeUndefined();
    expect(parseAngle('-15')).toBeUndefined();
    expect(parseAngle('12.5')).toBeUndefined();
    expect(parseAngle('')).toBeUndefined();
  });

  it('bounds a turned shape about its unchanged centre', () => {
    const stage = { posX: 0, posY: 0 };
    const size = { width: 400, height: 150 };
    expect(rotatedBounds(stage, size, 0)).toEqual({ minX: 0, minY: 0, maxX: 400, maxY: 150 });
    // 90°: width and height swap about the centre (200, 75).
    expect(rotatedBounds(stage, size, 90)).toEqual({ minX: 125, minY: -125, maxX: 275, maxY: 275 });
    expect(rotatedBounds(stage, size, 180)).toEqual({ minX: 0, minY: 0, maxX: 400, maxY: 150 });
    const diagonal = rotatedBounds({ posX: 0, posY: 0 }, { width: 100, height: 100 }, 45);
    expect(diagonal.maxX - diagonal.minX).toBeCloseTo(100 * Math.SQRT2);
    expect((diagonal.maxX + diagonal.minX) / 2).toBeCloseTo(50);
  });

  it('keeps the label box upright inside the turned shape', () => {
    const size = { width: 270, height: 120 };
    expect(uprightLabelBox(size, 0)).toEqual({ width: 270, height: 120 });
    expect(uprightLabelBox(size, 90)).toEqual({ width: 120, height: 270 });
    expect(uprightLabelBox(size, 180)).toEqual({ width: 270, height: 120 });
    const diagonal = uprightLabelBox(size, 45);
    expect(diagonal.width).toBeCloseTo(120 * Math.SQRT2);
    expect(diagonal.height).toBeCloseTo(120 * Math.SQRT2);
  });
});
