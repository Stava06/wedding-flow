// The AI seating suggestion of the in-memory BFF (API.md §B9a, contracts/openapi.yaml; SEAT-18…22,
// D-101…D-104): preferences (instructions versioned with the plan), rules and pins with their
// conflicts and caps, and suggestions that go PENDING → RUNNING → READY over two polls. The "AI"
// is a deterministic greedy pass (households together, by table number) standing in for Claude and
// the rule checker; apply follows D-103 (FILL_EMPTY applies what still fits and lists the rest,
// START_OVER and FIX_WARNINGS after a change are 409 `suggestion-outdated`). "Fix warnings"
// (SEAT-23) unseats declined guests and moves whole households off a table over capacity to the
// lowest-numbered table with room. Synthetic data only.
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

type Stored = Omit<SeatingSuggestion, 'tableNames'> & { polls: number; fingerprint: string };

export class FakeSeatingAi {
  /** False: the server has no Claude API key (D-101). */
  available = true;
  instructions: string | null = null;
  readonly rules = new Map<string, SeatingRule>();
  readonly pins = new Map<string, SeatingPin>();
  readonly suggestions = new Map<string, Stored>();
  /** The AI's summary of the next draft. */
  summary = 'Families stay together; the rest fill the lowest-numbered tables.';
  /**
   * D-115: the draft may change tables. A household that fits nowhere gets a table raised by up to 2
   * seats (HOUSEHOLD_TOGETHER) or, failing that, a new table of the default size; "Start over"
   * removes unnamed tables it leaves empty.
   */
  tableChanges = false;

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
  private draft(
    mode: 'FILL_EMPTY' | 'START_OVER',
  ): Pick<SeatingSuggestion, 'assignments' | 'unplaced' | 'tableNotes' | 'repaired' | 'addedTables' | 'removedTableIds' | 'capacityChanges' | 'moves' | 'warnings'> {
    const guests = [...this.seating.guests.values()].filter((guest) => guest.rsvpStatus === 'ATTENDING');
    const flagged = this.seating.flagged;
    const seats = new Map<string, string | null>();
    for (const guest of this.seating.guests.values()) {
      const keep = mode === 'FILL_EMPTY' || flagged.has(guest.guestId) || guest.rsvpStatus !== 'ATTENDING';
      seats.set(guest.guestId, keep ? guest.tableId : null);
    }
    const tables: { id: string; number: number; capacity: number }[] = [...this.seating.tables.values()]
      .sort((a, b) => a.number - b.number)
      .map((table) => ({ id: table.id, number: table.number, capacity: table.capacity }));
    const households = new Map<string, SeatingGuest[]>();
    for (const guest of guests.filter((candidate) => seats.get(candidate.guestId) === null)) {
      households.set(guest.householdId, [...(households.get(guest.householdId) ?? []), guest]);
    }
    const assignments: SeatingSuggestion['assignments'] = [];
    const unplaced: SeatingSuggestion['unplaced'] = [];
    const addedTables: SeatingSuggestion['addedTables'] = [];
    const capacityChanges: SeatingSuggestion['capacityChanges'] = [];
    const free = (table: { id: string; capacity: number }) => table.capacity - this.taken(table.id, seats);
    const nextNumber = () => {
      const used = new Set(tables.map((table) => table.number));
      let number = 1;
      while (used.has(number)) number += 1;
      return number;
    };
    const baseY = this.seating.tables.size === 0 ? 0 : Math.max(...[...this.seating.tables.values()].map((table) => table.posY)) + 200;
    for (const members of households.values()) {
      const need = members.filter((guest) => this.takes(guest)).length;
      let table = tables.find((candidate) => free(candidate) >= need);
      if (table === undefined && this.tableChanges) {
        const raisable = tables.find((candidate) => !addedTables.some((added) => added.tableId === candidate.id) && free(candidate) > 0 && need - free(candidate) <= 2);
        if (raisable !== undefined) {
          const to = raisable.capacity + need - free(raisable);
          capacityChanges.push({ tableId: raisable.id, tableNumber: raisable.number, from: raisable.capacity, to, reason: 'HOUSEHOLD_TOGETHER' });
          raisable.capacity = to;
          table = raisable;
        } else {
          const capacity = Math.max(need, this.seating.defaultTableCapacity);
          const added = { id: newId(), number: nextNumber(), capacity };
          tables.push(added);
          addedTables.push({
            tableId: added.id,
            number: added.number,
            name: members[0]?.householdName ?? `Table ${String(added.number)}`,
            nameSource: 'GROUPS',
            nameGroups: [members[0]?.householdName ?? ''],
            capacity,
            shape: 'ROUND',
            posX: (addedTables.length % 8) * 200,
            posY: baseY,
          });
          table = added;
        }
      }
      for (const guest of members) {
        if (table === undefined) {
          unplaced.push({ guestId: guest.guestId, reason: 'NO_ROOM', note: null });
          continue;
        }
        seats.set(guest.guestId, table.id);
        assignments.push({ guestId: guest.guestId, tableId: table.id, tableNumber: table.number, currentTableId: guest.tableId });
      }
    }
    const used = new Set([...seats.values()].filter((id): id is string => id !== null));
    const removedTableIds =
      this.tableChanges && mode === 'START_OVER'
        ? [...this.seating.tables.values()].filter((table) => table.customName === null && !table.coupleTable && !used.has(table.id)).map((table) => table.id)
        : [];
    const noted = new Set(assignments.map((seat) => seat.tableId));
    const tableNotes = tables.filter((table) => noted.has(table.id)).map((table) => ({ tableId: table.id, tableNumber: table.number, note: 'Households kept together.' }));
    return { assignments, unplaced, tableNotes, repaired: 0, addedTables, removedTableIds, capacityChanges, moves: [], warnings: [] };
  }

  /**
   * SEAT-23's stand-in: the warnings (tables over capacity, declined guests still seated), the
   * declined guests unseated, and whole households moved off each table over capacity, last seated
   * first, to the lowest-numbered table that isn't over capacity and has room.
   */
  private fix(): Pick<SeatingSuggestion, 'assignments' | 'unplaced' | 'tableNotes' | 'repaired' | 'addedTables' | 'removedTableIds' | 'capacityChanges' | 'moves' | 'warnings'> {
    const seats = new Map([...this.seating.guests.values()].map((guest) => [guest.guestId, guest.tableId]));
    const tables = [...this.seating.tables.values()].sort((a, b) => a.number - b.number);
    const moves: SeatingSuggestion['moves'] = [];
    const warnings: SeatingSuggestion['warnings'] = [];
    for (const guest of this.seating.guests.values()) {
      if (guest.tableId === null || guest.rsvpStatus !== 'DECLINED' || !this.seating.flagged.has(guest.guestId)) continue;
      const table = this.seating.tables.get(guest.tableId);
      warnings.push({ kind: 'DECLINED', tableId: guest.tableId, tableNumber: table?.number ?? null, guestId: guest.guestId, seats: 0, capacity: table?.capacity ?? 0, fixed: true });
      moves.push({ guestId: guest.guestId, fromTableId: guest.tableId, fromTableNumber: table?.number ?? null, toTableId: null, toTableNumber: null, reason: 'DECLINED', note: null });
      seats.set(guest.guestId, null);
    }
    const over = tables.filter((table) => this.taken(table.id, seats) > table.capacity);
    const assignments: SeatingSuggestion['assignments'] = [];
    for (const table of over) {
      const warning = { kind: 'OVER_CAPACITY' as const, tableId: table.id, tableNumber: table.number, guestId: null, seats: this.taken(table.id, seats), capacity: table.capacity, fixed: false };
      const households = new Map<string, SeatingGuest[]>();
      for (const guest of this.seating.guests.values()) {
        if (seats.get(guest.guestId) === table.id) households.set(guest.householdId, [...(households.get(guest.householdId) ?? []), guest]);
      }
      for (const members of [...households.values()].reverse()) {
        if (this.taken(table.id, seats) <= table.capacity) break;
        const need = members.filter((guest) => this.takes(guest)).length;
        const target = tables.find((candidate) => !over.includes(candidate) && candidate.capacity - this.taken(candidate.id, seats) >= need);
        if (target === undefined) continue;
        for (const guest of members) {
          seats.set(guest.guestId, target.id);
          assignments.push({ guestId: guest.guestId, tableId: target.id, tableNumber: target.number, currentTableId: table.id });
          moves.push({ guestId: guest.guestId, fromTableId: table.id, fromTableNumber: table.number, toTableId: target.id, toTableNumber: target.number, reason: 'OVER_CAPACITY', note: 'Moved together as a household.' });
        }
      }
      warnings.push({ ...warning, fixed: this.taken(table.id, seats) <= table.capacity });
    }
    return { assignments, unplaced: [], tableNotes: [], repaired: 0, addedTables: [], removedTableIds: [], capacityChanges: [], moves, warnings };
  }

  private view(stored: Stored): SeatingSuggestion {
    const { id, status, mode, errorCode, summary, assignments, unplaced, tableNotes, repaired, addedTables, removedTableIds, capacityChanges, moves, warnings, createdAt, finishedAt, appliedAt } = stored;
    const planChanged = status === 'READY' && stored.fingerprint !== this.fingerprint();
    // The fake leaves the names after the draft out (D-120): the review then shows the current ones.
    return { id, status, mode, errorCode, summary, planChanged, assignments, unplaced, tableNotes, repaired, addedTables, removedTableIds, capacityChanges, moves, warnings, tableNames: [], createdAt, finishedAt, appliedAt };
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
        moves: [],
        warnings: [],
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
        if (stored.mode === 'FIX_WARNINGS') {
          const fix = this.fix();
          if (fix.warnings.length === 0) Object.assign(stored, { status: 'FAILED', errorCode: 'NOTHING_TO_FIX', finishedAt: NOW });
          else Object.assign(stored, fix, { status: 'READY', summary: null, finishedAt: NOW, fingerprint: this.fingerprint() });
        } else {
          Object.assign(stored, this.draft(stored.mode), { status: 'READY', summary: this.summary, finishedAt: NOW, fingerprint: this.fingerprint() });
        }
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
      if (changed && stored.mode !== 'FILL_EMPTY') return problem(409, 'SUGGESTION_OUTDATED');
      const before = new Map([...this.seating.guests.values()].map((guest) => [guest.guestId, guest.tableId]));
      if (stored.mode === 'FIX_WARNINGS') {
        // The plan is as the draft saw it: unseat the declined guests, then make every move.
        const freed = stored.moves.filter((move) => move.toTableId === null);
        for (const move of freed) {
          this.seating.seat(move.guestId, null);
          this.seating.flagged.delete(move.guestId);
        }
        for (const seat of stored.assignments) this.seating.seat(seat.guestId, seat.tableId);
        Object.assign(stored, { status: 'APPLIED', appliedAt: NOW });
        const seatChanges = [...this.seating.guests.values()].flatMap((guest) => {
          const from = before.get(guest.guestId) ?? null;
          return from === guest.tableId ? [] : [{ guestId: guest.guestId, fromTableId: from, toTableId: guest.tableId }];
        });
        return {
          status: 200,
          body: { suggestionId: stored.id, seated: stored.assignments.length, unseated: freed.length, skipped: [], planChanged: false, addedTables: [], removedTables: [], capacityChanges: [], seatChanges },
        };
      }
      let unseated = 0;
      if (stored.mode === 'START_OVER') {
        for (const guest of this.seating.guests.values()) {
          if (guest.tableId !== null && guest.rsvpStatus === 'ATTENDING' && !this.seating.flagged.has(guest.guestId)) {
            this.seating.seat(guest.guestId, null);
            unseated += 1;
          }
        }
      }
      // D-115: removed tables (empty now), added tables (the draft's ids), raised capacities.
      const removedTables = stored.removedTableIds.flatMap((id) => {
        const table = this.seating.tables.get(id);
        if (table === undefined || [...this.seating.guests.values()].some((guest) => guest.tableId === id)) return [];
        this.seating.tables.delete(id);
        const { number, capacity, shape, posX, posY, rotation } = table;
        return [{ id, number, capacity, shape, posX, posY, rotation, groupTagId: table.seed?.tagId ?? null, groupIndex: table.seed?.index ?? null }];
      });
      const addedTables = stored.addedTables.map((added) => {
        const taken = new Set([...this.seating.tables.values()].map((table) => table.number));
        let number = added.number;
        while (taken.has(number)) number += 1;
        this.seating.planId ??= newId();
        this.seating.tables.set(added.tableId, {
          id: added.tableId,
          number,
          customName: null,
          seed: null,
          coupleTable: false,
          capacity: added.capacity,
          shape: added.shape,
          posX: added.posX,
          posY: added.posY,
          rotation: 0,
          version: 0,
        });
        return { tableId: added.tableId, number, capacity: added.capacity, shape: added.shape, posX: added.posX, posY: added.posY };
      });
      const capacityChanges = stored.capacityChanges.flatMap((change) => {
        const table = this.seating.tables.get(change.tableId);
        if (table === undefined || stored.addedTables.some((added) => added.tableId === change.tableId)) return [];
        if (table.capacity >= change.to) return [];
        table.capacity = change.to;
        table.version += 1;
        return [{ tableId: table.id, from: change.from, to: change.to, version: table.version }];
      });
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
      const seatChanges = [...this.seating.guests.values()].flatMap((guest) => {
        const from = before.get(guest.guestId) ?? null;
        return from === guest.tableId ? [] : [{ guestId: guest.guestId, fromTableId: from, toTableId: guest.tableId }];
      });
      Object.assign(stored, { status: 'APPLIED', appliedAt: NOW });
      return {
        status: 200,
        body: { suggestionId: stored.id, seated, unseated: Math.max(0, unseated - seated), skipped, planChanged: changed, addedTables, removedTables, capacityChanges, seatChanges },
      };
    }
    return undefined;
  }
}
