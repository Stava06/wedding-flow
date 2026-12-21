import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react';
import type { SeatingGuest, SeatingPlan, SeatingTable } from '../../api/generated/model';
import type { GroupRequest } from './GroupTablesDialog';

/** The drag type of a guest chip (React Aria `useDrag`/`useDrop`); the value is the guest id. */
export const GUEST_DRAG_TYPE = 'application/x-weddingflow-guest';

/** Releases one pause of the polling; calling it again does nothing. */
export type ReleasePause = () => void;

export interface SeatingContextValue {
  plan: SeatingPlan;
  /** Tables sorted by number (the focus order, not the spatial one; ACCESSIBILITY_AND_I18N §2.7, D-98). */
  tables: SeatingTable[];
  /** EDITOR+ on a writable wedding, at 768 px and wider (UX.md §6.10). */
  canEdit: boolean;
  guestName: (guest: Pick<SeatingGuest, 'firstName' | 'lastName'>) => string;
  /** Seat (`tableId`), move, or unseat (`null`) one guest: assign, move or unassign (UX.md §10.5). */
  place: (guestId: string, tableId: string | null) => void;
  /** Seat a household's unseated members at one table, one request each. */
  placeAll: (guestIds: readonly string[], tableId: string) => void;
  /**
   * Pauses polling while a drag is in progress or a menu or dialog is open (UX.md §4). Returns the
   * release; components use {@link usePollingPause}, which also releases on unmount.
   */
  pause: () => ReleasePause;
  /** Opens "New table for…" for households or a tag (D-96). */
  openGroup: (request: GroupRequest) => void;
  /** Focus entered (`true`) or left a table card: the table whose remote changes are announced (UX.md §6.10). */
  trackFocus: (tableId: string, focused: boolean) => void;
}

export const SeatingContext = createContext<SeatingContextValue | null>(null);

export function useSeating(): SeatingContextValue {
  const context = useContext(SeatingContext);
  if (context === null) throw new Error('useSeating must be used inside the seating page');
  return context;
}

/**
 * Ref-counted polling pauses: every `pause()` returns its own token's release, so two menus never
 * release each other's pause, and a pause can't leak under a shared key.
 */
export function usePauseTokens(): { paused: boolean; pause: () => ReleasePause } {
  const tokens = useRef(new Set<symbol>());
  const [count, setCount] = useState(0);
  const pause = useCallback((): ReleasePause => {
    const token = Symbol('pause');
    tokens.current.add(token);
    setCount(tokens.current.size);
    return () => {
      if (tokens.current.delete(token)) setCount(tokens.current.size);
    };
  }, []);
  return { paused: count > 0, pause };
}

/** Holds a polling pause while `active` is true, and releases it when `active` turns false or on unmount. */
export function usePollingPause(active: boolean): void {
  const { pause } = useSeating();
  useEffect(() => (active ? pause() : undefined), [active, pause]);
}
