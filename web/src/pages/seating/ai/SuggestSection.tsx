import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useId, useRef, useState } from 'react';
import { Button, Label, ProgressBar, RadioButton, RadioField, RadioGroup, Text } from 'react-aria-components';
import { Link, useSearchParams } from 'react-router';
import {
  applySeatingSuggestion,
  createSeatingSuggestion,
  discardSeatingSuggestion,
  getGetSeatingSuggestionQueryKey,
  getListSeatingSuggestionsQueryKey,
  getSeatingSuggestion,
  listSeatingSuggestions,
} from '../../../api/generated/endpoints/seating/seating';
import type {
  AppliedSeatingSuggestion,
  SeatingPlan,
  SeatingSuggestion,
  SeatingSuggestionSummary,
  SeatingSuggestionUnplacedReason,
  SeatingTable,
} from '../../../api/generated/model';
import { ApiProblemError } from '../../../api/http/problem';
import { usePersonName } from '../../../api/guests';
import { draftPreview, failureKey, isActive, pollInterval, SLOW_RUN_AFTER_MS, SUGGESTION_MODES, SUGGESTIONS_PER_DAY, type DraftTable, type SuggestionMode } from '../../../api/seatingAi';
import { linkClass, primaryButton, rowButton, secondaryButton, secondaryLink } from '../../../components/buttons';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import { formatInstantDateTime } from '../../../i18n/format';
import { useI18n } from '../../../i18n/I18nProvider';
import { useAnnounce } from '../../../shell/LiveRegions';
import { useActionError } from '../../../shell/useActionError';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { FloorMap } from '../FloorMap';
import { useTableLabels } from '../tableLabels';

type Translate = ReturnType<typeof useI18n>['t'];

/** The floor map of the draft needs 1024 px or more, like the seating page's (UX.md §6.10). */
const MAP_MIN_WIDTH = '(min-width: 64rem)';
const REASONS: readonly SeatingSuggestionUnplacedReason[] = ['NO_ROOM', 'RULE_CONFLICT', 'NOT_PLACEABLE', 'TABLE_GONE'];

/** What the page shows next to a draft that could not be applied or was applied. */
type Outcome = { kind: 'applied'; result: AppliedSeatingSuggestion } | { kind: 'outdated' } | { kind: 'gone' };

function useNow(active: boolean): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!active) return;
    const timer = setInterval(() => {
      setNow(Date.now());
    }, 1000);
    return () => {
      clearInterval(timer);
    };
  }, [active]);
  return now;
}

function elapsedText(ms: number): string {
  const seconds = Math.max(0, Math.floor(ms / 1000));
  return `${String(Math.floor(seconds / 60))}:${String(seconds % 60).padStart(2, '0')}`;
}

/**
 * "Suggest" (UX.md §6.10a): the mode, the running job (polled), the failure, the draft's preview
 * with Apply and Discard, the apply result, and the latest runs. The suggestion being shown is in
 * the URL (`?suggestion=<id>`), so a reload keeps the preview.
 */
export function SuggestSection({
  available,
  plan,
  tables,
  canEdit,
  refetchSeating,
}: {
  available: boolean;
  plan: SeatingPlan;
  tables: readonly SeatingTable[];
  canEdit: boolean;
  refetchSeating: () => Promise<unknown>;
}) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const queryClient = useQueryClient();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const headingId = useId();
  const [search, setSearch] = useSearchParams();
  const suggestionId = search.get('suggestion');
  const [mode, setMode] = useState<SuggestionMode>(plan.guests.some((guest) => guest.tableId !== null) ? 'FILL_EMPTY' : 'START_OVER');
  const [startError, setStartError] = useState<string>();
  const [starting, setStarting] = useState(false);
  const [outcome, setOutcome] = useState<Outcome>();

  const history = useQuery({
    queryKey: getListSeatingSuggestionsQueryKey(wedding.id),
    queryFn: ({ signal }) => listSeatingSuggestions(wedding.id, { signal }),
  });
  const suggestion = useQuery({
    queryKey: getGetSeatingSuggestionQueryKey(wedding.id, suggestionId ?? ''),
    queryFn: ({ signal }) => getSeatingSuggestion(wedding.id, suggestionId ?? '', { signal }),
    enabled: suggestionId !== null,
    retry: (count, error) => !(error instanceof ApiProblemError && error.status === 404) && count < 2,
    refetchInterval: (query) => {
      const data = query.state.data;
      return data !== undefined && isActive(data.status) ? pollInterval(Date.now() - Date.parse(data.createdAt)) : false;
    },
  });
  const current = suggestionId === null ? undefined : suggestion.data;

  const show = (id: string | null) => {
    setOutcome(undefined);
    setSearch(
      (params) => {
        const next = new URLSearchParams(params);
        if (id === null) next.delete('suggestion');
        else next.set('suggestion', id);
        return next;
      },
      { replace: true },
    );
  };

  // A suggestion deleted elsewhere (discarded, or cleaned up after 30 days).
  const gone = suggestionId !== null && suggestion.error instanceof ApiProblemError && suggestion.error.status === 404;

  // Announce the run's end once (UX.md §6.10a: the progress region is polite).
  const lastStatus = useRef<string | undefined>(undefined);
  useEffect(() => {
    const status = current?.status;
    if (status !== undefined && lastStatus.current !== undefined && isActive(lastStatus.current as SeatingSuggestion['status']) && !isActive(status)) {
      if (status === 'READY') announce(t('seatingAi.progress.ready'));
      else if (status === 'FAILED') announce(t(failureKey(current?.errorCode ?? null)), 'assertive');
      void history.refetch();
    }
    lastStatus.current = status;
  }, [current?.status, current?.errorCode, announce, t, history]);

  const start = (chosen: SuggestionMode) => {
    setStartError(undefined);
    setOutcome(undefined);
    setStarting(true);
    createSeatingSuggestion(wedding.id, { mode: chosen })
      .then((created) => {
        queryClient.setQueryData(getGetSeatingSuggestionQueryKey(wedding.id, created.id), created);
        show(created.id);
        announce(t('seatingAi.progress.started'));
        void history.refetch();
      })
      .catch((error: unknown) => {
        if (!(error instanceof ApiProblemError)) {
          onActionError(error);
          return;
        }
        if (error.code === 'SUGGESTION_IN_PROGRESS') {
          const running = error.problem.extensions.suggestionId;
          if (typeof running === 'string') show(running);
          setStartError(t('seatingAi.start.inProgress'));
        } else if (error.code === 'RATE_LIMITED') {
          setStartError(
            error.retryAfterSeconds === undefined
              ? t('seatingAi.start.limit', { max: SUGGESTIONS_PER_DAY })
              : t('seatingAi.start.limitFor', { max: SUGGESTIONS_PER_DAY, minutes: Math.max(1, Math.ceil(error.retryAfterSeconds / 60)) }),
          );
        } else if (error.code === 'AI_SUGGESTIONS_UNAVAILABLE') {
          setStartError(t('seatingAi.off'));
          void refetchSeating();
        } else {
          onActionError(error);
        }
      })
      .finally(() => {
        setStarting(false);
      });
  };

  const discard = (target: SeatingSuggestion, message: string) => {
    discardSeatingSuggestion(wedding.id, target.id)
      .then(() => {
        queryClient.removeQueries({ queryKey: getGetSeatingSuggestionQueryKey(wedding.id, target.id) });
        show(null);
        announce(message);
        void history.refetch();
      })
      .catch(onActionError);
  };

  const showChooser = canEdit && available && (current === undefined || !isActive(current.status));
  return (
    <section aria-labelledby={headingId} className="flex min-w-0 flex-col gap-4">
      <h2 id={headingId} className="text-xl font-semibold">
        {t('seatingAi.suggest.heading')}
      </h2>
      {!available && <p className="rounded-md bg-info-subtle p-3 text-info-fg">{t('seatingAi.offPage')}</p>}
      {gone && (
        <p role="alert" className="rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
          {t('seatingAi.gone')}
        </p>
      )}

      {current !== undefined && isActive(current.status) && (
        <Progress suggestion={current} canEdit={canEdit} onCancel={() => {
          discard(current, t('seatingAi.progress.cancelled'));
        }} />
      )}
      {current?.status === 'FAILED' && <Failed suggestion={current} canEdit={canEdit && available} onRetry={() => {
        start(current.mode);
      }} />}
      {current?.status === 'READY' && (
        <Draft
          key={current.id}
          suggestion={current}
          plan={plan}
          tables={tables}
          canEdit={canEdit}
          outdated={outcome?.kind === 'outdated'}
          onApplied={(result) => {
            setOutcome({ kind: 'applied', result });
            void refetchSeating();
            void history.refetch();
          }}
          onOutdated={() => {
            setOutcome({ kind: 'outdated' });
            void suggestion.refetch();
          }}
          onGone={() => {
            setOutcome({ kind: 'gone' });
            void suggestion.refetch();
            void history.refetch();
          }}
          onDiscard={() => {
            discard(current, t('seatingAi.draft.discarded'));
          }}
          onSuggestAgain={() => {
            start(current.mode);
          }}
        />
      )}
      {outcome?.kind === 'gone' && (
        <p role="alert" className="rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
          {t('seatingAi.apply.notReady')}
        </p>
      )}
      {outcome?.kind === 'applied' && <AppliedResult result={outcome.result} plan={plan} />}
      {outcome === undefined && current?.status === 'APPLIED' && current.appliedAt !== null && (
        <p className="rounded-md bg-success-subtle p-3">
          {t('seatingAi.apply.appliedAt', { time: formatInstantDateTime(locale, current.appliedAt, wedding.timeZone) })}{' '}
          <Link to={`/weddings/${wedding.id}/seating`} className={linkClass}>
            {t('seatingAi.apply.open')}
          </Link>
        </p>
      )}

      {showChooser && (
        <ModeChooser
          mode={mode}
          onMode={setMode}
          starting={starting}
          error={startError}
          again={current !== undefined}
          onStart={() => {
            start(mode);
          }}
        />
      )}
      {!showChooser && startError !== undefined && (
        <p role="alert" className="text-danger-fg">
          {startError}
        </p>
      )}

      <History items={history.data?.items ?? []} currentId={suggestionId} onOpen={show} />
    </section>
  );
}

function ModeChooser({
  mode,
  onMode,
  starting,
  error,
  again,
  onStart,
}: {
  mode: SuggestionMode;
  onMode: (mode: SuggestionMode) => void;
  starting: boolean;
  error: string | undefined;
  again: boolean;
  onStart: () => void;
}) {
  const { t } = useI18n();
  return (
    <div className="flex flex-col gap-3">
      <RadioGroup
        value={mode}
        onChange={(value) => {
          onMode(value === 'START_OVER' ? 'START_OVER' : 'FILL_EMPTY');
        }}
        className="flex flex-col gap-2"
      >
        <Label className="font-medium">{t('seatingAi.mode.label')}</Label>
        {SUGGESTION_MODES.map((value) => (
          <RadioField
            key={value}
            value={value}
            className="flex flex-col gap-1 rounded-md border border-line-strong p-3 has-checked:border-accent has-checked:bg-selected"
          >
            <RadioButton className="group flex cursor-default items-center gap-3 font-semibold">
              <span
                aria-hidden="true"
                className="inline-flex size-4 shrink-0 items-center justify-center rounded-full border border-line-strong bg-canvas group-data-selected:border-accent"
              >
                <span className="hidden size-2 rounded-full bg-accent group-data-selected:inline-block" />
              </span>
              {t(`seatingAi.mode.${value}`)}
            </RadioButton>
            <Text slot="description" className="ps-7 text-sm text-fg-muted">
              {t(`seatingAi.mode.${value}.help`)}
            </Text>
          </RadioField>
        ))}
      </RadioGroup>
      {error !== undefined && (
        <p role="alert" className="text-danger-fg">
          {error}
        </p>
      )}
      <div className="flex flex-wrap items-center gap-3">
        <Button isPending={starting} onPress={onStart} className={primaryButton}>
          {starting ? t('form.working') : again ? t('seatingAi.start.again') : t('seatingAi.start.button')}
        </Button>
        <span className="text-sm text-fg-muted">{t('seatingAi.start.limitHint', { max: SUGGESTIONS_PER_DAY })}</span>
      </div>
    </div>
  );
}

function Progress({ suggestion, canEdit, onCancel }: { suggestion: SeatingSuggestion; canEdit: boolean; onCancel: () => void }) {
  const { t } = useI18n();
  const now = useNow(true);
  const elapsed = now - Date.parse(suggestion.createdAt);
  const label = suggestion.status === 'PENDING' ? t('seatingAi.progress.pending') : t('seatingAi.progress.running');
  return (
    <div className="flex flex-col gap-3 rounded-md border border-line-strong p-4">
      <ProgressBar isIndeterminate aria-label={t('seatingAi.progress.label')} className="flex flex-col gap-2">
        <div className="h-2 w-full overflow-hidden rounded-full bg-sunken">
          <div className="h-full w-1/3 animate-pulse rounded-full bg-accent" />
        </div>
      </ProgressBar>
      <p aria-live="polite" className="font-medium">
        {label}
        {elapsed >= SLOW_RUN_AFTER_MS && <span className="block text-sm font-normal">{t('seatingAi.progress.slow')}</span>}
      </p>
      <p className="text-sm text-fg-muted">
        {t('seatingAi.progress.elapsed')} <span dir="ltr">{elapsedText(elapsed)}</span>
      </p>
      {canEdit && (
        <Button onPress={onCancel} className={`${secondaryButton} self-start`}>
          {t('seatingAi.progress.cancel')}
        </Button>
      )}
    </div>
  );
}

function Failed({ suggestion, canEdit, onRetry }: { suggestion: SeatingSuggestion; canEdit: boolean; onRetry: () => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  return (
    <div className="flex flex-col gap-3 rounded-md border border-danger-fg bg-danger-subtle p-4 text-danger-fg">
      <p className="font-semibold">{t('seatingAi.failed.heading')}</p>
      <p>{t(failureKey(suggestion.errorCode))}</p>
      <div className="flex flex-wrap gap-2">
        {suggestion.errorCode === 'NO_TABLES' && (
          <Link to={`/weddings/${wedding.id}/seating/setup`} className={secondaryLink}>
            {t('seating.setup.link')}
          </Link>
        )}
        {canEdit && suggestion.errorCode !== 'NO_TABLES' && suggestion.errorCode !== 'NOTHING_TO_SEAT' && (
          <Button onPress={onRetry} className={secondaryButton}>
            {t('seatingAi.failed.retry')}
          </Button>
        )}
      </div>
    </div>
  );
}

function reasonText(t: Translate, reason: SeatingSuggestionUnplacedReason): string {
  return t(`seatingAi.reason.${reason}`);
}

/** The ready draft (UX.md §6.10a "Preview"): what changes, who is left out and why, then Apply or Discard. */
function Draft({
  suggestion,
  plan,
  tables,
  canEdit,
  outdated,
  onApplied,
  onOutdated,
  onGone,
  onDiscard,
  onSuggestAgain,
}: {
  suggestion: SeatingSuggestion;
  plan: SeatingPlan;
  tables: readonly SeatingTable[];
  canEdit: boolean;
  outdated: boolean;
  onApplied: (result: AppliedSeatingSuggestion) => void;
  onOutdated: () => void;
  onGone: () => void;
  onDiscard: () => void;
  onSuggestAgain: () => void;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const announce = useAnnounce();
  const personName = usePersonName();
  const onActionError = useActionError(wedding.id);
  const headingId = useId();
  const [confirming, setConfirming] = useState(false);
  const [applying, setApplying] = useState(false);
  const showMap = typeof window.matchMedia === 'function' ? window.matchMedia(MAP_MIN_WIDTH).matches : false;
  const preview = draftPreview(plan, tables, suggestion);
  const guestName = (guestId: string) => {
    const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
    return guest === undefined ? t('seatingAi.guestUnknown') : personName(guest);
  };
  const startOver = suggestion.mode === 'START_OVER';
  const blocked = startOver && (suggestion.planChanged || outdated);
  // START_OVER replaces every seat except the ones that need attention or aren't attending (§B9a).
  const replaced = plan.guests.filter(
    (guest) => guest.tableId !== null && guest.rsvpStatus === 'ATTENDING' && !plan.tables.some((table) => table.assignments.some((a) => a.guestId === guest.guestId && a.needsAttention)),
  ).length;

  const apply = () => {
    setApplying(true);
    applySeatingSuggestion(wedding.id, suggestion.id)
      .then((result) => {
        setConfirming(false);
        announce(appliedText(t, result));
        onApplied(result);
      })
      .catch((error: unknown) => {
        setConfirming(false);
        if (error instanceof ApiProblemError && error.code === 'SUGGESTION_OUTDATED') {
          announce(t('seatingAi.draft.changedStartOver'), 'assertive');
          onOutdated();
        } else if (error instanceof ApiProblemError && error.code === 'SUGGESTION_NOT_READY') {
          announce(t('seatingAi.apply.notReady'), 'assertive');
          onGone();
        } else {
          onActionError(error);
        }
      })
      .finally(() => {
        setApplying(false);
      });
  };

  const unplacedBy = REASONS.map((reason) => ({ reason, items: suggestion.unplaced.filter((item) => item.reason === reason) })).filter((group) => group.items.length > 0);
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-4 rounded-md border border-line-strong p-4">
      <h3 id={headingId} className="text-lg font-semibold">
        {t('seatingAi.draft.heading', { mode: t(`seatingAi.mode.${suggestion.mode}`) })}
      </h3>
      {(suggestion.planChanged || outdated) && (
        <div role="alert" className="flex flex-col gap-2 rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
          <p>{startOver ? t('seatingAi.draft.changedStartOver') : t('seatingAi.draft.changedFill')}</p>
          {startOver && canEdit && (
            <Button onPress={onSuggestAgain} className={`${secondaryButton} self-start`}>
              {t('seatingAi.start.again')}
            </Button>
          )}
        </div>
      )}
      <p>
        {t('seatingAi.draft.counter', {
          seated: suggestion.assignments.length,
          added: preview.newSeats,
          moved: preview.moves,
          unplaced: suggestion.unplaced.length,
          repaired: suggestion.repaired,
        })}
      </p>
      {suggestion.summary !== null && (
        <div className="flex flex-col gap-1">
          <p className="font-medium">{t('seatingAi.draft.summary')}</p>
          <p dir="auto" className="whitespace-pre-line">
            {suggestion.summary}
          </p>
        </div>
      )}

      {unplacedBy.length > 0 && (
        <section aria-label={t('seatingAi.draft.notSeated', { count: suggestion.unplaced.length })} className="flex flex-col gap-2 rounded-md bg-surface p-3">
          <h4 className="font-semibold">{t('seatingAi.draft.notSeated', { count: suggestion.unplaced.length })}</h4>
          {unplacedBy.map((group) => (
            <div key={group.reason} className="flex flex-col gap-1">
              <p className="text-sm font-medium">{reasonText(t, group.reason)}</p>
              <ul className="flex flex-col gap-1 ps-4">
                {group.items.map((item) => (
                  <li key={item.guestId} className="list-disc">
                    <bdi>{guestName(item.guestId)}</bdi>
                    {item.note !== null && (
                      <span dir="auto" className="block text-sm text-fg-muted">
                        {item.note}
                      </span>
                    )}
                  </li>
                ))}
              </ul>
            </div>
          ))}
        </section>
      )}
      {startOver && preview.unseated.length > 0 && <p className="text-sm">{t('seatingAi.draft.unseated', { count: preview.unseated.length })}</p>}

      {showMap && <FloorMap tables={preview.tables.map((entry) => entry.table)} venueItems={plan.venueItems} label={t('seatingAi.draft.mapLabel')} />}
      <div className="grid grid-cols-[repeat(auto-fill,minmax(15rem,1fr))] items-start gap-3">
        {preview.tables.map((entry) => (
          <DraftTableCard key={entry.table.id} entry={entry} tables={tables} guestName={guestName} />
        ))}
      </div>

      {canEdit && (
        <div className="flex flex-wrap gap-2">
          <Button
            aria-disabled={blocked || undefined}
            isPending={applying && !confirming}
            onPress={() => {
              if (blocked || applying) return;
              if (startOver) setConfirming(true);
              else apply();
            }}
            className={`${primaryButton} ${blocked ? 'opacity-60' : ''}`}
          >
            {applying && !confirming ? t('form.working') : t('seatingAi.draft.apply')}
          </Button>
          <Button isDisabled={applying} onPress={onDiscard} className={secondaryButton}>
            {t('seatingAi.draft.discard')}
          </Button>
        </div>
      )}
      <ConfirmDialog
        isOpen={confirming}
        onOpenChange={(open) => {
          if (!open && !applying) setConfirming(false);
        }}
        title={t('seatingAi.apply.confirmTitle')}
        confirmLabel={t('seatingAi.draft.apply')}
        onConfirm={apply}
        pending={applying}
      >
        <p>{t('seatingAi.apply.confirmBody', { count: replaced })}</p>
      </ConfirmDialog>
    </section>
  );
}

function DraftTableCard({ entry, tables, guestName }: { entry: DraftTable; tables: readonly SeatingTable[]; guestName: (guestId: string) => string }) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { table } = entry;
  const label = labels.label(table);
  return (
    <section
      aria-label={label}
      className={`flex flex-col gap-2 border-2 bg-canvas p-3 ${table.shape === 'ROUND' ? 'rounded-lg' : 'rounded-sm'} ${
        table.seatsTaken > table.capacity ? 'border-warning-fg' : 'border-line-strong'
      }`}
    >
      <h4 className="flex flex-col">
        <span className="text-xl font-bold whitespace-nowrap">{labels.number(table.number)}</span>
        {table.nameSource !== 'NUMBER' && (
          <>
            <span className="sr-only"> · </span>
            <span className="text-sm font-semibold break-words">
              <bdi>{labels.name(table)}</bdi>
            </span>
          </>
        )}
      </h4>
      <div className="flex flex-wrap items-center gap-2 text-sm">
        <span dir="ltr">
          <span className="sr-only">{t('seating.table.seatsLabel', { taken: table.seatsTaken, capacity: table.capacity })}</span>
          <span aria-hidden="true">
            {table.seatsTaken} / {table.capacity}
          </span>
        </span>
        {entry.newCount > 0 && <span className="rounded-full bg-info-subtle px-2 font-medium text-info-fg">{t('seatingAi.draft.newBadge', { count: entry.newCount })}</span>}
      </div>
      {entry.note !== null && (
        <p dir="auto" className="text-sm text-fg-muted italic">
          {entry.note}
        </p>
      )}
      {entry.seats.length === 0 ? (
        <p className="text-sm text-fg-muted">{t('seating.table.empty')}</p>
      ) : (
        <ul aria-label={t('seating.table.guestsAt', { table: label })} className="flex flex-col items-start gap-1">
          {entry.seats.map((seat) => {
            const from = seat.fromTableId === null ? undefined : tables.find((candidate) => candidate.id === seat.fromTableId);
            return (
              <li
                key={seat.guestId}
                data-change={seat.change}
                className={`max-w-full rounded-full px-2 text-sm ${seat.change === 'kept' ? 'border border-line-subtle' : 'border-2 border-dashed border-accent'}`}
              >
                <bdi>{guestName(seat.guestId)}</bdi>
                {seat.change === 'new' && <span className="ms-1 font-semibold">{t('seatingAi.draft.newGuest')}</span>}
                {seat.change === 'moved' && from !== undefined && (
                  <span className="ms-1 text-fg-muted">{t('seatingAi.draft.movedFrom', { table: labels.number(from.number) })}</span>
                )}
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}

/** "38 guests seated. 4 couldn't be seated because the plan changed." (UX.md §6.10a) */
function appliedText(t: Translate, result: AppliedSeatingSuggestion): string {
  const parts = [t('seatingAi.apply.done', { count: result.seated })];
  if (result.unseated > 0) parts.push(t('seatingAi.apply.unseated', { count: result.unseated }));
  if (result.skipped.length > 0) parts.push(t('seatingAi.apply.skipped', { count: result.skipped.length }));
  return parts.join(' ');
}

function AppliedResult({ result, plan }: { result: AppliedSeatingSuggestion; plan: SeatingPlan }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const personName = usePersonName();
  const name = (guestId: string) => {
    const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
    return guest === undefined ? t('seatingAi.guestUnknown') : personName(guest);
  };
  return (
    <div role="status" className="flex flex-col gap-2 rounded-md border border-success-fg bg-success-subtle p-4">
      <p className="font-semibold">{appliedText(t, result)}</p>
      {result.skipped.length > 0 && (
        <div className="flex flex-col gap-1">
          <p>{t('seatingAi.apply.skippedHeading')}</p>
          <ul className="flex flex-col gap-1 ps-4">
            {result.skipped.map((item) => (
              <li key={item.guestId} className="list-disc">
                <bdi>{name(item.guestId)}</bdi> <span className="text-fg-muted">({reasonText(t, item.reason)})</span>
              </li>
            ))}
          </ul>
        </div>
      )}
      <p>{t('seatingAi.apply.next')}</p>
      <Link to={`/weddings/${wedding.id}/seating`} className={`${primaryButton} self-start`}>
        {t('seatingAi.apply.open')}
      </Link>
    </div>
  );
}

function History({ items, currentId, onOpen }: { items: readonly SeatingSuggestionSummary[]; currentId: string | null; onOpen: (id: string) => void }) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const headingId = useId();
  if (items.length === 0) return null;
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2">
      <h3 id={headingId} className="text-lg font-semibold">
        {t('seatingAi.history.heading')}
      </h3>
      <ul className="flex flex-col gap-2">
        {items.map((item) => {
          const text = t('seatingAi.history.line', {
            mode: t(`seatingAi.mode.${item.mode}`),
            status: t(`seatingAi.status.${item.status}`),
            time: formatInstantDateTime(locale, item.createdAt, wedding.timeZone),
          });
          const openable = item.status !== 'APPLIED' && item.id !== currentId;
          return (
            <li key={item.id} className="flex flex-wrap items-center gap-2 text-sm">
              <span className="min-w-0 flex-1">{text}</span>
              {openable && (
                <Button
                  aria-label={t('seatingAi.history.openLabel', { item: text })}
                  onPress={() => {
                    onOpen(item.id);
                  }}
                  className={rowButton}
                >
                  {t('seatingAi.history.open')}
                </Button>
              )}
            </li>
          );
        })}
      </ul>
    </section>
  );
}
