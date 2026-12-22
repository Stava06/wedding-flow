import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useId, useMemo, useState } from 'react';
import { Button, ToggleButton, ToggleButtonGroup } from 'react-aria-components';
import { Link, useSearchParams } from 'react-router';
import {
  assignSeat,
  createVenueItem,
  getGetSeatingPlanQueryKey,
  getListSeatingAttentionQueryKey,
  getSeatingPlan,
  listSeatingAttention,
  moveSeat,
  seatHousehold,
  unassignSeat,
  updateTable,
  updateVenueItem,
} from '../../api/generated/endpoints/seating/seating';
import type { AttentionItem, GroupTablesResult, SeatingPlan, SeatingResetResult, SeatingTable, TagRef, VenueItem } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { usePersonName } from '../../api/guests';
import {
  applyHouseholdPlacement,
  applyPlacement,
  downloadSeatingExport,
  familyTableFor,
  fits,
  householdMovers,
  householdRefusal,
  infantsFollowing,
  movesAsHousehold,
  placementRejection,
  SEATING_POLL_MS,
  sortTables,
  takesSeat,
  VENUE_ITEMS_MAX,
  type HouseholdRefusal,
} from '../../api/seating';
import { ghostButton, ghostLink, primaryButton, primaryLink, rowButton, secondaryButton, secondaryLink, segmentedGroup, segmentedItem } from '../../components/buttons';
import { ExportIcon, PlusIcon, TableIcon } from '../../shell/icons';
import { formatInstantDate } from '../../i18n/format';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useActionError } from '../../shell/useActionError';
import { useMediaQuery } from '../../shell/useMediaQuery';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { AiAssistantButton } from './ai/AiAssistantButton';
import { FloorMap, type FloorMapEditing } from './FloorMap';
import { GroupTablesDialog, type GroupRequest } from './GroupTablesDialog';
import {
  compositeCommand,
  createTableCommand,
  deleteTableCommand,
  editTableCommand,
  groupTablesCommand,
  householdCommand,
  isFamilyConflict,
  type Placement,
  moveItemCommand,
  moveTableCommand,
  runReset as runHistoryReset,
  runResetByTag,
  seatCommand,
  type SeatingCommand,
  type StepLabel,
  type StepResult,
  tableState,
} from './history';
import { useSeatingHistory } from './historyStore';
import { HouseholdRefusalNotice, MoveSomeDialog } from './HouseholdMove';
import { HistoryToolbar, ResetAllDialog, ResetByTagDialog, UndoSessionDialog, type ResetDialog } from './HistoryToolbar';
import { DeleteVenueItemDialog, RenumberDialog, VenueItemDialog } from './LayoutDialogs';
import { RelationColoursProvider, RelationLegend, useRelationColoursValue } from './relationColours';
import { SeatingContext, usePauseTokens, useSeating, type DraggedHousehold, type SeatingContextValue } from './seatingContext';
import { TableCard } from './TableCard';
import { DeleteTableDialog, TableFormDialog, type TableDialog } from './TableDialogs';
import { useTableLabels, type TableLabels } from './tableLabels';
import { UnseatedPanel } from './UnseatedPanel';

/** Editing needs 768 px or more; below, seating is view-only (PRD §6, UX.md §6.10). */
const EDIT_MIN_WIDTH = '(min-width: 48rem)';
/** The canvas view needs 1024 px or more; below, the list view is the only one (UX.md §6.10). */
const CANVAS_MIN_WIDTH = '(min-width: 64rem)';

type SeatingView = 'canvas' | 'list' | 'map';

/** The page's dialogs: a table's, a group's (D-96), renumbering (D-98), a venue item's (D-99). */
type PageDialog =
  | TableDialog
  | { kind: 'group'; request: GroupRequest }
  | { kind: 'renumber' }
  | { kind: 'venueEdit'; item: VenueItem }
  | { kind: 'venueDelete'; item: VenueItem }
  | { kind: 'reset'; reset: ResetDialog }
  | { kind: 'moveSome'; refusal: HouseholdRefusal };

/** What another user's change to a table looks like to this page (name, size, shape, guests, version). */
function tableSignature(table: SeatingTable): string {
  const guests = table.assignments.map((assignment) => `${assignment.guestId}:${String(assignment.needsAttention)}`).sort();
  return JSON.stringify([table.version, table.number, table.name, table.capacity, table.shape, table.seatsTaken, guests]);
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


/** Whether a key press belongs to a text field (the browser's own undo stays there). */
/** The node's placement before a floor-map change: the same fields the change sets (D-99, D-108). */
function placementBefore(node: { posX: number; posY: number; rotation: number }, change: Placement): Placement {
  return {
    ...(change.posX === undefined ? {} : { posX: node.posX }),
    ...(change.posY === undefined ? {} : { posY: node.posY }),
    ...(change.rotation === undefined ? {} : { rotation: node.rotation }),
  };
}

function isTextEntry(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  return target.isContentEditable || target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.tagName === 'SELECT';
}


/**
 * Needs attention (UX.md §6.10): seated guests who then declined (D-15, SEAT-7), and infants seated
 * without family (D-111: no attending non-infant member of the household at the table). "Unseat"
 * resolves either flag, and an infant can be moved to a table where its family sits; "Keep for now"
 * only hides the line on this page, because each flag clears by itself (the guest says yes again,
 * or family sits at the table). There is no dismiss (API.md §B9).
 */
function AttentionSection({ items }: { items: AttentionItem[] }) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const personName = usePersonName();
  const labels = useTableLabels();
  const headingId = useId();
  const [kept, setKept] = useState<ReadonlySet<string>>(new Set());
  const context = useSeating();
  // Kept per flag, not per guest: if the guest says yes and then declines again, the new flag (a
  // new `since`) is shown again.
  const keepKey = (item: AttentionItem) => `${item.guestId}|${item.since}`;
  const shown = items.filter((item) => !kept.has(keepKey(item)));
  if (shown.length === 0) return null;
  const infants = shown.some((item) => item.reason === 'INFANT_WITHOUT_FAMILY');
  const declined = shown.some((item) => item.reason !== 'INFANT_WITHOUT_FAMILY');
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2 rounded-md border border-warning-fg bg-warning-subtle p-3">
      <h2 id={headingId} className="text-lg font-semibold text-warning-fg">
        <span aria-hidden="true">⚠ </span>
        {t('seating.attention.heading', { count: shown.length })}
      </h2>
      <ul className="flex flex-col gap-2">
        {shown.map((item) => {
          const name = personName(item.guestName);
          const seatedAt = context.plan.tables.find((table) => table.id === item.tableId);
          const table =
            seatedAt === undefined
              ? labels.label({ number: item.tableNumber, name: item.tableName, nameSource: item.tableNameSource, nameGroups: item.tableNameGroups })
              : labels.label(seatedAt);
          const infant = item.reason === 'INFANT_WITHOUT_FAMILY';
          const guest = context.plan.guests.find((candidate) => candidate.guestId === item.guestId);
          const familyTable = infant ? familyTableFor(context.plan, item.guestId) : undefined;
          return (
            <li key={item.guestId} className="flex flex-col gap-1">
              <p>
                {infant
                  ? t('seating.attention.infantLine', { guest: name, table, household: guest?.householdName ?? '' })
                  : t('seating.attention.line', {
                      guest: name,
                      date: formatInstantDate(locale, item.since, wedding.timeZone),
                      table,
                    })}
              </p>
              {context.canEdit && (
                <div className="flex flex-wrap gap-2">
                  {familyTable !== undefined && (
                    <Button
                      aria-label={t('seating.attention.moveToFamilyLabel', { guest: name, table: labels.label(familyTable) })}
                      onPress={() => {
                        context.place(item.guestId, familyTable.id);
                      }}
                      className={rowButton}
                    >
                      {t('seating.attention.moveToFamily')}
                    </Button>
                  )}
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
      {declined && <p className="text-sm">{t('seating.attention.help')}</p>}
      {infants && <p className="text-sm">{t('seating.attention.infantHelp')}</p>}
    </section>
  );
}

/** "2 tables created (Table 5, Table 6), 12 guests seated. 3 not attending were skipped." (D-96) */
function groupResultText(t: ReturnType<typeof useI18n>['t'], labels: TableLabels, locale: string, result: GroupTablesResult): string {
  const tables = new Intl.ListFormat(locale, { type: 'conjunction' }).format(result.tables.map((table) => labels.label(table)));
  const parts = [t('seating.group.result', { count: result.tables.length, tableList: tables, seated: result.seatedGuestIds.length })];
  if (result.skippedNotAttending > 0) parts.push(t('seating.group.skippedNotAttending', { count: result.skippedNotAttending }));
  if (result.skippedAlreadySeated > 0) parts.push(t('seating.group.skippedSeated', { count: result.skippedAlreadySeated }));
  if (result.skippedInfantsWithoutFamily > 0) parts.push(t('seating.group.skippedInfants', { count: result.skippedInfantsWithoutFamily }));
  return parts.join(' ');
}

/**
 * The seating screen (`/weddings/:wid/seating`, UX.md §6.10 and §10.5, SEAT-1…SEAT-9, SEAT-11…17):
 * the unseated panel, needs attention, and the tables with their guests. Guests are seated, moved and
 * unseated by drag and drop, or by the chip's menu (keyboard and single pointer, 2.5.7). Placements
 * are optimistic; every rejection is explained inline, announced and the plan refetched. Polls every
 * 10 s, paused while a drag, a menu or a dialog is open, or a map move is unsaved; a poll that changed
 * the focused table is announced. Three views (`?view=canvas|list|map`): the canvas shows the table
 * cards in number order, wrapped to the width (1024 px and wider, the default there; D-109); the list stacks them by number
 * (the only view below 1024 px); the floor map (D-99) draws the hall with the venue items, and
 * editors move tables and items there. Tables are labelled by number everywhere (D-98). VIEWERs (and
 * read-only weddings, and screens under 768 px) see the plan without edit controls.
 */
export function SeatingPage() {
  const { t, locale } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const announce = useAnnounce();
  const labels = useTableLabels();
  const personName = usePersonName();
  const onActionError = useActionError(wedding.id);
  const wide = useMediaQuery(EDIT_MIN_WIDTH);
  const canEdit = permissions.canEdit && wide;
  const canvasFits = useMediaQuery(CANVAS_MIN_WIDTH);
  const [search, setSearch] = useSearchParams();
  // Canvas by default at 1024 px and wider; the list view at any width with `?view=list`.
  const requested = search.get('view');
  const view: SeatingView = !canvasFits || requested === 'list' ? 'list' : requested === 'map' ? 'map' : 'canvas';
  const { paused: menuOrDragOpen, pause } = usePauseTokens();
  const [inFlight, setInFlight] = useState(0);
  const [dialog, setDialog] = useState<PageDialog>();
  const [rejection, setRejection] = useState<string>();
  // D-123: a household move refused for want of seats, and the household being dragged.
  const [refusal, setRefusal] = useState<HouseholdRefusal>();
  const [dragging, setDragging] = useState<DraggedHousehold | null>(null);
  const [groupResult, setGroupResult] = useState<string>();
  const [resetPending, setResetPending] = useState(false);
  const [exporting, setExporting] = useState(false);
  const instructionsId = useId();
  // The undo/redo history (D-110): per wedding, shared with the AI assistant page, lost on reload.
  const history = useSeatingHistory(wedding.id);
  const describe = useCallback((label: StepLabel) => t(label.key, label.values), [t]);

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
            ? t('seating.table.gone', { table: labels.label(change.before) })
            : t('seating.table.updatedElsewhere', { table: labels.label(change.after) }),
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
    async (guestId: string, tableId: string | null, quiet = false, collect?: SeatingCommand[]): Promise<boolean> => {
      const current = queryClient.getQueryData<SeatingPlan>(planKey);
      const guest = current?.guests.find((candidate) => candidate.guestId === guestId);
      if (current === undefined || guest === undefined || guest.tableId === tableId) return true;
      const from = guest.tableId;
      const name = personName(guest);
      const tableName = (id: string) => {
        const found = current.tables.find((table) => table.id === id);
        return found === undefined ? undefined : labels.label(found);
      };
      const householdName = (id: string) => current.guests.find((candidate) => candidate.householdId === id)?.householdName;
      // D-111: the household's infants who leave the table with this guest (moved along or unseated).
      const followers = infantsFollowing(current, guestId, from).map((follower) => personName(follower));
      await queryClient.cancelQueries({ queryKey: planKey });
      const optimistic = applyPlacement(current, guestId, tableId);
      queryClient.setQueryData(planKey, optimistic);
      setRejection(undefined);
      setInFlight((count) => count + 1);
      try {
        if (tableId === null) await unassignSeat(wedding.id, guestId);
        else if (from === null) await assignSeat(wedding.id, { guestId, tableId });
        else await moveSeat(wedding.id, guestId, { tableId, fromTableId: from });
        const ref = (id: string | null) => {
          const found = id === null ? undefined : current.tables.find((table) => table.id === id);
          return found === undefined ? null : { id: found.id, label: labels.label(found) };
        };
        // D-111: the server unseated the infants with the guest; recorded first, so the undo seats the guest
        // back before them (a move needs nothing: the server moves them along both ways).
        const unseated = tableId === null ? infantsFollowing(current, guestId, from) : [];
        const own = seatCommand(guestId, name, ref(from), ref(tableId));
        const command =
          unseated.length === 0
            ? own
            : compositeCommand(own.label, [...unseated.map((infant) => seatCommand(infant.guestId, personName(infant), ref(from), null)), own]);
        if (collect === undefined) history.record(command);
        else collect.push(command);
        if (!quiet) {
          const table = optimistic.tables.find((candidate) => candidate.id === (tableId ?? from));
          if (table !== undefined) {
            const values = { guest: name, table: labels.label(table), taken: table.seatsTaken, capacity: table.capacity };
            const along =
              followers.length === 0
                ? ''
                : ` ${t(tableId === null ? 'seating.unseatedAlong' : 'seating.movedAlong', { names: new Intl.ListFormat(locale, { type: 'conjunction' }).format(followers), count: followers.length })}`;
            announce((tableId === null ? t('seating.unseatedResult', values) : t('seating.assigned', values)) + along);
          }
        }
        return true;
      } catch (error) {
        // Snap back (UX.md §10.5): the refetch below replaces the optimistic plan.
        queryClient.setQueryData(planKey, current);
        // A move whose guest is no longer seated (404, or 409 `seat-changed`): the seat changed meanwhile.
        const reason = placementRejection(error, name, tableName, from !== null && tableId !== null, householdName);
        if (reason !== undefined) setRejection(t(reason.key, reason.values));
        else onActionError(error);
        return false;
      } finally {
        setInFlight((count) => count - 1);
        void refetchSeating();
      }
    },
    [queryClient, planKey, personName, labels, wedding.id, announce, t, locale, onActionError, refetchSeating, history],
  );

  const place = useCallback(
    (guestId: string, tableId: string | null) => {
      void placeOne(guestId, tableId);
    },
    [placeOne],
  );

  /**
   * D-123: a household (or the listed members, `only`) to one table with one `seatHousehold` call,
   * all or nothing. Optimistic when the plan says it fits; a 409 `not-enough-seats` shows the
   * refusal at the table with its shortcuts; one history step.
   */
  const placeHousehold = useCallback(
    async (guestId: string, tableId: string, only?: readonly string[]): Promise<boolean> => {
      const current = queryClient.getQueryData<SeatingPlan>(planKey);
      const guest = current?.guests.find((candidate) => candidate.guestId === guestId);
      const table = current?.tables.find((candidate) => candidate.id === tableId);
      if (current === undefined || guest === undefined || table === undefined) return false;
      const movers =
        only === undefined
          ? householdMovers(current, guestId, tableId)
          : current.guests.filter((candidate) => only.includes(candidate.guestId) && candidate.tableId !== tableId);
      if (movers.length === 0) return true;
      const tableName = (id: string) => {
        const found = current.tables.find((candidate) => candidate.id === id);
        return found === undefined ? undefined : labels.label(found);
      };
      await queryClient.cancelQueries({ queryKey: planKey });
      setRejection(undefined);
      setRefusal(undefined);
      if (fits(table, movers)) {
        queryClient.setQueryData(planKey, applyHouseholdPlacement(current, movers.map((mover) => mover.guestId), tableId));
      }
      setInFlight((count) => count + 1);
      try {
        const result = await seatHousehold(wedding.id, guest.householdId, {
          tableId,
          ...(only === undefined ? {} : { guests: movers.map((mover) => ({ guestId: mover.guestId, fromTableId: mover.tableId })) }),
        });
        // A member may come from a table the cached plan doesn't have yet (a partner added it since
        // the last poll): keep its id, so Undo moves them back instead of unseating them.
        const ref = (id: string | null) => {
          if (id === null) return null;
          const found = current.tables.find((candidate) => candidate.id === id);
          return found === undefined ? { id, label: '' } : { id: found.id, label: labels.label(found) };
        };
        const infant = (id: string) => current.guests.find((candidate) => candidate.guestId === id)?.ageGroup === 'INFANT';
        if (result.moved.length > 0) {
          history.record(
            householdCommand(
              guest.householdId,
              guest.householdName,
              { id: table.id, label: labels.label(table) },
              result.moved.map((move) => ({ guestId: move.guestId, infant: infant(move.guestId), from: ref(move.fromTableId) })),
            ),
          );
          const seats = result.moved.filter((move) => current.guests.find((candidate) => candidate.guestId === move.guestId && takesSeat(candidate)) !== undefined && move.fromTableId !== tableId).length;
          announce(t('seatingHousehold.moved', { household: guest.householdName, table: labels.label(table), count: result.moved.length, taken: table.seatsTaken + seats, capacity: table.capacity }));
        }
        return true;
      } catch (error) {
        queryClient.setQueryData(planKey, current);
        const refused = householdRefusal(error, table, guest, only);
        if (refused !== undefined) {
          setRefusal(refused);
        } else {
          const reason = placementRejection(error, personName(guest), tableName, guest.tableId !== null, (id) => current.guests.find((candidate) => candidate.householdId === id)?.householdName);
          if (reason !== undefined) setRejection(t(reason.key, reason.values));
          else onActionError(error);
        }
        return false;
      } finally {
        setInFlight((count) => count - 1);
        void refetchSeating();
      }
    },
    [queryClient, planKey, labels, wedding.id, history, announce, t, personName, onActionError, refetchSeating],
  );

  /** "Seat … at…" on a household card: its unseated attending members, in one request (D-123). */
  const placeAll = useCallback(
    (guestIds: readonly string[], tableId: string) => {
      const [first] = guestIds;
      if (first !== undefined) void placeHousehold(first, tableId, guestIds);
    },
    [placeHousehold],
  );

  /** D-123: a drop or a menu choice: the household, unless `only` or the guest has no attending housemate. */
  const moveGuest = useCallback(
    (guestId: string, tableId: string, only: boolean) => {
      const current = queryClient.getQueryData<SeatingPlan>(planKey);
      const guest = current?.guests.find((candidate) => candidate.guestId === guestId);
      if (current === undefined || guest === undefined) return;
      if (only || !movesAsHousehold(current, guest)) void placeOne(guestId, tableId);
      else void placeHousehold(guestId, tableId);
    },
    [queryClient, planKey, placeOne, placeHousehold],
  );

  /**
   * The refusal's shortcuts (D-123): "Enlarge Table 2 to 5" raises the capacity (the table's
   * versioned update; one history step) and then moves the household; "Move only some…" opens the
   * picker.
   */
  const refusalActions = useMemo(
    () => ({
      dismiss: () => {
        setRefusal(undefined);
      },
      moveSome: () => {
        if (refusal !== undefined) setDialog({ kind: 'moveSome', refusal });
        setRefusal(undefined);
      },
      enlarge: () => {
        if (refusal === undefined) return;
        const current = refusal;
        setRefusal(undefined);
        void (async () => {
          const table = queryClient.getQueryData<SeatingPlan>(planKey)?.tables.find((candidate) => candidate.id === current.tableId);
          if (table === undefined) return;
          setInFlight((count) => count + 1);
          try {
            const saved = await updateTable(wedding.id, table.id, { capacity: current.enlargeTo, version: table.version });
            history.context.versions.set(saved.id, saved.version);
            history.record(editTableCommand({ id: saved.id, label: labels.label(saved) }, tableState(table), tableState(saved)));
            queryClient.setQueryData<SeatingPlan>(planKey, (plan) =>
              plan === undefined ? plan : { ...plan, tables: plan.tables.map((candidate) => (candidate.id === saved.id ? { ...candidate, capacity: saved.capacity, version: saved.version } : candidate)) },
            );
          } catch (error) {
            onActionError(error);
            return;
          } finally {
            setInFlight((count) => count - 1);
          }
          await placeHousehold(current.guestId, current.tableId, current.only);
        })();
      },
    }),
    [refusal, queryClient, planKey, wedding.id, history, labels, onActionError, placeHousehold],
  );

  const openGroup = useCallback((request: GroupRequest) => {
    setDialog({ kind: 'group', request });
  }, []);

  /**
   * Saves a moved or rotated table or venue item on the floor map (D-99, D-108): optimistic, then the versioned
   * PATCH; `stale-version` (someone changed it meanwhile) snaps it back with an explanation. Saves
   * of one node run one after another, and each reads the node's version from the cache when it
   * starts, where the previous save's response has put it, so quick moves never collide with
   * themselves. While later moves of the node are queued, a save's response updates only the
   * version and no refetch runs: the newest optimistic position stays, so the next move builds on
   * it. The last save of the run applies the server's position and refetches.
   */
  const [positionSaves] = useState(() => new Map<string, Promise<void>>());
  const [queuedSaves] = useState(() => new Map<string, number>());
  const savePosition = useCallback(
    (
      key: string,
      patch: (plan: SeatingPlan) => SeatingPlan,
      save: (plan: SeatingPlan) => Promise<(plan: SeatingPlan, keepPosition: boolean) => SeatingPlan>,
      name: string,
    ): Promise<void> => {
      // Optimistic at once (a queued move must already count for the next one), saved in turn.
      const before = queryClient.getQueryData<SeatingPlan>(planKey);
      if (before === undefined) return Promise.resolve();
      void queryClient.cancelQueries({ queryKey: planKey });
      queryClient.setQueryData(planKey, patch(before));
      setRejection(undefined);
      setInFlight((count) => count + 1);
      queuedSaves.set(key, (queuedSaves.get(key) ?? 0) + 1);
      const run = async () => {
        try {
          const current = queryClient.getQueryData<SeatingPlan>(planKey) ?? before;
          const saved = await save(current);
          const latest = queryClient.getQueryData<SeatingPlan>(planKey);
          const moreQueued = (queuedSaves.get(key) ?? 1) > 1;
          if (latest !== undefined) queryClient.setQueryData(planKey, saved(latest, moreQueued));
        } catch (error) {
          // Snap back: the refetch below brings the server's position.
          if (error instanceof ApiProblemError && (error.code === 'STALE_VERSION' || error.code === 'NOT_FOUND')) {
            setRejection(t('seating.map.moveRejected', { item: name }));
          } else {
            onActionError(error);
          }
        } finally {
          const left = (queuedSaves.get(key) ?? 1) - 1;
          if (left > 0) queuedSaves.set(key, left);
          else queuedSaves.delete(key);
          setInFlight((count) => count - 1);
          // Refetch only once no position save is queued for any node: a refetch that reads the
          // database before another node's queued save commits would put that node back on the map
          // and leave its older version in the cache for the next move (PR #78 review).
          if (queuedSaves.size === 0) void refetchSeating();
        }
      };
      const next = (positionSaves.get(key) ?? Promise.resolve()).then(run);
      positionSaves.set(key, next);
      void next.finally(() => {
        if (positionSaves.get(key) === next) positionSaves.delete(key);
      });
      return next;
    },
    [positionSaves, queuedSaves, queryClient, planKey, t, onActionError, refetchSeating],
  );

  /** One "Add venue item" at a time: a double activation must not create two items. */
  const [addingItem, setAddingItem] = useState(false);

  const tables = useMemo(() => sortTables(plan.data?.tables ?? [], locale), [plan.data?.tables, locale]);
  const value = useMemo<SeatingContextValue | undefined>(
    () =>
      plan.data === undefined
        ? undefined
        : {
            plan: plan.data,
            tables,
            canEdit,
            guestName: personName,
            place,
            placeAll,
            moveGuest,
            dragging,
            setDragging,
            refusal,
            refusalActions,
            pause,
            trackFocus,
            openGroup,
          },
    [plan.data, tables, canEdit, personName, place, placeAll, moveGuest, dragging, refusal, refusalActions, pause, trackFocus, openGroup],
  );
  // D-121: relation groups, their colours and the highlight (kept in `?highlight=`).
  const relationColours = useRelationColoursValue(plan.data);
  const mapRelations = useMemo(
    () => (relationColours === null ? undefined : { groups: relationColours.tableGroups, label: relationColours.label, highlight: relationColours.tableHighlight }),
    [relationColours],
  );

  const venueItems = plan.data?.venueItems;
  const editing = useMemo<FloorMapEditing | undefined>(
    () =>
      !canEdit
        ? undefined
        : {
            moveTable: (table, position) =>
              savePosition(
                `table:${table.id}`,
                (current) => ({ ...current, tables: current.tables.map((candidate) => (candidate.id === table.id ? { ...candidate, ...position } : candidate)) }),
                async (current) => {
                  const version = current.tables.find((candidate) => candidate.id === table.id)?.version ?? table.version;
                  const saved = await updateTable(wedding.id, table.id, { version, ...position });
                  history.context.versions.set(saved.id, saved.version);
                  history.record(moveTableCommand({ id: table.id, label: labels.label(table) }, placementBefore(table, position), position));
                  return (latest, keepPosition) => ({
                    ...latest,
                    tables: latest.tables.map((candidate) =>
                      candidate.id !== saved.id
                        ? candidate
                        : keepPosition
                          ? { ...candidate, version: saved.version }
                          : { ...candidate, version: saved.version, posX: saved.posX, posY: saved.posY, rotation: saved.rotation },
                    ),
                  });
                },
                labels.label(table),
              ),
            moveItem: (item, position) =>
              savePosition(
                `item:${item.id}`,
                (current) => ({ ...current, venueItems: current.venueItems.map((candidate) => (candidate.id === item.id ? { ...candidate, ...position } : candidate)) }),
                async (current) => {
                  const version = current.venueItems.find((candidate) => candidate.id === item.id)?.version ?? item.version;
                  const saved = await updateVenueItem(wedding.id, item.id, { version, ...position });
                  history.context.versions.set(saved.id, saved.version);
                  history.record(moveItemCommand(item.id, item.label ?? t(`seating.venue.kind.${item.kind}`), placementBefore(item, position), position));
                  return (latest, keepPosition) => ({
                    ...latest,
                    venueItems: latest.venueItems.map((candidate) =>
                      candidate.id !== saved.id
                        ? candidate
                        : keepPosition
                          ? { ...saved, posX: candidate.posX, posY: candidate.posY, rotation: candidate.rotation }
                          : saved,
                    ),
                  });
                },
                item.label ?? t(`seating.venue.kind.${item.kind}`),
              ),
            addItem: (kind, position) => {
              if (addingItem) return;
              setAddingItem(true);
              createVenueItem(wedding.id, { kind, ...position })
                .then((created) => {
                  announce(t('seating.venue.added', { item: t(`seating.venue.kind.${created.kind}`) }));
                })
                .catch((error: unknown) => {
                  if (error instanceof ApiProblemError && error.problem.errors?.some((item) => item.code === 'LIMIT_REACHED') === true) {
                    setRejection(t('seating.venue.limit', { max: VENUE_ITEMS_MAX }));
                  } else {
                    onActionError(error);
                  }
                })
                .finally(() => {
                  setAddingItem(false);
                  void refetchSeating();
                });
            },
            editItem: (item) => {
              setDialog({ kind: 'venueEdit', item });
            },
            deleteItem: (item) => {
              setDialog({ kind: 'venueDelete', item });
            },
            editTable: (table) => {
              setDialog({ kind: 'edit', table });
            },
            deleteTable: (table) => {
              setDialog({ kind: 'delete', table });
            },
            pause,
            canAddItem: (venueItems?.length ?? 0) < VENUE_ITEMS_MAX,
          },
    [canEdit, savePosition, wedding.id, labels, t, announce, onActionError, refetchSeating, pause, venueItems, addingItem, history],
  );

  /** Back or Forward (D-110): one step of the history, announced; a conflict drops it and reloads. */
  const runStep = useCallback(
    async (direction: 'undo' | 'redo') => {
      if (history.busy) return;
      setRejection(undefined);
      setInFlight((count) => count + 1);
      try {
        const result: StepResult = direction === 'undo' ? await history.undo() : await history.redo();
        if (result.status === 'done') {
          const step = describe(result.command.label);
          const parts = [t(direction === 'undo' ? 'seating.history.undone' : 'seating.history.redone', { step })];
          if (result.outcome.skipped > 0) parts.push(t('seating.history.skipped', { count: result.outcome.skipped }));
          announce(parts.join(' '));
          if (result.outcome.skipped > 0) setGroupResult(parts.join(' '));
        } else if (result.status === 'conflict') {
          const family = isFamilyConflict(result.error);
          const key = direction === 'undo' ? (family ? 'seating.history.infantUndo' : 'seating.history.conflictUndo') : family ? 'seating.history.infantRedo' : 'seating.history.conflictRedo';
          setRejection(t(key, { step: describe(result.command.label) }));
        }
      } catch (error) {
        onActionError(error);
      } finally {
        setInFlight((count) => count - 1);
        void refetchSeating();
      }
    },
    [history, describe, t, announce, onActionError, refetchSeating],
  );

  /** Runs a reset or the session undo from its dialog, then closes it and reports the result. */
  const runReset = useCallback(
    async (work: () => Promise<string | { stopped: string }>) => {
      setResetPending(true);
      setRejection(undefined);
      setInFlight((count) => count + 1);
      try {
        const message = await work();
        if (typeof message === 'string') {
          announce(message);
          setGroupResult(message);
        } else {
          setRejection(message.stopped);
        }
      } catch (error) {
        onActionError(error);
      } finally {
        setResetPending(false);
        setInFlight((count) => count - 1);
        setDialog(undefined);
        void refetchSeating();
      }
    },
    [announce, onActionError, refetchSeating],
  );

  const resetText = useCallback(
    (result: SeatingResetResult) =>
      result.tablesDeleted > 0
        ? t('seating.reset.doneDelete', { count: result.guestsUnseated, tables: result.tablesDeleted })
        : t('seating.reset.done', { count: result.guestsUnseated }),
    [t],
  );

  // Ctrl/Cmd+Z undoes, Ctrl/Cmd+Shift+Z and Ctrl+Y redo (D-110), except in text fields and while a
  // dialog is open (the browser's own undo stays in text fields).
  const dialogOpen = dialog !== undefined;
  useEffect(() => {
    if (!canEdit || dialogOpen) return;
    const onKey = (event: KeyboardEvent) => {
      if (isTextEntry(event.target) || !(event.ctrlKey || event.metaKey) || event.altKey) return;
      const key = event.key.toLowerCase();
      const redo = (key === 'z' && event.shiftKey) || (key === 'y' && event.ctrlKey && !event.shiftKey);
      const undo = key === 'z' && !event.shiftKey;
      if (!undo && !redo) return;
      event.preventDefault();
      void runStep(undo ? 'undo' : 'redo');
    };
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('keydown', onKey);
    };
  }, [canEdit, dialogOpen, runStep]);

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
  // The plan also lists household members who haven't answered (D-100); they don't wait for a seat yet.
  const seatTakers = value.plan.guests.filter((guest) => (guest.rsvpStatus !== 'NO_ANSWER' || guest.tableId !== null) && takesSeat(guest)).length;
  const base = `/weddings/${wedding.id}/seating`;
  const refetchTables = async () => {
    await refetchSeating();
    return queryClient.getQueryData<SeatingPlan>(planKey)?.tables ?? [];
  };

  // SEAT-10: the caterer's CSV (EDITOR+, D-42: it carries dietary notes), at any width.
  const exportCsv = async () => {
    setExporting(true);
    try {
      await downloadSeatingExport(wedding.id, wedding.timeZone);
      announce(t('seating.export.done'));
    } catch (error) {
      onActionError(error);
    } finally {
      setExporting(false);
    }
  };

  return (
    <Page
      titleKey="seating.title"
      description={
        <span aria-live="polite" data-numeric>
          {t('seating.summary', { seated: seatedAttending, attending: attending.length, taken: seatsTaken, capacity })}
        </span>
      }
      actions={
        <>
          {canEdit && tables.length > 0 && (
            <Button
              onPress={() => {
                setDialog({ kind: 'create' });
              }}
              className={`${primaryButton} max-sm:w-full`}
            >
              <PlusIcon />
              {t('seating.table.addButton')}
            </Button>
          )}
          <AiAssistantButton />
          {canEdit && (
            <Link to={`${base}/setup`} className={secondaryLink}>
              {t('seating.setup.link')}
            </Link>
          )}
          {tables.length > 0 && (
            <Link to={`${base}/print`} className={ghostLink}>
              {t('seating.print.link')}
            </Link>
          )}
          {permissions.canExport && tables.length > 0 && (
            <Button onPress={() => void exportCsv()} isPending={exporting} className={ghostButton}>
              <ExportIcon />
              {exporting ? t('seating.export.preparing') : t('seating.export.button')}
            </Button>
          )}
          {canEdit && tables.length > 1 && (
            <Button
              onPress={() => {
                setDialog({ kind: 'renumber' });
              }}
              className={ghostButton}
            >
              {t('seating.renumber.button')}
            </Button>
          )}
        </>
      }
    >
      <SeatingContext value={value}>
        <RelationColoursProvider value={relationColours}>
        {/* The views and, for editors, undo/redo and resets (D-110), which act on every view. */}
        <div className="flex flex-wrap items-center justify-between gap-3">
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
                    params.set('view', next === 'list' ? 'list' : next === 'map' ? 'map' : 'canvas');
                    return params;
                  },
                  { replace: true },
                );
              }}
              className={segmentedGroup}
            >
              <ToggleButton id="canvas" className={segmentedItem}>
                {t('seating.view.canvas')}
              </ToggleButton>
              <ToggleButton id="list" className={segmentedItem}>
                {t('seating.view.list')}
              </ToggleButton>
              <ToggleButton id="map" className={segmentedItem}>
                {t('seating.view.map')}
              </ToggleButton>
            </ToggleButtonGroup>
          )}
          {canEdit && (
            <HistoryToolbar
              history={history}
              describe={describe}
              onUndo={() => void runStep('undo')}
              onRedo={() => void runStep('redo')}
              onReset={(reset) => {
                setDialog({ kind: 'reset', reset });
              }}
            />
          )}
        </div>
        <RelationLegend />
        {permissions.canEdit && !wide && <p className="rounded-md bg-info-subtle px-4 py-3 text-sm text-info-fg">{t('seating.viewOnlySmall')}</p>}

        {/* D-123: on the floor map there are no table cards, so the refusal shows here. */}
        {refusal !== undefined && view === 'map' && <HouseholdRefusalNotice refusal={refusal} />}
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
        {groupResult !== undefined && (
          <div role="status" className="flex flex-wrap items-center gap-3 rounded-md border border-success-fg bg-success-subtle p-3 text-success-fg">
            <p className="min-w-0 flex-1">{groupResult}</p>
            <Button
              onPress={() => {
                setGroupResult(undefined);
              }}
              className={rowButton}
            >
              {t('dialog.close')}
            </Button>
          </div>
        )}

        <AttentionSection items={attention.data ?? []} />

        {view === 'map' ? (
          <div className="flex flex-col gap-3">
            <h2 className="text-lg font-semibold">
              {t('seating.map.heading', { count: tables.length })}
            </h2>
            <FloorMap tables={tables} venueItems={value.plan.venueItems} editing={editing} label={t('seating.map.label')} relations={mapRelations} />
          </div>
        ) : (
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
                <div className="flex flex-col items-center gap-3 rounded-lg border border-dashed border-line px-6 py-10 text-center">
                  <span aria-hidden="true" className="inline-flex size-12 items-center justify-center rounded-full bg-selected text-fg-accent">
                    <TableIcon />
                  </span>
                  <p className="max-w-measure text-pretty">{canEdit ? t('seating.empty', { count: seatTakers }) : t('seating.emptyReadOnly')}</p>
                  {canEdit && (
                    <div className="flex flex-wrap justify-center gap-2">
                      <Link to={`${base}/setup`} className={primaryLink}>
                        {t('seating.setup.emptyAction')}
                      </Link>
                      <Button
                        onPress={() => {
                          setDialog({ kind: 'create' });
                        }}
                        className={secondaryButton}
                      >
                        {t('seating.table.addFirst')}
                      </Button>
                    </div>
                  )}
                </div>
              ) : view === 'canvas' ? (
                // The canvas is a board of table cards in number order that wraps to the width (D-109); the
                // physical layout lives on the floor map (D-99). It follows the reading direction like the list.
                <div
                  role="region"
                  aria-label={t('seating.view.canvasLabel')}
                  data-view="canvas"
                  className="grid grid-cols-[repeat(auto-fill,minmax(15rem,1fr))] items-start gap-3"
                >
                  {tables.map((table) => (
                    <div key={table.id} className="min-w-0">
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
        )}

        {(dialog?.kind === 'create' || dialog?.kind === 'edit') && (
          <TableFormDialog
            key={dialog.kind === 'edit' ? dialog.table.id : 'new'}
            dialog={dialog}
            tables={tables}
            defaultCapacity={value.plan.defaultTableCapacity}
            onClose={() => {
              setDialog(undefined);
            }}
            onSaved={(change) => {
              if (change.kind === 'created') {
                history.context.versions.set(change.table.id, change.table.version);
                history.record(createTableCommand(change.table, labels.label(change.table)));
              } else {
                history.context.versions.set(change.after.id, change.after.version);
                history.record(editTableCommand({ id: change.after.id, label: labels.label(change.after) }, tableState(change.before), tableState(change.after)));
              }
              void refetchSeating();
            }}
            refetch={refetchTables}
          />
        )}
        {dialog?.kind === 'delete' && (
          <DeleteTableDialog
            table={dialog.table}
            onClose={() => {
              setDialog(undefined);
            }}
            onDeleted={(deleted) => {
              if (deleted) {
                // The latest copy of the table, so the undo seats the guests it had when it went.
                const latest = queryClient.getQueryData<SeatingPlan>(planKey)?.tables.find((table) => table.id === dialog.table.id) ?? dialog.table;
                history.record(deleteTableCommand(latest, labels.label(latest)));
              }
              void refetchSeating();
            }}
          />
        )}
        {dialog?.kind === 'group' && (
          <GroupTablesDialog
            request={dialog.request}
            plan={value.plan}
            onClose={() => {
              setDialog(undefined);
            }}
            onDone={(result) => {
              const request = dialog.request;
              const group = request.kind === 'tag' ? request.tag.name : new Intl.ListFormat(locale, { type: 'conjunction' }).format(request.households.map((household) => household.name));
              for (const table of result.tables) history.context.versions.set(table.id, table.version);
              history.record(groupTablesCommand(result, group, request.kind === 'tag' ? request.tag.id : null));
              setGroupResult(groupResultText(t, labels, locale, result));
            }}
            refetch={async () => {
              await refetchSeating();
            }}
          />
        )}
        {dialog?.kind === 'renumber' && (
          <RenumberDialog
            count={tables.length}
            onClose={() => {
              setDialog(undefined);
            }}
            onDone={(result) => {
              // Renumbering bumps versions; the history's next table step must send the new ones.
              for (const table of result?.tables ?? []) history.context.versions.set(table.id, table.version);
              void refetchSeating();
            }}
          />
        )}
        {dialog?.kind === 'venueEdit' && (
          <VenueItemDialog
            item={dialog.item}
            onClose={() => {
              setDialog(undefined);
            }}
            onSaved={(item) => {
              history.context.versions.set(item.id, item.version);
              void refetchSeating();
            }}
            refetch={async () => {
              await refetchSeating();
              return queryClient.getQueryData<SeatingPlan>(planKey)?.venueItems ?? [];
            }}
          />
        )}
        {dialog?.kind === 'reset' && dialog.reset === 'all' && (
          <ResetAllDialog
            plan={value.plan}
            pending={resetPending}
            onClose={() => {
              setDialog(undefined);
            }}
            onConfirm={(deleteTables) => {
              void runReset(async () => resetText(await runHistoryReset(history, deleteTables)));
            }}
          />
        )}
        {dialog?.kind === 'reset' && dialog.reset === 'tag' && (
          <ResetByTagDialog
            plan={value.plan}
            pending={resetPending}
            onClose={() => {
              setDialog(undefined);
            }}
            onConfirm={(tag: TagRef) => {
              void runReset(async () => {
                const result = await runResetByTag(history, tag.id, tag.name);
                return t('seating.reset.tagDone', { count: result.guestsUnseated, tag: tag.name });
              });
            }}
          />
        )}
        {dialog?.kind === 'reset' && dialog.reset === 'session' && (
          <UndoSessionDialog
            count={history.undoCount}
            pending={resetPending}
            onClose={() => {
              setDialog(undefined);
            }}
            onConfirm={() => {
              void runReset(async () => {
                const result = await history.undoAll();
                const skipped = result.skipped > 0 ? ` ${t('seating.history.skipped', { count: result.skipped })}` : '';
                if (result.conflict !== undefined) {
                  const key = isFamilyConflict(result.error) ? 'seating.reset.sessionStoppedFamily' : 'seating.reset.sessionStopped';
                  return { stopped: t(key, { count: result.undone, step: describe(result.conflict.label) }) + skipped };
                }
                return t('seating.reset.sessionDone', { count: result.undone }) + skipped;
              });
            }}
          />
        )}
        {dialog?.kind === 'moveSome' && (
          <MoveSomeDialog
            refusal={dialog.refusal}
            onClose={() => {
              setDialog(undefined);
            }}
            onMove={(guestIds) => {
              const [first] = guestIds;
              if (first !== undefined) void placeHousehold(first, dialog.refusal.tableId, guestIds);
            }}
          />
        )}
        {dialog?.kind === 'venueDelete' && (
          <DeleteVenueItemDialog
            item={dialog.item}
            onClose={() => {
              setDialog(undefined);
            }}
            onDeleted={() => void refetchSeating()}
          />
        )}
        </RelationColoursProvider>
      </SeatingContext>
    </Page>
  );
}
