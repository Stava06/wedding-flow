// AI seating suggestion helpers (UX.md §6.10a; API.md §B9a; SEAT-18…22, D-101…D-104): the limits,
// the polling schedule, the subject picker's choices, the failure texts, and the draft preview
// computed against the current plan.
import type { MessageKey } from '../i18n/locale';
import type {
  SeatingGuest,
  SeatingPlan,
  SeatingSubjectRef,
  SeatingSuggestion,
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

export type SuggestionMode = 'FILL_EMPTY' | 'START_OVER';
export const SUGGESTION_MODES: readonly SuggestionMode[] = ['FILL_EMPTY', 'START_OVER'];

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
 * tags, each sorted by name. One combobox lists all three; the type is shown next to the name.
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

export interface DraftTable {
  /** The table as it would be: `seatsTaken` and `assignments` after the draft. */
  table: SeatingTable;
  seats: DraftSeat[];
  note: string | null;
  newCount: number;
}

export interface DraftPreview {
  tables: DraftTable[];
  /** Guests the draft seats who have no seat now. */
  newSeats: number;
  /** Guests the draft moves to another table. */
  moves: number;
  /** START_OVER: seated guests the draft leaves without a seat (they are in `unplaced`). */
  unseated: string[];
  /** Guests seated after the draft (seat-taking or not). */
  seatedAfter: number;
}

/**
 * The plan as the draft would leave it (API.md §B9a "Modes"): `FILL_EMPTY` adds the draft's seats to
 * the current ones; `START_OVER` keeps only the seats that need attention (D-15) or belong to guests
 * not attending, and seats everyone else where the draft says. Tables keep their number order.
 */
export function draftPreview(plan: SeatingPlan, tables: readonly SeatingTable[], suggestion: SeatingSuggestion): DraftPreview {
  const guests = new Map(plan.guests.map((guest) => [guest.guestId, guest]));
  const flagged = new Set(plan.tables.flatMap((table) => table.assignments.filter((a) => a.needsAttention).map((a) => a.guestId)));
  const after = new Map<string, string>();
  for (const guest of plan.guests) {
    if (guest.tableId === null) continue;
    const kept = suggestion.mode === 'FILL_EMPTY' || flagged.has(guest.guestId) || guest.rsvpStatus !== 'ATTENDING';
    if (kept) after.set(guest.guestId, guest.tableId);
  }
  for (const seat of suggestion.assignments) after.set(seat.guestId, seat.tableId);
  const notes = new Map(suggestion.tableNotes.map((note) => [note.tableId, note.note]));
  let newSeats = 0;
  let moves = 0;
  const result: DraftTable[] = tables.map((table) => {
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
    return { table: { ...table, seatsTaken, assignments }, seats, note: notes.get(table.id) ?? null, newCount: seats.filter((seat) => seat.change === 'new').length };
  });
  const unseated = plan.guests.filter((guest) => guest.tableId !== null && !after.has(guest.guestId)).map((guest) => guest.guestId);
  return { tables: result, newSeats, moves, unseated, seatedAfter: after.size };
}
