import { useEffect, useId, useRef, useState } from 'react';
import { Button } from 'react-aria-components';
import { Link } from 'react-router';
import { applySeatingSuggestion } from '../../../api/generated/endpoints/seating/seating';
import type { AppliedSeatingSuggestion, SeatingPlan, SeatingSuggestion, SeatingSuggestionUnplacedReason, SeatingTable } from '../../../api/generated/model';
import { ApiProblemError } from '../../../api/http/problem';
import { usePersonName } from '../../../api/guests';
import { draftPreview, type DraftTable } from '../../../api/seatingAi';
import { primaryButton, primaryLink, secondaryButton } from '../../../components/buttons';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import { formatInstantDateTime } from '../../../i18n/format';
import { useI18n } from '../../../i18n/I18nProvider';
import { useAnnounce } from '../../../shell/LiveRegions';
import { useActionError } from '../../../shell/useActionError';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { FloorMap } from '../FloorMap';
import { useTableLabels } from '../tableLabels';
import type { SuggestionFlow } from './useSuggestionFlow';

type Translate = ReturnType<typeof useI18n>['t'];

/** The floor map of the draft needs 1024 px or more, like the seating page's (UX.md §6.10). */
const MAP_MIN_WIDTH = '(min-width: 64rem)';
const REASONS: readonly SeatingSuggestionUnplacedReason[] = ['NO_ROOM', 'HALL_FULL', 'RULE_CONFLICT', 'NOT_PLACEABLE', 'TABLE_GONE'];
/** Keeps the sticky action bar from covering the focused element (2.4.11, DESIGN_TOKENS §7). */
const SCROLL_PADDING = 'scroll-pb-16';

function reasonText(t: Translate, reason: SeatingSuggestionUnplacedReason): string {
  return t(`seatingAi.reason.${reason}`);
}

/** "38 guests seated. 4 couldn't be seated because the plan changed." (UX.md §6.10a) */
function appliedText(t: Translate, result: AppliedSeatingSuggestion): string {
  const parts = [t('seatingAi.apply.done', { count: result.seated })];
  if (result.unseated > 0) parts.push(t('seatingAi.apply.unseated', { count: result.unseated }));
  if (result.skipped.length > 0) parts.push(t('seatingAi.apply.skipped', { count: result.skipped.length }));
  return parts.join(' ');
}

/**
 * Step 3, "Review and apply" (UX.md §6.10a): before a draft exists, one line saying where it will
 * appear; then the draft (a summary first, the tables as cards with a key, who couldn't be placed
 * and why, the notes) with Apply and Discard in a sticky bar; after Apply, the result with "Go to
 * the seating plan".
 */
export function ReviewStep({ flow, plan, tables, canEdit, refetchSeating }: { flow: SuggestionFlow; plan: SeatingPlan; tables: readonly SeatingTable[]; canEdit: boolean; refetchSeating: () => Promise<unknown> }) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const { current, outcome } = flow;
  const notReady =
    outcome?.kind === 'gone' ? (
      <p role="alert" className="rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
        {t('seatingAi.apply.notReady')}
      </p>
    ) : null;

  if (outcome?.kind === 'applied') return <AppliedResult result={outcome.result} plan={plan} />;
  if (current?.status === 'READY') {
    return (
      <>
        {notReady}
        <Draft
          key={current.id}
          suggestion={current}
          plan={plan}
          tables={tables}
          canEdit={canEdit}
          outdated={outcome?.kind === 'outdated'}
          onApplied={(result) => {
            flow.setOutcome({ kind: 'applied', result });
            void refetchSeating();
            flow.refetchHistory();
          }}
          onOutdated={() => {
            flow.setOutcome({ kind: 'outdated' });
            flow.refetchCurrent();
          }}
          onGone={() => {
            flow.setOutcome({ kind: 'gone' });
            flow.refetchCurrent();
            flow.refetchHistory();
          }}
          onDiscard={() => {
            flow.discard(current, t('seatingAi.draft.discarded'));
          }}
          onSuggestAgain={() => {
            flow.start(current.mode);
          }}
        />
      </>
    );
  }
  if (current?.status === 'APPLIED' && current.appliedAt !== null) {
    return (
      <div className="flex flex-col gap-3 rounded-md border border-success-fg bg-success-subtle p-4">
        {notReady}
        <p>{t('seatingAi.apply.appliedAt', { time: formatInstantDateTime(locale, current.appliedAt, wedding.timeZone) })}</p>
        <Link to={`/weddings/${wedding.id}/seating`} className={`${primaryLink} self-start`}>
          {t('seatingAi.apply.open')}
        </Link>
      </div>
    );
  }
  return (
    <>
      {notReady}
      <p className="text-fg-muted">{t('seatingAi.review.waiting')}</p>
    </>
  );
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
  const tablesHeadingId = useId();
  const unplacedHeadingId = useId();
  const notesHeadingId = useId();
  const [confirming, setConfirming] = useState(false);
  const [applying, setApplying] = useState(false);
  const [showMap, setShowMap] = useState(false);
  const mapAvailable = typeof window.matchMedia === 'function' ? window.matchMedia(MAP_MIN_WIDTH).matches : false;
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
  // "Seats 58 of 60 guests": the attending guests the draft leaves with a seat, of all attending.
  const attending = plan.guests.filter((guest) => guest.rsvpStatus === 'ATTENDING');
  const seatedAfter = preview.tables.flatMap((entry) => entry.seats).filter((seat) => seat.guest?.rsvpStatus === 'ATTENDING').length;

  useEffect(() => {
    if (!canEdit) return;
    document.documentElement.classList.add(SCROLL_PADDING);
    return () => {
      document.documentElement.classList.remove(SCROLL_PADDING);
    };
  }, [canEdit]);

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
  const stats = [
    t('seatingAi.draft.stat.new', { count: preview.newSeats }),
    t('seatingAi.draft.stat.moved', { count: preview.moves }),
    ...(suggestion.unplaced.length > 0 ? [t('seatingAi.draft.stat.unplaced', { count: suggestion.unplaced.length })] : []),
  ];
  return (
    <div data-draft className="flex flex-col gap-6">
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

      <div className="flex flex-col gap-1 rounded-md bg-surface p-4">
        <p data-draft-summary className="text-xl font-semibold">
          {t('seatingAi.draft.headline', { seated: seatedAfter, total: attending.length })}
        </p>
        <p className="text-fg-muted">
          {t('seatingAi.draft.madeWith', { mode: t(`seatingAi.mode.${suggestion.mode}`) })} · {stats.join(' · ')}
        </p>
        {startOver && preview.unseated.length > 0 && <p className="text-sm">{t('seatingAi.draft.unseated', { count: preview.unseated.length })}</p>}
      </div>

      {unplacedBy.length > 0 && (
        <section aria-labelledby={unplacedHeadingId} className="flex flex-col gap-2 rounded-md border border-warning-fg p-4">
          <h3 id={unplacedHeadingId} className="text-lg font-semibold">
            {t('seatingAi.draft.notSeated', { count: suggestion.unplaced.length })}
          </h3>
          {unplacedBy.map((group) => (
            <div key={group.reason} className="flex flex-col gap-1">
              <p className="font-medium">{reasonText(t, group.reason)}</p>
              <ul className="flex flex-col gap-1 ps-5">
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

      <section aria-labelledby={tablesHeadingId} className="flex flex-col gap-3">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h3 id={tablesHeadingId} className="text-lg font-semibold">
            {t('seatingAi.draft.tablesHeading')}
          </h3>
          {mapAvailable && (
            <Button
              aria-expanded={showMap}
              onPress={() => {
                setShowMap((open) => !open);
              }}
              className={secondaryButton}
            >
              {showMap ? t('seatingAi.draft.hideMap') : t('seatingAi.draft.showMap')}
            </Button>
          )}
        </div>
        <Legend />
        {mapAvailable && showMap && <FloorMap tables={preview.tables.map((entry) => entry.table)} venueItems={plan.venueItems} label={t('seatingAi.draft.mapLabel')} />}
        <div className="grid grid-cols-[repeat(auto-fill,minmax(15rem,1fr))] items-start gap-3">
          {preview.tables.map((entry) => (
            <DraftTableCard key={entry.table.id} entry={entry} tables={tables} guestName={guestName} />
          ))}
        </div>
      </section>

      {(suggestion.summary !== null || suggestion.repaired > 0) && (
        <section aria-labelledby={notesHeadingId} className="flex flex-col gap-2">
          <h3 id={notesHeadingId} className="text-lg font-semibold">
            {t('seatingAi.draft.notesHeading')}
          </h3>
          {suggestion.summary !== null && (
            <div className="flex flex-col gap-1">
              <p className="font-medium">{t('seatingAi.draft.summary')}</p>
              <p dir="auto" className="whitespace-pre-line">
                {suggestion.summary}
              </p>
            </div>
          )}
          {suggestion.repaired > 0 && <p>{t('seatingAi.draft.repaired', { count: suggestion.repaired })}</p>}
        </section>
      )}

      {canEdit && (
        <div data-action-bar className="sticky bottom-0 z-(--wf-z-sticky) -mx-4 flex flex-wrap items-center gap-3 border-t border-line-strong bg-canvas px-4 py-3 shadow-2 sm:-mx-5 sm:px-5">
          <p className="hidden min-w-0 flex-1 basis-label-min text-sm sm:block">{t('seatingAi.draft.applyHint')}</p>
          <div className="ms-auto flex flex-wrap gap-2">
            <Button isDisabled={applying} onPress={onDiscard} className={secondaryButton}>
              {t('seatingAi.draft.discard')}
            </Button>
            <Button
              aria-disabled={blocked || undefined}
              isPending={applying && !confirming}
              onPress={() => {
                if (blocked || applying) return;
                if (startOver) setConfirming(true);
                else apply();
              }}
              className={primaryButton}
            >
              {applying && !confirming ? t('form.working') : t('seatingAi.draft.apply')}
            </Button>
          </div>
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
    </div>
  );
}

const chipBase = 'max-w-full rounded-full px-2 text-sm';
const chipKept = `${chipBase} border border-line-strong`;
const chipChanged = `${chipBase} border-2 border-dashed border-accent bg-selected`;

/** The key to the draft's table cards; the changes are marked by outline and text, not colour alone. */
function Legend() {
  const { t } = useI18n();
  return (
    <dl className="flex flex-wrap items-center gap-x-5 gap-y-2 text-sm">
      <div className="flex items-center gap-2">
        <dt className={chipChanged}>
          <span className="font-semibold">{t('seatingAi.draft.newGuest')}</span>
        </dt>
        <dd>{t('seatingAi.legend.new')}</dd>
      </div>
      <div className="flex items-center gap-2">
        <dt className={chipChanged}>{t('seatingAi.legend.movedSample')}</dt>
        <dd>{t('seatingAi.legend.moved')}</dd>
      </div>
      <div className="flex items-center gap-2">
        <dt className={chipKept}>{t('seatingAi.legend.keptSample')}</dt>
        <dd>{t('seatingAi.legend.kept')}</dd>
      </div>
    </dl>
  );
}

/** A table of the draft, read-only, in the seating page's `TableCard` style (UX.md §6.10). */
function DraftTableCard({ entry, tables, guestName }: { entry: DraftTable; tables: readonly SeatingTable[]; guestName: (guestId: string) => string }) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { table } = entry;
  const label = labels.label(table);
  const over = table.seatsTaken > table.capacity;
  return (
    <section
      aria-label={label}
      className={`flex flex-col gap-2 border-2 bg-canvas p-3 ${table.shape === 'ROUND' ? 'rounded-lg' : 'rounded-sm'} ${
        over ? 'border-warning-fg' : 'border-line-strong'
      }`}
    >
      <h4 className="flex flex-col">
        <span className="text-2xl font-semibold whitespace-nowrap">{labels.number(table.number)}</span>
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
              <li key={seat.guestId} data-change={seat.change} className={seat.change === 'kept' ? chipKept : chipChanged}>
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

function AppliedResult({ result, plan }: { result: AppliedSeatingSuggestion; plan: SeatingPlan }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const personName = usePersonName();
  const heading = useRef<HTMLHeadingElement>(null);
  // Apply removed the button that had focus: the result takes it (its text is announced too).
  useEffect(() => {
    heading.current?.focus();
  }, []);
  const name = (guestId: string) => {
    const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
    return guest === undefined ? t('seatingAi.guestUnknown') : personName(guest);
  };
  return (
    <div role="status" data-applied className="flex flex-col gap-3 rounded-md border-2 border-success-fg bg-success-subtle p-4">
      <h3 ref={heading} tabIndex={-1} className="text-xl font-semibold">
        <span aria-hidden="true">✓ </span>
        {t('seatingAi.apply.heading')}
      </h3>
      <p className="font-semibold">{appliedText(t, result)}</p>
      {result.skipped.length > 0 && (
        <div className="flex flex-col gap-1">
          <p>{t('seatingAi.apply.skippedHeading')}</p>
          <ul className="flex flex-col gap-1 ps-5">
            {result.skipped.map((item) => (
              <li key={item.guestId} className="list-disc">
                <bdi>{name(item.guestId)}</bdi> <span className="text-fg-muted">({reasonText(t, item.reason)})</span>
              </li>
            ))}
          </ul>
        </div>
      )}
      <p>{t('seatingAi.apply.next')}</p>
      <Link to={`/weddings/${wedding.id}/seating`} className={`${primaryLink} self-start`}>
        {t('seatingAi.apply.open')}
      </Link>
    </div>
  );
}
