// Where the seating undo history (D-110) lives. It belongs to the seating "session" of one wedding in
// this tab: the seating page and the AI assistant page (UX.md §6.10a) share it, so an AI apply made
// on the assistant page is one more step on the seating page's Back button. It is created when one of
// those pages mounts, survives moving between them, and is dropped once neither is open (and, as
// before, on reload).
import { useEffect, useMemo } from 'react';
import {
  assignSeat,
  deleteEmptyTables,
  deleteTable,
  moveSeat,
  resetSeating,
  resetSeatingByTag,
  restoreSeating,
  seatHousehold,
  unassignSeat,
  updateTable,
  updateVenueItem,
} from '../../api/generated/endpoints/seating/seating';
import { SeatingHistory, type HistoryApi } from './history';

/** The writes of the undo history (D-110), on the generated client. */
export function historyApi(weddingId: string): HistoryApi {
  return {
    assign: (guestId, tableId) => assignSeat(weddingId, { guestId, tableId }),
    move: (guestId, tableId, fromTableId) => moveSeat(weddingId, guestId, { tableId, fromTableId }),
    unassign: (guestId, fromTableId) => unassignSeat(weddingId, guestId, { fromTableId }),
    seatHousehold: (householdId, tableId, guests) => seatHousehold(weddingId, householdId, { tableId, guests }),
    updateTable: (tableId, patch) => updateTable(weddingId, tableId, patch),
    updateVenueItem: (itemId, patch) => updateVenueItem(weddingId, itemId, patch),
    deleteTable: (tableId) => deleteTable(weddingId, tableId),
    deleteEmptyTables: (tableIds) => deleteEmptyTables(weddingId, { tableIds }),
    reset: (deleteTables) => resetSeating(weddingId, { deleteTables }),
    resetByTag: (tagId) => resetSeatingByTag(weddingId, { tagId }),
    restore: (request) => restoreSeating(weddingId, request),
  };
}

interface Entry {
  history: SeatingHistory;
  holders: number;
  timer: ReturnType<typeof setTimeout> | undefined;
}

const entries = new Map<string, Entry>();

function lookup(weddingId: string): SeatingHistory {
  const found = entries.get(weddingId);
  if (found !== undefined) return found.history;
  const history = new SeatingHistory(historyApi(weddingId));
  entries.set(weddingId, { history, holders: 0, timer: undefined });
  return history;
}

function hold(weddingId: string, history: SeatingHistory): void {
  let entry = entries.get(weddingId);
  if (entry?.history !== history) {
    entry = { history, holders: 0, timer: undefined };
    entries.set(weddingId, entry);
  }
  entry.holders += 1;
  clearTimeout(entry.timer);
  entry.timer = undefined;
}

function release(weddingId: string, history: SeatingHistory): void {
  const entry = entries.get(weddingId);
  if (entry?.history !== history) return;
  entry.holders -= 1;
  if (entry.holders > 0) return;
  // Deferred: moving from the seating page to the assistant unmounts one before the other mounts.
  entry.timer = setTimeout(() => {
    if (entries.get(weddingId) === entry && entry.holders <= 0) entries.delete(weddingId);
  }, 0);
}

/** The wedding's seating undo history, shared by the seating page and the AI assistant page. */
export function useSeatingHistory(weddingId: string): SeatingHistory {
  const history = useMemo(() => lookup(weddingId), [weddingId]);
  useEffect(() => {
    hold(weddingId, history);
    return () => {
      release(weddingId, history);
    };
  }, [weddingId, history]);
  return history;
}

/** For tests: forget every history (a test's pages never see the previous test's steps). */
export function resetSeatingHistories(): void {
  for (const entry of entries.values()) clearTimeout(entry.timer);
  entries.clear();
}
