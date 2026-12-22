import { describe, expect, it } from 'vitest';
import type { RestoreSeatingRequest, RestoreSeatingResult, SeatingResetResult, SeatingTable, TableDefinition, VenueItem } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import {
  compositeCommand,
  createTableCommand,
  deleteTableCommand,
  editTableCommand,
  groupTablesCommand,
  householdCommand,
  type HistoryApi,
  moveItemCommand,
  moveTableCommand,
  runReset,
  runResetByTag,
  SeatingHistory,
  seatCommand,
  tableState,
} from './history';

const conflict = (code: string) => new ApiProblemError({ type: 'about:blank', status: 409, code, extensions: {} });

/**
 * A small in-memory seating server with the API's conditional semantics: versioned table and item
 * edits, `fromTableId` on move and unassign, empty-only bulk delete, and a restore that skips.
 */
class FakeServer implements HistoryApi {
  tables = new Map<string, TableDefinition & { version: number }>();
  items = new Map<string, VenueItem>();
  seats = new Map<string, string>();
  tags = new Map<string, string[]>();
  guests = new Set<string>();
  private nextId = 0;
  calls: string[] = [];

  table(number: number, extra: Partial<TableDefinition> = {}): string {
    const id = this.id('t');
    this.tables.set(id, { id, number, name: null, capacity: 10, shape: 'ROUND', posX: 0, posY: 0, rotation: 0, coupleTable: false, groupTagId: null, groupIndex: null, version: 0, ...extra });
    return id;
  }

  guest(): string {
    const id = this.id('g');
    this.guests.add(id);
    return id;
  }

  view(id: string): SeatingTable {
    const t = this.tables.get(id);
    if (t === undefined) throw new Error('no table');
    const assignments = [...this.seats].filter(([, table]) => table === id).map(([guestId]) => ({
      guestId, tableId: id, tableNumber: t.number, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null,
    }));
    return {
      id, number: t.number, name: t.name ?? `Table ${String(t.number)}`, nameSource: t.name === null ? 'NUMBER' : 'CUSTOM', nameGroups: [],
      capacity: t.capacity, shape: t.shape, posX: t.posX, posY: t.posY, rotation: t.rotation, coupleTable: t.coupleTable, seatsTaken: assignments.length, version: t.version, assignments,
    };
  }

  private id(prefix: string): string {
    this.nextId += 1;
    return `${prefix}${String(this.nextId)}`;
  }

  assign = (guestId: string, tableId: string) => {
    this.calls.push(`assign ${guestId} ${tableId}`);
    if (!this.tables.has(tableId)) return Promise.reject(conflict('NOT_FOUND'));
    if (this.seats.has(guestId)) return Promise.reject(conflict('GUEST_ALREADY_SEATED'));
    this.seats.set(guestId, tableId);
    return Promise.resolve();
  };

  move = (guestId: string, tableId: string, fromTableId: string) => {
    this.calls.push(`move ${guestId} ${tableId}`);
    if (this.seats.get(guestId) !== fromTableId) return Promise.reject(conflict('SEAT_CHANGED'));
    this.seats.set(guestId, tableId);
    return Promise.resolve();
  };

  unassign = (guestId: string, fromTableId: string) => {
    this.calls.push(`unassign ${guestId}`);
    const at = this.seats.get(guestId);
    if (at !== undefined && at !== fromTableId) return Promise.reject(conflict('SEAT_CHANGED'));
    this.seats.delete(guestId);
    return Promise.resolve();
  };

  /** D-123: all or nothing; each listed guest must sit where `fromTableId` says (null: unseated). */
  seatHousehold = (householdId: string, tableId: string, guests: { guestId: string; fromTableId: string | null }[]) => {
    this.calls.push(`seatHousehold ${householdId} ${tableId} ${guests.map((g) => g.guestId).join(',')}`);
    if (!this.tables.has(tableId)) return Promise.reject(conflict('NOT_FOUND'));
    if (guests.some((g) => (this.seats.get(g.guestId) ?? null) !== g.fromTableId)) return Promise.reject(conflict('SEAT_CHANGED'));
    for (const g of guests) this.seats.set(g.guestId, tableId);
    return Promise.resolve();
  };

  updateTable = (tableId: string, patch: { version: number } & Partial<TableDefinition>) => {
    const t = this.tables.get(tableId);
    if (t === undefined) return Promise.reject(conflict('NOT_FOUND'));
    if (t.version !== patch.version) return Promise.reject(conflict('STALE_VERSION'));
    Object.assign(t, patch, { version: t.version + 1 });
    return Promise.resolve(this.view(tableId));
  };

  updateVenueItem = (itemId: string, patch: { version: number; posX?: number; posY?: number; rotation?: number }) => {
    const item = this.items.get(itemId);
    if (item === undefined) return Promise.reject(conflict('NOT_FOUND'));
    if (item.version !== patch.version) return Promise.reject(conflict('STALE_VERSION'));
    const next = { ...item, ...patch, version: item.version + 1 };
    this.items.set(itemId, next);
    return Promise.resolve(next);
  };

  deleteTable = (tableId: string) => {
    this.tables.delete(tableId);
    for (const [guest, table] of [...this.seats]) if (table === tableId) this.seats.delete(guest);
    return Promise.resolve();
  };

  deleteEmptyTables = (tableIds: string[]) => {
    if (tableIds.some((id) => [...this.seats.values()].includes(id))) return Promise.reject(conflict('TABLE_NOT_EMPTY'));
    for (const id of tableIds) this.tables.delete(id);
    return Promise.resolve();
  };

  reset = (deleteTables: boolean): Promise<SeatingResetResult> => {
    const unseated = [...this.seats].map(([guestId, tableId]) => ({ guestId, tableId }));
    this.seats.clear();
    const deletedTables = deleteTables ? [...this.tables.values()].map((table): TableDefinition => ({ ...table })) : [];
    if (deleteTables) this.tables.clear();
    return Promise.resolve({ guestsUnseated: unseated.length, tablesDeleted: deletedTables.length, unseated, deletedTables });
  };

  resetByTag = (tagId: string): Promise<SeatingResetResult> => {
    const tagged = this.tags.get(tagId) ?? [];
    const unseated = tagged.filter((g) => this.seats.has(g)).map((guestId) => ({ guestId, tableId: this.seats.get(guestId) ?? '' }));
    for (const seat of unseated) this.seats.delete(seat.guestId);
    return Promise.resolve({ guestsUnseated: unseated.length, tablesDeleted: 0, unseated, deletedTables: [] });
  };

  restore = (request: RestoreSeatingRequest): Promise<RestoreSeatingResult> => {
    this.calls.push('restore');
    const tableIds: { ref: string; id: string }[] = [];
    const created: SeatingTable[] = [];
    const ids = new Map<string, string>();
    for (const def of request.tables ?? []) {
      const id = this.table(def.number, { ...def });
      this.tables.set(id, { ...def, id, version: 0 });
      tableIds.push({ ref: def.id, id });
      ids.set(def.id, id);
    }
    const seatedGuestIds: string[] = [];
    const skipped: RestoreSeatingResult['skipped'] = [];
    for (const seat of request.assignments ?? []) {
      const table = ids.get(seat.tableId) ?? (this.tables.has(seat.tableId) ? seat.tableId : undefined);
      if (!this.guests.has(seat.guestId)) skipped.push({ guestId: seat.guestId, reason: 'GUEST_GONE' });
      else if (this.seats.has(seat.guestId) && this.seats.get(seat.guestId) !== table) skipped.push({ guestId: seat.guestId, reason: 'SEATED_ELSEWHERE' });
      else if (table === undefined) skipped.push({ guestId: seat.guestId, reason: 'TABLE_GONE' });
      else {
        this.seats.set(seat.guestId, table);
        seatedGuestIds.push(seat.guestId);
      }
    }
    for (const { id } of tableIds) created.push(this.view(id));
    return Promise.resolve({ tables: created, tableIds, seatedGuestIds, skipped, renumbered: [], coupleTableDropped: false });
  };
}

function setUp() {
  const server = new FakeServer();
  const history = new SeatingHistory(server);
  return { server, history };
}

describe('householdCommand (D-123)', () => {
  it('undoes a household move as one step, back to each member\'s own table, and redoes it', async () => {
    const { server, history } = setUp();
    const [t1, t2, t3] = [server.table(1), server.table(2), server.table(3)];
    const [maria, tomas, lia] = [server.guest(), server.guest(), server.guest()];
    server.seats.set(maria, t1);
    server.seats.set(tomas, t2);
    // The page already moved them (one seatHousehold call) and records the step.
    await server.seatHousehold('riveras', t3, [
      { guestId: maria, fromTableId: t1 },
      { guestId: tomas, fromTableId: t2 },
      { guestId: lia, fromTableId: null },
    ]);
    const ref = (id: string, n: number) => ({ id, label: `Table ${String(n)}` });
    history.record(
      householdCommand('riveras', 'The Riveras', ref(t3, 3), [
        { guestId: maria, infant: false, from: ref(t1, 1) },
        { guestId: tomas, infant: false, from: ref(t2, 2) },
        { guestId: lia, infant: false, from: null },
      ]),
    );
    expect(history.undoCount).toBe(1);
    expect(history.nextUndo?.label).toEqual({ key: 'seating.history.step.moveHousehold', values: { household: 'The Riveras', table: 'Table 3', count: 3 } });

    expect((await history.undo()).status).toBe('done');
    expect(server.seats.get(maria)).toBe(t1);
    expect(server.seats.get(tomas)).toBe(t2);
    expect(server.seats.has(lia)).toBe(false);

    server.calls.length = 0;
    expect((await history.redo()).status).toBe('done');
    expect(server.calls).toEqual([`seatHousehold riveras ${t3} ${maria},${tomas},${lia}`]);
    expect([maria, tomas, lia].map((g) => server.seats.get(g))).toEqual([t3, t3, t3]);
  });

  it('drops the step when someone moved a member meanwhile', async () => {
    const { server, history } = setUp();
    const [t1, t2, t3] = [server.table(1), server.table(2), server.table(3)];
    const maria = server.guest();
    server.seats.set(maria, t2);
    history.record(householdCommand('riveras', 'The Riveras', { id: t2, label: 'Table 2' }, [{ guestId: maria, infant: false, from: { id: t1, label: 'Table 1' } }]));
    server.seats.set(maria, t3);
    expect((await history.undo()).status).toBe('conflict');
    expect(server.seats.get(maria)).toBe(t3);
  });
});

describe('SeatingHistory', () => {
  it('undoes and redoes a seat, a move and an unseat', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    const t2 = server.table(2);
    const dana = server.guest();
    await history.execute(seatCommand(dana, 'Dana', null, { id: t1, label: 'Table 1' }));
    await history.execute(seatCommand(dana, 'Dana', { id: t1, label: 'Table 1' }, { id: t2, label: 'Table 2' }));
    expect(server.seats.get(dana)).toBe(t2);
    expect(history.nextUndo?.label).toEqual({ key: 'seating.history.step.move', values: { guest: 'Dana', table: 'Table 2' } });

    expect((await history.undo()).status).toBe('done');
    expect(server.seats.get(dana)).toBe(t1);
    expect((await history.undo()).status).toBe('done');
    expect(server.seats.has(dana)).toBe(false);
    expect((await history.undo()).status).toBe('empty');

    await history.redo();
    await history.redo();
    expect(server.seats.get(dana)).toBe(t2);
    expect(history.nextRedo).toBeUndefined();
  });

  it('clears the redo stack when a new step is recorded', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    const [dana, noa] = [server.guest(), server.guest()];
    await history.execute(seatCommand(dana, 'Dana', null, { id: t1, label: 'Table 1' }));
    await history.undo();
    expect(history.nextRedo).toBeDefined();
    await server.assign(noa, t1);
    history.record(seatCommand(noa, 'Noa', null, { id: t1, label: 'Table 1' }));
    expect(history.nextRedo).toBeUndefined();
    expect(history.undoCount).toBe(1);
  });

  it('drops a step whose undo meets a change by someone else, and keeps it on other failures', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    const t2 = server.table(2);
    const dana = server.guest();
    await history.execute(seatCommand(dana, 'Dana', null, { id: t1, label: 'Table 1' }));
    // The partner moves Dana meanwhile: undoing "seat Dana at Table 1" must not unseat her from Table 2.
    server.seats.set(dana, t2);
    const result = await history.undo();
    expect(result.status).toBe('conflict');
    expect(server.seats.get(dana)).toBe(t2);
    expect(history.undoCount).toBe(0);
    expect(history.nextRedo).toBeUndefined();

    // A network failure is not a conflict: the step stays and the error reaches the caller.
    await history.execute(seatCommand(server.guest(), 'Noa', null, { id: t1, label: 'Table 1' }));
    const offline = new Error('offline');
    server.unassign = () => Promise.reject(offline);
    await expect(history.undo()).rejects.toBe(offline);
    expect(history.undoCount).toBe(1);
  });

  it('sends the version of its own last write, so a partner edit of the table is a stale-version conflict', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    const moved = await server.updateTable(t1, { version: 0, posX: 200, posY: 0 });
    history.context.versions.set(t1, moved.version);
    history.record(moveTableCommand({ id: t1, label: 'Table 1' }, { posX: 0, posY: 0 }, { posX: 200, posY: 0 }));
    expect((await history.undo()).status).toBe('done');
    expect(server.tables.get(t1)?.posX).toBe(0);
    await history.redo();
    expect(server.tables.get(t1)?.posX).toBe(200);

    const partner = server.tables.get(t1);
    if (partner !== undefined) partner.version += 1;              // someone else saved the table
    expect((await history.undo()).status).toBe('conflict');
    expect(server.tables.get(t1)?.posX).toBe(200);
  });

  it('undoes an edit field by field and a venue item move', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    const before = tableState(server.view(t1));
    const edited = await server.updateTable(t1, { version: 0, name: 'Family', capacity: 12 });
    history.context.versions.set(t1, edited.version);
    history.record(editTableCommand({ id: t1, label: 'Table 1' }, before, tableState(edited)));
    await history.undo();
    expect(server.tables.get(t1)).toMatchObject({ name: null, capacity: 10, number: 1 });

    server.items.set('i1', { id: 'i1', kind: 'BAR', label: null, posX: 0, posY: 0, width: 100, height: 100, rotation: 0, version: 0 });
    const item = await server.updateVenueItem('i1', { version: 0, posX: 40 });
    history.context.versions.set('i1', item.version);
    history.record(moveItemCommand('i1', 'Bar', { posX: 0, posY: 0 }, { posX: 40, posY: 0 }));
    await history.undo();
    expect(server.items.get('i1')?.posX).toBe(0);
  });

  it('undoes and redoes a rotation (D-108) by its angle alone, named "rotate"', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1, { shape: 'RECT', posX: 200 });
    const rotated = await server.updateTable(t1, { version: 0, rotation: 90 });
    history.context.versions.set(t1, rotated.version);
    const step = moveTableCommand({ id: t1, label: 'Table 1' }, { rotation: 0 }, { rotation: 90 });
    expect(step.label.key).toBe('seating.history.step.rotateTable');
    history.record(step);
    await history.undo();
    expect(server.tables.get(t1)).toMatchObject({ rotation: 0, posX: 200 });
    await history.redo();
    expect(server.tables.get(t1)).toMatchObject({ rotation: 90, posX: 200 });

    server.items.set('i1', { id: 'i1', kind: 'STAGE', label: null, posX: 0, posY: 0, width: 300, height: 100, rotation: 0, version: 0 });
    const item = await server.updateVenueItem('i1', { version: 0, rotation: 45, posX: 20 });
    history.context.versions.set('i1', item.version);
    const both = moveItemCommand('i1', 'Stage', { posX: 0, rotation: 0 }, { posX: 20, rotation: 45 });
    expect(both.label.key).toBe('seating.history.step.moveItem');
    history.record(both);
    await history.undo();
    expect(server.items.get('i1')).toMatchObject({ posX: 0, rotation: 0 });
  });

  it('re-creates a deleted table with its guests, and older steps follow the new id', async () => {
    const { server, history } = setUp();
    const t1 = server.table(4, { name: 'Family' });
    const [dana, noa] = [server.guest(), server.guest()];
    await history.execute(seatCommand(dana, 'Dana', null, { id: t1, label: 'Table 4' }));
    await server.assign(noa, t1);
    const snapshot = server.view(t1);
    await history.execute(deleteTableCommand(snapshot, 'Table 4 · Family'));
    expect(server.tables.size).toBe(0);

    await history.undo();
    const [recreated] = [...server.tables.values()];
    expect(recreated).toMatchObject({ number: 4, name: 'Family' });
    expect(recreated?.id).not.toBe(t1);
    expect(server.seats.get(dana)).toBe(recreated?.id);
    expect(server.seats.get(noa)).toBe(recreated?.id);
    // "Seat Dana at Table 4" was recorded against the old id; its undo finds the new table.
    await history.undo();
    expect(server.seats.has(dana)).toBe(false);
  });

  it('undoes a created table only while it is empty', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    history.record(createTableCommand(server.view(t1), 'Table 1'));
    await server.assign(server.guest(), t1);                       // a partner seats someone there
    expect((await history.undo()).status).toBe('conflict');
    expect(server.tables.has(t1)).toBe(true);
  });

  it('undoes group tables: unseats their guests and deletes them; redo brings the same tables back', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1, { name: null });
    const [a, b] = [server.guest(), server.guest()];
    await server.assign(a, t1);
    await server.assign(b, t1);
    history.record(groupTablesCommand({ tables: [server.view(t1)], seatedGuestIds: [a, b], skippedNotAttending: 0, skippedAlreadySeated: 0, skippedInfantsWithoutFamily: 0 }, 'Cohen', 'tag1'));
    await history.undo();
    expect(server.tables.size).toBe(0);
    expect(server.seats.size).toBe(0);
    await history.redo();
    const [again] = [...server.tables.values()];
    expect(again).toMatchObject({ number: 1, groupTagId: 'tag1', groupIndex: null });
    expect(server.seats.get(a)).toBe(again?.id);
  });

  it('undoes "reset all" with delete: the tables come back with their guests; redo resets again', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1, { name: 'Us', coupleTable: true });
    const t2 = server.table(2);
    const [dana, noa, gone] = [server.guest(), server.guest(), server.guest()];
    await server.assign(dana, t1);
    await server.assign(noa, t2);
    await server.assign(gone, t2);
    // An older step on t1, to check it still resolves after the reset is undone.
    history.record(seatCommand(dana, 'Dana', null, { id: t1, label: 'Table 1' }));

    const result = await runReset(history, true);
    expect(result).toMatchObject({ guestsUnseated: 3, tablesDeleted: 2 });
    expect(server.tables.size).toBe(0);
    server.guests.delete(gone);                                      // deleted meanwhile: skipped, not failed

    const undone = await history.undo();
    expect(undone).toMatchObject({ status: 'done', outcome: { skipped: 1 } });
    const byNumber = [...server.tables.values()].sort((x, y) => x.number - y.number);
    expect(byNumber.map((t) => [t.number, t.name, t.coupleTable])).toEqual([[1, 'Us', true], [2, null, false]]);
    expect(server.seats.get(dana)).toBe(byNumber[0]?.id);
    expect(server.seats.get(noa)).toBe(byNumber[1]?.id);

    await history.redo();
    expect(server.tables.size).toBe(0);
    await history.undo();
    expect(server.tables.size).toBe(2);
    await history.undo();                                             // the older seat step
    expect(server.seats.has(dana)).toBe(false);
  });

  it('undoes "reset by tag": only the tagged guests come back, to their tables', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    const [work, family] = [server.guest(), server.guest()];
    server.tags.set('work', [work]);
    await server.assign(work, t1);
    await server.assign(family, t1);
    const result = await runResetByTag(history, 'work', 'Work');
    expect(result.guestsUnseated).toBe(1);
    expect(server.seats.has(work)).toBe(false);
    expect(server.seats.get(family)).toBe(t1);
    expect(history.nextUndo?.label).toEqual({ key: 'seating.history.step.resetTag', values: { tag: 'Work' } });
    await history.undo();
    expect(server.seats.get(work)).toBe(t1);
  });

  it('undoes the whole session newest first and stops at the first conflict', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    const t2 = server.table(2);
    const [a, b, c] = [server.guest(), server.guest(), server.guest()];
    await history.execute(seatCommand(a, 'A', null, { id: t1, label: 'Table 1' }));
    await history.execute(compositeCommand({ key: 'seating.history.step.seatMany', values: { count: 2, table: 'Table 2' } }, [
      seatCommand(b, 'B', null, { id: t2, label: 'Table 2' }),
      seatCommand(c, 'C', null, { id: t2, label: 'Table 2' }),
    ]));
    expect(await history.undoAll()).toEqual({ undone: 2, skipped: 0 });
    expect(server.seats.size).toBe(0);

    await history.execute(seatCommand(a, 'A', null, { id: t1, label: 'Table 1' }));
    await history.execute(seatCommand(b, 'B', null, { id: t1, label: 'Table 1' }));
    server.seats.set(b, t2);                                         // a partner moved B
    const all = await history.undoAll();
    expect(all.undone).toBe(0);
    expect(all.conflict?.label.values).toMatchObject({ guest: 'B' });
    expect(history.undoCount).toBe(1);
  });

  it('runs one step at a time', async () => {
    const { server, history } = setUp();
    const t1 = server.table(1);
    const first = history.execute(seatCommand(server.guest(), 'A', null, { id: t1, label: 'Table 1' }));
    expect(history.busy).toBe(true);
    await expect(history.undo()).rejects.toThrow('already running');
    await first;
    expect(history.busy).toBe(false);
  });
});
