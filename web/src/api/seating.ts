// Seating helpers (UX.md §6.10, §10.5; API.md §B9; SEAT-3…SEAT-9, D-15, D-19): seat counting,
// the optimistic placement applied to the cached plan, client-side sorting and search, the next
// free grid spot for a new table, and the 409 texts of a rejected placement.
import type { MessageKey } from '../i18n/locale';
import type { MessageValues } from '../i18n/richTags';
import { todayIn } from '../i18n/format';
import { exportSeating } from './generated/endpoints/dashboard/dashboard';
import type { SeatingGuest, SeatingPlan, SeatingTable } from './generated/model';
import { saveTextFile } from './guests';
import { ApiProblemError } from './http/problem';

/** Polling interval of the seating screen (UX.md §4, A-11, SEAT-9). */
export const SEATING_POLL_MS = 10_000;
export const TABLE_NAME_MAX = 50;
export const CAPACITY_MIN = 1;
export const CAPACITY_MAX = 30;
export const TABLE_SHAPES = ['ROUND', 'RECT'] as const;
/** New tables go to the next free spot of this grid (UX.md §6.10). */
export const GRID_COLUMNS = 5;
export const GRID_STEP = 200;
/** Table numbers (D-98) and the plan's caps (API.md §B9). */
export const NUMBER_MIN = 1;
export const NUMBER_MAX = 9999;
export const TABLES_MAX = 150;

/** The most tables the plan may have (D-118): the hall's limit when one is set, else the plan cap. */
export function tableLimit(plan: Pick<SeatingPlan, 'maxTables'>): number {
  return plan.maxTables ?? TABLES_MAX;
}
export const VENUE_ITEMS_MAX = 30;
/** The inventory wizard (D-95): 1–10 rows of 1–150 tables. */
export const INVENTORY_ROWS_MAX = 10;
export const INVENTORY_COUNT_MAX = 150;
/** Venue items (D-99): label ≤ 50, width and height 10–5,000 units. */
export const VENUE_LABEL_MAX = 50;
export const VENUE_SIZE_MIN = 10;
export const VENUE_SIZE_MAX = 5000;
export const VENUE_ITEM_KINDS = ['DANCE_FLOOR', 'STAGE', 'BAR', 'ENTRANCE'] as const;
/** The floor map's snap grid (UX.md §6.10, D-99), in plan units; Shift + arrow moves 10 steps. */
export const LAYOUT_SNAP = 20;
export const LAYOUT_BIG_STEP = 10;
export const POSITION_LIMIT = 100_000;
/**
 * A table's size on the floor map grows with its capacity in steps of 5 seats (owner, 2026-12-21:
 * "we can do it in jumps of 5"): 1–5 seats is step 1, 6–10 step 2, … 26–30 step 6.
 */
export function tableSizeStep(capacity: number): number {
  return Math.min(6, Math.max(1, Math.ceil(capacity / 5)));
}

/**
 * A table's footprint in plan units. Tables sit 200 apart on the default grid (`GRID_STEP`), so the
 * largest footprint is 200: a round table's diameter and a long table's length grow 15 a step
 * (125 at 1–5 seats, 140 at 6–10, 155 at 11–15 … 200 at 26–30), and no auto-placed tables overlap.
 */
export function tableFootprint(shape: SeatingTable['shape'], capacity: number): { width: number; height: number } {
  const size = 110 + 15 * tableSizeStep(capacity);
  return shape === 'RECT' ? { width: size, height: 110 } : { width: size, height: size };
}

/** Adults and children always take a seat; infants only with `needsSeat` (D-19). */
export function takesSeat(guest: Pick<SeatingGuest, 'ageGroup' | 'needsSeat'>): boolean {
  return guest.ageGroup !== 'INFANT' || guest.needsSeat;
}

export function freeSeats(table: Pick<SeatingTable, 'capacity' | 'seatsTaken'>): number {
  return Math.max(0, table.capacity - table.seatsTaken);
}

/** Whether the guests fit at the table: only seat-taking guests count (SEAT-5). */
export function fits(table: Pick<SeatingTable, 'capacity' | 'seatsTaken'>, guests: readonly Pick<SeatingGuest, 'ageGroup' | 'needsSeat'>[]): boolean {
  return guests.filter(takesSeat).length <= freeSeats(table);
}

/**
 * Tables sorted by number (D-98: the number is the table's identity), then by name as people read
 * them ("Table 10" after "Table 9", ACCESSIBILITY_AND_I18N §4.4) for ties in test data.
 */
export function sortTables<T extends Pick<SeatingTable, 'name' | 'number'>>(tables: readonly T[], locale: string): T[] {
  const collator = new Intl.Collator(locale, { sensitivity: 'base', numeric: true });
  return [...tables].sort((a, b) => a.number - b.number || collator.compare(a.name, b.name));
}

/** Case- and accent-insensitive form of a search text (the same idea as the server's, §4.4). */
export function normalizeSearch(value: string, locale: string): string {
  return value.normalize('NFD').replace(/\p{M}/gu, '').toLocaleLowerCase(locale).trim();
}

/**
 * The first grid spot no table occupies (`posX`/`posY` of a new table). Tables keep their physical
 * positions; the canvas isn't mirrored in RTL (ACCESSIBILITY_AND_I18N §3.3).
 */
export function nextGridSpot(tables: readonly Pick<SeatingTable, 'posX' | 'posY'>[]): { posX: number; posY: number } {
  const taken = new Set(tables.map((table) => `${String(table.posX)},${String(table.posY)}`));
  for (let index = 0; ; index++) {
    const spot = { posX: (index % GRID_COLUMNS) * GRID_STEP, posY: Math.floor(index / GRID_COLUMNS) * GRID_STEP };
    if (!taken.has(`${String(spot.posX)},${String(spot.posY)}`)) return spot;
  }
}

/**
 * D-111: whether an infant may sit at `tableId`. A non-infant may sit anywhere. An infant needs a
 * non-infant member of its household at the table, unless the plan shows no non-infant member of
 * the household at all (an infants-only household is exempt; the server, which also knows the
 * members who declined, has the last word).
 */
export function familyAt(plan: Pick<SeatingPlan, 'guests'>, guest: Pick<SeatingGuest, 'guestId' | 'householdId' | 'ageGroup'>, tableId: string): boolean {
  if (guest.ageGroup !== 'INFANT') return true;
  const family = plan.guests.filter((candidate) => candidate.householdId === guest.householdId && candidate.ageGroup !== 'INFANT');
  return family.length === 0 || family.some((member) => member.tableId === tableId);
}

/**
 * D-111 attention ("Move to family's table"): the table, other than the infant's own, where an
 * attending non-infant member of its household sits and the infant fits, with the most such family
 * members (then the lowest number). Undefined when there is none.
 */
export function familyTableFor(plan: Pick<SeatingPlan, 'guests' | 'tables'>, infantId: string): SeatingTable | undefined {
  const infant = plan.guests.find((candidate) => candidate.guestId === infantId);
  if (infant === undefined) return undefined;
  const family = new Map<string, number>();
  for (const member of plan.guests) {
    if (member.householdId !== infant.householdId || member.ageGroup === 'INFANT' || member.rsvpStatus !== 'ATTENDING') continue;
    if (member.tableId === null || member.tableId === infant.tableId) continue;
    family.set(member.tableId, (family.get(member.tableId) ?? 0) + 1);
  }
  return plan.tables
    .filter((table) => family.has(table.id) && fits(table, [infant]))
    .sort((a, b) => (family.get(b.id) ?? 0) - (family.get(a.id) ?? 0) || a.number - b.number)[0];
}

/**
 * D-111: the household's infants who leave `fromTableId` with `guestId`, because no other
 * non-infant member of the household stays there. They move along (or are unseated) with them.
 */
export function infantsFollowing(plan: Pick<SeatingPlan, 'guests'>, guestId: string, fromTableId: string | null): SeatingGuest[] {
  const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
  if (guest === undefined || fromTableId === null || guest.ageGroup === 'INFANT') return [];
  const household = plan.guests.filter((candidate) => candidate.householdId === guest.householdId);
  if (household.some((member) => member.guestId !== guestId && member.ageGroup !== 'INFANT' && member.tableId === fromTableId)) return [];
  return household.filter((member) => member.ageGroup === 'INFANT' && member.tableId === fromTableId);
}

/** One guest to `tableId` (or out, `null`): assignments and `seatsTaken` follow. */
function moveOne(plan: SeatingPlan, guestId: string, tableId: string | null): SeatingPlan {
  const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
  if (guest === undefined) return plan;
  const seat = takesSeat(guest) ? 1 : 0;
  const from = guest.tableId;
  const tables = plan.tables.map((table) => {
    if (table.id === from && table.id !== tableId) {
      return {
        ...table,
        seatsTaken: Math.max(0, table.seatsTaken - seat),
        assignments: table.assignments.filter((assignment) => assignment.guestId !== guestId),
      };
    }
    if (table.id === tableId && table.id !== from) {
      return {
        ...table,
        seatsTaken: table.seatsTaken + seat,
        assignments: [
          ...table.assignments,
          { guestId, tableId, tableNumber: table.number, takesSeat: seat === 1, needsAttention: false, attentionReason: null, attentionSince: null },
        ],
      };
    }
    return table;
  });
  return { ...plan, tables, guests: plan.guests.map((candidate) =>
    candidate.guestId === guestId
      ? { ...candidate, tableId, tableNumber: plan.tables.find((t) => t.id === tableId)?.number ?? null }
      : candidate,
  ) };
}

/**
 * The plan after a placement, applied before the server answers (UX.md §10.5): the guest moves to
 * `tableId` (or out, `null`), assignments and `seatsTaken` follow, and so do the household's
 * infants who leave with them (D-111). Every rejection refetches the plan, so a wrong guess lasts
 * at most one round trip.
 */
export function applyPlacement(plan: SeatingPlan, guestId: string, tableId: string | null): SeatingPlan {
  const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
  if (guest === undefined) return plan;
  const followers = infantsFollowing(plan, guestId, guest.tableId);
  return [guestId, ...followers.map((follower) => follower.guestId)].reduce((next, id) => moveOne(next, id, tableId), plan);
}

/**
 * D-123: the guests a drag of `guestId` to `tableId` moves, as the server's `seatHousehold` picks
 * them without a list: every attending member of the guest's household (plus-ones included) not
 * already at the table, with the household's infants left alone at a table the movers leave
 * (D-111). Waiting and declined members stay (D-100). Attending infants whose family won't sit at
 * the table stay too (the server counts them). The dragged guest comes first.
 */
export function householdMovers(plan: Pick<SeatingPlan, 'guests'>, guestId: string, tableId: string): SeatingGuest[] {
  const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
  if (guest === undefined) return [];
  const household = plan.guests.filter((candidate) => candidate.householdId === guest.householdId);
  const movers = household.filter((member) => member.rsvpStatus === 'ATTENDING' && member.tableId !== tableId);
  const moving = new Set(movers.map((member) => member.guestId));
  // D-111: the infants left alone at a table the movers leave go along.
  for (const infant of household) {
    if (infant.ageGroup !== 'INFANT' || moving.has(infant.guestId) || infant.tableId === null || infant.tableId === tableId) continue;
    const family = household.filter((member) => member.ageGroup !== 'INFANT' && member.tableId === infant.tableId);
    if (family.length > 0 && family.every((member) => moving.has(member.guestId))) {
      movers.push(infant);
      moving.add(infant.guestId);
    }
  }
  const hasFamily = household.some((member) => member.ageGroup !== 'INFANT');
  const familyThere = household.some((member) => member.ageGroup !== 'INFANT' && (moving.has(member.guestId) || member.tableId === tableId));
  const kept = hasFamily && !familyThere ? movers.filter((member) => member.ageGroup !== 'INFANT') : movers;
  return [...kept.filter((member) => member.guestId === guestId), ...kept.filter((member) => member.guestId !== guestId)];
}

/**
 * D-123: whether a drag of this guest moves the household: the guest is attending and the household
 * has another attending member. Solo guests and households of one move as before.
 */
export function movesAsHousehold(plan: Pick<SeatingPlan, 'guests'>, guest: Pick<SeatingGuest, 'guestId' | 'householdId' | 'rsvpStatus'>): boolean {
  if (guest.rsvpStatus !== 'ATTENDING') return false;
  return plan.guests.some((other) => other.guestId !== guest.guestId && other.householdId === guest.householdId && other.rsvpStatus === 'ATTENDING');
}

/** The plan after a household move (D-123), applied before the server answers: each mover to `tableId`. */
export function applyHouseholdPlacement(plan: SeatingPlan, guestIds: readonly string[], tableId: string): SeatingPlan {
  return guestIds.reduce((next, id) => moveOne(next, id, tableId), plan);
}

/** D-123: a household that doesn't fit, from the 409 `not-enough-seats` (or the plan, before asking). */
export interface HouseholdRefusal {
  tableId: string;
  householdId: string;
  household: string;
  /** The guest who was dragged or chosen: the first pick of "Move only some…". */
  guestId: string;
  freeSeats: number;
  needed: number;
  /** The capacity "Enlarge" sets: the seats taken plus the ones needed. */
  enlargeTo: number;
  /** The members the user chose ("Seat … at…", "Move only some…"); "Enlarge" moves only them. Absent: the whole household. */
  only?: readonly string[];
}

/** The refusal from a 409 `not-enough-seats`; undefined for any other error. */
export function householdRefusal(error: unknown, table: Pick<SeatingTable, 'id' | 'capacity' | 'seatsTaken'> | undefined, guest: Pick<SeatingGuest, 'guestId' | 'householdId' | 'householdName'>, only?: readonly string[]): HouseholdRefusal | undefined {
  if (!(error instanceof ApiProblemError) || error.code !== 'NOT_ENOUGH_SEATS' || table === undefined) return undefined;
  const free = error.problem.extensions.freeSeats;
  const needed = error.problem.extensions.needed;
  const capacity = error.problem.extensions.capacity;
  if (typeof free !== 'number' || typeof needed !== 'number') return undefined;
  const cap = typeof capacity === 'number' ? capacity : table.capacity;
  // The server clamps `freeSeats` at 0, so a table already over capacity would make `cap - free`
  // too low and the follow-up move would be refused again: the cached seats taken cover that case.
  const taken = Math.max(cap - free, table.seatsTaken);
  return { tableId: table.id, householdId: guest.householdId, household: guest.householdName, guestId: guest.guestId, freeSeats: free, needed, enlargeTo: taken + needed, ...(only === undefined ? {} : { only }) };
}

export interface Rejection {
  key: MessageKey;
  values?: MessageValues;
}

/**
 * The text of a rejected placement (UX.md §7: `capacity-exceeded`, `guest-already-seated`,
 * `guest-not-attending`, `seat-changed`, `stale-version`, `infant-without-family`). `undefined`: not a seating rejection,
 * the generic action error applies.
 */
export function placementRejection(
  error: unknown,
  guestName: string,
  tableName: (id: string) => string | undefined,
  isMove = false,
  householdName: (id: string) => string | undefined = () => undefined,
): Rejection | undefined {
  if (!(error instanceof ApiProblemError)) return undefined;
  // A move of a guest who isn't seated any more (PR #62: 409 `seat-changed`; a 404 means the same).
  if (isMove && error.code === 'NOT_FOUND') return { key: 'seating.error.seatChanged', values: { guest: guestName } };
  const extension = (name: string) => error.problem.extensions[name];
  switch (error.code) {
    case 'CAPACITY_EXCEEDED': {
      const tableId = extension('tableId');
      const capacity = extension('capacity');
      const seatsTaken = extension('seatsTaken');
      const table = typeof tableId === 'string' ? tableName(tableId) : undefined;
      if (table !== undefined && typeof capacity === 'number' && typeof seatsTaken === 'number') {
        return { key: 'seating.error.full', values: { guest: guestName, table, taken: seatsTaken, capacity } };
      }
      return { key: 'seating.error.fullUnknown', values: { guest: guestName } };
    }
    case 'GUEST_ALREADY_SEATED':
      return { key: 'seating.error.alreadySeated', values: { guest: guestName } };
    case 'GUEST_NOT_ATTENDING':
      return { key: 'seating.error.notAttending', values: { guest: guestName } };
    case 'SEAT_CHANGED':
      return { key: 'seating.error.seatChanged', values: { guest: guestName } };
    case 'STALE_VERSION':
      return { key: 'seating.error.householdChanged', values: { guest: guestName } };
    case 'INFANT_WITHOUT_FAMILY': {
      // D-111: "Seat Dana with their family: no one from The Cohens is at Table 4."
      const tableId = extension('tableId');
      const householdId = extension('householdId');
      const table = typeof tableId === 'string' ? tableName(tableId) : undefined;
      const household = typeof householdId === 'string' ? householdName(householdId) : undefined;
      if (table !== undefined && household !== undefined) {
        return { key: 'seating.error.infantWithoutFamily', values: { guest: guestName, household, table } };
      }
      return { key: 'seating.error.infantWithoutFamilyUnknown', values: { guest: guestName } };
    }
    default:
      return undefined;
  }
}

/** Snaps a position to the layout grid and keeps it inside the API's range (API.md §B9). */
export function snap(value: number): number {
  const snapped = Math.round(value / LAYOUT_SNAP) * LAYOUT_SNAP;
  return Math.max(-POSITION_LIMIT, Math.min(POSITION_LIMIT, snapped));
}

export type ArrowKey = 'ArrowLeft' | 'ArrowRight' | 'ArrowUp' | 'ArrowDown';

export function isArrowKey(key: string): key is ArrowKey {
  return key === 'ArrowLeft' || key === 'ArrowRight' || key === 'ArrowUp' || key === 'ArrowDown';
}

/**
 * A keyboard move on the floor map (UX.md §6.10): one grid step, ten with Shift. The map is a
 * picture of the hall and never mirrored, so ArrowLeft always moves left, in RTL too (D-99).
 */
export function nudge(position: { posX: number; posY: number }, key: ArrowKey, big: boolean): { posX: number; posY: number } {
  const step = LAYOUT_SNAP * (big ? LAYOUT_BIG_STEP : 1);
  const dx = key === 'ArrowLeft' ? -step : key === 'ArrowRight' ? step : 0;
  const dy = key === 'ArrowUp' ? -step : key === 'ArrowDown' ? step : 0;
  return { posX: snap(position.posX + dx), posY: snap(position.posY + dy) };
}

/**
 * Rotation on the floor map (D-108): a whole number of degrees clockwise about the shape's centre,
 * 0–359. The panel and `[` / `]` turn a shape in 15° steps; the angle field takes any whole value.
 * `posX`/`posY` stay the unrotated shape's top-left corner, so a turn never moves the centre.
 */
export const ROTATION_STEP = 15;
export const ROTATION_MAX = 359;

/** Any whole angle, as 0–359 (−15 → 345, 360 → 0). */
export function normalizeAngle(degrees: number): number {
  return ((Math.round(degrees) % 360) + 360) % 360;
}

/**
 * One step left (counter-clockwise) or right (clockwise). An angle between steps (typed, e.g. 50°)
 * goes to the neighbouring step first (60° right, 45° left), so steps always land on 0, 15, 30…
 */
export function rotateStep(angle: number, direction: 'left' | 'right'): number {
  const current = normalizeAngle(angle);
  const below = Math.floor(current / ROTATION_STEP) * ROTATION_STEP;
  if (direction === 'right') return normalizeAngle(below + ROTATION_STEP);
  return normalizeAngle(below === current ? current - ROTATION_STEP : below);
}

/** Round tables look the same at any angle, so they are drawn unrotated (the stored angle is kept). */
export function drawnRotation(shape: SeatingTable['shape'] | 'ITEM', rotation: number): number {
  return shape === 'ROUND' ? 0 : normalizeAngle(rotation);
}

export function canRotate(shape: SeatingTable['shape'] | 'ITEM'): boolean {
  return shape !== 'ROUND';
}

/** The input of the angle field: a whole number 0–359, else `undefined` (the field shows an error). */
export function parseAngle(text: string): number | undefined {
  const trimmed = text.trim();
  if (!/^\d{1,3}$/.test(trimmed)) return undefined;
  const value = Number(trimmed);
  return value <= ROTATION_MAX ? value : undefined;
}

const radians = (degrees: number) => (normalizeAngle(degrees) * Math.PI) / 180;
/** Cos/sin rounded to 1e-9, so 90° gives exactly 0 and the boxes below stay whole numbers. */
const trig = (degrees: number) => {
  const round = (value: number) => Math.round(value * 1e9) / 1e9;
  return { cos: Math.abs(round(Math.cos(radians(degrees)))), sin: Math.abs(round(Math.sin(radians(degrees)))) };
};

/**
 * The axis-aligned box a rotated shape covers, in plan units (D-108): the map's extent, the print
 * page's fit. The centre is the unrotated one: `posX + width / 2`, `posY + height / 2`.
 */
export function rotatedBounds(
  position: { posX: number; posY: number },
  size: { width: number; height: number },
  rotation: number,
): { minX: number; minY: number; maxX: number; maxY: number } {
  const { cos, sin } = trig(rotation);
  const halfWidth = (size.width * cos + size.height * sin) / 2;
  const halfHeight = (size.width * sin + size.height * cos) / 2;
  const centreX = position.posX + size.width / 2;
  const centreY = position.posY + size.height / 2;
  return { minX: centreX - halfWidth, minY: centreY - halfHeight, maxX: centreX + halfWidth, maxY: centreY + halfHeight };
}

/**
 * The upright box for a rotated shape's label (D-108: the shape turns, its number and name don't).
 * Its proportions are those of the shape's horizontal and vertical chords through the centre (0°
 * gives the shape itself, 90° swaps width and height), scaled down until all four corners lie
 * inside the turned shape: on a diagonal the chords alone reach past its edges (a square at 45°
 * would get its bounding box, PR #94 review). FloorMap also clips the label to this box.
 */
export function uprightLabelBox(size: { width: number; height: number }, rotation: number): { width: number; height: number } {
  const { cos, sin } = trig(rotation);
  const chord = (along: number, across: number, c: number, s: number) =>
    Math.min(c === 0 ? Infinity : along / c, s === 0 ? Infinity : across / s);
  const ratio = chord(size.width, size.height, cos, sin) / chord(size.height, size.width, cos, sin);
  // An upright w × h box turned into the shape's frame spans w·cos + h·sin by w·sin + h·cos.
  const height = Math.min(size.width / (ratio * cos + sin), size.height / (ratio * sin + cos));
  return { width: ratio * height, height };
}

/** The grid cell of a position as announced ("row 3, column 5"), counted from 1 at the origin. */
export function gridCell(position: { posX: number; posY: number }): { row: number; column: number } {
  return { row: Math.round(position.posY / LAYOUT_SNAP) + 1, column: Math.round(position.posX / LAYOUT_SNAP) + 1 };
}

/** One kind of table in the hall's inventory (D-95): its capacity and shape, and its tables. */
export interface InventoryGroup {
  capacity: number;
  shape: SeatingTable['shape'];
  tables: SeatingTable[];
  /** The empty tables of this kind, highest numbers first: the ones "Remove empty tables" picks. */
  empty: SeatingTable[];
}

/** The current inventory grouped by capacity and shape, largest tables first (UX.md §6.10). */
export function inventoryGroups(tables: readonly SeatingTable[]): InventoryGroup[] {
  const groups = new Map<string, InventoryGroup>();
  for (const table of tables) {
    const key = `${String(table.capacity)}|${table.shape}`;
    const group = groups.get(key) ?? { capacity: table.capacity, shape: table.shape, tables: [], empty: [] };
    group.tables.push(table);
    if (table.assignments.length === 0) group.empty.push(table);
    groups.set(key, group);
  }
  for (const group of groups.values()) group.empty.sort((a, b) => b.number - a.number);
  return [...groups.values()].sort((a, b) => b.capacity - a.capacity || a.shape.localeCompare(b.shape));
}

/**
 * How many tables a group needs (D-96, the server's packing): first-fit decreasing by seats per
 * household, never splitting one; a household larger than the table size gets a table of its own.
 * Only a preview for the confirm dialog: the server decides.
 */
export function packedTableCount(householdSeats: readonly number[], capacity: number): number {
  const free: number[] = [];
  for (const seats of [...householdSeats].filter((value) => value > 0).sort((a, b) => b - a)) {
    const index = free.findIndex((room) => room >= seats);
    if (index >= 0) free[index] = (free[index] ?? 0) - seats;
    else free.push(Math.max(capacity, seats) - seats);
  }
  return free.length;
}

/**
 * SEAT-10: the seating chart as CSV for the caterer or venue (API.md §B5; EDITOR+ like the guest
 * export, D-42, since it carries dietary notes). Fetched through apiFetch so 401/429/503 get the
 * normal Problem handling, then saved as `seating-<yyyy-mm-dd>.csv` (the server's name).
 */
export async function downloadSeatingExport(weddingId: string, timeZone: string): Promise<void> {
  const csv = await exportSeating(weddingId, { headers: { Accept: 'text/csv, application/problem+json' } });
  // A non-string means the generated client parsed the body (a wrong Content-Type): a bug to surface.
  if (typeof csv !== 'string') throw new TypeError(`Seating export: expected CSV text, got ${typeof csv}`);
  saveTextFile(csv, `seating-${todayIn(timeZone)}.csv`);
}
