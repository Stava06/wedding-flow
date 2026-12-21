// The seating module of the in-memory BFF (slice 7.8; API.md §B9, contracts/openapi.yaml): tables
// with numbers and capacity (SEAT-2, SEAT-8, D-98; names may repeat since D-97), assignments with the capacity and one-seat rules (SEAT-4,
// SEAT-5, D-19), moves with the `fromTableId` precondition, unassign, and the D-15 attention flags.
// Its guests are seeded by the test (`addGuest`), with their RSVP status. Synthetic data only.
import type { AssignSeatRequest, AttentionItem, CreateTableRequest, MoveSeatRequest, SeatingGuest, SeatingPlan, SeatingTable, UpdateTableRequest } from '../src/api/generated/model';
import { invalidBody, newId, problem, type Reply, type Shape } from './fakeBff';

const CREATE: Shape<CreateTableRequest> = { name: 'optional', capacity: 'required', shape: 'optional', posX: 'optional', posY: 'optional', number: 'optional', coupleTable: 'optional' };
const UPDATE: Shape<UpdateTableRequest> = { name: 'optional', number: 'optional', capacity: 'optional', shape: 'optional', posX: 'optional', posY: 'optional', coupleTable: 'optional', version: 'required' };
const ASSIGN: Shape<AssignSeatRequest> = { guestId: 'required', tableId: 'required' };
const MOVE: Shape<MoveSeatRequest> = { tableId: 'required', fromTableId: 'required' };

type StoredTable = Omit<SeatingTable, 'assignments' | 'seatsTaken'>;

export interface SeatingRequestContext {
  method: string;
  rest: string;
  body: unknown;
  requireRole: (role: 'EDITOR' | 'OWNER') => Reply | undefined;
  requireWritable: () => Reply | undefined;
}

export class FakeSeating {
  readonly guests = new Map<string, SeatingGuest>();
  readonly tables = new Map<string, StoredTable>();
  /** Guest id → the D-15 flag's start, for seated guests who then declined. */
  readonly flagged = new Map<string, string>();
  planId: string | null = null;

  addGuest(firstName: string, lastName: string | null, householdName: string, overrides: Partial<SeatingGuest> = {}): string {
    const guestId = newId();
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
      ...overrides,
    });
    return guestId;
  }

  addTable(name: string | null, capacity: number, shape: 'ROUND' | 'RECT' = 'ROUND'): string {
    const id = newId();
    this.planId ??= newId();
    const number = Math.max(0, ...[...this.tables.values()].map((table) => table.number)) + 1;
    this.tables.set(id, {
      id, number, name: name ?? `Table ${number}`, nameSource: name === null ? 'NUMBER' : 'CUSTOM', nameGroups: [],
      coupleTable: false, capacity, shape, posX: 0, posY: 0, version: 0,
    });
    return id;
  }

  /** A seat taken directly (another user, or the seed). */
  seat(guestId: string, tableId: string | null): void {
    const guest = this.guests.get(guestId);
    if (guest !== undefined) {
      this.guests.set(guestId, { ...guest, tableId, tableNumber: tableId === null ? null : (this.tables.get(tableId)?.number ?? null) });
    }
  }

  private takes(guest: SeatingGuest): boolean {
    return guest.ageGroup !== 'INFANT' || guest.needsSeat;
  }

  private seatsTaken(tableId: string): number {
    return [...this.guests.values()].filter((guest) => guest.tableId === tableId && this.takes(guest)).length;
  }

  private view(table: StoredTable): SeatingTable {
    const assignments = [...this.guests.values()]
      .filter((guest) => guest.tableId === table.id)
      .map((guest) => {
        const since = this.flagged.get(guest.guestId) ?? null;
        return { guestId: guest.guestId, tableId: table.id, tableNumber: table.number, takesSeat: this.takes(guest), needsAttention: since !== null, attentionReason: since === null ? null : 'DECLINED', attentionSince: since };
      });
    return { ...table, seatsTaken: this.seatsTaken(table.id), assignments };
  }

  plan(): SeatingPlan {
    return {
      planId: this.planId,
      defaultTableCapacity: 10,
      planVersion: 0,
      venueItems: [],
      tables: [...this.tables.values()].map((table) => this.view(table)),
      guests: [...this.guests.values()].filter((guest) => guest.rsvpStatus === 'ATTENDING' || guest.tableId !== null),
    };
  }

  attention(): AttentionItem[] {
    return [...this.flagged].flatMap(([guestId, since]) => {
      const guest = this.guests.get(guestId);
      const table = guest?.tableId == null ? undefined : this.tables.get(guest.tableId);
      if (guest === undefined || table === undefined) return [];
      return [{ guestId, tableId: table.id, reason: 'DECLINED' as const, since, guestName: { firstName: guest.firstName, lastName: guest.lastName }, tableName: table.name, tableNumber: table.number }];
    });
  }

  handle(context: SeatingRequestContext): Reply | undefined {
    const { method, rest, body } = context;
    if (rest === 'seating' && method === 'GET') return { status: 200, body: this.plan() };
    if (rest === 'seating/attention' && method === 'GET') return { status: 200, body: this.attention() };
    const write = () => context.requireRole('EDITOR') ?? context.requireWritable();
    if (rest === 'seating/tables' && method === 'POST') {
      const refused = invalidBody(body, CREATE) ?? write();
      if (refused !== undefined) return refused;
      const request = body as CreateTableRequest;
      const id = this.addTable(request.name?.trim() ?? null, request.capacity, request.shape ?? 'ROUND');
      const stored = this.tables.get(id);
      if (stored === undefined) return problem(500, 'INTERNAL');
      this.tables.set(id, { ...stored, posX: request.posX ?? 0, posY: request.posY ?? 0 });
      return { status: 201, body: this.view(this.tables.get(id) ?? stored) };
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
        const taken = this.seatsTaken(table.id);
        if (request.capacity !== undefined && request.capacity < taken) {
          return problem(409, 'CAPACITY_BELOW_ASSIGNED', { tableId: table.id, seatsTaken: taken });
        }
        const updated = {
          ...table,
          name: request.name?.trim() ?? (request.name === null ? `Table ${table.number}` : table.name),
          nameSource: request.name === null ? ('NUMBER' as const) : request.name === undefined ? table.nameSource : ('CUSTOM' as const),
          capacity: request.capacity ?? table.capacity,
          shape: request.shape ?? table.shape,
          posX: request.posX ?? table.posX,
          posY: request.posY ?? table.posY,
          version: table.version + 1,
        };
        this.tables.set(table.id, updated);
        return { status: 200, body: this.view(updated) };
      }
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
        this.seat(guestId, null);
        this.flagged.delete(guestId);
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

  private place(guestId: string, tableId: string, from: string | null, status: number): Reply {
    const guest = this.guests.get(guestId);
    const table = this.tables.get(tableId);
    if (guest === undefined || table === undefined) return problem(404, 'NOT_FOUND');
    if (from === null && guest.tableId !== null) return problem(409, 'GUEST_ALREADY_SEATED', { guestId });
    if (from !== null && guest.tableId !== from) return problem(409, 'SEAT_CHANGED', { guestId });
    if (guest.rsvpStatus !== 'ATTENDING') return problem(409, 'GUEST_NOT_ATTENDING', { guestId });
    const taken = this.seatsTaken(table.id);
    if (this.takes(guest) && taken + 1 > table.capacity) {
      return problem(409, 'CAPACITY_EXCEEDED', { tableId: table.id, capacity: table.capacity, seatsTaken: taken });
    }
    this.seat(guestId, tableId);
    return { status, body: { guestId, tableId, tableNumber: table.number, takesSeat: this.takes(guest), needsAttention: false, attentionReason: null, attentionSince: null } };
  }
}
