// The AI seating suggestion of the in-memory BFF (API.md §B9a, contracts/openapi.yaml; SEAT-18…22,
// D-101…D-104): preferences (instructions versioned with the plan), rules and pins with their
// conflicts and caps, and suggestions that go PENDING → RUNNING → READY over two polls. The "AI"
// is a deterministic greedy pass (households together, by table number) standing in for Claude and
// the rule checker; apply follows D-103 (FILL_EMPTY applies what still fits and lists the rest,
// START_OVER after a change is 409 `suggestion-outdated`). Synthetic data only.
import type {
  CreateSeatingPinRequest,
  CreateSeatingRuleRequest,
  CreateSeatingSuggestionRequest,
  SeatingGuest,
  SeatingPin,
  SeatingRule,
  SeatingSubject,
  SeatingSubjectRef,
  SeatingSuggestion,
  UpdateSeatingPreferencesRequest,
} from '../src/api/generated/model';
import { invalidBody, newId, problem, type Reply, type Shape } from './fakeBff';
import type { FakeSeating, SeatingRequestContext } from './fakeSeating';

const PREFS: Shape<UpdateSeatingPreferencesRequest> = { instructions: 'optional', version: 'required' };
const RULE: Shape<CreateSeatingRuleRequest> = { kind: 'required', a: 'required', b: 'required' };
const PIN: Shape<CreateSeatingPinRequest> = { subject: 'required', tableId: 'optional', venueItemId: 'optional' };
const SUGGEST: Shape<CreateSeatingSuggestionRequest> = { mode: 'required' };
const NOW = '2026-12-17T10:00:00Z';

type Stored = SeatingSuggestion & { polls: number; fingerprint: string };

export class FakeSeatingAi {
  /** False: the server has no Claude API key (D-101). */
  available = true;
  instructions: string | null = null;
  readonly rules = new Map<string, SeatingRule>();
  readonly pins = new Map<string, SeatingPin>();
  readonly suggestions = new Map<string, Stored>();
  /** The AI's summary of the next draft. */
  summary = 'Families stay together; the rest fill the lowest-numbered tables.';

  constructor(private readonly seating: FakeSeating) {}

  private takes(guest: SeatingGuest): boolean {
    return guest.ageGroup !== 'INFANT' || guest.needsSeat;
  }

  private taken(tableId: string, seats: ReadonlyMap<string, string | null>): number {
    return [...this.seating.guests.values()].filter((guest) => seats.get(guest.guestId) === tableId && this.takes(guest)).length;
  }

  /** What "changed" means for apply (API.md §B9a): the tables' capacities and the seats. */
  private fingerprint(): string {
    const tables = [...this.seating.tables.values()].map((table) => `${table.id}:${String(table.capacity)}`).sort();
    const seats = [...this.seating.guests.values()].map((guest) => `${guest.guestId}:${guest.tableId ?? '-'}`).sort();
    return JSON.stringify([tables, seats]);
  }

  private label(subject: SeatingSubjectRef): SeatingSubject {
    const guests = [...this.seating.guests.values()];
    let label: string | null;
    if (subject.type === 'GUEST') {
      const guest = this.seating.guests.get(subject.id);
      label = guest === undefined ? null : [guest.firstName, guest.lastName].filter(Boolean).join(' ');
    } else if (subject.type === 'HOUSEHOLD') {
      label = guests.find((guest) => guest.householdId === subject.id)?.householdName ?? null;
    } else {
      label = guests.flatMap((guest) => guest.tags).find((tag) => tag.id === subject.id)?.name ?? null;
    }
    return { ...subject, label };
  }

  private preferences() {
    return {
      instructions: this.instructions,
      version: this.seating.planVersion,
      rules: [...this.rules.values()],
      pins: [...this.pins.values()],
      aiSuggestionsAvailable: this.available,
    };
  }

  /** The stand-in for Claude and the checker: households together at the lowest-numbered table with room. */
  private draft(mode: 'FILL_EMPTY' | 'START_OVER'): Pick<SeatingSuggestion, 'assignments' | 'unplaced' | 'tableNotes' | 'repaired'> {
    const guests = [...this.seating.guests.values()].filter((guest) => guest.rsvpStatus === 'ATTENDING');
    const flagged = this.seating.flagged;
    const seats = new Map<string, string | null>();
    for (const guest of this.seating.guests.values()) {
      const keep = mode === 'FILL_EMPTY' || flagged.has(guest.guestId) || guest.rsvpStatus !== 'ATTENDING';
      seats.set(guest.guestId, keep ? guest.tableId : null);
    }
    const tables = [...this.seating.tables.values()].sort((a, b) => a.number - b.number);
    const households = new Map<string, SeatingGuest[]>();
    for (const guest of guests.filter((candidate) => seats.get(candidate.guestId) === null)) {
      households.set(guest.householdId, [...(households.get(guest.householdId) ?? []), guest]);
    }
    const assignments: SeatingSuggestion['assignments'] = [];
    const unplaced: SeatingSuggestion['unplaced'] = [];
    for (const members of households.values()) {
      const need = members.filter((guest) => this.takes(guest)).length;
      const table = tables.find((candidate) => candidate.capacity - this.taken(candidate.id, seats) >= need);
      for (const guest of members) {
        if (table === undefined) {
          unplaced.push({ guestId: guest.guestId, reason: 'NO_ROOM', note: null });
          continue;
        }
        seats.set(guest.guestId, table.id);
        assignments.push({ guestId: guest.guestId, tableId: table.id, tableNumber: table.number, currentTableId: guest.tableId });
      }
    }
    const used = new Set(assignments.map((seat) => seat.tableId));
    const tableNotes = tables.filter((table) => used.has(table.id)).map((table) => ({ tableId: table.id, tableNumber: table.number, note: 'Households kept together.' }));
    return { assignments, unplaced, tableNotes, repaired: 0 };
  }

  private view(stored: Stored): SeatingSuggestion {
    const { id, status, mode, errorCode, summary, assignments, unplaced, tableNotes, repaired, addedTables, removedTableIds, capacityChanges, createdAt, finishedAt, appliedAt } = stored;
    const planChanged = status === 'READY' && stored.fingerprint !== this.fingerprint();
    return { id, status, mode, errorCode, summary, planChanged, assignments, unplaced, tableNotes, repaired, addedTables, removedTableIds, capacityChanges, createdAt, finishedAt, appliedAt };
  }

  handle(context: SeatingRequestContext): Reply | undefined {
    const { method, rest, body } = context;
    const write = () => context.requireRole('EDITOR') ?? context.requireWritable();
    if (rest === 'seating/preferences' && method === 'GET') return { status: 200, body: this.preferences() };
    if (rest === 'seating/preferences' && method === 'PATCH') {
      const refused = invalidBody(body, PREFS) ?? write();
      if (refused !== undefined) return refused;
      const request = body as UpdateSeatingPreferencesRequest;
      if (request.version !== this.seating.planVersion) return problem(409, 'STALE_VERSION', { currentVersion: this.seating.planVersion });
      if (request.instructions !== undefined) this.instructions = request.instructions?.trim() ? request.instructions : null;
      this.seating.planId ??= newId();
      this.seating.planVersion += 1;
      return { status: 200, body: this.preferences() };
    }
    if (rest === 'seating/rules' && method === 'POST') {
      const refused = invalidBody(body, RULE) ?? write();
      if (refused !== undefined) return refused;
      const request = body as CreateSeatingRuleRequest;
      const key = (ref: SeatingSubjectRef) => `${ref.type}:${ref.id}`;
      if (key(request.a) === key(request.b)) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/b', code: 'DUPLICATE_VALUE', detail: 'x' }] });
      const pair = [key(request.a), key(request.b)].sort().join('|');
      if ([...this.rules.values()].some((rule) => [key(rule.a), key(rule.b)].sort().join('|') === pair)) return problem(409, 'SEATING_RULE_EXISTS');
      if (this.rules.size >= 100) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '', code: 'LIMIT_REACHED', detail: 'x' }] });
      const rule: SeatingRule = { id: newId(), kind: request.kind, a: this.label(request.a), b: this.label(request.b), createdAt: NOW };
      this.rules.set(rule.id, rule);
      return { status: 201, body: rule };
    }
    const ruleMatch = /^seating\/rules\/([^/]+)$/.exec(rest);
    if (ruleMatch !== null && method === 'DELETE') {
      const refused = write();
      if (refused !== undefined) return refused;
      this.rules.delete(ruleMatch[1] ?? '');
      return { status: 204 };
    }
    if (rest === 'seating/pins' && method === 'POST') {
      const refused = invalidBody(body, PIN) ?? write();
      if (refused !== undefined) return refused;
      const request = body as CreateSeatingPinRequest;
      if ((request.tableId === undefined) === (request.venueItemId === undefined)) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/tableId', code: 'REQUIRED', detail: 'x' }] });
      if ([...this.pins.values()].some((pin) => pin.subject.type === request.subject.type && pin.subject.id === request.subject.id)) return problem(409, 'SEATING_RULE_EXISTS');
      const table = request.tableId === undefined ? undefined : this.seating.tables.get(request.tableId);
      const item = request.venueItemId === undefined ? undefined : this.seating.venueItems.get(request.venueItemId);
      if (request.tableId !== undefined && table === undefined) return problem(404, 'NOT_FOUND');
      if (request.venueItemId !== undefined && item === undefined) return problem(404, 'NOT_FOUND');
      const pin: SeatingPin = {
        id: newId(),
        subject: this.label(request.subject),
        tableId: table?.id ?? null,
        tableNumber: table?.number ?? null,
        venueItemId: item?.id ?? null,
        venueItemKind: item?.kind ?? null,
        venueItemLabel: item?.label ?? null,
        createdAt: NOW,
      };
      this.pins.set(pin.id, pin);
      return { status: 201, body: pin };
    }
    const pinMatch = /^seating\/pins\/([^/]+)$/.exec(rest);
    if (pinMatch !== null && method === 'DELETE') {
      const refused = write();
      if (refused !== undefined) return refused;
      this.pins.delete(pinMatch[1] ?? '');
      return { status: 204 };
    }
    if (rest === 'seating/suggestions' && method === 'GET') {
      const items = [...this.suggestions.values()].reverse().slice(0, 10).map((stored) => {
        const { id, status, mode, errorCode, createdAt, finishedAt, appliedAt } = stored;
        return { id, status, mode, errorCode, createdAt, finishedAt, appliedAt };
      });
      return { status: 200, body: { aiSuggestionsAvailable: this.available, items } };
    }
    if (rest === 'seating/suggestions' && method === 'POST') {
      const refused = invalidBody(body, SUGGEST) ?? write();
      if (refused !== undefined) return refused;
      if (!this.available) return problem(409, 'AI_SUGGESTIONS_UNAVAILABLE');
      const running = [...this.suggestions.values()].find((stored) => stored.status === 'PENDING' || stored.status === 'RUNNING');
      if (running !== undefined) return problem(409, 'SUGGESTION_IN_PROGRESS', { suggestionId: running.id });
      const mode = (body as CreateSeatingSuggestionRequest).mode;
      const id = newId();
      const stored: Stored = {
        id,
        status: 'PENDING',
        mode,
        errorCode: null,
        summary: null,
        planChanged: false,
        assignments: [],
        unplaced: [],
        tableNotes: [],
        repaired: 0,
        addedTables: [],
        removedTableIds: [],
        capacityChanges: [],
        createdAt: NOW,
        finishedAt: null,
        appliedAt: null,
        polls: 0,
        fingerprint: this.fingerprint(),
      };
      this.suggestions.set(id, stored);
      return { status: 202, body: this.view(stored), headers: { location: `/api/v1/weddings/x/seating/suggestions/${id}` } };
    }
    const suggestionMatch = /^seating\/suggestions\/([^/]+)(\/apply)?$/.exec(rest);
    if (suggestionMatch === null) return undefined;
    const stored = this.suggestions.get(suggestionMatch[1] ?? '');
    if (stored === undefined) return problem(404, 'NOT_FOUND');
    if (suggestionMatch[2] === undefined && method === 'GET') {
      // Two polls: RUNNING, then the draft (the run reads the plan when it starts).
      stored.polls += 1;
      if (stored.status === 'PENDING') stored.status = 'RUNNING';
      else if (stored.status === 'RUNNING') {
        Object.assign(stored, this.draft(stored.mode), { status: 'READY', summary: this.summary, finishedAt: NOW, fingerprint: this.fingerprint() });
      }
      return { status: 200, body: this.view(stored) };
    }
    if (suggestionMatch[2] === undefined && method === 'DELETE') {
      const refused = write();
      if (refused !== undefined) return refused;
      this.suggestions.delete(stored.id);
      return { status: 204 };
    }
    if (suggestionMatch[2] !== undefined && method === 'POST') {
      const refused = write();
      if (refused !== undefined) return refused;
      if (stored.status !== 'READY') return problem(409, 'SUGGESTION_NOT_READY', { suggestionStatus: stored.status });
      const changed = stored.fingerprint !== this.fingerprint();
      if (changed && stored.mode === 'START_OVER') return problem(409, 'SUGGESTION_OUTDATED');
      let unseated = 0;
      if (stored.mode === 'START_OVER') {
        for (const guest of this.seating.guests.values()) {
          if (guest.tableId !== null && guest.rsvpStatus === 'ATTENDING' && !this.seating.flagged.has(guest.guestId)) {
            this.seating.seat(guest.guestId, null);
            unseated += 1;
          }
        }
      }
      const seats = new Map([...this.seating.guests.values()].map((guest) => [guest.guestId, guest.tableId]));
      const skipped: { guestId: string; reason: 'NO_ROOM' }[] = [];
      let seated = 0;
      for (const seat of stored.assignments) {
        const guest = this.seating.guests.get(seat.guestId);
        const table = this.seating.tables.get(seat.tableId);
        const fits = guest !== undefined && table !== undefined && guest.tableId === null && table.capacity - this.taken(table.id, seats) >= (this.takes(guest) ? 1 : 0);
        if (!fits) {
          skipped.push({ guestId: seat.guestId, reason: 'NO_ROOM' });
          continue;
        }
        this.seating.seat(seat.guestId, seat.tableId);
        seats.set(seat.guestId, seat.tableId);
        seated += 1;
      }
      Object.assign(stored, { status: 'APPLIED', appliedAt: NOW });
      return { status: 200, body: { suggestionId: stored.id, seated, unseated: Math.max(0, unseated - seated), skipped, planChanged: changed, addedTables: [], removedTables: [], capacityChanges: [] } };
    }
    return undefined;
  }
}
