import { describe, expect, it } from 'vitest';
import type { SeatingGuest, SeatingPlan, SeatingTable } from './generated/model';
import { ApiProblemError } from './http/problem';
import {
  applyHouseholdPlacement,
  applyPlacement,
  canRotate,
  drawnRotation,
  familyAt,
  fits,
  GRID_STEP,
  gridCell,
  householdMovers,
  householdRefusal,
  infantsFollowing,
  inventoryGroups,
  movesAsHousehold,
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
  broughtByGuestId: null,
  broughtByName: null,
  side: null,
  relation: null,
  relationType: null,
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
    const plan: SeatingPlan = { planId: 'p', defaultTableCapacity: 10, maxTables: null, planVersion: 0, venueItems: [], tables: [table('t1'), table('t2')], guests: [guest('a'), guest('i', { ageGroup: 'INFANT', needsSeat: false })] };
    const seated = applyPlacement(plan, 'a', 't1');
    expect(seated.tables[0]).toMatchObject({ seatsTaken: 1, assignments: [{ guestId: 'a', takesSeat: true }] });
    const moved = applyPlacement(seated, 'a', 't2');
    expect(moved.tables.map((t) => t.seatsTaken)).toEqual([0, 1]);
    expect(moved.guests[0]?.tableId).toBe('t2');
    expect(applyPlacement(moved, 'a', null).tables.map((t) => t.seatsTaken)).toEqual([0, 0]);
    expect(applyPlacement(plan, 'i', 't1').tables[0]?.seatsTaken).toBe(0);
  });

  it('keeps an infant with their family (D-111): a seated infant counts no seat, and follows the last parent', () => {
    const t1 = table('t1', { capacity: 10, seatsTaken: 1, assignments: [
      { guestId: 'dana', tableId: 't1', tableNumber: 1, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null },
      { guestId: 'baby', tableId: 't1', tableNumber: 1, takesSeat: false, needsAttention: false, attentionReason: null, attentionSince: null },
    ] });
    const plan: SeatingPlan = { planId: 'p', defaultTableCapacity: 10, maxTables: null, planVersion: 0, venueItems: [], tables: [t1, table('t2', { capacity: 10 })], guests: [
      guest('dana', { tableId: 't1', tableNumber: 1 }),
      guest('baby', { ageGroup: 'INFANT', needsSeat: false, tableId: 't1', tableNumber: 1 }),
      guest('solo', { householdId: 'twins', ageGroup: 'INFANT', needsSeat: false }),
    ] };
    const [, baby, solo] = plan.guests;
    if (baby === undefined || solo === undefined) throw new Error('seed');
    expect(familyAt(plan, baby, 't1')).toBe(true);
    expect(familyAt(plan, baby, 't2')).toBe(false);
    expect(familyAt(plan, solo, 't2'), 'an infants-only household is exempt').toBe(true);
    expect(infantsFollowing(plan, 'dana', 't1').map((g) => g.guestId)).toEqual(['baby']);
    expect(infantsFollowing(plan, 'baby', 't1')).toEqual([]);

    const moved = applyPlacement(plan, 'dana', 't2');
    expect(moved.guests.find((g) => g.guestId === 'baby')?.tableId).toBe('t2');
    expect(moved.tables.map((t) => t.seatsTaken)).toEqual([0, 1]);
    expect(moved.tables[1]?.assignments.map((a) => a.guestId)).toEqual(['dana', 'baby']);
    const unseated = applyPlacement(plan, 'dana', null);
    expect(unseated.guests.find((g) => g.guestId === 'baby')?.tableId).toBeNull();
    expect(unseated.tables[0]?.assignments).toEqual([]);
  });

  it('explains infant-without-family with the household and the table (D-111)', () => {
    const tables = (id: string) => (id === 't4' ? 'Table 4' : undefined);
    const households = (id: string) => (id === 'h1' ? 'The Cohens' : undefined);
    const error = conflict('INFANT_WITHOUT_FAMILY', { guestId: 'g', householdId: 'h1', tableId: 't4' });
    expect(placementRejection(error, 'Dana', tables, false, households)).toEqual({
      key: 'seating.error.infantWithoutFamily',
      values: { guest: 'Dana', household: 'The Cohens', table: 'Table 4' },
    });
    expect(placementRejection(error, 'Dana', tables)?.key).toBe('seating.error.infantWithoutFamilyUnknown');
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

  it('draws a 15-seat table bigger than a 10-seat one, and never wider than a grid cell', () => {
    expect(tableFootprint('ROUND', 10)).toEqual({ width: 140, height: 140 });
    expect(tableFootprint('ROUND', 15)).toEqual({ width: 155, height: 155 });
    expect(tableFootprint('RECT', 15)).toEqual({ width: 155, height: 110 });
    expect(tableFootprint('ROUND', 12)).toEqual(tableFootprint('ROUND', 15));
    for (const capacity of [1, 30]) {
      for (const shape of ['ROUND', 'RECT'] as const) expect(tableFootprint(shape, capacity).width).toBeLessThanOrEqual(GRID_STEP);
    }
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
    expect(diagonal.width).toBeCloseTo(120 / Math.SQRT2);
    expect(diagonal.height).toBeCloseTo(120 / Math.SQRT2);
    // Every corner of the box, turned into the shape's frame, lies inside the shape (PR #94 review).
    for (const angle of [15, 30, 45, 60, 75, 120, 200, 345]) {
      for (const shape of [size, { width: 100, height: 100 }, { width: 400, height: 60 }]) {
        const box = uprightLabelBox(shape, angle);
        const c = Math.abs(Math.cos((angle * Math.PI) / 180));
        const s = Math.abs(Math.sin((angle * Math.PI) / 180));
        expect(box.width * c + box.height * s).toBeLessThanOrEqual(shape.width + 1e-6);
        expect(box.width * s + box.height * c).toBeLessThanOrEqual(shape.height + 1e-6);
        expect(box.width).toBeGreaterThan(0);
      }
    }
  });
});

describe('a household moves as one (D-123)', () => {
  const riveras = (overrides: Record<string, Partial<SeatingGuest>> = {}) => [
    guest('maria', { householdId: 'r', householdName: 'The Riveras', tableId: 't1', ...overrides.maria }),
    guest('tomas', { householdId: 'r', householdName: 'The Riveras', tableId: 't1', ...overrides.tomas }),
    guest('lia', { householdId: 'r', householdName: 'The Riveras', ...overrides.lia }),
    guest('noah', { householdId: 'o', householdName: 'Okafor' }),
  ];

  it('moves every attending member not already at the table, the dragged guest first', () => {
    const plan = { guests: riveras({ lia: { tableId: 't2' } }) };
    expect(householdMovers(plan, 'tomas', 't3').map((g) => g.guestId)).toEqual(['tomas', 'maria', 'lia']);
    expect(householdMovers(plan, 'maria', 't2').map((g) => g.guestId)).toEqual(['maria', 'tomas']);
  });

  it('leaves waiting and declined members where they are (D-100)', () => {
    const plan = { guests: riveras({ lia: { rsvpStatus: 'NO_ANSWER' }, tomas: { rsvpStatus: 'DECLINED' } }) };
    expect(householdMovers(plan, 'maria', 't3').map((g) => g.guestId)).toEqual(['maria']);
    expect(movesAsHousehold(plan, plan.guests[0] as SeatingGuest)).toBe(false);
  });

  it('takes the infants the family leaves, and keeps infants with their family (D-111)', () => {
    const guests = [
      ...riveras(),
      guest('baby', { householdId: 'r', householdName: 'The Riveras', ageGroup: 'INFANT', needsSeat: false, tableId: 't1', rsvpStatus: 'DECLINED' }),
    ];
    expect(householdMovers({ guests }, 'maria', 't3').map((g) => g.guestId)).toEqual(['maria', 'tomas', 'lia', 'baby']);
  });

  it('is a household move only with another attending member; solo guests move alone', () => {
    const plan = { guests: riveras() };
    expect(movesAsHousehold(plan, plan.guests[0] as SeatingGuest)).toBe(true);
    expect(movesAsHousehold(plan, plan.guests[3] as SeatingGuest)).toBe(false);
  });

  it('applies the move to the cached plan: seats and assignments follow', () => {
    const plan: SeatingPlan = {
      planId: 'p', defaultTableCapacity: 10, maxTables: null, planVersion: 0, venueItems: [],
      tables: [table('t1', { capacity: 5, seatsTaken: 2 }), table('t3', { capacity: 5 })],
      guests: riveras(),
    };
    const next = applyHouseholdPlacement(plan, ['maria', 'tomas', 'lia'], 't3');
    expect(next.tables.map((t) => t.seatsTaken)).toEqual([0, 3]);
    expect(next.guests.filter((g) => g.tableId === 't3').map((g) => g.guestId)).toEqual(['maria', 'tomas', 'lia']);
  });

  it('turns 409 not-enough-seats into the refusal with the size "Enlarge" sets', () => {
    const refusal = householdRefusal(
      conflict('NOT_ENOUGH_SEATS', { tableId: 't2', capacity: 5, freeSeats: 3, needed: 5 }),
      table('t2', { capacity: 5, seatsTaken: 2 }),
      guest('maria', { householdId: 'r', householdName: 'The Riveras' }),
    );
    expect(refusal).toEqual({ tableId: 't2', householdId: 'r', household: 'The Riveras', guestId: 'maria', freeSeats: 3, needed: 5, enlargeTo: 7 });
    expect(householdRefusal(conflict('CAPACITY_EXCEEDED'), table('t2'), guest('maria'))).toBeUndefined();
  });

  it('sizes "Enlarge" from the seats taken when the table is already over capacity (freeSeats clamped at 0)', () => {
    const refusal = householdRefusal(
      conflict('NOT_ENOUGH_SEATS', { tableId: 't2', capacity: 5, freeSeats: 0, needed: 3 }),
      table('t2', { capacity: 5, seatsTaken: 6 }),
      guest('maria', { householdId: 'r', householdName: 'The Riveras' }),
    );
    expect(refusal?.enlargeTo).toBe(9);
  });
});
