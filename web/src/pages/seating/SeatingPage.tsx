import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useId, useMemo, useState } from 'react';
import { Button } from 'react-aria-components';
import {
  assignSeat,
  getGetSeatingPlanQueryKey,
  getListSeatingAttentionQueryKey,
  getSeatingPlan,
  listSeatingAttention,
  moveSeat,
  unassignSeat,
} from '../../api/generated/endpoints/seating/seating';
import type { AttentionItem, SeatingPlan } from '../../api/generated/model';
import { usePersonName } from '../../api/guests';
import { applyPlacement, placementRejection, SEATING_POLL_MS, sortTables, takesSeat } from '../../api/seating';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { formatInstantDate } from '../../i18n/format';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { SeatingContext, useSeating, type SeatingContextValue } from './seatingContext';
import { TableCard } from './TableCard';
import { DeleteTableDialog, TableFormDialog, type TableDialog } from './TableDialogs';
import { UnseatedPanel } from './UnseatedPanel';

/** Editing needs 768 px or more; below, seating is view-only (PRD §6, UX.md §6.10). */
const EDIT_MIN_WIDTH = '(min-width: 48rem)';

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
  const shown = items.filter((item) => !kept.has(item.guestId));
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
                      setKept((current) => new Set([...current, item.guestId]));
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
 * 10 s, paused while a drag, a menu or a dialog is open. VIEWERs (and read-only weddings, and
 * screens under 768 px) see the plan without edit controls.
 */
export function SeatingPage() {
  const { t, locale } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const announce = useAnnounce();
  const personName = usePersonName();
  const onActionError = useActionError(wedding.id);
  const wide = useMediaQuery(EDIT_MIN_WIDTH);
  const canEdit = permissions.canEdit && wide;
  const [busy, setBusyState] = useState<ReadonlySet<string>>(new Set());
  const [inFlight, setInFlight] = useState(0);
  const [dialog, setDialog] = useState<TableDialog>();
  const [rejection, setRejection] = useState<string>();
  const instructionsId = useId();

  const paused = busy.size > 0 || inFlight > 0 || dialog !== undefined;
  const planKey = getGetSeatingPlanQueryKey(wedding.id);
  const plan = useQuery({
    queryKey: planKey,
    queryFn: ({ signal }) => getSeatingPlan(wedding.id, { signal }),
    refetchInterval: paused ? false : SEATING_POLL_MS,
  });
  const attention = useQuery({
    queryKey: getListSeatingAttentionQueryKey(wedding.id),
    queryFn: ({ signal }) => listSeatingAttention(wedding.id, { signal }),
    refetchInterval: paused ? false : SEATING_POLL_MS,
  });

  const setBusy = useCallback((reason: string, on: boolean) => {
    setBusyState((current) => {
      if (current.has(reason) === on) return current;
      const next = new Set(current);
      if (on) next.add(reason);
      else next.delete(reason);
      return next;
    });
  }, []);

  const refetchSeating = useCallback(
    () =>
      queryClient.invalidateQueries({
        predicate: (query) => {
          const first = query.queryKey[0];
          return typeof first === 'string' && first.startsWith(`/api/v1/weddings/${wedding.id}/seating`);
        },
      }),
    [queryClient, wedding.id],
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
        : { plan: plan.data, tables, canEdit, guestName: personName, place, placeAll, setBusy },
    [plan.data, tables, canEdit, personName, place, placeAll, setBusy],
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
          <div role="group" aria-labelledby={`${instructionsId}-heading`} aria-describedby={instructionsId} className="flex flex-col gap-3">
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
            ) : (
              <div className="grid grid-cols-[repeat(auto-fill,minmax(14rem,1fr))] gap-3">
                {tables.map((table) => (
                  <TableCard key={table.id} table={table} openDialog={setDialog} />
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
