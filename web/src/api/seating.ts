// Seating helpers (UX.md §6.10, §10.5; API.md §B9; SEAT-3…SEAT-9, D-15, D-19): seat counting,
// the optimistic placement applied to the cached plan, client-side sorting and search, the next
// free grid spot for a new table, and the 409 texts of a rejected placement.
import type { MessageKey } from '../i18n/locale';
import type { MessageValues } from '../i18n/richTags';
import type { SeatingGuest, SeatingPlan, SeatingTable } from './generated/model';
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

/** Tables sorted by name as people read them: "Table 10" after "Table 9" (ACCESSIBILITY_AND_I18N §4.4). */
export function sortTables<T extends Pick<SeatingTable, 'name'>>(tables: readonly T[], locale: string): T[] {
  const collator = new Intl.Collator(locale, { sensitivity: 'base', numeric: true });
  return [...tables].sort((a, b) => collator.compare(a.name, b.name));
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
 * The plan after a placement, applied before the server answers (UX.md §10.5): the guest moves to
 * `tableId` (or out, `null`), assignments and `seatsTaken` follow. Every rejection refetches the
 * plan, so a wrong guess lasts at most one round trip.
 */
export function applyPlacement(plan: SeatingPlan, guestId: string, tableId: string | null): SeatingPlan {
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

export interface Rejection {
  key: MessageKey;
  values?: MessageValues;
}

/**
 * The text of a rejected placement (UX.md §7: `capacity-exceeded`, `guest-already-seated`,
 * `guest-not-attending`, `seat-changed`, `stale-version`). `undefined`: not a seating rejection,
 * the generic action error applies.
 */
export function placementRejection(
  error: unknown,
  guestName: string,
  tableName: (id: string) => string | undefined,
  isMove = false,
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
    default:
      return undefined;
  }
}
