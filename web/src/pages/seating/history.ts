// The seating page's undo/redo history (D-110; UX.md §6.10 "Undo, redo and resets"). Client-side and
// per page: it lives as long as the seating page is open, and is lost on reload or on another device.
//
// Every step the page takes is recorded as a command that knows how to revert itself (undo) and how
// to apply itself again (redo) through the existing API. Commands never write blindly over someone
// else's change: table and venue-item edits send the version this page last saw *from its own
// writes* (a poll never refreshes it), seat changes are conditional (`fromTableId`), and re-created
// tables and seats go through `restoreSeating`, which skips what changed meanwhile. A 409 during an
// undo or redo is a conflict: the step is dropped from the history and the page reloads.
//
// Ids change when a table is re-created (an undone delete or reset gets new ids), so commands never
// use a table id directly: they resolve it through `ids`, which maps every id this page has seen to
// the id of its current incarnation. New kinds of steps (rotation, D-108) are one more factory
// returning a `SeatingCommand`; the stack doesn't need to know them.
import type {
  AppliedSeatingSuggestion,
  GroupTablesResult,
  RestoreSeatingRequest,
  RestoreSeatingResult,
  SeatRef,
  SeatingResetResult,
  SeatingTable,
  TableDefinition,
  UpdateTableRequest,
  UpdateVenueItemRequest,
  VenueItem,
} from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';

/** The writes the history uses (the generated client in the page; a fake in tests). */
export interface HistoryApi {
  assign: (guestId: string, tableId: string) => Promise<unknown>;
  move: (guestId: string, tableId: string, fromTableId: string) => Promise<unknown>;
  unassign: (guestId: string, fromTableId: string) => Promise<unknown>;
  /** D-123: these members of the household to `tableId`, each from the table given (null: unseated), all or nothing. */
  seatHousehold: (householdId: string, tableId: string, guests: { guestId: string; fromTableId: string | null }[]) => Promise<unknown>;
  updateTable: (tableId: string, patch: UpdateTableRequest) => Promise<SeatingTable>;
  updateVenueItem: (itemId: string, patch: UpdateVenueItemRequest) => Promise<VenueItem>;
  deleteTable: (tableId: string) => Promise<unknown>;
  deleteEmptyTables: (tableIds: string[]) => Promise<unknown>;
  reset: (deleteTables: boolean) => Promise<SeatingResetResult>;
  resetByTag: (tagId: string) => Promise<SeatingResetResult>;
  restore: (request: RestoreSeatingRequest) => Promise<RestoreSeatingResult>;
}

/** Where every id this page has seen lives now: an undone delete re-creates a table under a new id. */
export class IdMap {
  private readonly next = new Map<string, string>();

  resolve(id: string): string {
    let current = id;
    for (let guard = 0; guard < 1000; guard++) {
      const following = this.next.get(current);
      if (following === undefined) return current;
      current = following;
    }
    return current;
  }

  alias(from: string, to: string): void {
    if (from !== to) this.next.set(from, to);
  }
}

/**
 * The versions this page's own writes left on tables and venue items. Never refreshed by a poll: a
 * change by someone else must make the undo fail with `stale-version`, not overwrite it.
 */
export class VersionMap {
  private readonly versions = new Map<string, number>();

  get(id: string): number | undefined {
    return this.versions.get(id);
  }

  set(id: string, version: number): void {
    this.versions.set(id, version);
  }
}

export interface CommandContext {
  api: HistoryApi;
  ids: IdMap;
  versions: VersionMap;
}

/** How a step is named in the buttons ("Undo: seat Dana at Table 4") and announcements. */
export interface StepLabel {
  key: StepKey;
  values?: Record<string, string | number>;
}

export type StepKey =
  | 'seating.history.step.seat'
  | 'seating.history.step.move'
  | 'seating.history.step.unseat'
  | 'seating.history.step.seatMany'
  | 'seating.history.step.moveHousehold'
  | 'seating.history.step.moveTable'
  | 'seating.history.step.moveItem'
  | 'seating.history.step.rotateTable'
  | 'seating.history.step.rotateItem'
  | 'seating.history.step.editTable'
  | 'seating.history.step.createTable'
  | 'seating.history.step.deleteTable'
  | 'seating.history.step.groupTables'
  | 'seating.history.step.resetAll'
  | 'seating.history.step.resetAllDelete'
  | 'seating.history.step.resetTag'
  | 'seating.history.step.aiApply';

/** What an undo or redo couldn't put back: seats skipped by the restore (guest gone, seated elsewhere…). */
export interface StepOutcome {
  skipped: number;
}

const DONE: StepOutcome = { skipped: 0 };

export interface SeatingCommand {
  readonly label: StepLabel;
  undo: (context: CommandContext) => Promise<StepOutcome>;
  redo: (context: CommandContext) => Promise<StepOutcome>;
}

/** The 409s (and 404s) that mean "someone else changed this meanwhile" during an undo or redo. */
const CONFLICTS = new Set([
  'STALE_VERSION',
  'SEAT_CHANGED',
  'GUEST_ALREADY_SEATED',
  'GUEST_NOT_ATTENDING',
  'CAPACITY_EXCEEDED',
  'CAPACITY_BELOW_ASSIGNED',
  'TABLE_NOT_EMPTY',
  'TABLE_NUMBER_TAKEN',
  'COUPLE_TABLE_EXISTS',
  'INFANT_WITHOUT_FAMILY',
  'NOT_ENOUGH_SEATS',
  'NOT_FOUND',
]);

export function isConflict(error: unknown): boolean {
  return error instanceof ApiProblemError && CONFLICTS.has(error.code);
}

/** D-111: the step would seat a baby at a table where nobody from its household sits. */
export function isFamilyConflict(error: unknown): boolean {
  return error instanceof ApiProblemError && error.code === 'INFANT_WITHOUT_FAMILY';
}

export type StepResult =
  | { status: 'done'; command: SeatingCommand; outcome: StepOutcome }
  | { status: 'conflict'; command: SeatingCommand; error: unknown }
  | { status: 'empty' };

/**
 * The undo and redo stacks. One step runs at a time (`busy`); a new step clears the redo stack. A
 * conflict drops the step; any other failure (offline, 5xx) puts it back so it can be tried again,
 * and is thrown to the caller.
 */
export class SeatingHistory {
  readonly context: CommandContext;
  private readonly undoStack: SeatingCommand[] = [];
  private readonly redoStack: SeatingCommand[] = [];
  private running = false;
  private readonly listeners = new Set<() => void>();
  private revision = 0;

  constructor(api: HistoryApi) {
    this.context = { api, ids: new IdMap(), versions: new VersionMap() };
  }

  /** For `useSyncExternalStore`: re-render on every change of the stacks or `busy`. */
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  snapshot = (): number => this.revision;

  get busy(): boolean {
    return this.running;
  }

  get undoCount(): number {
    return this.undoStack.length;
  }

  get nextUndo(): SeatingCommand | undefined {
    return this.undoStack.at(-1);
  }

  get nextRedo(): SeatingCommand | undefined {
    return this.redoStack.at(-1);
  }

  /** A step the page already applied. */
  record(command: SeatingCommand): void {
    this.undoStack.push(command);
    this.redoStack.length = 0;
    this.changed();
  }

  /** Applies a step through the history (its `redo`) and records it. */
  async execute(command: SeatingCommand): Promise<StepOutcome> {
    let outcome = DONE;
    await this.perform(async (context) => {
      outcome = await command.redo(context);
      return command;
    });
    return outcome;
  }

  /**
   * Runs a step whose command is only known from the server's answer (a reset returns what it
   * removed), then records that command. Nothing is recorded when the step fails.
   */
  async perform(run: (context: CommandContext) => Promise<SeatingCommand>): Promise<void> {
    await this.exclusive(async () => {
      const command = await run(this.context);
      this.undoStack.push(command);
      this.redoStack.length = 0;
    });
  }

  undo(): Promise<StepResult> {
    return this.step(this.undoStack, this.redoStack, (command) => command.undo(this.context));
  }

  redo(): Promise<StepResult> {
    return this.step(this.redoStack, this.undoStack, (command) => command.redo(this.context));
  }

  /**
   * "Undo this session's changes": undoes every step, newest first, and stops at the first
   * conflict or failure. Returns how many steps were undone, the seats that couldn't be put back,
   * and the conflict (with its error) if there was one.
   */
  async undoAll(): Promise<{ undone: number; skipped: number; conflict?: SeatingCommand; error?: unknown }> {
    let undone = 0;
    let skipped = 0;
    while (this.undoStack.length > 0) {
      const result = await this.undo();
      if (result.status === 'conflict') return { undone, skipped, conflict: result.command, error: result.error };
      if (result.status === 'done') {
        undone += 1;
        skipped += result.outcome.skipped;
      }
    }
    return { undone, skipped };
  }

  private async step(from: SeatingCommand[], to: SeatingCommand[], run: (command: SeatingCommand) => Promise<StepOutcome>): Promise<StepResult> {
    return this.exclusive(async () => {
      const command = from.pop();
      if (command === undefined) return { status: 'empty' } as const;
      try {
        const outcome = await run(command);
        to.push(command);
        return { status: 'done', command, outcome } as const;
      } catch (error) {
        if (isConflict(error)) return { status: 'conflict', command, error } as const;
        from.push(command);
        throw error;
      }
    });
  }

  private async exclusive<T>(work: () => Promise<T>): Promise<T> {
    if (this.running) throw new Error('A history step is already running');
    this.running = true;
    this.changed();
    try {
      return await work();
    } finally {
      this.running = false;
      this.changed();
    }
  }

  private changed(): void {
    this.revision += 1;
    for (const listener of this.listeners) listener();
  }
}

// ---- commands -------------------------------------------------------------------------------------

/** A table as a command names it: its id when the step happened, and its label then. */
export interface TableRef {
  id: string;
  label: string;
}

/** One guest's seat change: seat (`from` null), unseat (`to` null) or move. */
export function seatCommand(guestId: string, guest: string, from: TableRef | null, to: TableRef | null): SeatingCommand {
  const go = async ({ api, ids }: CommandContext, source: TableRef | null, target: TableRef | null) => {
    if (source === null && target !== null) await api.assign(guestId, ids.resolve(target.id));
    else if (source !== null && target === null) await api.unassign(guestId, ids.resolve(source.id));
    else if (source !== null && target !== null) await api.move(guestId, ids.resolve(target.id), ids.resolve(source.id));
    return DONE;
  };
  const label: StepLabel =
    from === null && to !== null
      ? { key: 'seating.history.step.seat', values: { guest, table: to.label } }
      : to === null
        ? { key: 'seating.history.step.unseat', values: { guest } }
        : { key: 'seating.history.step.move', values: { guest, table: to.label } };
  return {
    label,
    undo: (context) => go(context, to, from),
    redo: (context) => go(context, from, to),
  };
}

/** One member of a household move (D-123): where it sat before (null: unseated). */
export interface HouseholdMove {
  guestId: string;
  /** Seat-free infants move too; the undo puts the family back before them. */
  infant: boolean;
  from: TableRef | null;
}

/**
 * A household moved to one table (D-123): one history step. Redo moves the same members again,
 * each from where the undo left it, in one `seatHousehold` call (all or nothing). Undo is one step
 * but not atomic, like `compositeCommand`: it first unseats the members who were unseated before,
 * infants first, each only at the target (`fromTableId`), then sends each group back to the table
 * it came from with one `seatHousehold` call per source table; a failure partway leaves the rest
 * where they are.
 */
export function householdCommand(householdId: string, household: string, to: TableRef, moved: readonly HouseholdMove[]): SeatingCommand {
  return {
    label: { key: 'seating.history.step.moveHousehold', values: { household, table: to.label, count: moved.length } },
    undo: async ({ api, ids }) => {
      const target = ids.resolve(to.id);
      // The members who were unseated first (infants before their family), while the rest of the
      // household still sits at the target, so no infant follows anyone back to another table.
      const unseated = moved.filter((move) => move.from === null);
      for (const move of [...unseated.filter((m) => m.infant), ...unseated.filter((m) => !m.infant)]) {
        await api.unassign(move.guestId, target);
      }
      const bySource = new Map<string, HouseholdMove[]>();
      for (const move of moved) {
        if (move.from !== null) bySource.set(move.from.id, [...(bySource.get(move.from.id) ?? []), move]);
      }
      for (const [source, moves] of bySource) {
        await api.seatHousehold(householdId, ids.resolve(source), moves.map((move) => ({ guestId: move.guestId, fromTableId: target })));
      }
      return DONE;
    },
    redo: async ({ api, ids }) => {
      await api.seatHousehold(
        householdId,
        ids.resolve(to.id),
        moved.map((move) => ({ guestId: move.guestId, fromTableId: move.from === null ? null : ids.resolve(move.from.id) })),
      );
      return DONE;
    },
  };
}

/** Several steps as one (a household seated at once): undone newest first, redone in order. */
export function compositeCommand(label: StepLabel, steps: readonly SeatingCommand[]): SeatingCommand {
  return {
    label,
    undo: async (context) => {
      let skipped = 0;
      for (const step of [...steps].reverse()) skipped += (await step.undo(context)).skipped;
      return { skipped };
    },
    redo: async (context) => {
      let skipped = 0;
      for (const step of steps) skipped += (await step.redo(context)).skipped;
      return { skipped };
    },
  };
}

/** A floor-map placement: a position, a rotation (D-108), or both; only the fields that changed. */
export interface Placement {
  posX?: number;
  posY?: number;
  rotation?: number;
}

/** "rotate …" when only the angle changed, else "move …". */
const placementStep = (to: Placement) => (to.posX === undefined && to.posY === undefined && to.rotation !== undefined ? 'rotate' : 'move');

/** A versioned PATCH of a table; the version is the one this page's last write left. */
async function patchTable({ api, ids, versions }: CommandContext, tableId: string, patch: Omit<UpdateTableRequest, 'version'>): Promise<void> {
  const id = ids.resolve(tableId);
  const version = versions.get(id);
  if (version === undefined) throw new Error('No known version for the table');
  const saved = await api.updateTable(id, { ...patch, version });
  versions.set(saved.id, saved.version);
}

/** A table dragged, nudged or rotated on the floor map (D-99, D-108). */
export function moveTableCommand(table: TableRef, from: Placement, to: Placement): SeatingCommand {
  return {
    label: { key: placementStep(to) === 'rotate' ? 'seating.history.step.rotateTable' : 'seating.history.step.moveTable', values: { table: table.label } },
    undo: async (context) => {
      await patchTable(context, table.id, from);
      return DONE;
    },
    redo: async (context) => {
      await patchTable(context, table.id, to);
      return DONE;
    },
  };
}

/** A venue item moved or rotated on the floor map (D-99, D-108). */
export function moveItemCommand(itemId: string, item: string, from: Placement, to: Placement): SeatingCommand {
  const go = async ({ api, versions }: CommandContext, position: Placement) => {
    const version = versions.get(itemId);
    if (version === undefined) throw new Error('No known version for the venue item');
    const saved = await api.updateVenueItem(itemId, { ...position, version });
    versions.set(saved.id, saved.version);
    return DONE;
  };
  return {
    label: { key: placementStep(to) === 'rotate' ? 'seating.history.step.rotateItem' : 'seating.history.step.moveItem', values: { item } },
    undo: (context) => go(context, from),
    redo: (context) => go(context, to),
  };
}

/** The editable fields of a table, as the edit dialog changes them (`name` null = automatic, D-97). */
export interface TableState {
  name: string | null;
  number: number;
  capacity: number;
  shape: SeatingTable['shape'];
  coupleTable: boolean;
}

export function tableState(table: SeatingTable): TableState {
  return {
    name: table.nameSource === 'CUSTOM' ? table.name : null,
    number: table.number,
    capacity: table.capacity,
    shape: table.shape,
    coupleTable: table.coupleTable,
  };
}

/** Only the fields that differ, so an undo never writes a field the step didn't change. */
function difference(target: TableState, current: TableState): Omit<UpdateTableRequest, 'version'> {
  return {
    ...(target.name === current.name ? {} : { name: target.name }),
    ...(target.number === current.number ? {} : { number: target.number }),
    ...(target.capacity === current.capacity ? {} : { capacity: target.capacity }),
    ...(target.shape === current.shape ? {} : { shape: target.shape }),
    ...(target.coupleTable === current.coupleTable ? {} : { coupleTable: target.coupleTable }),
  };
}

/** A table renamed or edited in its dialog: name, number, capacity, shape, the couple's flag. */
export function editTableCommand(table: TableRef, before: TableState, after: TableState): SeatingCommand {
  return {
    label: { key: 'seating.history.step.editTable', values: { table: table.label } },
    undo: async (context) => {
      await patchTable(context, table.id, difference(before, after));
      return DONE;
    },
    redo: async (context) => {
      await patchTable(context, table.id, difference(after, before));
      return DONE;
    },
  };
}

/** The full definition of a table, to re-create it (`restoreSeating`). */
export function tableDefinition(table: SeatingTable, group?: { tagId: string; index: number | null }): TableDefinition {
  return {
    id: table.id,
    number: table.number,
    name: table.nameSource === 'CUSTOM' ? table.name : null,
    capacity: table.capacity,
    shape: table.shape,
    posX: table.posX,
    posY: table.posY,
    rotation: table.rotation,
    coupleTable: table.coupleTable,
    groupTagId: group?.tagId ?? null,
    groupIndex: group?.index ?? null,
  };
}

/**
 * Re-creates tables and seats in one transaction. Table ids are resolved first (the step may refer
 * to an earlier incarnation), and every re-created table's new id is recorded, so older steps
 * find it.
 */
async function restore(context: CommandContext, tables: readonly TableDefinition[], seats: readonly SeatRef[]): Promise<RestoreSeatingResult> {
  const { api, ids, versions } = context;
  const result = await api.restore({
    tables: tables.map((table) => ({ ...table, id: ids.resolve(table.id) })),
    assignments: seats.map((seat) => ({ guestId: seat.guestId, tableId: ids.resolve(seat.tableId) })),
  });
  for (const created of result.tableIds) ids.alias(created.ref, created.id);
  for (const table of result.tables) versions.set(table.id, table.version);
  return result;
}

/** A table added with the "Add table" dialog. Undo deletes it only while it is empty (`table-not-empty`). */
export function createTableCommand(table: SeatingTable, label: string): SeatingCommand {
  const definition = tableDefinition(table);
  return {
    label: { key: 'seating.history.step.createTable', values: { table: label } },
    undo: async ({ api, ids }) => {
      await api.deleteEmptyTables([ids.resolve(table.id)]);
      return DONE;
    },
    redo: async (context) => {
      await restore(context, [definition], []);
      return DONE;
    },
  };
}

/** A table deleted with its guests (SEAT-2). Undo re-creates it and seats its guests again. */
export function deleteTableCommand(table: SeatingTable, label: string): SeatingCommand {
  const definition = tableDefinition(table);
  let seats: SeatRef[] = table.assignments.map((assignment) => ({ guestId: assignment.guestId, tableId: table.id }));
  return {
    label: { key: 'seating.history.step.deleteTable', values: { table: label } },
    undo: async (context) => {
      const result = await restore(context, [definition], seats);
      // A redo and a later undo bring back only the guests this undo could seat.
      const seated = new Set(result.seatedGuestIds);
      seats = seats.filter((seat) => seated.has(seat.guestId));
      return { skipped: result.skipped.length };
    },
    redo: async ({ api, ids }) => {
      await api.deleteTable(ids.resolve(table.id));
      return DONE;
    },
  };
}

/**
 * "New table for…" (D-96). Undo unseats the guests it seated (conditionally, at its tables) and
 * deletes its tables while they are empty; redo re-creates the same tables with the same guests.
 * Tables from a tag keep the tag, numbered as the server names a split group.
 */
export function groupTablesCommand(result: GroupTablesResult, group: string, tagId: string | null): SeatingCommand {
  const split = result.tables.length > 1;
  const definitions = result.tables.map((table, index) =>
    tableDefinition(table, tagId === null ? undefined : { tagId, index: split ? index + 1 : null }),
  );
  const seats: SeatRef[] = result.tables.flatMap((table) =>
    table.assignments.filter((a) => result.seatedGuestIds.includes(a.guestId)).map((a) => ({ guestId: a.guestId, tableId: table.id })),
  );
  return {
    label: { key: 'seating.history.step.groupTables', values: { count: result.tables.length, group } },
    undo: async ({ api, ids }) => {
      for (const seat of seats) await api.unassign(seat.guestId, ids.resolve(seat.tableId));
      await api.deleteEmptyTables(result.tables.map((table) => ids.resolve(table.id)));
      return DONE;
    },
    redo: async (context) => {
      const restored = await restore(context, definitions, seats);
      return { skipped: restored.skipped.length };
    },
  };
}

/** "Reset all…" (D-110): unseat everyone, or unseat everyone and delete every table. */
export function resetCommand(deleteTables: boolean, applied: SeatingResetResult): SeatingCommand {
  let last = applied;
  return {
    label: { key: deleteTables ? 'seating.history.step.resetAllDelete' : 'seating.history.step.resetAll' },
    undo: async (context) => {
      const result = await restore(context, last.deletedTables, last.unseated);
      return { skipped: result.skipped.length };
    },
    redo: async ({ api }) => {
      last = await api.reset(deleteTables);
      return DONE;
    },
  };
}

/** "Reset by tag…" (D-110): unseat the guests with the tag; their tables stay. */
export function resetByTagCommand(tagId: string, tag: string, applied: SeatingResetResult): SeatingCommand {
  let last = applied;
  return {
    label: { key: 'seating.history.step.resetTag', values: { tag } },
    undo: async (context) => {
      const result = await restore(context, [], last.unseated);
      return { skipped: result.skipped.length };
    },
    redo: async ({ api }) => {
      last = await api.resetByTag(tagId);
      return DONE;
    },
  };
}

/** Applies a reset through the history: the server's answer is what its undo restores. */
export async function runReset(history: SeatingHistory, deleteTables: boolean): Promise<SeatingResetResult> {
  let applied: SeatingResetResult | undefined;
  await history.perform(async ({ api }) => {
    applied = await api.reset(deleteTables);
    return resetCommand(deleteTables, applied);
  });
  return applied as SeatingResetResult;
}

export async function runResetByTag(history: SeatingHistory, tagId: string, tag: string): Promise<SeatingResetResult> {
  let applied: SeatingResetResult | undefined;
  await history.perform(async ({ api }) => {
    applied = await api.resetByTag(tagId);
    return resetByTagCommand(tagId, tag, applied);
  });
  return applied as SeatingResetResult;
}

/**
 * An applied AI draft (D-115, UX.md §6.10a "Undo"; the owner's "Undo-able"). Undo, from what apply
 * returned: unseat every seat it wrote (conditionally, at that table; infants first, so the server
 * never unseats them along with their family, D-111), delete the tables it added, re-create the
 * tables it removed and put back the seats it replaced (`restoreSeating`, which skips what changed
 * meanwhile), then lower each raised capacity with the version the apply left. Redo does the same
 * the other way round. A partner's change meanwhile stops the step as a conflict, as every other
 * step does (`seat-changed`, `table-not-empty`, `stale-version`, `capacity-below-assigned`).
 */
export function aiApplyCommand(result: AppliedSeatingSuggestion, infants: ReadonlySet<string>): SeatingCommand {
  const infantsFirst = <T extends { guestId: string }>(seats: readonly T[]) =>
    [...seats].sort((a, b) => Number(infants.has(b.guestId)) - Number(infants.has(a.guestId)));
  const written = infantsFirst(result.seatChanges.flatMap((c) => (c.toTableId === null ? [] : [{ guestId: c.guestId, tableId: c.toTableId }])));
  const replaced = infantsFirst(result.seatChanges.flatMap((c) => (c.fromTableId === null ? [] : [{ guestId: c.guestId, tableId: c.fromTableId }])));
  const added: TableDefinition[] = result.addedTables.map((table) => ({
    id: table.tableId,
    number: table.number,
    name: null,
    capacity: table.capacity,
    shape: table.shape,
    posX: table.posX,
    posY: table.posY,
    rotation: 0,
    coupleTable: false,
    groupTagId: null,
    groupIndex: null,
  }));
  const removed: TableDefinition[] = result.removedTables.map((table) => ({
    id: table.id,
    number: table.number,
    name: null,
    capacity: table.capacity,
    shape: table.shape,
    posX: table.posX,
    posY: table.posY,
    rotation: table.rotation,
    coupleTable: false,
    groupTagId: table.groupTagId,
    groupIndex: table.groupIndex,
  }));
  const addedIds = new Set(result.addedTables.map((table) => table.tableId));
  // A raise of a table the apply created goes with that table.
  const raised = result.capacityChanges.filter((change) => !addedIds.has(change.tableId));
  const unseat = async ({ api, ids }: CommandContext, seats: readonly SeatRef[]) => {
    for (const seat of seats) await api.unassign(seat.guestId, ids.resolve(seat.tableId));
  };
  return {
    label: { key: 'seating.history.step.aiApply' },
    undo: async (context) => {
      await unseat(context, written);
      if (added.length > 0) await context.api.deleteEmptyTables(added.map((table) => context.ids.resolve(table.id)));
      let skipped = 0;
      if (removed.length > 0 || replaced.length > 0) skipped = (await restore(context, removed, replaced)).skipped.length;
      for (const change of raised) await patchTable(context, change.tableId, { capacity: change.from });
      return { skipped };
    },
    redo: async (context) => {
      await unseat(context, replaced);
      if (removed.length > 0) await context.api.deleteEmptyTables(removed.map((table) => context.ids.resolve(table.id)));
      for (const change of raised) await patchTable(context, change.tableId, { capacity: change.to });
      const restored = await restore(context, added, written);
      return { skipped: restored.skipped.length };
    },
  };
}

/**
 * Records an AI apply that already happened (the assistant page applies it) as one step of the
 * wedding's history, with the versions the apply left on the raised tables.
 */
export function recordAiApply(history: SeatingHistory, result: AppliedSeatingSuggestion, infants: ReadonlySet<string>): SeatingCommand {
  for (const change of result.capacityChanges) {
    if (change.version !== null) history.context.versions.set(change.tableId, change.version);
  }
  const command = aiApplyCommand(result, infants);
  history.record(command);
  return command;
}
