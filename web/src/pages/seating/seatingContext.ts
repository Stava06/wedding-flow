import { createContext, useContext } from 'react';
import type { SeatingGuest, SeatingPlan, SeatingTable } from '../../api/generated/model';

/** The drag type of a guest chip (React Aria `useDrag`/`useDrop`); the value is the guest id. */
export const GUEST_DRAG_TYPE = 'application/x-weddingflow-guest';

export interface SeatingContextValue {
  plan: SeatingPlan;
  /** Tables sorted by name (the focus order, not the spatial one; ACCESSIBILITY_AND_I18N §2.7). */
  tables: SeatingTable[];
  /** EDITOR+ on a writable wedding, at 768 px and wider (UX.md §6.10). */
  canEdit: boolean;
  guestName: (guest: Pick<SeatingGuest, 'firstName' | 'lastName'>) => string;
  /** Seat (`tableId`), move, or unseat (`null`) one guest: assign, move or unassign (UX.md §10.5). */
  place: (guestId: string, tableId: string | null) => void;
  /** Seat a household's unseated members at one table, one request each. */
  placeAll: (guestIds: readonly string[], tableId: string) => void;
  /** Pauses polling while a drag is in progress or a menu or dialog is open (UX.md §4). */
  setBusy: (reason: string, busy: boolean) => void;
}

export const SeatingContext = createContext<SeatingContextValue | null>(null);

export function useSeating(): SeatingContextValue {
  const context = useContext(SeatingContext);
  if (context === null) throw new Error('useSeating must be used inside the seating page');
  return context;
}
