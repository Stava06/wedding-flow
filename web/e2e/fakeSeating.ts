// The seating module of the in-memory BFF (slices 7.8 and seating v2; API.md §B9,
// contracts/openapi.yaml): tables with numbers (smallest free, unique; D-98), custom or automatic
// names (D-97: after the households seated there, or the tag a group table was made from), the
// couple's table (D-99), capacity (SEAT-2, SEAT-8), assignments with the capacity and one-seat rules
// (SEAT-4, SEAT-5, D-19), moves with the `fromTableId` precondition, unassign, the D-15 attention
// flags (and D-111's infant flag, cleared when the infant is moved to its family), the plan's default table size and the suggestion (D-95), the inventory wizard and batch
// delete of empty tables, group tables (D-96), renumbering by position, venue items (D-99), and the
// resets and the restore that undoes them (D-110), with unassign's `fromTableId`, and a household
// moved to one table, all or nothing (D-123, `seatHousehold`).
// Its guests are seeded by the test (`addGuest`), with their RSVP status. Synthetic data only.
import type {
  AssignSeatRequest,
  AttentionItem,
  CreateTableRequest,
  CreateTablesFromHouseholdsRequest,
  CreateTablesFromTagRequest,
  CreateTablesRequest,
  CreateVenueItemRequest,
  DeleteEmptyTablesRequest,
  MoveSeatRequest,
  RenumberTablesRequest,
  ResetSeatingByTagRequest,
  ResetSeatingRequest,
  RestoreSeatingRequest,
  RestoreSeatingResult,
  SeatHouseholdRequest,
  SeatRef,
  SeatingGuest,
  SeatingPlan,
  SeatingTable,
  TableDefinition,
  TableSuggestion,
  UpdateSeatingPlanRequest,
  UpdateTableRequest,
  UpdateVenueItemRequest,
  VenueItem,
} from '../src/api/generated/model';
import { invalidBody, newId, problem, type Reply, type Shape } from './fakeBff';
import type { SeatingRelation } from './fakeGuests';
import { FakeSeatingAi } from './fakeSeatingAi';

const CREATE: Shape<CreateTableRequest> = { name: 'optional', capacity: 'required', shape: 'optional', posX: 'optional', posY: 'optional', number: 'optional', coupleTable: 'optional', rotation: 'optional' };
const UPDATE: Shape<UpdateTableRequest> = { name: 'optional', number: 'optional', capacity: 'optional', shape: 'optional', posX: 'optional', posY: 'optional', coupleTable: 'optional', rotation: 'optional', version: 'required' };
const ASSIGN: Shape<AssignSeatRequest> = { guestId: 'required', tableId: 'required' };
const MOVE: Shape<MoveSeatRequest> = { tableId: 'required', fromTableId: 'required' };
const SEAT_HOUSEHOLD: Shape<SeatHouseholdRequest> = { tableId: 'required', guests: 'optional' };
const PLAN: Shape<UpdateSeatingPlanRequest> = { defaultTableCapacity: 'optional', maxTables: 'optional', version: 'required' };
const BULK_CREATE: Shape<CreateTablesRequest> = { rows: 'required' };
const BULK_DELETE: Shape<DeleteEmptyTablesRequest> = { tableIds: 'required' };
const FROM_HOUSEHOLDS: Shape<CreateTablesFromHouseholdsRequest> = { householdIds: 'required', capacity: 'optional', shape: 'optional' };
const FROM_TAG: Shape<CreateTablesFromTagRequest> = { tagId: 'required', capacity: 'optional', shape: 'optional' };
const RENUMBER: Shape<RenumberTablesRequest> = { readingDirection: 'optional', rowTolerance: 'optional' };
const CREATE_ITEM: Shape<CreateVenueItemRequest> = { kind: 'required', label: 'optional', posX: 'optional', posY: 'optional', width: 'optional', height: 'optional', rotation: 'optional' };
const UPDATE_ITEM: Shape<UpdateVenueItemRequest> = { kind: 'optional', label: 'optional', posX: 'optional', posY: 'optional', width: 'optional', height: 'optional', rotation: 'optional', version: 'required' };
const RESET: Shape<ResetSeatingRequest> = { deleteTables: 'optional' };
const RESET_BY_TAG: Shape<ResetSeatingByTagRequest> = { tagId: 'required' };
const RESTORE: Shape<RestoreSeatingRequest> = { tables: 'optional', assignments: 'optional' };
const ITEM_SIZE = { DANCE_FLOOR: [400, 400], STAGE: [400, 150], BAR: [300, 100], ENTRANCE: [200, 50] } as const;
const TABLES_MAX = 150;
const ITEMS_MAX = 30;

/** A table as stored: `customName` null = automatic (D-97); `seed` = the tag a group table was made from. */
export interface StoredTable {
  id: string;
  number: number;
  customName: string | null;
  seed: { tagId: string; tagName: string; index: number | null } | null;
  coupleTable: boolean;
  capacity: number;
  shape: 'ROUND' | 'RECT';
  posX: number;
  posY: number;
  rotation: number;
  version: number;
}

export interface SeatingRequestContext {
  method: string;
  rest: string;
  body: unknown;
  query: URLSearchParams;
  requireRole: (role: 'EDITOR' | 'OWNER') => Reply | undefined;
  requireWritable: () => Reply | undefined;
}

/** D-116: what group tables read of the guest module (the same guest ids when the test seeds both). */
export interface SeatingRelations {
  seatingRelation(guestId: string): SeatingRelation | undefined;
  linkPairs(): [string, string][];
}

export class FakeSeating {
  constructor(private readonly relations?: SeatingRelations) {}

  readonly guests = new Map<string, SeatingGuest>();
  readonly tables = new Map<string, StoredTable>();
  readonly venueItems = new Map<string, VenueItem>();
  /** Guest id → the attention flag's start: a seated guest who then declined (D-15), or an infant without family (D-111). */
  readonly flagged = new Map<string, string>();
  /** Guest id → the flag's reason when it isn't DECLINED (the default). */
  readonly flagReason = new Map<string, 'INFANT_WITHOUT_FAMILY'>();
  planId: string | null = null;
  defaultTableCapacity = 10;
  /** The hall's table limit (D-118); null = none. */
  maxTables: number | null = null;
  planVersion = 0;
  /** Guests with the tag who haven't answered (not in the plan's guests): counted in the suggestion. */
  awaiting = 0;
  /** The AI seating suggestion's preferences and runs (API.md §B9a). */
  readonly ai = new FakeSeatingAi(this);

  addGuest(firstName: string, lastName: string | null, householdName: string, overrides: Partial<SeatingGuest> = {}): string {
    const guestId = overrides.guestId ?? newId();
    this.guests.set(guestId, {
      guestId,
      firstName,
      lastName,
      householdId: overrides.householdId ?? `${householdName}-id`,
      householdName,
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
    return guestId;
  }

  private freeNumber(): number {
    const taken = new Set([...this.tables.values()].map((table) => table.number));
    let number = 1;
    while (taken.has(number)) number += 1;
    return number;
  }

  /** A table with the next free number; `name` null = automatic. */
  addTable(name: string | null, capacity: number, shape: 'ROUND' | 'RECT' = 'ROUND', extra: Partial<StoredTable> = {}): string {
    const id = newId();
    this.planId ??= newId();
    this.tables.set(id, { id, number: this.freeNumber(), customName: name, seed: null, coupleTable: false, capacity, shape, posX: 0, posY: 0, rotation: 0, version: 0, ...extra });
    return id;
  }

  addVenueItem(kind: VenueItem['kind'], posX: number, posY: number, label: string | null = null): string {
    const id = newId();
    this.planId ??= newId();
    const [width, height] = ITEM_SIZE[kind];
    this.venueItems.set(id, { id, kind, label, posX, posY, width, height, rotation: 0, version: 0 });
    return id;
  }

  /** A seat taken directly (another user, or the seed). */
  seat(guestId: string, tableId: string | null): void {
    const guest = this.guests.get(guestId);
    if (guest !== undefined) {
      this.guests.set(guestId, { ...guest, tableId, tableNumber: tableId === null ? null : (this.tables.get(tableId)?.number ?? null) });
    }
  }

  /** D-111: the household has someone an infant can sit with. */
  private hasFamily(householdId: string): boolean {
    return [...this.guests.values()].some((guest) => guest.householdId === householdId && guest.ageGroup !== 'INFANT');
  }

  /** D-111: the household's infants who leave the guest's table with them (the last non-infant there). */
  private followers(guestId: string): SeatingGuest[] {
    const guest = this.guests.get(guestId);
    if (guest === undefined || guest.tableId === null || guest.ageGroup === 'INFANT') return [];
    const household = [...this.guests.values()].filter((other) => other.householdId === guest.householdId && other.tableId === guest.tableId);
    if (household.some((other) => other.guestId !== guestId && other.ageGroup !== 'INFANT')) return [];
    return household.filter((other) => other.ageGroup === 'INFANT');
  }

  private takes(guest: SeatingGuest): boolean {
    return guest.ageGroup !== 'INFANT' || guest.needsSeat;
  }

  private seatsTaken(tableId: string): number {
    return [...this.guests.values()].filter((guest) => guest.tableId === tableId && this.takes(guest)).length;
  }

  /** The automatic name (D-97), as the server's `TableNames`: the tag group first, then households by size. */
  private naming(table: StoredTable): Pick<SeatingTable, 'name' | 'nameSource' | 'nameGroups'> {
    if (table.customName !== null) return { name: table.customName, nameSource: 'CUSTOM', nameGroups: [] };
    const seated = [...this.guests.values()].filter((guest) => guest.tableId === table.id);
    const groups: string[] = [];
    const rest = seated.filter((guest) => table.seed === null || !guest.tags.some((tag) => tag.id === table.seed?.tagId));
    if (table.seed !== null && (rest.length < seated.length || seated.length === 0)) {
      groups.push(table.seed.index === null ? table.seed.tagName : `${table.seed.tagName} ${String(table.seed.index)}`);
    }
    const counts = new Map<string, number>();
    for (const guest of rest) counts.set(guest.householdName, (counts.get(guest.householdName) ?? 0) + 1);
    groups.push(...[...counts].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0])).map(([name]) => name));
    if (groups.length === 0) return { name: `Table ${String(table.number)}`, nameSource: 'NUMBER', nameGroups: [] };
    const [first = '', second = ''] = groups;
    const name = groups.length === 1 ? first : groups.length === 2 ? `${first} & ${second}` : `${first}, ${second} +${String(groups.length - 2)}`;
    return { name, nameSource: 'GROUPS', nameGroups: groups };
  }

  private view(table: StoredTable): SeatingTable {
    const assignments = [...this.guests.values()]
      .filter((guest) => guest.tableId === table.id)
      .map((guest) => {
        const since = this.flagged.get(guest.guestId) ?? null;
        return { guestId: guest.guestId, tableId: table.id, tableNumber: table.number, takesSeat: this.takes(guest), needsAttention: since !== null, attentionReason: since === null ? null : this.reason(guest.guestId), attentionSince: since };
      });
    const { id, number, coupleTable, capacity, shape, posX, posY, rotation, version } = table;
    return { id, number, coupleTable, capacity, shape, posX, posY, rotation, version, ...this.naming(table), seatsTaken: this.seatsTaken(table.id), assignments };
  }

  private sortedTables(): StoredTable[] {
    return [...this.tables.values()].sort((a, b) => a.number - b.number);
  }

  plan(): SeatingPlan {
    return {
      planId: this.planId,
      defaultTableCapacity: this.defaultTableCapacity,
      maxTables: this.maxTables,
      planVersion: this.planVersion,
      venueItems: [...this.venueItems.values()],
      tables: this.sortedTables().map((table) => this.view(table)),
      guests: this.planGuests(),
    };
  }

  /**
   * SEAT-10 (`GET …/exports/seating.csv`, API.md §B5): the caterer's CSV, as the server writes it
   * but without meal columns (the fake keeps no meals): tables, an empty line, then seated guests.
   */
  exportCsv(): { status: number; raw: string; headers: Record<string, string> } {
    const { tables, guests } = this.plan();
    const byId = new Map(guests.map((guest) => [guest.guestId, guest]));
    const tableLines = tables.map((table) => {
      const seated = table.assignments.map((a) => ({ a, guest: byId.get(a.guestId) }));
      const count = (test: (s: (typeof seated)[number]) => boolean) => String(seated.filter(test).length);
      return [
        String(table.number), table.name, String(table.capacity), String(table.seatsTaken),
        count((s) => s.guest?.ageGroup === 'ADULT'), count((s) => s.guest?.ageGroup === 'CHILD'),
        count((s) => s.guest?.ageGroup === 'INFANT' && s.a.takesSeat), count((s) => s.guest?.ageGroup === 'INFANT' && !s.a.takesSeat),
        String(seated.length),
      ].join(',');
    });
    const guestLines = tables.flatMap((table) =>
      table.assignments.map((a) => {
        const guest = byId.get(a.guestId);
        const name = [guest?.firstName, guest?.lastName].filter((part) => part != null && part !== '').join(' ');
        return [String(table.number), table.name, name, guest?.ageGroup ?? '', String(a.takesSeat), '', ''].join(',');
      }),
    );
    const lines = [
      'table_number,table_name,capacity,seats_taken,adults,children,infants_with_seat,infants_on_lap,no_meal',
      ...tableLines,
      '',
      'table_number,table_name,guest_name,age_group,takes_seat,meal,dietary_notes',
      ...guestLines,
    ];
    return {
      status: 200,
      raw: `\uFEFF${lines.join('\r\n')}\r\n`,
      headers: { 'Content-Type': 'text/csv;charset=UTF-8', 'Content-Disposition': 'attachment; filename="seating-2026-12-22.csv"' },
    };
  }

  /** As the server: attending or seated, plus the members without an answer of a household with an attending guest (D-100). */
  private planGuests(): SeatingGuest[] {
    const all = [...this.guests.values()];
    const attendingHouseholds = new Set(all.filter((guest) => guest.rsvpStatus === 'ATTENDING').map((guest) => guest.householdId));
    return all.filter(
      (guest) =>
        guest.rsvpStatus === 'ATTENDING' || guest.tableId !== null || (guest.rsvpStatus === 'NO_ANSWER' && attendingHouseholds.has(guest.householdId)),
    );
  }

  private reason(guestId: string): 'DECLINED' | 'INFANT_WITHOUT_FAMILY' {
    return this.flagReason.get(guestId) ?? 'DECLINED';
  }

  /** D-111: an infant's flag clears once an attending non-infant of its household sits at its table (the server re-checks after every change). */
  private clearInfantFlags(): void {
    for (const guestId of this.flagReason.keys()) {
      const infant = this.guests.get(guestId);
      const withFamily = [...this.guests.values()].some(
        (other) => other.householdId === infant?.householdId && other.ageGroup !== 'INFANT' && other.rsvpStatus === 'ATTENDING' && other.tableId !== null && other.tableId === infant.tableId,
      );
      if (infant?.tableId == null || withFamily) {
        this.flagged.delete(guestId);
        this.flagReason.delete(guestId);
      }
    }
  }

  attention(): AttentionItem[] {
    return [...this.flagged].flatMap(([guestId, since]) => {
      const guest = this.guests.get(guestId);
      const table = guest?.tableId == null ? undefined : this.tables.get(guest.tableId);
      if (guest === undefined || table === undefined) return [];
      const naming = this.naming(table);
      return [
        {
          guestId,
          tableId: table.id,
          reason: this.reason(guestId),
          since,
          guestName: { firstName: guest.firstName, lastName: guest.lastName },
          tableName: naming.name,
          tableNameSource: naming.nameSource,
          tableNameGroups: naming.nameGroups,
          tableNumber: table.number,
        },
      ];
    });
  }

  private suggestion(): TableSuggestion {
    const capacity = this.defaultTableCapacity;
    const attending = [...this.guests.values()].filter((guest) => guest.rsvpStatus === 'ATTENDING' && this.takes(guest)).length;
    const expected = attending + this.awaiting;
    const seats = [...this.tables.values()].reduce((sum, table) => sum + table.capacity, 0);
    return {
      tableCapacity: capacity,
      attendingGuests: attending,
      awaitingGuests: this.awaiting,
      expectedGuests: expected,
      suggestedTables: Math.ceil(expected / capacity),
      suggestedTablesForAttending: Math.ceil(attending / capacity),
      existingTables: this.tables.size,
      existingSeats: seats,
      seatsTaken: [...this.tables.keys()].reduce((sum, id) => sum + this.seatsTaken(id), 0),
      additionalTablesNeeded: Math.ceil(Math.max(0, expected - seats) / capacity),
    };
  }

  /** SEAT-11's plan cap, or the hall's table limit when one is set (D-118: 409, all or nothing). */
  private room(adding: number): Reply | undefined {
    if (this.maxTables !== null && this.tables.size + adding > this.maxTables) {
      return problem(409, 'HALL_TABLE_LIMIT_REACHED', { maxTables: this.maxTables, tables: this.tables.size, requested: adding });
    }
    return this.tables.size + adding > TABLES_MAX ? this.limit() : undefined;
  }

  private limit(): Reply {
    return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '', code: 'LIMIT_REACHED', detail: 'x' }] });
  }

  /** New tables on the 8-column, 200-unit grid below the existing ones (the server's layout). */
  private gridBelow(index: number): { posX: number; posY: number } {
    const base = this.tables.size === 0 ? 0 : Math.max(...[...this.tables.values()].map((table) => table.posY)) + 200;
    return { posX: (index % 8) * 200, posY: base + Math.floor(index / 8) * 200 };
  }

  /** D-96: the group's attending, unseated guests at new tables, first-fit decreasing by household. */
  private groupTables(members: SeatingGuest[], capacity: number, shape: 'ROUND' | 'RECT', seed: StoredTable['seed']): Reply {
    const eligible = members.filter((guest) => guest.rsvpStatus === 'ATTENDING' && guest.tableId === null);
    // D-111: an infant only goes with a non-infant member of its household who is seated with it.
    const lonely = (guest: SeatingGuest) =>
      guest.ageGroup === 'INFANT' &&
      this.hasFamily(guest.householdId) &&
      !eligible.some((other) => other.householdId === guest.householdId && other.ageGroup !== 'INFANT');
    const attending = eligible.filter((guest) => !lonely(guest));
    const skippedInfantsWithoutFamily = eligible.length - attending.length;
    const skippedNotAttending = members.filter((guest) => guest.rsvpStatus !== 'ATTENDING').length;
    const skippedAlreadySeated = members.filter((guest) => guest.rsvpStatus === 'ATTENDING' && guest.tableId !== null).length;
    if (attending.length === 0) return problem(409, 'NO_GUESTS_TO_SEAT', { notAttending: skippedNotAttending, alreadySeated: skippedAlreadySeated });
    const households = new Map<string, SeatingGuest[]>();
    for (const guest of attending) households.set(guest.householdId, [...(households.get(guest.householdId) ?? []), guest]);
    for (const [householdId, guests] of households) {
      const seats = guests.filter((guest) => this.takes(guest)).length;
      if (seats > 30) return problem(409, 'HOUSEHOLD_TOO_LARGE', { householdId, seatsNeeded: seats, maxCapacity: 30 });
    }
    const bins: { capacity: number; free: number; guests: SeatingGuest[] }[] = [];
    // D-116 (the server's GroupPacking): family first by closeness, then by group; a household joins
    // the bin it scores best with (a link 100, its family 3, its group 2), never one of strangers only.
    const info = (guests: SeatingGuest[]) => {
      const relations = guests.map((guest) => this.relations?.seatingRelation(guest.guestId));
      const groups = relations.map((relation) => relation?.group ?? null).filter((group): group is string => group !== null);
      const family = relations.filter((relation) => relation?.family === true).length * 2 > groups.length && groups.length > 0;
      return {
        group: groups.sort().find((group, _, all) => all.filter((g) => g === group).length * 2 >= all.length) ?? null,
        family,
        rank: family ? Math.min(...relations.map((relation) => relation?.closenessRank ?? 3)) : Number.MAX_SAFE_INTEGER,
      };
    };
    const links = this.relations?.linkPairs() ?? [];
    const linked = (a: SeatingGuest[], b: SeatingGuest[]) =>
      links.some(([x, y]) => (a.some((g) => g.guestId === x) && b.some((g) => g.guestId === y)) || (a.some((g) => g.guestId === y) && b.some((g) => g.guestId === x)));
    const score = (guests: SeatingGuest[], bin: SeatingGuest[]) => {
      const mine = info(guests);
      let total = 0;
      let foreign = bin.length > 0;
      for (const other of households.values()) {
        if (!bin.includes(other[0] as SeatingGuest)) continue;
        const theirs = info(other);
        const s = linked(guests, other) ? 100 : mine.group !== null && mine.group === theirs.group ? (mine.family && theirs.family ? 3 : 2) : 0;
        total += s;
        foreign &&= s === 0 && theirs.group !== null;
      }
      return mine.group !== null && foreign && total === 0 ? -1 : total;
    };
    const ordered = [...households.values()].sort((a, b) => {
      const [x, y] = [info(a), info(b)];
      return x.rank - y.rank || (x.group ?? '').localeCompare(y.group ?? '') || b.length - a.length;
    });
    for (const guests of ordered) {
      const seats = guests.filter((guest) => this.takes(guest)).length;
      let bin: (typeof bins)[number] | undefined;
      let best = -1;
      for (const candidate of bins) {
        if (candidate.free < seats) continue;
        const s = score(guests, candidate.guests);
        if (s > best) {
          best = s;
          bin = candidate;
        }
      }
      if (bin === undefined) bins.push({ capacity: Math.max(capacity, seats), free: Math.max(capacity, seats) - seats, guests: [...guests] });
      else {
        bin.free -= seats;
        bin.guests.push(...guests);
      }
    }
    const noRoom = this.room(bins.length);
    if (noRoom !== undefined) return noRoom;
    const created = bins.map((bin, index) => {
      const id = this.addTable(null, bin.capacity, shape, { ...this.gridBelow(index), seed: seed === null ? null : { ...seed, index: bins.length > 1 ? index + 1 : null } });
      for (const guest of bin.guests) this.seat(guest.guestId, id);
      return id;
    });
    return {
      status: 200,
      body: {
        tables: created.map((id) => this.view(this.tables.get(id) as StoredTable)),
        seatedGuestIds: attending.map((guest) => guest.guestId),
        skippedNotAttending,
        skippedAlreadySeated,
        skippedInfantsWithoutFamily,
      },
    };
  }

  /** D-110: what a reset removed, as the server returns it. */
  private resetResult(unseated: SeatRef[], deleted: StoredTable[]): Reply {
    const deletedTables: TableDefinition[] = deleted
      .sort((a, b) => a.number - b.number)
      .map((table) => ({
        id: table.id, number: table.number, name: table.customName, capacity: table.capacity, shape: table.shape, posX: table.posX, posY: table.posY, rotation: table.rotation,
        coupleTable: table.coupleTable, groupTagId: table.seed?.tagId ?? null, groupIndex: table.seed?.index ?? null,
      }));
    return { status: 200, body: { guestsUnseated: unseated.length, tablesDeleted: deleted.length, unseated, deletedTables } };
  }

  /** D-110: re-creates tables (new ids, a taken number → the smallest free) and seats, skipping what changed. */
  private restore(request: RestoreSeatingRequest): Reply {
    const definitions = request.tables ?? [];
    const noRoom = this.room(definitions.length);
    if (noRoom !== undefined) return noRoom;
    const ids = new Map<string, string>();
    const renumbered: RestoreSeatingResult['renumbered'] = [];
    let coupleTableDropped = false;
    const taken = new Set([...this.tables.values()].map((table) => table.number));
    for (const definition of definitions) {
      let number = definition.number;
      if (taken.has(number)) {
        number = this.freeNumber();
        renumbered.push({ ref: definition.id, requested: definition.number, number });
      }
      taken.add(number);
      const couple = definition.coupleTable && ![...this.tables.values()].some((table) => table.coupleTable);
      if (definition.coupleTable && !couple) coupleTableDropped = true;
      const tagName = [...this.guests.values()].flatMap((guest) => guest.tags).find((tag) => tag.id === definition.groupTagId)?.name;
      const id = this.addTable(definition.name, definition.capacity, definition.shape, {
        number, posX: definition.posX, posY: definition.posY, rotation: definition.rotation, coupleTable: couple,
        seed: definition.groupTagId === null || tagName === undefined ? null : { tagId: definition.groupTagId, tagName, index: definition.groupIndex },
      });
      ids.set(definition.id, id);
    }
    const seatedGuestIds: string[] = [];
    const skipped: RestoreSeatingResult['skipped'] = [];
    // D-111: the family first, so an infant finds its household at the table.
    const infant = (id: string) => this.guests.get(id)?.ageGroup === 'INFANT';
    const seats = [...(request.assignments ?? [])].sort((a, b) => Number(infant(a.guestId)) - Number(infant(b.guestId)));
    for (const seat of seats) {
      const guest = this.guests.get(seat.guestId);
      const tableId = ids.get(seat.tableId) ?? (this.tables.has(seat.tableId) ? seat.tableId : undefined);
      const table = tableId === undefined ? undefined : this.tables.get(tableId);
      let reason: RestoreSeatingResult['skipped'][number]['reason'] | undefined;
      if (guest === undefined) reason = 'GUEST_GONE';
      else if (guest.rsvpStatus !== 'ATTENDING') reason = 'NOT_ATTENDING';
      else if (guest.tableId !== null && guest.tableId !== tableId) reason = 'SEATED_ELSEWHERE';
      else if (table === undefined) reason = 'TABLE_GONE';
      else if (guest.tableId === null && this.takes(guest) && this.seatsTaken(table.id) + 1 > table.capacity) reason = 'TABLE_FULL';
      else if (guest.ageGroup === 'INFANT' && this.hasFamily(guest.householdId) && ![...this.guests.values()].some((other) => other.householdId === guest.householdId && other.ageGroup !== 'INFANT' && other.tableId === table.id)) {
        reason = 'INFANT_WITHOUT_FAMILY';
      }
      if (reason !== undefined) {
        skipped.push({ guestId: seat.guestId, reason });
        continue;
      }
      this.seat(seat.guestId, tableId ?? null);
      seatedGuestIds.push(seat.guestId);
    }
    const created = [...ids.values()].map((id) => this.view(this.tables.get(id) as StoredTable)).sort((a, b) => a.number - b.number);
    return { status: 200, body: { tables: created, tableIds: [...ids].map(([ref, id]) => ({ ref, id })), seatedGuestIds, skipped, renumbered, coupleTableDropped } };
  }

  handle(context: SeatingRequestContext): Reply | undefined {
    const { method, rest, body } = context;
    if (/^seating\/(preferences|rules|pins|suggestions)(\/|$)/.test(rest)) return this.ai.handle(context);
    if (rest === 'seating' && method === 'GET') return { status: 200, body: this.plan() };
    if (rest === 'seating/attention' && method === 'GET') return { status: 200, body: this.attention() };
    if (rest === 'seating/suggestion' && method === 'GET') return { status: 200, body: this.suggestion() };
    const write = () => context.requireRole('EDITOR') ?? context.requireWritable();
    if (rest === 'seating' && method === 'PATCH') {
      const refused = invalidBody(body, PLAN) ?? write();
      if (refused !== undefined) return refused;
      const request = body as UpdateSeatingPlanRequest;
      if (request.version !== this.planVersion) return problem(409, 'STALE_VERSION', { currentVersion: this.planVersion });
      if (request.maxTables !== undefined && request.maxTables !== null && request.maxTables < this.tables.size) {
        return problem(409, 'HALL_TABLE_LIMIT_BELOW_TABLES', { maxTables: request.maxTables, tables: this.tables.size });
      }
      this.planId ??= newId();
      this.defaultTableCapacity = request.defaultTableCapacity ?? this.defaultTableCapacity;
      if (request.maxTables !== undefined) this.maxTables = request.maxTables;
      this.planVersion += 1;
      return { status: 200, body: { planId: this.planId, defaultTableCapacity: this.defaultTableCapacity, maxTables: this.maxTables, version: this.planVersion } };
    }
    if (rest === 'seating/reset' && method === 'POST') {
      const refused = invalidBody(body, RESET) ?? write();
      if (refused !== undefined) return refused;
      const deleteTables = (body as ResetSeatingRequest).deleteTables === true;
      const unseated = [...this.guests.values()].filter((guest) => guest.tableId !== null).map((guest) => ({ guestId: guest.guestId, tableId: guest.tableId ?? '' }));
      for (const seat of unseated) {
        this.seat(seat.guestId, null);
        this.flagged.delete(seat.guestId);
      }
      const deleted = deleteTables ? [...this.tables.values()] : [];
      if (deleteTables) this.tables.clear();
      return this.resetResult(unseated, deleted);
    }
    if (rest === 'seating/reset-by-tag' && method === 'POST') {
      const refused = invalidBody(body, RESET_BY_TAG) ?? write();
      if (refused !== undefined) return refused;
      const tagId = (body as ResetSeatingByTagRequest).tagId;
      const tagged = [...this.guests.values()].filter((guest) => guest.tags.some((tag) => tag.id === tagId));
      if (tagged.length === 0) return problem(404, 'NOT_FOUND');
      const unseated = tagged.filter((guest) => guest.tableId !== null).map((guest) => ({ guestId: guest.guestId, tableId: guest.tableId ?? '' }));
      // D-111: an infant whose family leaves its table with this reset leaves with them.
      const emptied = new Set(unseated.map((seat) => `${this.guests.get(seat.guestId)?.householdId ?? ''}|${seat.tableId}`));
      for (const seat of unseated) {
        this.seat(seat.guestId, null);
        this.flagged.delete(seat.guestId);
      }
      for (const guest of [...this.guests.values()]) {
        if (guest.ageGroup !== 'INFANT' || guest.tableId === null || !emptied.has(`${guest.householdId}|${guest.tableId}`)) continue;
        if ([...this.guests.values()].some((other) => other.householdId === guest.householdId && other.ageGroup !== 'INFANT' && other.tableId === guest.tableId)) continue;
        unseated.push({ guestId: guest.guestId, tableId: guest.tableId });
        this.seat(guest.guestId, null);
      }
      return this.resetResult(unseated, []);
    }
    if (rest === 'seating/restore' && method === 'POST') {
      const refused = invalidBody(body, RESTORE) ?? write();
      if (refused !== undefined) return refused;
      return this.restore(body as RestoreSeatingRequest);
    }
    if (rest === 'seating/tables' && method === 'POST') {
      const refused = invalidBody(body, CREATE) ?? write();
      if (refused !== undefined) return refused;
      const request = body as CreateTableRequest;
      if (request.number !== undefined && [...this.tables.values()].some((table) => table.number === request.number)) {
        return problem(409, 'TABLE_NUMBER_TAKEN', { number: request.number });
      }
      if (request.coupleTable === true && [...this.tables.values()].some((table) => table.coupleTable)) return problem(409, 'COUPLE_TABLE_EXISTS');
      const noRoom = this.room(1);
      if (noRoom !== undefined) return noRoom;
      const id = this.addTable(request.name?.trim() ?? null, request.capacity, request.shape ?? 'ROUND', {
        posX: request.posX ?? 0,
        posY: request.posY ?? 0,
        rotation: request.rotation ?? 0,
        coupleTable: request.coupleTable ?? false,
        ...(request.number === undefined ? {} : { number: request.number }),
      });
      return { status: 201, body: this.view(this.tables.get(id) as StoredTable) };
    }
    if (rest === 'seating/tables/bulk-create' && method === 'POST') {
      const refused = invalidBody(body, BULK_CREATE) ?? write();
      if (refused !== undefined) return refused;
      const rows = (body as CreateTablesRequest).rows;
      const total = rows.reduce((sum, row) => sum + row.count, 0);
      const noRoom = this.room(total);
      if (noRoom !== undefined) return noRoom;
      const created: string[] = [];
      let index = 0;
      const below = (i: number) => this.gridBelow(i);
      const positions = Array.from({ length: total }, (_, i) => below(i));
      for (const row of rows) {
        for (let n = 0; n < row.count; n++) {
          created.push(this.addTable(null, row.capacity, row.shape ?? 'ROUND', positions[index]));
          index += 1;
        }
      }
      return { status: 200, body: { tables: created.map((id) => this.view(this.tables.get(id) as StoredTable)) } };
    }
    if (rest === 'seating/tables/bulk-delete' && method === 'POST') {
      const refused = invalidBody(body, BULK_DELETE) ?? write();
      if (refused !== undefined) return refused;
      const ids = (body as DeleteEmptyTablesRequest).tableIds;
      const filled = ids.filter((id) => this.seatsTaken(id) > 0 || [...this.guests.values()].some((guest) => guest.tableId === id));
      if (filled.length > 0) return problem(409, 'TABLE_NOT_EMPTY', { tableIds: filled });
      for (const id of ids) this.tables.delete(id);
      return { status: 204 };
    }
    if (rest === 'seating/tables/from-households' && method === 'POST') {
      const refused = invalidBody(body, FROM_HOUSEHOLDS) ?? write();
      if (refused !== undefined) return refused;
      const request = body as CreateTablesFromHouseholdsRequest;
      const members = [...this.guests.values()].filter((guest) => request.householdIds.includes(guest.householdId));
      return this.groupTables(members, request.capacity ?? this.defaultTableCapacity, request.shape ?? 'ROUND', null);
    }
    if (rest === 'seating/tables/from-tag' && method === 'POST') {
      const refused = invalidBody(body, FROM_TAG) ?? write();
      if (refused !== undefined) return refused;
      const request = body as CreateTablesFromTagRequest;
      const members = [...this.guests.values()].filter((guest) => guest.tags.some((tag) => tag.id === request.tagId));
      const tagName = members.flatMap((guest) => guest.tags).find((tag) => tag.id === request.tagId)?.name ?? 'Tag';
      return this.groupTables(members, request.capacity ?? this.defaultTableCapacity, request.shape ?? 'ROUND', { tagId: request.tagId, tagName, index: null });
    }
    if (rest === 'seating/tables/renumber' && method === 'POST') {
      const refused = invalidBody(body, RENUMBER) ?? write();
      if (refused !== undefined) return refused;
      const rtl = (body as RenumberTablesRequest).readingDirection === 'RTL';
      const ordered = [...this.tables.values()].sort((a, b) => a.posY - b.posY || (rtl ? b.posX - a.posX : a.posX - b.posX));
      ordered.forEach((table, index) => {
        this.tables.set(table.id, { ...table, number: index + 1, version: table.version + 1 });
      });
      for (const guest of this.guests.values()) if (guest.tableId !== null) this.seat(guest.guestId, guest.tableId);
      return { status: 200, body: { tables: this.sortedTables().map(({ id, number, version }) => ({ id, number, version })) } };
    }
    const tableMatch = /^seating\/tables\/([^/]+)$/.exec(rest);
    if (tableMatch !== null) {
      const refused = (method === 'PATCH' ? invalidBody(body, UPDATE) : undefined) ?? write();
      if (refused !== undefined) return refused;
      const table = this.tables.get(tableMatch[1] ?? '');
      if (table === undefined) return problem(404, 'NOT_FOUND');
      if (method === 'DELETE') {
        for (const guest of this.guests.values()) if (guest.tableId === table.id) this.seat(guest.guestId, null);
        this.tables.delete(table.id);
        return { status: 204 };
      }
      if (method === 'PATCH') {
        const request = body as UpdateTableRequest;
        if (request.version !== table.version) return problem(409, 'STALE_VERSION', { currentVersion: table.version });
        if (request.number !== undefined && [...this.tables.values()].some((other) => other.id !== table.id && other.number === request.number)) {
          return problem(409, 'TABLE_NUMBER_TAKEN', { number: request.number });
        }
        if (request.coupleTable === true && [...this.tables.values()].some((other) => other.id !== table.id && other.coupleTable)) {
          return problem(409, 'COUPLE_TABLE_EXISTS');
        }
        const taken = this.seatsTaken(table.id);
        if (request.capacity !== undefined && request.capacity < taken) {
          return problem(409, 'CAPACITY_BELOW_ASSIGNED', { tableId: table.id, seatsTaken: taken });
        }
        const updated: StoredTable = {
          ...table,
          customName: request.name === undefined ? table.customName : request.name === null ? null : request.name.trim(),
          number: request.number ?? table.number,
          capacity: request.capacity ?? table.capacity,
          shape: request.shape ?? table.shape,
          posX: request.posX ?? table.posX,
          posY: request.posY ?? table.posY,
          rotation: request.rotation ?? table.rotation,
          coupleTable: request.coupleTable ?? table.coupleTable,
          version: table.version + 1,
        };
        this.tables.set(table.id, updated);
        for (const guest of this.guests.values()) if (guest.tableId === table.id) this.seat(guest.guestId, table.id);
        return { status: 200, body: this.view(updated) };
      }
    }
    if (rest === 'seating/venue-items' && method === 'POST') {
      const refused = invalidBody(body, CREATE_ITEM) ?? write();
      if (refused !== undefined) return refused;
      const request = body as CreateVenueItemRequest;
      if (this.venueItems.size >= ITEMS_MAX) return this.limit();
      const id = this.addVenueItem(request.kind, request.posX ?? 0, request.posY ?? 0, request.label?.trim() || null);
      const item = this.venueItems.get(id) as VenueItem;
      const stored = { ...item, width: request.width ?? item.width, height: request.height ?? item.height, rotation: request.rotation ?? 0 };
      this.venueItems.set(id, stored);
      return { status: 201, body: stored, headers: { location: `/api/v1/weddings/x/seating/venue-items/${id}` } };
    }
    const itemMatch = /^seating\/venue-items\/([^/]+)$/.exec(rest);
    if (itemMatch !== null) {
      const refused = (method === 'PATCH' ? invalidBody(body, UPDATE_ITEM) : undefined) ?? write();
      if (refused !== undefined) return refused;
      const item = this.venueItems.get(itemMatch[1] ?? '');
      if (item === undefined) return problem(404, 'NOT_FOUND');
      if (method === 'DELETE') {
        this.venueItems.delete(item.id);
        return { status: 204 };
      }
      if (method === 'PATCH') {
        const request = body as UpdateVenueItemRequest;
        if (request.version !== item.version) return problem(409, 'STALE_VERSION', { currentVersion: item.version });
        const updated: VenueItem = {
          ...item,
          label: request.label === undefined ? item.label : request.label,
          posX: request.posX ?? item.posX,
          posY: request.posY ?? item.posY,
          width: request.width ?? item.width,
          height: request.height ?? item.height,
          rotation: request.rotation ?? item.rotation,
          version: item.version + 1,
        };
        this.venueItems.set(item.id, updated);
        return { status: 200, body: updated };
      }
    }
    const householdMatch = /^seating\/households\/([^/]+)\/seat$/.exec(rest);
    if (householdMatch !== null && method === 'POST') {
      const refused = invalidBody(body, SEAT_HOUSEHOLD) ?? write();
      if (refused !== undefined) return refused;
      return this.seatHousehold(decodeURIComponent(householdMatch[1] ?? ''), body as SeatHouseholdRequest);
    }
    if (rest === 'seating/assignments' && method === 'POST') {
      const refused = invalidBody(body, ASSIGN) ?? write();
      if (refused !== undefined) return refused;
      const request = body as AssignSeatRequest;
      return this.place(request.guestId, request.tableId, null, 201);
    }
    const assignmentMatch = /^seating\/assignments\/([^/]+)$/.exec(rest);
    if (assignmentMatch !== null) {
      const guestId = assignmentMatch[1] ?? '';
      if (method === 'DELETE') {
        const refused = write();
        if (refused !== undefined) return refused;
        const from = context.query.get('fromTableId');
        const at = this.guests.get(guestId)?.tableId ?? null;
        if (from !== null && at !== null && at !== from) return problem(409, 'SEAT_CHANGED', { guestId });
        const followers = this.followers(guestId);
        this.seat(guestId, null);
        this.flagged.delete(guestId);
        this.flagReason.delete(guestId);
        for (const follower of followers) this.seat(follower.guestId, null);
        return { status: 204 };
      }
      if (method === 'PUT') {
        const refused = invalidBody(body, MOVE) ?? write();
        if (refused !== undefined) return refused;
        const request = body as MoveSeatRequest;
        return this.place(guestId, request.tableId, request.fromTableId, 200);
      }
    }
    return undefined;
  }

  /** Calls of `seatHousehold`, for the tests. */
  readonly householdMoves: { householdId: string; request: SeatHouseholdRequest }[] = [];

  /** D-123, as the server: every attending member (or the listed ones) to one table, all or nothing. */
  private seatHousehold(householdId: string, request: SeatHouseholdRequest): Reply {
    this.householdMoves.push({ householdId, request });
    const table = this.tables.get(request.tableId);
    const members = [...this.guests.values()].filter((guest) => guest.householdId === householdId);
    if (table === undefined || members.length === 0) return problem(404, 'NOT_FOUND');
    let movers: SeatingGuest[];
    let skippedNotAttending = 0;
    if (request.guests !== undefined) {
      movers = [];
      for (const listed of request.guests) {
        const guest = members.find((member) => member.guestId === listed.guestId);
        if (guest === undefined) return problem(404, 'NOT_FOUND');
        if (guest.tableId !== listed.fromTableId) return problem(409, 'SEAT_CHANGED', { guestId: guest.guestId });
        if (guest.rsvpStatus !== 'ATTENDING') return problem(409, 'GUEST_NOT_ATTENDING', { guestId: guest.guestId });
        if (guest.tableId !== table.id) movers.push(guest);
      }
    } else {
      skippedNotAttending = members.filter((member) => member.rsvpStatus !== 'ATTENDING').length;
      movers = members.filter((member) => member.rsvpStatus === 'ATTENDING' && member.tableId !== table.id);
    }
    const moving = new Set(movers.map((mover) => mover.guestId));
    for (const infant of members) {
      if (infant.ageGroup !== 'INFANT' || moving.has(infant.guestId) || infant.tableId === null || infant.tableId === table.id) continue;
      const family = members.filter((member) => member.ageGroup !== 'INFANT' && member.tableId === infant.tableId);
      if (family.length > 0 && family.every((member) => moving.has(member.guestId))) {
        movers.push(infant);
        moving.add(infant.guestId);
      }
    }
    const familyThere = members.some((member) => member.ageGroup !== 'INFANT' && (moving.has(member.guestId) || member.tableId === table.id));
    let skippedInfantsWithoutFamily = 0;
    if (this.hasFamily(householdId) && !familyThere) {
      const infant = movers.find((mover) => mover.ageGroup === 'INFANT');
      if (request.guests !== undefined && infant !== undefined) return problem(409, 'INFANT_WITHOUT_FAMILY', { guestId: infant.guestId, householdId, tableId: table.id });
      skippedInfantsWithoutFamily = movers.filter((mover) => mover.ageGroup === 'INFANT').length;
      movers = movers.filter((mover) => mover.ageGroup !== 'INFANT');
    }
    if (movers.length === 0 && request.guests === undefined && !members.some((member) => member.rsvpStatus === 'ATTENDING')) {
      return problem(409, 'NO_GUESTS_TO_SEAT', { notAttending: skippedNotAttending, alreadySeated: 0 });
    }
    const needed = movers.filter((mover) => this.takes(mover)).length;
    const free = table.capacity - this.seatsTaken(table.id);
    if (needed > free) {
      return problem(409, 'NOT_ENOUGH_SEATS', { tableId: table.id, householdId, capacity: table.capacity, freeSeats: Math.max(0, free), needed });
    }
    const moved = movers.map((mover) => ({ guestId: mover.guestId, fromTableId: mover.tableId }));
    for (const mover of movers) this.seat(mover.guestId, table.id);
    this.clearInfantFlags();
    return { status: 200, body: { tableId: table.id, moved, skippedNotAttending, skippedInfantsWithoutFamily } };
  }

  private place(guestId: string, tableId: string, from: string | null, status: number): Reply {
    const guest = this.guests.get(guestId);
    const table = this.tables.get(tableId);
    if (guest === undefined || table === undefined) return problem(404, 'NOT_FOUND');
    if (from === null && guest.tableId !== null) return problem(409, 'GUEST_ALREADY_SEATED', { guestId });
    if (from !== null && guest.tableId !== from) return problem(409, 'SEAT_CHANGED', { guestId });
    if (guest.rsvpStatus !== 'ATTENDING') return problem(409, 'GUEST_NOT_ATTENDING', { guestId });
    if (guest.ageGroup === 'INFANT' && this.hasFamily(guest.householdId) && ![...this.guests.values()].some((other) => other.householdId === guest.householdId && other.ageGroup !== 'INFANT' && other.tableId === tableId)) {
      return problem(409, 'INFANT_WITHOUT_FAMILY', { guestId, householdId: guest.householdId, tableId });
    }
    const followers = this.followers(guestId);
    const taken = this.seatsTaken(table.id);
    const seats = [guest, ...followers].filter((candidate) => this.takes(candidate)).length;
    if (seats > 0 && taken + seats > table.capacity) {
      return problem(409, 'CAPACITY_EXCEEDED', { tableId: table.id, capacity: table.capacity, seatsTaken: taken });
    }
    this.seat(guestId, tableId);
    for (const follower of followers) this.seat(follower.guestId, tableId);
    this.clearInfantFlags();
    return { status, body: { guestId, tableId, tableNumber: table.number, takesSeat: this.takes(guest), needsAttention: false, attentionReason: null, attentionSince: null } };
  }
}
