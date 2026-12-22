// The guest module of the in-memory BFF (slice 7.3; API.md §B4–§B5, contracts/openapi.yaml):
// households, guests, tags, bulk actions, the CSV import (preview → commit with Idempotency-Key)
// and the export; D-116: side, relation and closeness, relation types, guest links and the bulk set. Synthetic data only; the parsing is deliberately simple (no quoted CSV fields).
import type { Request } from '@playwright/test';
import type {
  BulkCreateSoloGuestsRequest,
  BulkDeleteGuestsRequest,
  BulkSetRelationsRequest,
  CreateGuestLinkRequest,
  CreateRelationTypeRequest,
  GuestLink,
  RelationType,
  UpdateGuestLinkRequest,
  UpdateRelationTypeRequest,
  BulkTagRequest,
  CommitImportRequest,
  CreateGuestRequest,
  CreateHouseholdRequest,
  CreateTagRequest,
  Guest,
  GuestListItem,
  Household,
  ImportBatch,
  ImportRow,
  MoveGuestsRequest,
  NewGuest,
  SearchRequest,
  Tag,
  UpdateGuestRequest,
  UpdateHouseholdRequest,
  UpdateTagRequest,
} from '../src/api/generated/model';
import { invalidBody, newId, problem, type Reply, type Shape } from './fakeBff';

const NEW_GUEST: Shape<NewGuest> = {
  ageGroup: 'optional',
  email: 'optional',
  firstName: 'required',
  lastName: 'optional',
  needsSeat: 'optional',
  notes: 'optional',
  phone: 'optional',
  plusOneAllowance: 'optional',
  tagIds: 'optional',
  side: 'optional',
  relation: 'optional',
  relationTypeId: 'optional',
  closeness: 'optional',
};
const BULK_CREATE: Shape<BulkCreateSoloGuestsRequest> = { guests: 'required' };
const CREATE_HOUSEHOLD: Shape<CreateHouseholdRequest> = {
  contactEmail: 'optional',
  contactPhone: 'optional',
  // D-112: optional with exactly one guest (a solo guest, named after them).
  displayName: 'optional',
  guests: 'optional',
  notes: 'optional',
  plusOneAllowance: 'optional',
};
const UPDATE_HOUSEHOLD: Shape<UpdateHouseholdRequest> = {
  contactEmail: 'optional',
  contactPhone: 'optional',
  displayName: 'optional',
  notes: 'optional',
  plusOneAllowance: 'optional',
  version: 'required',
};
const CREATE_GUEST: Shape<CreateGuestRequest> = { ...NEW_GUEST, householdId: 'required' };
const UPDATE_GUEST: Shape<UpdateGuestRequest> = { ...NEW_GUEST, firstName: 'optional', version: 'required' };
const CREATE_TAG: Shape<CreateTagRequest> = { name: 'required' };
const UPDATE_TAG: Shape<UpdateTagRequest> = { name: 'optional', version: 'required' };
const BULK_TAG: Shape<BulkTagRequest> = { addTagIds: 'optional', guestIds: 'required', removeTagIds: 'optional' };
const BULK_DELETE: Shape<BulkDeleteGuestsRequest> = { guestIds: 'required' };
const MOVE: Shape<MoveGuestsRequest> = { guests: 'required', targetHouseholdId: 'required' };
const COMMIT: Shape<CommitImportRequest> = { excludedRows: 'optional', version: 'required' };
const SEARCH: Shape<SearchRequest> = { q: 'required' };
const CREATE_TYPE: Shape<CreateRelationTypeRequest> = { name: 'required', category: 'optional' };
const UPDATE_TYPE: Shape<UpdateRelationTypeRequest> = { name: 'optional', category: 'optional', version: 'required' };
const CREATE_LINK: Shape<CreateGuestLinkRequest> = { guestAId: 'required', guestBId: 'required', label: 'optional' };
const UPDATE_LINK: Shape<UpdateGuestLinkRequest> = { label: 'optional', version: 'required' };
const BULK_RELATIONS: Shape<BulkSetRelationsRequest> = { guestIds: 'required', side: 'optional', relation: 'optional', relationTypeId: 'optional', closeness: 'optional' };
const CLOSENESS_RANK = { IMMEDIATE: 0, EXTENDED: 1, ACQUAINTANCE: 2 } as const;

const PHONE = /^\+[1-9][0-9]{1,14}$/;

/** D-112, as the server names a solo guest's household: "First Last", or the first name alone. */
function soloName(firstName: string, lastName: string | null | undefined): string {
  const last = lastName?.trim() ?? '';
  return last === '' ? firstName.trim() : `${firstName.trim()} ${last}`;
}
const NOW = '2026-12-17T10:00:00Z';
const BOM = '\uFEFF';

/** `relation` is the built-in one only; a relation type's category is added by `toGuest` (D-116). */
interface StoredGuest extends Guest {
  tagIds: string[];
}

/** D-116, what the seating helpers read of a guest: its group "SIDE/RELATION", family and closeness. */
export interface SeatingRelation {
  group: string | null;
  side: string | null;
  family: boolean;
  closenessRank: number;
}

interface StoredImport {
  batch: ImportBatch;
  rows: ImportRow[];
}

export interface GuestRequestContext {
  method: string;
  rest: string;
  url: URL;
  body: unknown;
  request: Request;
  requireRole: (role: 'EDITOR' | 'OWNER') => Reply | undefined;
  requireWritable: () => Reply | undefined;
}

const normalize = (value: string) => value.normalize('NFKD').replace(/\p{Diacritic}/gu, '').toLowerCase();

export class FakeGuests {
  readonly households = new Map<string, Household>();
  readonly guests = new Map<string, StoredGuest>();
  readonly tags = new Map<string, Tag>();
  readonly relationTypes = new Map<string, RelationType>();
  readonly links = new Map<string, GuestLink>();
  readonly imports = new Map<string, StoredImport>();
  /** Idempotency-Key → the commit's reply (D-33). */
  readonly commitKeys = new Map<string, Reply>();
  /** D-119: `bulkCreateSoloGuests` replies by Idempotency-Key. */
  readonly bulkReplies = new Map<string, Reply>();

  /** Seeds a household with members (synthetic). Returns its id. */
  addHousehold(displayName: string, members: { firstName: string; lastName?: string; tagIds?: string[] }[] = []): string {
    const id = newId();
    this.households.set(id, {
      id,
      displayName,
      contactEmail: null,
      contactPhone: null,
      plusOneAllowance: 0,
      notes: null,
      memberCount: 0,
      anonymized: false,
      version: 1,
      createdAt: NOW,
      updatedAt: NOW,
    });
    for (const member of members) this.storeGuest(id, { firstName: member.firstName, lastName: member.lastName ?? null, tagIds: member.tagIds ?? [] }, 'MANUAL');
    return id;
  }

  /** D-116: sets a guest's relation fields (synthetic seeding). */
  setRelation(guestId: string, fields: Partial<Pick<Guest, 'side' | 'relation' | 'relationTypeId' | 'closeness'>>): void {
    const guest = this.guests.get(guestId);
    if (guest === undefined) throw new Error(`no guest ${guestId}`);
    this.guests.set(guestId, { ...guest, ...fields, version: guest.version + 1 });
  }

  /** The household's guest ids, in insertion order. */
  memberIds(householdId: string): string[] {
    return this.membersOf(householdId).map((guest) => guest.id);
  }

  /** D-116: a guest's seating group, for the seating fake's group tables. */
  seatingRelation(guestId: string): SeatingRelation | undefined {
    const stored = this.guests.get(guestId);
    if (stored === undefined) return undefined;
    const guest = this.toGuest(stored);
    if (guest.relation === null) return { group: null, side: guest.side, family: false, closenessRank: 3 };
    return {
      group: `${guest.side ?? ''}/${guest.relationTypeId ?? guest.relation}`,
      side: guest.side,
      family: guest.relation === 'FAMILY',
      closenessRank: guest.closeness === null ? 3 : CLOSENESS_RANK[guest.closeness],
    };
  }

  /** D-116: every link as a pair of guest ids. */
  linkPairs(): [string, string][] {
    return [...this.links.values()].map((link) => [link.a.id, link.b.id]);
  }

  addTag(name: string): string {
    const id = newId();
    this.tags.set(id, { id, name, guestCount: 0, version: 1 });
    return id;
  }

  handle(context: GuestRequestContext): Reply | undefined {
    const { method, rest, body } = context;
    const write = () => context.requireRole('EDITOR') ?? context.requireWritable();

    if (rest === 'exports/guests.csv' && method === 'GET') return context.requireRole('EDITOR') ?? this.exportCsv();

    if (rest === 'guests' && method === 'GET') return this.list(context.url, undefined);
    if (rest === 'guests/search' && method === 'POST') return invalidBody(body, SEARCH) ?? this.list(context.url, (body as SearchRequest).q);
    if (rest === 'guests' && method === 'POST') return invalidBody(body, CREATE_GUEST) ?? write() ?? this.createGuest(body as CreateGuestRequest);
    if (rest === 'guests/bulk-create' && method === 'POST') {
      return invalidBody(body, BULK_CREATE) ?? write() ?? this.bulkCreateSolo(body as BulkCreateSoloGuestsRequest, context.request.headers()['idempotency-key']);
    }
    if (rest === 'guests/bulk-delete' && method === 'POST') return invalidBody(body, BULK_DELETE) ?? write() ?? this.bulkDelete(body as BulkDeleteGuestsRequest);
    if (rest === 'guests/bulk-tag' && method === 'POST') return invalidBody(body, BULK_TAG) ?? write() ?? this.bulkTag(body as BulkTagRequest);
    if (rest === 'guests/move' && method === 'POST') return invalidBody(body, MOVE) ?? write() ?? this.move(body as MoveGuestsRequest);
    if (rest === 'guests/bulk-relations' && method === 'POST') return invalidBody(body, BULK_RELATIONS) ?? write() ?? this.bulkRelations(body as BulkSetRelationsRequest);
    const relations = this.handleRelations(context, write);
    if (relations !== undefined) return relations;
    const guestMatch = /^guests\/([^/]+)(\/erasure)?$/.exec(rest);
    if (guestMatch !== null) {
      const guest = this.guests.get(guestMatch[1] ?? '');
      if (guestMatch[2] !== undefined && method === 'POST') {
        const refused = context.requireRole('EDITOR');
        if (refused !== undefined) return refused;
        if (guest === undefined) return problem(404, 'NOT_FOUND');
        const erased = { ...guest, firstName: 'Erased', lastName: null, email: null, phone: null, notes: null, anonymized: true, version: guest.version + 1 };
        this.guests.set(guest.id, erased);
        this.dropLinks(guest.id);
        return { status: 200, body: this.toGuest(erased) };
      }
      if (method === 'GET') return guest === undefined ? problem(404, 'NOT_FOUND') : { status: 200, body: this.toGuest(guest) };
      if (method === 'PATCH') return invalidBody(body, UPDATE_GUEST) ?? write() ?? this.updateGuest(guest, body as UpdateGuestRequest);
      if (method === 'DELETE') {
        const refused = write();
        if (refused !== undefined) return refused;
        if (guest === undefined) return problem(404, 'NOT_FOUND');
        this.guests.delete(guest.id);
        this.dropLinks(guest.id);
        return { status: 204 };
      }
    }

    if (rest === 'households' && method === 'GET') return { status: 200, body: this.householdPage(context.url, undefined) };
    if (rest === 'households/search' && method === 'POST') {
      return invalidBody(body, SEARCH) ?? { status: 200, body: this.householdPage(context.url, (body as SearchRequest).q) };
    }
    if (rest === 'households' && method === 'POST') return invalidBody(body, CREATE_HOUSEHOLD) ?? write() ?? this.createHousehold(body as CreateHouseholdRequest);
    const householdMatch = /^households\/([^/]+)$/.exec(rest);
    if (householdMatch !== null) {
      const household = this.households.get(householdMatch[1] ?? '');
      if (method === 'GET') return household === undefined ? problem(404, 'NOT_FOUND') : { status: 200, body: this.detail(household) };
      if (method === 'PATCH') return invalidBody(body, UPDATE_HOUSEHOLD) ?? write() ?? this.updateHousehold(household, body as UpdateHouseholdRequest);
      if (method === 'DELETE') {
        const refused = write();
        if (refused !== undefined) return refused;
        if (household === undefined) return problem(404, 'NOT_FOUND');
        for (const guest of this.membersOf(household.id)) this.guests.delete(guest.id);
        this.households.delete(household.id);
        return { status: 204 };
      }
    }

    if (rest === 'tags' && method === 'GET') return { status: 200, body: this.tagList() };
    if (rest === 'tags' && method === 'POST') return invalidBody(body, CREATE_TAG) ?? write() ?? this.createTag((body as CreateTagRequest).name);
    const tagMatch = /^tags\/([^/]+)$/.exec(rest);
    if (tagMatch !== null) {
      const tag = this.tags.get(tagMatch[1] ?? '');
      if (method === 'PATCH') {
        const refused = invalidBody(body, UPDATE_TAG) ?? write();
        if (refused !== undefined) return refused;
        if (tag === undefined) return problem(404, 'NOT_FOUND');
        const { name, version } = body as UpdateTagRequest;
        if (version !== tag.version) return problem(409, 'STALE_VERSION', { currentVersion: tag.version });
        if (name !== undefined && this.tagTaken(name, tag.id)) return problem(409, 'NAME_TAKEN', { field: 'name' });
        const updated = { ...tag, name: name ?? tag.name, version: tag.version + 1 };
        this.tags.set(tag.id, updated);
        return { status: 200, body: updated };
      }
      if (method === 'DELETE') {
        const refused = write();
        if (refused !== undefined) return refused;
        if (tag === undefined) return problem(404, 'NOT_FOUND');
        this.tags.delete(tag.id);
        for (const guest of this.guests.values()) guest.tagIds = guest.tagIds.filter((id) => id !== tag.id);
        return { status: 204 };
      }
    }

    if (rest === 'imports' && method === 'POST') return write() ?? this.createImport(context.request);
    const importMatch = /^imports\/([^/]+)(\/commit|\/rows)?$/.exec(rest);
    if (importMatch !== null) {
      const stored = this.imports.get(importMatch[1] ?? '');
      const refused = context.requireRole('EDITOR');
      if (refused !== undefined) return refused;
      if (stored === undefined) return problem(404, 'NOT_FOUND');
      if (importMatch[2] === undefined && method === 'GET') return { status: 200, body: stored.batch };
      if (importMatch[2] === undefined && method === 'DELETE') {
        if (stored.batch.status !== 'PREVIEWED') return problem(409, 'IMPORT_NOT_COMMITTABLE');
        stored.batch = { ...stored.batch, status: 'CANCELLED' };
        return { status: 204 };
      }
      if (importMatch[2] === '/rows' && method === 'GET') return this.importRows(stored, context.url);
      if (importMatch[2] === '/commit' && method === 'POST') {
        return invalidBody(body, COMMIT) ?? write() ?? this.commit(stored, body as CommitImportRequest, context.request.headers()['idempotency-key']);
      }
    }
    return undefined;
  }

  // -------------------------------------------------------------------------------------------

  /** D-106: a plus-one someone named on their own link ("Dana Levi +1"). */
  addPlusOne(bringerId: string, input: { firstName: string; lastName?: string | null; ageGroup?: Guest['ageGroup'] }): string {
    const bringer = this.guests.get(bringerId);
    if (bringer === undefined) throw new Error(`no guest ${bringerId}`);
    const guest = this.storeGuest(bringer.householdId, { firstName: input.firstName, lastName: input.lastName ?? null, ageGroup: input.ageGroup ?? 'ADULT' }, 'PLUS_ONE');
    guest.broughtByGuestId = bringerId;
    guest.broughtByName = soloName(bringer.firstName, bringer.lastName);
    return guest.id;
  }

  private membersOf(householdId: string): StoredGuest[] {
    return [...this.guests.values()].filter((guest) => guest.householdId === householdId);
  }

  private storeGuest(householdId: string, input: Partial<NewGuest> & { firstName: string; tagIds?: string[] }, origin: Guest['origin']): StoredGuest {
    const ageGroup = input.ageGroup ?? 'ADULT';
    const guest: StoredGuest = {
      id: newId(),
      householdId,
      firstName: input.firstName,
      lastName: input.lastName ?? null,
      ageGroup,
      needsSeat: input.needsSeat ?? ageGroup !== 'INFANT',
      email: input.email ?? null,
      phone: input.phone ?? null,
      notes: input.notes ?? null,
      origin,
      tags: [],
      tagIds: input.tagIds ?? [],
      side: input.side ?? null,
      relation: input.relation ?? null,
      relationTypeId: input.relationTypeId ?? null,
      relationTypeName: null,
      closeness: input.closeness ?? null,
      anonymized: false,
      plusOneAllowance: input.plusOneAllowance ?? 0,
      broughtByGuestId: null,
      broughtByName: null,
      version: 1,
      createdAt: NOW,
      updatedAt: NOW,
    };
    this.guests.set(guest.id, guest);
    return guest;
  }

  private tagRefs(ids: string[]) {
    return ids.flatMap((id) => {
      const tag = this.tags.get(id);
      return tag === undefined ? [] : [{ id: tag.id, name: tag.name }];
    });
  }

  private toGuest(guest: StoredGuest): Guest {
    const { tagIds, ...rest } = guest;
    const type = guest.relationTypeId === null ? undefined : this.relationTypes.get(guest.relationTypeId);
    return {
      ...rest,
      tags: this.tagRefs(tagIds),
      relation: type?.category ?? guest.relation,
      relationTypeId: type?.id ?? null,
      relationTypeName: type?.name ?? null,
    };
  }

  private toHousehold(household: Household): Household {
    return { ...household, memberCount: this.membersOf(household.id).length };
  }

  private detail(household: Household) {
    return { ...this.toHousehold(household), members: this.membersOf(household.id).map((guest) => ({ ...this.toGuest(guest), rsvp: null })) };
  }

  private listItem(guest: StoredGuest): GuestListItem {
    const full: Partial<Guest> = this.toGuest(guest);
    delete full.notes;
    const rest = full as Omit<Guest, 'notes'>;
    return {
      ...rest,
      householdName: this.households.get(guest.householdId)?.displayName ?? '',
      householdMemberCount: this.membersOf(guest.householdId).length,
      rsvpStatus: 'NO_ANSWER',
      seating: 'UNSEATED',
      mealOptionId: null,
      tableId: null,
      tableName: null,
      tableNumber: null,
    };
  }

  private list(url: URL, q: string | undefined): Reply {
    const params = url.searchParams;
    const any = (name: string, value: string) => params.getAll(name).length === 0 || params.getAll(name).includes(value);
    const tagIds = params.getAll('tagId');
    const typeIds = params.getAll('relationTypeId');
    const items = [...this.guests.values()]
      .filter((guest) => {
        const shown = this.toGuest(guest);
        return any('side', shown.side ?? 'NONE') && any('relation', shown.relation ?? 'NONE') && (typeIds.length === 0 || typeIds.includes(shown.relationTypeId ?? ''));
      })
      .filter((guest) => any('householdId', guest.householdId) && any('ageGroup', guest.ageGroup) && any('origin', guest.origin))
      .filter(() => any('rsvpStatus', 'NO_ANSWER') && any('seating', 'UNSEATED'))
      .filter((guest) => tagIds.length === 0 || guest.tagIds.some((id) => tagIds.includes(id)))
      .filter((guest) => q === undefined || normalize(`${guest.firstName} ${guest.lastName ?? ''}`).includes(normalize(q)))
      .sort((a, b) => (a.lastName ?? '').localeCompare(b.lastName ?? '') || a.firstName.localeCompare(b.firstName) || a.id.localeCompare(b.id));
    const page = Number(params.get('page') ?? '0');
    const size = Number(params.get('size') ?? '50');
    return { status: 200, body: { items: items.slice(page * size, (page + 1) * size).map((guest) => this.listItem(guest)), page, size, totalItems: items.length } };
  }

  private householdPage(url: URL, q: string | undefined) {
    const items = [...this.households.values()]
      .filter((household) => q === undefined || normalize(household.displayName).includes(normalize(q)))
      .sort((a, b) => a.displayName.localeCompare(b.displayName))
      .map((household) => this.toHousehold(household));
    const size = Number(url.searchParams.get('size') ?? '50');
    return { items: items.slice(0, size), page: 0, size, totalItems: items.length };
  }

  /** D-119 `bulkCreateSoloGuests`: each person a solo guest (D-112); Idempotency-Key required, ≤ 200, replays by key. */
  private bulkCreateSolo(request: BulkCreateSoloGuestsRequest, key: string | undefined): Reply {
    if (key === undefined || key === '') {
      return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '#/header/Idempotency-Key', code: 'IDEMPOTENCY_KEY_REQUIRED', detail: 'x' }] });
    }
    const replay = this.bulkReplies.get(key);
    if (replay !== undefined) return replay;
    if (request.guests.length === 0 || request.guests.length > 200) {
      return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/guests', code: request.guests.length === 0 ? 'TOO_FEW_ITEMS' : 'TOO_MANY_ITEMS', detail: 'x' }] });
    }
    const errors = request.guests.flatMap((guest, index) =>
      guest.phone != null && !PHONE.test(guest.phone) ? [{ pointer: `/guests/${String(index)}/phone`, code: 'INVALID_PHONE', detail: 'x' }] : [],
    );
    if (errors.length > 0) return problem(400, 'VALIDATION_FAILED', { errors });
    const created = request.guests.map((guest) => {
      const householdId = this.addHousehold(soloName(guest.firstName, guest.lastName));
      const household = this.households.get(householdId);
      if (household !== undefined) this.households.set(householdId, { ...household, contactEmail: guest.email ?? null, contactPhone: guest.phone ?? null });
      return { guestId: this.storeGuest(householdId, guest, 'MANUAL').id, householdId };
    });
    const reply: Reply = { status: 200, body: { created } };
    this.bulkReplies.set(key, reply);
    return reply;
  }

  private createHousehold(request: CreateHouseholdRequest): Reply {
    const members = request.guests ?? [];
    const errors = members.flatMap((guest, index) => [
      ...(invalidBody(guest, NEW_GUEST) === undefined ? [] : [{ pointer: `/guests/${String(index)}`, code: 'UNKNOWN_PROPERTY', detail: 'x' }]),
      ...(guest.phone != null && !PHONE.test(guest.phone) ? [{ pointer: `/guests/${String(index)}/phone`, code: 'INVALID_PHONE', detail: 'x' }] : []),
    ]);
    const only = members.length === 1 ? members[0] : undefined;
    const displayName = request.displayName?.trim() || (only === undefined ? '' : soloName(only.firstName, only.lastName));
    if (displayName === '') errors.unshift({ pointer: '/displayName', code: 'REQUIRED', detail: 'x' });
    if (errors.length > 0) return problem(400, 'VALIDATION_FAILED', { errors });
    const id = this.addHousehold(displayName);
    const household = this.households.get(id);
    if (household === undefined) return problem(500, 'INTERNAL_ERROR');
    this.households.set(id, {
      ...household,
      contactEmail: request.contactEmail ?? null,
      contactPhone: request.contactPhone ?? null,
      plusOneAllowance: request.plusOneAllowance ?? 0,
      notes: request.notes ?? null,
    });
    for (const member of members) this.storeGuest(id, member, 'MANUAL');
    const created = this.households.get(id);
    return created === undefined ? problem(500, 'INTERNAL_ERROR') : { status: 201, body: this.detail(created), headers: { Location: `households/${id}` } };
  }

  private updateHousehold(household: Household | undefined, request: UpdateHouseholdRequest): Reply {
    if (household === undefined) return problem(404, 'NOT_FOUND');
    const { version, ...changes } = request;
    if (version !== household.version) return problem(409, 'STALE_VERSION', { currentVersion: household.version });
    const updated: Household = { ...household, ...(changes as Partial<Household>), version: household.version + 1 };
    this.households.set(household.id, updated);
    return { status: 200, body: this.toHousehold(updated) };
  }

  private createGuest(request: CreateGuestRequest): Reply {
    const household = this.households.get(request.householdId);
    if (household === undefined) return problem(404, 'NOT_FOUND');
    if (household.anonymized) return problem(409, 'CONFLICT', { code: 'ANONYMIZED' });
    const { householdId, ...guest } = request;
    return { status: 201, body: this.toGuest(this.storeGuest(householdId, guest, 'MANUAL')) };
  }

  private updateGuest(guest: StoredGuest | undefined, request: UpdateGuestRequest): Reply {
    if (guest === undefined) return problem(404, 'NOT_FOUND');
    if (guest.anonymized) return problem(409, 'CONFLICT', { code: 'ANONYMIZED' });
    const { version, tagIds, ...changes } = request;
    if (version !== guest.version) return problem(409, 'STALE_VERSION', { currentVersion: guest.version });
    if (changes.relation != null && changes.relationTypeId != null) {
      return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/relationTypeId', code: 'MUTUALLY_EXCLUSIVE', detail: 'x' }] });
    }
    // D-116: a relation and a relation type replace each other.
    if (changes.relation != null) changes.relationTypeId = null;
    if (changes.relationTypeId != null) {
      if (!this.relationTypes.has(changes.relationTypeId)) return problem(404, 'NOT_FOUND');
      changes.relation = null;
    }
    const updated: StoredGuest = { ...guest, ...(changes as Partial<StoredGuest>), tagIds: tagIds ?? guest.tagIds, version: guest.version + 1 };
    this.guests.set(guest.id, updated);
    // D-112: a solo guest's household follows their name while it still carries the automatic one.
    const household = this.households.get(guest.householdId);
    const before = soloName(guest.firstName, guest.lastName);
    const after = soloName(updated.firstName, updated.lastName);
    if (household !== undefined && before !== after && household.displayName === before && this.membersOf(household.id).length === 1) {
      this.households.set(household.id, { ...household, displayName: after, version: household.version + 1 });
    }
    return { status: 200, body: this.toGuest(updated) };
  }

  private bulkDelete({ guestIds }: BulkDeleteGuestsRequest): Reply {
    if (guestIds.some((id) => !this.guests.has(id))) return problem(404, 'NOT_FOUND');
    for (const id of guestIds) this.guests.delete(id);
    return { status: 200, body: { deleted: guestIds.length } };
  }

  private bulkTag({ guestIds, addTagIds = [], removeTagIds = [] }: BulkTagRequest): Reply {
    if (guestIds.some((id) => !this.guests.has(id)) || [...addTagIds, ...removeTagIds].some((id) => !this.tags.has(id))) {
      return problem(404, 'NOT_FOUND');
    }
    for (const id of guestIds) {
      const guest = this.guests.get(id);
      if (guest === undefined) continue;
      guest.tagIds = [...new Set([...guest.tagIds, ...addTagIds])].filter((tagId) => !removeTagIds.includes(tagId));
    }
    return { status: 200, body: { updatedGuests: guestIds.length } };
  }

  private move({ targetHouseholdId, guests }: MoveGuestsRequest): Reply {
    if (!this.households.has(targetHouseholdId)) return problem(404, 'NOT_FOUND');
    if (guests.some((item) => item.fromHouseholdId === targetHouseholdId)) {
      return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/targetHouseholdId', code: 'MOVE_TARGET_IS_SOURCE', detail: 'x' }] });
    }
    const stale = guests.filter((item) => {
      const guest = this.guests.get(item.id);
      return guest === undefined || guest.version !== item.version || guest.householdId !== item.fromHouseholdId;
    });
    if (stale.length > 0) return problem(409, 'STALE_VERSION', { staleIds: stale.map((item) => item.id).sort() });
    const moved = guests.flatMap((item) => {
      const guest = this.guests.get(item.id);
      if (guest === undefined) return [];
      const updated: StoredGuest = { ...guest, householdId: targetHouseholdId, origin: guest.origin === 'PLUS_ONE' ? 'MANUAL' : guest.origin, version: guest.version + 1 };
      this.guests.set(guest.id, updated);
      return [this.toGuest(updated)];
    });
    return { status: 200, body: { moved } };
  }

  // ---- D-116: relation types, links, the bulk set -------------------------------------------

  private handleRelations(context: GuestRequestContext, write: () => Reply | undefined): Reply | undefined {
    const { method, rest, body } = context;
    if (rest === 'relation-types' && method === 'GET') return { status: 200, body: this.typeList() };
    if (rest === 'relation-types' && method === 'POST') return invalidBody(body, CREATE_TYPE) ?? write() ?? this.createType(body as CreateRelationTypeRequest);
    const typeMatch = /^relation-types\/([^/]+)$/.exec(rest);
    if (typeMatch !== null) {
      const type = this.relationTypes.get(typeMatch[1] ?? '');
      if (method === 'PATCH') {
        const refused = invalidBody(body, UPDATE_TYPE) ?? write();
        if (refused !== undefined) return refused;
        if (type === undefined) return problem(404, 'NOT_FOUND');
        const { name, category, version } = body as UpdateRelationTypeRequest;
        if (version !== type.version) return problem(409, 'STALE_VERSION', { currentVersion: type.version });
        if (name !== undefined && this.typeTaken(name, type.id)) return problem(409, 'NAME_TAKEN', { field: 'name' });
        const updated = { ...type, name: name?.trim() ?? type.name, category: category ?? type.category, version: type.version + 1 };
        this.relationTypes.set(type.id, updated);
        return { status: 200, body: { ...updated, guestCount: this.typeCount(type.id) } };
      }
      if (method === 'DELETE') {
        const refused = write();
        if (refused !== undefined) return refused;
        if (type === undefined) return problem(404, 'NOT_FOUND');
        // Its guests keep the type's category as their relation.
        for (const guest of this.guests.values()) {
          if (guest.relationTypeId === type.id) this.guests.set(guest.id, { ...guest, relationTypeId: null, relation: type.category, version: guest.version + 1 });
        }
        this.relationTypes.delete(type.id);
        return { status: 204 };
      }
    }
    if (rest === 'guest-links' && method === 'GET') {
      const guestId = context.url.searchParams.get('guestId');
      const links = [...this.links.values()].filter((link) => guestId === null || link.a.id === guestId || link.b.id === guestId);
      return { status: 200, body: links.map((link) => this.linkView(link)) };
    }
    if (rest === 'guest-links' && method === 'POST') return invalidBody(body, CREATE_LINK) ?? write() ?? this.createLink(body as CreateGuestLinkRequest);
    const linkMatch = /^guest-links\/([^/]+)$/.exec(rest);
    if (linkMatch !== null) {
      const link = this.links.get(linkMatch[1] ?? '');
      if (method === 'PATCH') {
        const refused = invalidBody(body, UPDATE_LINK) ?? write();
        if (refused !== undefined) return refused;
        if (link === undefined) return problem(404, 'NOT_FOUND');
        const { label, version } = body as UpdateGuestLinkRequest;
        if (version !== link.version) return problem(409, 'STALE_VERSION', { currentVersion: link.version });
        const updated = { ...link, label: label === undefined ? link.label : label, version: link.version + 1 };
        this.links.set(link.id, updated);
        return { status: 200, body: this.linkView(updated) };
      }
      if (method === 'DELETE') {
        const refused = write();
        if (refused !== undefined) return refused;
        if (link === undefined) return problem(404, 'NOT_FOUND');
        this.links.delete(link.id);
        return { status: 204 };
      }
    }
    return undefined;
  }

  private typeCount(typeId: string): number {
    return [...this.guests.values()].filter((guest) => guest.relationTypeId === typeId).length;
  }

  private typeList(): RelationType[] {
    return [...this.relationTypes.values()].map((type) => ({ ...type, guestCount: this.typeCount(type.id) })).sort((a, b) => a.name.localeCompare(b.name));
  }

  private typeTaken(name: string, except?: string): boolean {
    const wanted = name.trim().toLowerCase();
    return ['family', 'friends', 'work', 'other'].includes(wanted) || [...this.relationTypes.values()].some((type) => type.id !== except && type.name.toLowerCase() === wanted);
  }

  private createType({ name, category }: CreateRelationTypeRequest): Reply {
    if (name.includes(';')) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/name', code: 'INVALID_CHARACTERS', detail: 'x' }] });
    if (this.typeTaken(name)) return problem(409, 'NAME_TAKEN', { field: 'name' });
    const id = newId();
    const type: RelationType = { id, name: name.trim(), category: category ?? 'OTHER', guestCount: 0, version: 0 };
    this.relationTypes.set(id, type);
    return { status: 201, body: type, headers: { Location: `relation-types/${id}` } };
  }

  private linkView(link: GuestLink): GuestLink {
    const end = (id: string) => {
      const guest = this.guests.get(id);
      return { id, name: guest === undefined ? '' : soloName(guest.firstName, guest.lastName) };
    };
    return { ...link, a: end(link.a.id), b: end(link.b.id) };
  }

  private createLink({ guestAId, guestBId, label }: CreateGuestLinkRequest): Reply {
    if (guestAId === guestBId) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/guestBId', code: 'DUPLICATE_VALUE', detail: 'x' }] });
    if (!this.guests.has(guestAId) || !this.guests.has(guestBId)) return problem(404, 'NOT_FOUND');
    const [a, b] = [guestAId, guestBId].sort() as [string, string];
    if ([...this.links.values()].some((link) => link.a.id === a && link.b.id === b)) return problem(409, 'CONFLICT', { code: 'LINK_EXISTS' });
    const id = newId();
    const link: GuestLink = { id, a: { id: a, name: '' }, b: { id: b, name: '' }, label: label?.trim() || null, version: 0, createdAt: NOW };
    this.links.set(id, link);
    return { status: 201, body: this.linkView(link), headers: { Location: `guest-links/${id}` } };
  }

  private dropLinks(guestId: string): void {
    for (const link of [...this.links.values()]) if (link.a.id === guestId || link.b.id === guestId) this.links.delete(link.id);
  }

  private bulkRelations(request: BulkSetRelationsRequest): Reply {
    const { guestIds, ...fields } = request;
    if (Object.keys(fields).length === 0) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '', code: 'REQUIRED', detail: 'x' }] });
    if (guestIds.some((id) => !this.guests.has(id))) return problem(404, 'NOT_FOUND');
    if (guestIds.some((id) => this.guests.get(id)?.anonymized === true)) return problem(409, 'CONFLICT', { code: 'ANONYMIZED' });
    const changes: Partial<StoredGuest> = {};
    if ('side' in fields) changes.side = fields.side ?? null;
    if ('closeness' in fields) changes.closeness = fields.closeness ?? null;
    if ('relationTypeId' in fields && fields.relationTypeId != null) {
      if (!this.relationTypes.has(fields.relationTypeId)) return problem(404, 'NOT_FOUND');
      changes.relationTypeId = fields.relationTypeId;
      changes.relation = null;
    } else if ('relation' in fields || 'relationTypeId' in fields) {
      changes.relation = fields.relation ?? null;
      changes.relationTypeId = null;
    }
    const guests = guestIds.map((id) => {
      const guest = this.guests.get(id) as StoredGuest;
      const updated = { ...guest, ...changes, version: guest.version + 1 };
      this.guests.set(id, updated);
      return this.toGuest(updated);
    });
    return { status: 200, body: { guests } };
  }

  private tagList(): Tag[] {
    return [...this.tags.values()]
      .map((tag) => ({ ...tag, guestCount: [...this.guests.values()].filter((guest) => guest.tagIds.includes(tag.id)).length }))
      .sort((a, b) => a.name.localeCompare(b.name));
  }

  private tagTaken(name: string, except?: string): boolean {
    return [...this.tags.values()].some((tag) => tag.id !== except && tag.name.toLowerCase() === name.trim().toLowerCase());
  }

  private createTag(name: string): Reply {
    if (name.includes(';')) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/name', code: 'INVALID_CHARACTERS', detail: 'x' }] });
    if (this.tagTaken(name)) return problem(409, 'NAME_TAKEN', { field: 'name' });
    const id = this.addTag(name.trim());
    return { status: 201, body: this.tags.get(id) };
  }

  private exportCsv(): Reply {
    const header = 'household,first_name,last_name,age_group,needs_seat,email,phone,tags,household_email,household_phone,plus_one_allowance,notes,rsvp_status,meal,dietary_notes,table,origin';
    const lines = [...this.guests.values()].map((guest) =>
      [this.households.get(guest.householdId)?.displayName ?? '', guest.firstName, guest.lastName ?? '', guest.ageGroup, String(guest.needsSeat), guest.email ?? '', guest.phone ?? '', this.tagRefs(guest.tagIds).map((tag) => tag.name).join(';'), '', '', '0', '', 'NO_ANSWER', '', '', '', guest.origin].join(','),
    );
    return {
      status: 200,
      raw: `${BOM}${[header, ...lines].join('\r\n')}\r\n`,
      headers: { 'Content-Type': 'text/csv;charset=UTF-8', 'Content-Disposition': 'attachment; filename="guests-2026-12-17.csv"' },
    };
  }

  /** The multipart part `file`, parsed as simple CSV (no quoted fields). */
  private createImport(request: Request): Reply {
    const raw = request.postData() ?? '';
    const part = /name="file"[^\r\n]*\r?\n(?:[^\r\n]+\r?\n)*\r?\n([\s\S]*?)\r?\n--/.exec(raw)?.[1];
    if (part === undefined) return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/file', code: 'REQUIRED', detail: 'x' }] });
    const [headerLine = '', ...lines] = part.replace(/^\uFEFF/, '').split(/\r?\n/).filter((line) => line.trim() !== '');
    const header = headerLine.split(',').map((name) => name.trim().toLowerCase());
    if (!header.includes('first_name')) {   // D-112: the household column is optional
      return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/file', code: 'CSV_HEADER', detail: 'x' }] });
    }
    const seen = new Map<string, number>();
    const rows: ImportRow[] = lines.map((line, index) => {
      const cells = line.split(',');
      const values = Object.fromEntries(header.map((name, i) => [name, cells[i]?.trim() ?? ''])) as Record<string, string>;
      const errors = [
        ...(values.first_name === '' ? [{ column: 'first_name', code: 'REQUIRED' }] : []),
        ...(values.phone !== undefined && values.phone !== '' && !PHONE.test(values.phone) ? [{ column: 'phone', code: 'INVALID_PHONE' }] : []),
      ];
      const key = normalize(`${values.first_name ?? ''} ${values.last_name ?? ''}`);
      const existing = [...this.guests.values()].find((guest) => normalize(`${guest.firstName} ${guest.lastName ?? ''}`) === key);
      const earlier = seen.get(key);
      if (earlier === undefined) seen.set(key, index + 1);
      const duplicates = [
        ...(existing === undefined ? [] : [{ on: 'NAME' as const, matchedGuestId: existing.id, matchedRowNo: null, matchedGuestName: { firstName: existing.firstName, lastName: existing.lastName } }]),
        ...(earlier === undefined ? [] : [{ on: 'NAME' as const, matchedGuestId: null, matchedRowNo: earlier, matchedGuestName: null as unknown as { firstName: string; lastName: string | null } }]),
      ];
      return { rowNo: index + 1, status: errors.length > 0 ? 'ERROR' : 'VALID', values, errors, duplicates, warnings: [] };
    });
    const id = newId();
    const batch: ImportBatch = {
      id,
      status: 'PREVIEWED',
      version: 1,
      rowCount: rows.length,
      validCount: rows.filter((row) => row.status === 'VALID').length,
      errorCount: rows.filter((row) => row.status === 'ERROR').length,
      duplicateCount: rows.filter((row) => row.duplicates.length > 0).length,
      expiresAt: '2026-12-18T10:00:00Z',
      createdAt: NOW,
      result: null as unknown as ImportBatch['result'],
    };
    this.imports.set(id, { batch, rows });
    return { status: 201, body: batch, headers: { Location: `imports/${id}` } };
  }

  private importRows(stored: StoredImport, url: URL): Reply {
    if (stored.batch.status !== 'PREVIEWED') return problem(409, 'IMPORT_NOT_COMMITTABLE');
    const filter = url.searchParams.get('filter') ?? 'ALL';
    const rows = stored.rows.filter((row) => filter === 'ALL' || (filter === 'ERRORS' ? row.status === 'ERROR' : row.duplicates.length > 0));
    return { status: 200, body: { items: rows, page: 0, size: 100, totalItems: rows.length } };
  }

  private commit(stored: StoredImport, request: CommitImportRequest, key: string | undefined): Reply {
    if (key === undefined || !/^[A-Za-z0-9._:-]{1,255}$/.test(key)) {
      return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '#/header/Idempotency-Key', code: 'IDEMPOTENCY_KEY_REQUIRED', detail: 'x' }] });
    }
    const replay = this.commitKeys.get(key);
    if (replay !== undefined) return replay;
    if (stored.batch.status === 'COMMITTED') return { status: 200, body: stored.batch.result };
    if (stored.batch.status !== 'PREVIEWED') return problem(409, 'IMPORT_NOT_COMMITTABLE');
    if (request.version !== stored.batch.version) return problem(409, 'STALE_VERSION', { currentVersion: stored.batch.version });
    const excluded = new Set(request.excludedRows ?? []);
    const imported = stored.rows.filter((row) => row.status === 'VALID' && !excluded.has(row.rowNo));
    const households = new Map<string, string>();
    let tagsCreated = 0;
    for (const row of imported) {
      const name = row.values.household ?? '';
      // D-112: a row without a household is a solo guest, in a household of its own.
      const key = name === '' ? `row:${String(row.rowNo)}` : name;
      const householdId = households.get(key) ?? this.addHousehold(name === '' ? soloName(row.values.first_name ?? '', row.values.last_name) : name);
      households.set(key, householdId);
      const tagIds = (row.values.tags ?? '')
        .split(';')
        .map((tag) => tag.trim())
        .filter((tag) => tag !== '')
        .map((tag) => {
          const found = [...this.tags.values()].find((candidate) => candidate.name.toLowerCase() === tag.toLowerCase());
          if (found !== undefined) return found.id;
          tagsCreated += 1;
          return this.addTag(tag);
        });
      this.storeGuest(householdId, { firstName: row.values.first_name ?? '', lastName: row.values.last_name || null, tagIds }, 'IMPORT');
    }
    const result = {
      householdsCreated: households.size,
      guestsCreated: imported.length,
      tagsCreated,
      rowsImported: imported.length,
      rowsExcluded: stored.rows.length - imported.length,
    };
    stored.batch = { ...stored.batch, status: 'COMMITTED', version: stored.batch.version + 1, result };
    const reply: Reply = { status: 200, body: result };
    this.commitKeys.set(key, reply);
    return reply;
  }
}
