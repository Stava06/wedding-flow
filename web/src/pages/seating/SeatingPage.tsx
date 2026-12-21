import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useId, useMemo, useState } from 'react';
import { Button, ToggleButton, ToggleButtonGroup } from 'react-aria-components';
import { useSearchParams } from 'react-router';
import {
  assignSeat,
  getGetSeatingPlanQueryKey,
  getListSeatingAttentionQueryKey,
  getSeatingPlan,
  listSeatingAttention,
  moveSeat,
  unassignSeat,
} from '../../api/generated/endpoints/seating/seating';
import type { AttentionItem, SeatingPlan, SeatingTable } from '../../api/generated/model';
import { usePersonName } from '../../api/guests';
import { applyPlacement, GRID_STEP, placementRejection, SEATING_POLL_MS, sortTables, takesSeat } from '../../api/seating';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { formatInstantDate } from '../../i18n/format';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { SeatingContext, usePauseTokens, useSeating, type SeatingContextValue } from './seatingContext';
import { TableCard } from './TableCard';
import { DeleteTableDialog, TableFormDialog, type TableDialog } from './TableDialogs';
import { UnseatedPanel } from './UnseatedPanel';

/** Editing needs 768 px or more; below, seating is view-only (PRD §6, UX.md §6.10). */
const EDIT_MIN_WIDTH = '(min-width: 48rem)';
/** The canvas view needs 1024 px or more; below, the list view is the only one (UX.md §6.10). */
const CANVAS_MIN_WIDTH = '(min-width: 64rem)';

type SeatingView = 'canvas' | 'list';

/** What another user's change to a table looks like to this page (name, size, shape, guests, version). */
function tableSignature(table: SeatingTable): string {
  const guests = table.assignments.map((assignment) => `${assignment.guestId}:${String(assignment.needsAttention)}`).sort();
  return JSON.stringify([table.version, table.name, table.capacity, table.shape, table.seatsTaken, guests]);
}

/**
 * Tells a change by someone else to the focused table from this page's own changes (UX.md §6.10):
 * the table card that has focus (its menus included), and how many refetches this page started
 * after its own changes are still running. Plain mutable state outside React's render.
 */
class RemoteChangeTracker {
  private focusedTable: string | undefined;
  private ownRefetches = 0;

  trackFocus(tableId: string, focused: boolean): void {
    if (focused) this.focusedTable = tableId;
    else if (this.focusedTable === tableId) this.focusedTable = undefined;
  }

  async own<T>(refetch: () => Promise<T>): Promise<T> {
    this.ownRefetches += 1;
    try {
      return await refetch();
    } finally {
      this.ownRefetches -= 1;
    }
  }

  /**
   * The focused table before and after a fetched plan, when that fetch was a poll: `after` is
   * undefined when the table is gone. Undefined when nothing is to be announced.
   */
  remoteChange(before: SeatingPlan | undefined, next: SeatingPlan): { before: SeatingTable; after: SeatingTable | undefined } | undefined {
    if (this.ownRefetches > 0 || this.focusedTable === undefined) return undefined;
    const old = before?.tables.find((table) => table.id === this.focusedTable);
    if (old === undefined) return undefined;
    const after = next.tables.find((table) => table.id === old.id);
    if (after !== undefined && tableSignature(after) === tableSignature(old)) return undefined;
    return { before: old, after };
  }
}

/**
 * The canvas grid cell of each table, from `posX`/`posY` (GRID_STEP apart). A table whose cell is
 * already taken, or that lies off the grid, is placed by the browser in the next free cell.
 */
function canvasCells(tables: readonly SeatingTable[]): Map<string, { gridColumnStart: number; gridRowStart: number } | undefined> {
  const taken = new Set<string>();
  const cells = new Map<string, { gridColumnStart: number; gridRowStart: number } | undefined>();
  for (const table of tables) {
    const column = Math.round(table.posX / GRID_STEP) + 1;
    const row = Math.round(table.posY / GRID_STEP) + 1;
    const cell = `${String(column)},${String(row)}`;
    if (column < 1 || row < 1 || taken.has(cell)) {
      cells.set(table.id, undefined);
    } else {
      taken.add(cell);
      cells.set(table.id, { gridColumnStart: column, gridRowStart: row });
    }
  }
  return cells;
}

function useMediaQuery(query: string): boolean {
  const get = () => (typeof window.matchMedia === 'function' ? window.matchMedia(query).matches : true);
  const [matches, setMatches] = useState(get);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return;
    const list = window.matchMedia(query);
    const onChange = () => {
      setMatches(list.matches);
    };
    list.addEventListener('change', onChange);
    return () => {
      list.removeEventListener('change', onChange);
    };
  }, [query]);
  return matches;
}

/**
 * Needs attention (D-15, SEAT-7; UX.md §6.10): seated guests who then declined. "Unseat" resolves the
 * flag; "Keep for now" only hides the line on this page, because the flag clears by itself if the
 * guest says yes again. There is no dismiss (API.md §B9).
 */
function AttentionSection({ items }: { items: AttentionItem[] }) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const personName = usePersonName();
  const headingId = useId();
  const [kept, setKept] = useState<ReadonlySet<string>>(new Set());
  const context = useSeating();
  // Kept per flag, not per guest: if the guest says yes and then declines again, the new flag (a
  // new `since`) is shown again.
  const keepKey = (item: AttentionItem) => `${item.guestId}|${item.since}`;
  const shown = items.filter((item) => !kept.has(keepKey(item)));
  if (shown.length === 0) return null;
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2 rounded-md border border-warning-fg bg-warning-subtle p-3">
      <h2 id={headingId} className="text-lg font-semibold text-warning-fg">
        <span aria-hidden="true">⚠ </span>
        {t('seating.attention.heading', { count: shown.length })}
      </h2>
      <ul className="flex flex-col gap-2">
        {shown.map((item) => {
          const name = personName(item.guestName);
          return (
            <li key={item.guestId} className="flex flex-col gap-1">
              <p>
                {t('seating.attention.line', {
                  guest: name,
                  date: formatInstantDate(locale, item.since, wedding.timeZone),
                  table: item.tableName,
                })}
              </p>
              {context.canEdit && (
                <div className="flex flex-wrap gap-2">
                  <Button
                    aria-label={t('seating.attention.unseatLabel', { guest: name })}
                    onPress={() => {
                      context.place(item.guestId, null);
                    }}
                    className={rowButton}
                  >
                    {t('seating.menu.unseat')}
                  </Button>
                  <Button
                    aria-label={t('seating.attention.keepLabel', { guest: name })}
                    onPress={() => {
                      setKept((current) => new Set([...current, keepKey(item)]));
                    }}
                    className={rowButton}
                  >
                    {t('seating.attention.keep')}
                  </Button>
                </div>
              )}
            </li>
          );
        })}
      </ul>
      <p className="text-sm">{t('seating.attention.help')}</p>
    </section>
  );
}

/**
 * The seating screen (`/weddings/:wid/seating`, UX.md §6.10 and §10.5, SEAT-1…SEAT-9): the
 * unseated panel, needs attention, and the tables with their guests. Guests are seated, moved and
 * unseated by drag and drop, or by the chip's menu (keyboard and single pointer, 2.5.7). Placements
 * are optimistic; every rejection is explained inline, announced and the plan refetched. Polls every
 * 10 s, paused while a drag, a menu or a dialog is open; a poll that changed the focused table is
 * announced. Two views (`?view=canvas|list`): the canvas places the tables by position (1024 px and
 * wider, the default there); the list stacks them by name (the only view below 1024 px). VIEWERs (and read-only weddings, and
 * screens under 768 px) see the plan without edit controls.
 */
export function SeatingPage() {
  const { t, locale, direction } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const announce = useAnnounce();
  const personName = usePersonName();
  const onActionError = useActionError(wedding.id);
  const wide = useMediaQuery(EDIT_MIN_WIDTH);
  const canEdit = permissions.canEdit && wide;
  const canvasFits = useMediaQuery(CANVAS_MIN_WIDTH);
  const [search, setSearch] = useSearchParams();
  // Canvas by default at 1024 px and wider; the list view at any width with `?view=list`.
  const view: SeatingView = canvasFits && search.get('view') !== 'list' ? 'canvas' : 'list';
  const { paused: menuOrDragOpen, pause } = usePauseTokens();
  const [inFlight, setInFlight] = useState(0);
  const [dialog, setDialog] = useState<TableDialog>();
  const [rejection, setRejection] = useState<string>();
  const instructionsId = useId();

  const paused = menuOrDragOpen || inFlight > 0 || dialog !== undefined;
  const planKey = getGetSeatingPlanQueryKey(wedding.id);
  const [tracker] = useState(() => new RemoteChangeTracker());
  const plan = useQuery({
    queryKey: planKey,
    queryFn: async ({ signal }) => {
      const next = await getSeatingPlan(wedding.id, { signal });
      // A poll (not a refetch after this page's own change) that changed the focused table was a
      // change by someone else: announce it politely (UX.md §6.10). Compared here, before the cache
      // takes the new plan, so the page's own optimistic updates never count.
      const change = tracker.remoteChange(queryClient.getQueryData<SeatingPlan>(planKey), next);
      if (change !== undefined) {
        announce(
          change.after === undefined
            ? t('seating.table.gone', { table: change.before.name })
            : t('seating.table.updatedElsewhere', { table: change.after.name }),
        );
      }
      return next;
    },
    refetchInterval: paused ? false : SEATING_POLL_MS,
  });
  const attention = useQuery({
    queryKey: getListSeatingAttentionQueryKey(wedding.id),
    queryFn: ({ signal }) => listSeatingAttention(wedding.id, { signal }),
    refetchInterval: paused ? false : SEATING_POLL_MS,
  });

  const trackFocus = useCallback(
    (tableId: string, focused: boolean) => {
      tracker.trackFocus(tableId, focused);
    },
    [tracker],
  );

  /** Refetches the plan and needs attention after this page's own change (not announced as remote). */
  const refetchSeating = useCallback(
    () =>
      tracker.own(() =>
        queryClient.invalidateQueries({
          predicate: (query) => {
            const first = query.queryKey[0];
            return typeof first === 'string' && first.startsWith(`/api/v1/weddings/${wedding.id}/seating`);
          },
        }),
      ),
    [tracker, queryClient, wedding.id],
  );

  /** One placement: optimistic, then assign, move or unassign; returns whether it was accepted. */
  const placeOne = useCallback(
    async (guestId: string, tableId: string | null, quiet = false): Promise<boolean> => {
      const current = queryClient.getQueryData<SeatingPlan>(planKey);
      const guest = current?.guests.find((candidate) => candidate.guestId === guestId);
      if (current === undefined || guest === undefined || guest.tableId === tableId) return true;
      const from = guest.tableId;
      const name = personName(guest);
      const tableName = (id: string) => current.tables.find((table) => table.id === id)?.name;
      await queryClient.cancelQueries({ queryKey: planKey });
      const optimistic = applyPlacement(current, guestId, tableId);
      queryClient.setQueryData(planKey, optimistic);
      setRejection(undefined);
      setInFlight((count) => count + 1);
      try {
        if (tableId === null) await unassignSeat(wedding.id, guestId);
        else if (from === null) await assignSeat(wedding.id, { guestId, tableId });
        else await moveSeat(wedding.id, guestId, { tableId, fromTableId: from });
        if (!quiet) {
          const table = optimistic.tables.find((candidate) => candidate.id === (tableId ?? from));
          if (table !== undefined) {
            announce(
              tableId === null
                ? t('seating.unseatedResult', { guest: name, table: table.name, taken: table.seatsTaken, capacity: table.capacity })
                : t('seating.assigned', { guest: name, table: table.name, taken: table.seatsTaken, capacity: table.capacity }),
            );
          }
        }
        return true;
      } catch (error) {
        // Snap back (UX.md §10.5): the refetch below replaces the optimistic plan.
        queryClient.setQueryData(planKey, current);
        // A move whose guest is no longer seated (404, or 409 `seat-changed`): the seat changed meanwhile.
        const reason = placementRejection(error, name, tableName, from !== null && tableId !== null);
        if (reason !== undefined) setRejection(t(reason.key, reason.values));
        else onActionError(error);
        return false;
      } finally {
        setInFlight((count) => count - 1);
        void refetchSeating();
      }
    },
    [queryClient, planKey, personName, wedding.id, announce, t, onActionError, refetchSeating],
  );

  const place = useCallback(
    (guestId: string, tableId: string | null) => {
      void placeOne(guestId, tableId);
    },
    [placeOne],
  );

  const placeAll = useCallback(
    (guestIds: readonly string[], tableId: string) => {
      void (async () => {
        let seated = 0;
        for (const guestId of guestIds) {
          if (!(await placeOne(guestId, tableId, true))) break;
          seated += 1;
        }
        const table = queryClient.getQueryData<SeatingPlan>(planKey)?.tables.find((candidate) => candidate.id === tableId);
        if (seated > 0 && table !== undefined) {
          announce(t('seating.household.seated', { count: seated, table: table.name, taken: table.seatsTaken, capacity: table.capacity }));
        }
      })();
    },
    [placeOne, queryClient, planKey, announce, t],
  );

  const tables = useMemo(() => sortTables(plan.data?.tables ?? [], locale), [plan.data?.tables, locale]);
  const value = useMemo<SeatingContextValue | undefined>(
    () =>
      plan.data === undefined
        ? undefined
        : { plan: plan.data, tables, canEdit, guestName: personName, place, placeAll, pause, trackFocus },
    [plan.data, tables, canEdit, personName, place, placeAll, pause, trackFocus],
  );

  if (plan.isError && plan.data === undefined) {
    return (
      <Page titleKey="seating.title">
        <ErrorPanel error={plan.error} onRetry={() => void plan.refetch()} />
      </Page>
    );
  }
  if (value === undefined) {
    return (
      <Page titleKey="seating.title">
        <p aria-busy="true" className="text-fg-muted">
          {t('seating.loading')}
        </p>
      </Page>
    );
  }

  const attending = value.plan.guests.filter((guest) => guest.rsvpStatus === 'ATTENDING');
  const seatedAttending = attending.filter((guest) => guest.tableId !== null).length;
  const seatsTaken = tables.reduce((sum, table) => sum + table.seatsTaken, 0);
  const capacity = tables.reduce((sum, table) => sum + table.capacity, 0);
  const seatTakers = value.plan.guests.filter(takesSeat).length;
  const cells = canvasCells(tables);
  const canvasColumns = Math.max(1, ...[...cells.values()].map((cell) => cell?.gridColumnStart ?? 1));

  return (
    <Page titleKey="seating.title">
      <SeatingContext value={value}>
        <div className="flex flex-wrap items-center gap-3">
          <p className="min-w-0 flex-1" aria-live="polite">
            {t('seating.summary', { seated: seatedAttending, attending: attending.length, taken: seatsTaken, capacity })}
          </p>
          {canEdit && tables.length > 0 && (
            <Button
              onPress={() => {
                setDialog({ kind: 'create' });
              }}
              className={secondaryButton}
            >
              {t('seating.table.addButton')}
            </Button>
          )}
        </div>
        {canvasFits && (
          <ToggleButtonGroup
            aria-label={t('seating.view.label')}
            selectionMode="single"
            disallowEmptySelection
            selectedKeys={[view]}
            onSelectionChange={(keys) => {
              const next = [...keys][0];
              setSearch(
                (current) => {
                  const params = new URLSearchParams(current);
                  params.set('view', next === 'list' ? 'list' : 'canvas');
                  return params;
                },
                { replace: true },
              );
            }}
            className="flex gap-1"
          >
            <ToggleButton id="canvas" className={`${rowButton} data-selected:bg-selected data-selected:font-semibold`}>
              {t('seating.view.canvas')}
            </ToggleButton>
            <ToggleButton id="list" className={`${rowButton} data-selected:bg-selected data-selected:font-semibold`}>
              {t('seating.view.list')}
            </ToggleButton>
          </ToggleButtonGroup>
        )}
        {permissions.canEdit && !wide && <p className="rounded-md bg-info-subtle p-3 text-info-fg">{t('seating.viewOnlySmall')}</p>}

        {rejection !== undefined && (
          <div role="alert" className="flex flex-wrap items-center gap-3 rounded-md border border-danger-fg bg-danger-subtle p-3 text-danger-fg">
            <p className="min-w-0 flex-1">{rejection}</p>
            <Button
              onPress={() => {
                setRejection(undefined);
              }}
              className={rowButton}
            >
              {t('dialog.close')}
            </Button>
          </div>
        )}

        <AttentionSection items={attention.data ?? []} />

        <div className="grid gap-4 lg:grid-cols-[minmax(16rem,20rem)_1fr]">
          <UnseatedPanel />
          <div role="group" aria-labelledby={`${instructionsId}-heading`} aria-describedby={instructionsId} className="flex min-w-0 flex-col gap-3">
            <h2 id={`${instructionsId}-heading`} className="text-lg font-semibold">
              {t('seating.tables.heading', { count: tables.length })}
            </h2>
            <p id={instructionsId} className="text-sm text-fg-muted">
              {canEdit ? t('seating.tables.instructions') : t('seating.tables.instructionsReadOnly')}
            </p>
            {tables.length === 0 ? (
              <div className="flex flex-col items-start gap-2 rounded-md border border-dashed border-line-strong p-6">
                <p>{canEdit ? t('seating.empty', { count: seatTakers }) : t('seating.emptyReadOnly')}</p>
                {canEdit && (
                  <Button
                    onPress={() => {
                      setDialog({ kind: 'create' });
                    }}
                    className={primaryButton}
                  >
                    {t('seating.table.addFirst')}
                  </Button>
                )}
              </div>
            ) : view === 'canvas' ? (
              // The canvas keeps the tables' physical positions, not mirrored in RTL (ACCESSIBILITY_AND_I18N
              // §3.3); each card's content still follows the locale. DOM (focus) order stays by name.
              // Focusable, because it scrolls sideways when the room is wider than the screen.
              <div
                role="region"
                aria-label={t('seating.view.canvasLabel')}
                tabIndex={0}
                dir="ltr"
                data-view="canvas"
                className="grid gap-3 overflow-x-auto pb-1"
                style={{ gridTemplateColumns: `repeat(${String(canvasColumns)}, minmax(14rem, 1fr))` }}
              >
                {tables.map((table) => (
                  <div key={table.id} dir={direction} style={cells.get(table.id)} className="min-w-0">
                    <TableCard table={table} openDialog={setDialog} />
                  </div>
                ))}
              </div>
            ) : (
              <div data-view="list" className="flex flex-col gap-3">
                {tables.map((table) => (
                  <TableCard key={table.id} table={table} openDialog={setDialog} list />
                ))}
              </div>
            )}
          </div>
        </div>

        {(dialog?.kind === 'create' || dialog?.kind === 'edit') && (
          <TableFormDialog
            key={dialog.kind === 'edit' ? dialog.table.id : 'new'}
            dialog={dialog}
            tables={tables}
            onClose={() => {
              setDialog(undefined);
            }}
            onSaved={() => void refetchSeating()}
            refetch={async () => {
              await refetchSeating();
              return queryClient.getQueryData<SeatingPlan>(planKey)?.tables ?? [];
            }}
          />
        )}
        {dialog?.kind === 'delete' && (
          <DeleteTableDialog
            table={dialog.table}
            onClose={() => {
              setDialog(undefined);
            }}
            onDeleted={() => void refetchSeating()}
          />
        )}
      </SeatingContext>
    </Page>
  );
}
