// AI seating suggestion helpers (UX.md §6.10a; API.md §B9a; SEAT-18…22, D-101…D-104): the limits,
// the polling schedule, the subject picker's choices, the failure texts, and the draft preview
// computed against the current plan.
import type { MessageKey } from '../i18n/locale';
import type {
  SeatingGuest,
  SeatingPlan,
  SeatingSubjectRef,
  SeatingSuggestion,
  SeatingSuggestionAddedTable,
  SeatingSuggestionCapacityChangeReason,
  SeatingSuggestionStatus,
  SeatingTable,
  Tag,
} from './generated/model';
import { takesSeat } from './seating';

/** D-104: one free-text box of at most 2,000 characters; at most 100 rules and 100 pins. */
export const INSTRUCTIONS_MAX = 2000;
export const RULES_MAX = 100;
export const PINS_MAX = 100;
/** W6 (API.md §A8): ten suggestions a day per wedding. */
export const SUGGESTIONS_PER_DAY = 10;
/** UX.md §6.10a: poll every 2 s, every 3 s after 30 s; "taking longer than usual" after 2 minutes. */
export const POLL_FAST_MS = 2000;
export const POLL_SLOW_MS = 3000;
export const POLL_SLOWDOWN_AFTER_MS = 30_000;
export const SLOW_RUN_AFTER_MS = 120_000;

export type SuggestionMode = 'FILL_EMPTY' | 'START_OVER' | 'FIX_WARNINGS';
export const SUGGESTION_MODES: readonly SuggestionMode[] = ['FILL_EMPTY', 'START_OVER', 'FIX_WARNINGS'];

/**
 * SEAT-23: whether the plan has a warning "Fix warnings" can work on: a table over capacity
 * (D-107) or a seat that needs attention (D-15 declined, D-111 infant without family). The mode's
 * card shows only then; the server answers `NOTHING_TO_FIX` when it finds none.
 */
export function planHasWarnings(plan: SeatingPlan): boolean {
  return plan.tables.some((table) => table.seatsTaken > table.capacity || table.assignments.some((a) => a.needsAttention));
}

/** Failure codes a retry would hit again: no button to try the same mode again. */
export function retryable(errorCode: string | null): boolean {
  return errorCode !== 'NO_TABLES' && errorCode !== 'NOTHING_TO_SEAT' && errorCode !== 'NOTHING_TO_FIX';
}

export function isActive(status: SeatingSuggestionStatus): boolean {
  return status === 'PENDING' || status === 'RUNNING';
}

/** How long to wait before the next poll of a running suggestion. */
export function pollInterval(elapsedMs: number): number {
  return elapsedMs >= POLL_SLOWDOWN_AFTER_MS ? POLL_SLOW_MS : POLL_FAST_MS;
}

/** A failed run's plain text (PROBLEM_TYPES §6a); unknown codes read as "Try again later". */
export function failureKey(errorCode: string | null): MessageKey {
  switch (errorCode) {
    case 'NO_TABLES':
      return 'seatingAi.failed.NO_TABLES';
    case 'NOTHING_TO_SEAT':
      return 'seatingAi.failed.NOTHING_TO_SEAT';
    case 'NOTHING_TO_FIX':
      return 'seatingAi.failed.NOTHING_TO_FIX';
    case 'AI_REFUSED':
    case 'AI_INCOMPLETE':
    case 'AI_INVALID_OUTPUT':
      return 'seatingAi.failed.aiOutput';
    case 'AI_UNAVAILABLE':
    case 'TIMED_OUT':
      return 'seatingAi.failed.aiUnavailable';
    default:
      return 'seatingAi.failed.internal';
  }
}

/** A subject choice's key in a picker: `GUEST:<id>`, `HOUSEHOLD:<id>`, `TAG:<id>`. */
export function subjectKey(subject: SeatingSubjectRef): string {
  return `${subject.type}:${subject.id}`;
}

export function parseSubjectKey(key: string): SeatingSubjectRef | undefined {
  const index = key.indexOf(':');
  const type = key.slice(0, index);
  const id = key.slice(index + 1);
  if (index < 0 || id === '' || (type !== 'GUEST' && type !== 'HOUSEHOLD' && type !== 'TAG')) return undefined;
  return { type, id };
}

export interface SubjectChoice {
  id: string;
  type: SeatingSubjectRef['type'];
  name: string;
}

/**
 * The rule and pin pickers' choices (UX.md §6.10a): the plan's guests (attending, seated, or
 * waiting for an answer in an attending household, D-100), their households, and the wedding's
 * tags, each sorted by name. The picker groups them under a heading per type (SubjectPicker).
 */
export function subjectChoices(
  plan: SeatingPlan,
  tags: readonly Tag[],
  guestName: (guest: SeatingGuest) => string,
  locale: string,
): SubjectChoice[] {
  const collator = new Intl.Collator(locale, { sensitivity: 'base', numeric: true });
  const byName = (a: SubjectChoice, b: SubjectChoice) => collator.compare(a.name, b.name);
  const guests = plan.guests.map((guest) => ({ id: subjectKey({ type: 'GUEST', id: guest.guestId }), type: 'GUEST' as const, name: guestName(guest) }));
  const households = new Map<string, SubjectChoice>();
  for (const guest of plan.guests) {
    households.set(guest.householdId, { id: subjectKey({ type: 'HOUSEHOLD', id: guest.householdId }), type: 'HOUSEHOLD', name: guest.householdName });
  }
  const tagChoices = tags.map((tag) => ({ id: subjectKey({ type: 'TAG', id: tag.id }), type: 'TAG' as const, name: tag.name }));
  return [...households.values()].sort(byName).concat(tagChoices.sort(byName), guests.sort(byName));
}

/** What the draft does to one guest at a table: newly seated, moved from another table, or unchanged. */
export type DraftChange = 'new' | 'moved' | 'kept';

export interface DraftSeat {
  guestId: string;
  guest: SeatingGuest | undefined;
  change: DraftChange;
  /** The table the guest sits at now, for a moved guest. */
  fromTableId: string | null;
}

/** What the draft does to a table (D-115): nothing, adds it, or removes it. */
export type DraftTableChange = 'kept' | 'added' | 'removed';

export interface DraftRaise {
  from: number;
  to: number;
  reason: SeatingSuggestionCapacityChangeReason;
}

export interface DraftTable {
  /**
   * The table as it would be: `seatsTaken`, `assignments` and a raised `capacity` after the draft.
   * An added table (D-115) is built from the draft (its id becomes the real table's on apply).
   */
  table: SeatingTable;
  seats: DraftSeat[];
  note: string | null;
  newCount: number;
  change: DraftTableChange;
  /** D-115: the draft gives the table more seats. */
  raise: DraftRaise | null;
}

export interface DraftPreview {
  /** Every table after the draft, the plan's and the added ones, in number order; removed ones excluded. */
  tables: DraftTable[];
  /** D-115: the plan tables the draft removes (empty after it), in number order. */
  removed: DraftTable[];
  /** Guests the draft seats who have no seat now. */
  newSeats: number;
  /** Guests the draft moves to another table. */
  moves: number;
  /** START_OVER: seated guests the draft leaves without a seat (they are in `unplaced`); FIX_WARNINGS: the declined guests it unseats. */
  unseated: string[];
  /** Guests seated after the draft (seat-taking or not). */
  seatedAfter: number;
  /** D-115: how many tables it adds, removes and enlarges. */
  added: number;
  enlarged: number;
}

/** An added table (D-115) as the seating page's `SeatingTable`, before it exists. */
/**
 * D-120: a plan table as the draft would leave it named. An automatic name (D-97) is computed by the
 * server from the seats after the apply (`tableNames`), so the review never shows a table under the
 * name of the guests who are leaving it; a name the couple typed stays as is.
 */
function afterName(table: SeatingTable, suggestion: SeatingSuggestion): SeatingTable {
  if (table.nameSource === 'CUSTOM') return table;
  const after = suggestion.tableNames.find((entry) => entry.tableId === table.id);
  if (after === undefined) return table;
  return { ...table, name: after.name, nameSource: after.nameSource, nameGroups: after.nameGroups };
}

function addedTable(added: SeatingSuggestionAddedTable): SeatingTable {
  return {
    id: added.tableId,
    number: added.number,
    name: added.name,
    nameSource: added.nameSource,
    nameGroups: added.nameGroups,
    capacity: added.capacity,
    shape: added.shape,
    posX: added.posX,
    posY: added.posY,
    rotation: 0,
    coupleTable: false,
    version: 0,
    seatsTaken: 0,
    assignments: [],
  };
}

/**
 * The plan as the draft would leave it (API.md §B9a "Modes"): `FILL_EMPTY` adds the draft's seats to
 * the current ones; `START_OVER` keeps only the seats that need attention (D-15) or belong to guests
 * not attending, and seats everyone else where the draft says (a lone infant the draft moves to its
 * family, D-111, follows the draft). With D-115 the draft also adds tables (their seats count like
 * any other), removes empty ones and raises capacities. Tables keep their number order.
 *
 * `FIX_WARNINGS` (SEAT-23) keeps every seat but the declined guests it unseats (`moves` with no
 * `toTableId`), and moves the guests in `assignments`.
 *
 * With `FILL_EMPTY` after a plan change, a draft seat of a guest seated meanwhile shows as "moved";
 * apply skips it (§B9a) and the "changed" banner says so (PR #91 review).
 */
export function draftPreview(plan: SeatingPlan, tables: readonly SeatingTable[], suggestion: SeatingSuggestion): DraftPreview {
  const guests = new Map(plan.guests.map((guest) => [guest.guestId, guest]));
  const flagged = new Set(plan.tables.flatMap((table) => table.assignments.filter((a) => a.needsAttention).map((a) => a.guestId)));
  const after = new Map<string, string>();
  const unseats = new Set(suggestion.moves.filter((move) => move.toTableId === null).map((move) => move.guestId));
  for (const guest of plan.guests) {
    if (guest.tableId === null) continue;
    const kept =
      suggestion.mode === 'FIX_WARNINGS'
        ? !unseats.has(guest.guestId)
        : suggestion.mode === 'FILL_EMPTY' || flagged.has(guest.guestId) || guest.rsvpStatus !== 'ATTENDING';
    if (kept) after.set(guest.guestId, guest.tableId);
  }
  for (const seat of suggestion.assignments) after.set(seat.guestId, seat.tableId);
  const notes = new Map(suggestion.tableNotes.map((note) => [note.tableId, note.note]));
  const raises = new Map(suggestion.capacityChanges.map((change) => [change.tableId, { from: change.from, to: change.to, reason: change.reason }]));
  const removedIds = new Set(suggestion.removedTableIds);
  const all: { table: SeatingTable; change: DraftTableChange }[] = [
    ...tables.map((table) => ({ table: removedIds.has(table.id) ? table : afterName(table, suggestion), change: removedIds.has(table.id) ? ('removed' as const) : ('kept' as const) })),
    ...suggestion.addedTables.map((added) => ({ table: addedTable(added), change: 'added' as const })),
  ];
  let newSeats = 0;
  let moves = 0;
  const entries: DraftTable[] = all.map(({ table, change: tableChange }) => {
    const seats: DraftSeat[] = [];
    for (const [guestId, tableId] of after) {
      if (tableId !== table.id) continue;
      const guest = guests.get(guestId);
      const current = guest?.tableId ?? null;
      const change: DraftChange = current === null ? 'new' : current === table.id ? 'kept' : 'moved';
      if (change === 'new') newSeats += 1;
      if (change === 'moved') moves += 1;
      seats.push({ guestId, guest, change, fromTableId: change === 'moved' ? current : null });
    }
    const seatsTaken = seats.filter((seat) => seat.guest === undefined || takesSeat(seat.guest)).length;
    const assignments = seats.map((seat) => ({
      guestId: seat.guestId,
      tableId: table.id,
      tableNumber: table.number,
      takesSeat: seat.guest === undefined || takesSeat(seat.guest),
      needsAttention: flagged.has(seat.guestId),
      attentionReason: null,
      attentionSince: null,
    }));
    const raise = raises.get(table.id) ?? null;
    // An added table's capacity already includes its raise; a plan table's grows here.
    const capacity = raise !== null && tableChange === 'kept' ? Math.max(table.capacity, raise.to) : table.capacity;
    return {
      table: { ...table, capacity, seatsTaken, assignments },
      seats,
      note: notes.get(table.id) ?? null,
      newCount: seats.filter((seat) => seat.change === 'new').length,
      change: tableChange,
      raise: raise !== null && tableChange !== 'removed' ? raise : null,
    };
  });
  const byNumber = (a: DraftTable, b: DraftTable) => a.table.number - b.table.number;
  const unseated = plan.guests.filter((guest) => guest.tableId !== null && !after.has(guest.guestId)).map((guest) => guest.guestId);
  const kept = entries.filter((entry) => entry.change !== 'removed').sort(byNumber);
  return {
    tables: kept,
    removed: entries.filter((entry) => entry.change === 'removed').sort(byNumber),
    newSeats,
    moves,
    unseated,
    seatedAfter: after.size,
    added: suggestion.addedTables.length,
    enlarged: kept.filter((entry) => entry.raise !== null).length,
  };
}
