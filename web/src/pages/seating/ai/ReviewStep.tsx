import { useEffect, useId, useRef, useState } from 'react';
import { Button } from 'react-aria-components';
import { Link } from 'react-router';
import { applySeatingSuggestion } from '../../../api/generated/endpoints/seating/seating';
import type {
  AppliedSeatingSuggestion,
  SeatingPlan,
  SeatingSuggestion,
  SeatingSuggestionMode,
  SeatingSuggestionUnplacedReason,
  SeatingSuggestionWarning,
  SeatingTable,
} from '../../../api/generated/model';
import { ApiProblemError } from '../../../api/http/problem';
import { usePersonName } from '../../../api/guests';
import { draftPreview, type DraftPreview, type DraftTable } from '../../../api/seatingAi';
import { primaryButton, primaryLink, secondaryButton } from '../../../components/buttons';
import { ConfirmDialog } from '../../../components/ConfirmDialog';
import { formatInstantDateTime } from '../../../i18n/format';
import { useI18n } from '../../../i18n/I18nProvider';
import { useAnnounce } from '../../../shell/LiveRegions';
import { useActionError } from '../../../shell/useActionError';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { useMediaQuery } from '../../../shell/useMediaQuery';
import { FloorMap, type TableMark } from '../FloorMap';
import { recordAiApply, type SeatingCommand, type SeatingHistory } from '../history';
import { useHistoryState } from '../HistoryToolbar';
import { useTableLabels, type TableLabels } from '../tableLabels';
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

/**
 * "38 guests seated. 4 couldn't be seated because the plan changed." (UX.md §6.10a); for Fix
 * warnings (SEAT-23) "3 guests moved. 1 seat freed."
 */
function appliedText(t: Translate, result: AppliedSeatingSuggestion, mode: SeatingSuggestionMode): string {
  const fix = mode === 'FIX_WARNINGS';
  const parts = [t(fix ? 'seatingAi.apply.moved' : 'seatingAi.apply.done', { count: result.seated })];
  if (result.unseated > 0) parts.push(t(fix ? 'seatingAi.apply.freed' : 'seatingAi.apply.unseated', { count: result.unseated }));
  if (result.skipped.length > 0) parts.push(t(fix ? 'seatingAi.apply.kept' : 'seatingAi.apply.skipped', { count: result.skipped.length }));
  if (result.addedTables.length > 0) parts.push(t('seatingAi.apply.tablesAdded', { count: result.addedTables.length }));
  if (result.removedTables.length > 0) parts.push(t('seatingAi.apply.tablesRemoved', { count: result.removedTables.length }));
  const enlarged = result.capacityChanges.filter((change) => !result.addedTables.some((table) => table.tableId === change.tableId)).length;
  if (enlarged > 0) parts.push(t('seatingAi.apply.tablesEnlarged', { count: enlarged }));
  return parts.join(' ');
}

/** "· adds 2 tables · removes 1 · enlarges 1" (D-115), empty when the draft changes no table. */
function tableStats(t: Translate, preview: DraftPreview): string[] {
  return [
    ...(preview.added > 0 ? [t('seatingAi.draft.stat.added', { count: preview.added })] : []),
    ...(preview.removed.length > 0 ? [t('seatingAi.draft.stat.removed', { count: preview.removed.length })] : []),
    ...(preview.enlarged > 0 ? [t('seatingAi.draft.stat.enlarged', { count: preview.enlarged })] : []),
  ];
}

/**
 * The Apply confirmation's table sentences (D-115: "every added/removed table shows in the review"):
 * "Adds 2 tables: Table 12, Table 13." "Removes 1 empty table: Table 5." "Gives more seats to Table 3 (10 → 12)."
 */
function tableSentences(t: Translate, labels: TableLabels, locale: string, preview: DraftPreview): string[] {
  const list = (items: string[]) => new Intl.ListFormat(locale, { type: 'conjunction' }).format(items);
  const added = preview.tables.filter((entry) => entry.change === 'added');
  const enlarged = preview.tables.filter((entry) => entry.raise !== null && entry.change !== 'added');
  return [
    ...(added.length > 0 ? [t('seatingAi.apply.confirmAdds', { count: added.length, tables: list(added.map((entry) => labels.number(entry.table.number))) })] : []),
    ...(preview.removed.length > 0
      ? [t('seatingAi.apply.confirmRemoves', { count: preview.removed.length, tables: list(preview.removed.map((entry) => labels.number(entry.table.number))) })]
      : []),
    ...(enlarged.length > 0
      ? [
          t('seatingAi.apply.confirmEnlarges', {
            tables: list(enlarged.map((entry) => t('seatingAi.apply.enlargedTable', { table: labels.number(entry.table.number), from: entry.raise?.from ?? 0, to: entry.raise?.to ?? 0 }))),
          }),
        ]
      : []),
  ];
}

/**
 * Step 3, "Review and apply" (UX.md §6.10a): before a draft exists, one line saying where it will
 * appear; then the draft (a summary first, the tables as cards with a key, who couldn't be placed
 * and why, the notes) with Apply and Discard in a sticky bar; after Apply, the result with "Go to
 * the seating plan".
 */
export function ReviewStep({
  flow,
  plan,
  tables,
  canEdit,
  refetchSeating,
  history,
}: {
  flow: SuggestionFlow;
  plan: SeatingPlan;
  tables: readonly SeatingTable[];
  canEdit: boolean;
  refetchSeating: () => Promise<unknown>;
  history: SeatingHistory;
}) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const { current, outcome } = flow;
  const notReady =
    outcome?.kind === 'gone' ? (
      <p role="alert" className="rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
        {t('seatingAi.apply.notReady')}
      </p>
    ) : null;

  if (outcome?.kind === 'applied') {
    return (
      <AppliedResult
        result={outcome.result}
        mode={current?.mode ?? 'FILL_EMPTY'}
        command={outcome.command}
        plan={plan}
        canEdit={canEdit}
        history={history}
        refetchSeating={refetchSeating}
      />
    );
  }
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
            // One step of the wedding's undo history (D-110), shared with the seating page.
            const infants = new Set(plan.guests.filter((guest) => guest.ageGroup === 'INFANT').map((guest) => guest.guestId));
            const command = recordAiApply(history, result, infants);
            flow.setOutcome({ kind: 'applied', result, command });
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
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const announce = useAnnounce();
  const personName = usePersonName();
  const labels = useTableLabels();
  const onActionError = useActionError(wedding.id);
  const tablesHeadingId = useId();
  const removedHeadingId = useId();
  const unplacedHeadingId = useId();
  const notesHeadingId = useId();
  const [confirming, setConfirming] = useState(false);
  const [applying, setApplying] = useState(false);
  const [showMap, setShowMap] = useState(false);
  const mapAvailable = useMediaQuery(MAP_MIN_WIDTH, false);
  const preview = draftPreview(plan, tables, suggestion);
  const tableChanges = tableSentences(t, labels, locale, preview);
  const marks = new Map<string, TableMark>();
  for (const entry of preview.tables) {
    if (entry.change === 'added') marks.set(entry.table.id, { kind: 'new' });
    else if (entry.raise !== null) marks.set(entry.table.id, { kind: 'enlarged', from: entry.raise.from, to: entry.raise.to });
  }
  for (const entry of preview.removed) marks.set(entry.table.id, { kind: 'removed' });
  const guestName = (guestId: string) => {
    const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
    return guest === undefined ? t('seatingAi.guestUnknown') : personName(guest);
  };
  const startOver = suggestion.mode === 'START_OVER';
  const fix = suggestion.mode === 'FIX_WARNINGS';
  // START_OVER and FIX_WARNINGS change seats the couple may have changed meanwhile: refused (§B9a).
  const refusedWhenChanged = startOver || fix;
  const blocked = refusedWhenChanged && (suggestion.planChanged || outdated);
  const moved = suggestion.moves.filter((move) => move.toTableId !== null).length;
  const freed = suggestion.moves.length - moved;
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
        announce(appliedText(t, result, suggestion.mode));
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
    ...(fix ? [] : [t('seatingAi.draft.stat.new', { count: preview.newSeats })]),
    t('seatingAi.draft.stat.moved', { count: preview.moves }),
    ...(fix && freed > 0 ? [t('seatingAi.draft.stat.freed', { count: freed })] : []),
    ...(suggestion.unplaced.length > 0 ? [t('seatingAi.draft.stat.unplaced', { count: suggestion.unplaced.length })] : []),
    ...tableStats(t, preview),
  ];
  return (
    <div data-draft className="flex flex-col gap-6">
      {(suggestion.planChanged || outdated) && (
        <div role="alert" className="flex flex-col gap-2 rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
          <p>{refusedWhenChanged ? t('seatingAi.draft.changedStartOver') : t('seatingAi.draft.changedFill')}</p>
          {refusedWhenChanged && canEdit && (
            <Button onPress={onSuggestAgain} className={`${secondaryButton} self-start`}>
              {t('seatingAi.start.again')}
            </Button>
          )}
        </div>
      )}

      <div className="flex flex-col gap-1 rounded-md bg-surface p-4">
        <p data-draft-summary className="text-xl font-semibold">
          {fix
            ? t('seatingAi.draft.headlineFix', { fixed: suggestion.warnings.filter((warning) => warning.fixed).length, total: suggestion.warnings.length })
            : t('seatingAi.draft.headline', { seated: seatedAfter, total: attending.length })}
        </p>
        <p className="text-fg-muted">
          {t('seatingAi.draft.madeWith', { mode: t(`seatingAi.mode.${suggestion.mode}`) })} · {stats.join(' · ')}
        </p>
        {startOver && preview.unseated.length > 0 && <p className="text-sm">{t('seatingAi.draft.unseated', { count: preview.unseated.length })}</p>}
      </div>

      {fix && <FixSection suggestion={suggestion} guestName={guestName} />}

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
        <Legend tableChanges={{ added: preview.added > 0, removed: preview.removed.length > 0, enlarged: preview.enlarged > 0 }} />
        {mapAvailable && showMap && (
          <FloorMap
            tables={[...preview.tables, ...preview.removed].map((entry) => entry.table)}
            venueItems={plan.venueItems}
            label={t('seatingAi.draft.mapLabel')}
            marks={marks}
          />
        )}
        <div className="grid grid-cols-[repeat(auto-fill,minmax(15rem,1fr))] items-start gap-3">
          {preview.tables.map((entry) => (
            <DraftTableCard key={entry.table.id} entry={entry} tables={tables} guestName={guestName} />
          ))}
        </div>
      </section>

      {preview.removed.length > 0 && (
        <section aria-labelledby={removedHeadingId} className="flex flex-col gap-2">
          <h3 id={removedHeadingId} className="text-lg font-semibold">
            {t('seatingAi.draft.removedHeading', { count: preview.removed.length })}
          </h3>
          <ul className="flex flex-wrap gap-3">
            {preview.removed.map((entry) => (
              <li
                key={entry.table.id}
                data-removed-table
                aria-label={t('seatingAi.table.removedLabel', { table: labels.label(entry.table) })}
                className={`flex flex-col gap-1 border-2 border-dashed border-line-strong bg-sunken p-3 text-fg-muted ${entry.table.shape === 'ROUND' ? 'rounded-lg' : 'rounded-sm'}`}
              >
                <span className="text-xl font-semibold line-through">{labels.label(entry.table)}</span>
                <span className="text-sm font-semibold">{t('seatingAi.table.removed')}</span>
                <span className="text-sm">{t('seatingAi.table.removedEmpty')}</span>
              </li>
            ))}
          </ul>
        </section>
      )}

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
          <p className="hidden min-w-0 flex-1 basis-label-min text-sm sm:block">
            {tableChanges.length > 0 ? t('seatingAi.draft.applyHintTables') : t('seatingAi.draft.applyHint')}
          </p>
          <div className="ms-auto flex flex-wrap gap-2">
            <Button isDisabled={applying} onPress={onDiscard} className={secondaryButton}>
              {t('seatingAi.draft.discard')}
            </Button>
            <Button
              aria-disabled={blocked || undefined}
              isPending={applying && !confirming}
              onPress={() => {
                if (blocked || applying) return;
                // Start over replaces seats and Fix warnings moves seated guests; table changes
                // (D-115) are listed before anything happens.
                if (refusedWhenChanged || tableChanges.length > 0) setConfirming(true);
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
        title={startOver ? t('seatingAi.apply.confirmTitle') : fix ? t('seatingAi.apply.confirmFixTitle') : t('seatingAi.apply.confirmTablesTitle')}
        confirmLabel={t('seatingAi.draft.apply')}
        onConfirm={apply}
        pending={applying}
      >
        {startOver && <p>{t('seatingAi.apply.confirmBody', { count: replaced })}</p>}
        {fix && moved > 0 && <p>{t('seatingAi.apply.confirmFixMoves', { count: moved })}</p>}
        {fix && freed > 0 && <p>{t('seatingAi.apply.confirmFixFrees', { count: freed })}</p>}
        {tableChanges.length > 0 && (
          <ul data-confirm-tables className="flex flex-col gap-1 ps-5">
            {tableChanges.map((sentence) => (
              <li key={sentence} className="list-disc">
                {sentence}
              </li>
            ))}
          </ul>
        )}
        {(fix || tableChanges.length > 0) && <p className="text-sm text-fg-muted">{t('seatingAi.apply.undoHint')}</p>}
      </ConfirmDialog>
    </div>
  );
}

/** A warning as a sentence: "Table 3 has 9 guests for 8 seats", "Dana Levi isn't coming but still has a seat at Table 3". */
function WarningText({ warning, guestName }: { warning: SeatingSuggestionWarning; guestName: (guestId: string) => string }) {
  const { t, rich } = useI18n();
  const labels = useTableLabels();
  const table = warning.tableNumber === null ? t('seatingAi.fix.tableGone') : labels.number(warning.tableNumber);
  if (warning.kind === 'OVER_CAPACITY') return <>{t('seatingAi.fix.warning.OVER_CAPACITY', { table, seats: warning.seats, capacity: warning.capacity })}</>;
  const name = warning.guestId === null ? t('seatingAi.guestUnknown') : guestName(warning.guestId);
  return <>{rich(`seatingAi.fix.warning.${warning.kind}`, { name, table })}</>;
}

/**
 * Fix warnings (SEAT-23, UX.md §6.10a): the plan's warnings when the draft was made, each marked
 * "Fixed" or "Not fixed" in text, then every seat the draft changes with its reason and the AI's
 * note. Names come from the loaded plan (D-102).
 */
function FixSection({ suggestion, guestName }: { suggestion: SeatingSuggestion; guestName: (guestId: string) => string }) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const warningsId = useId();
  const movesId = useId();
  const table = (number: number | null) => (number === null ? t('seatingAi.fix.tableGone') : labels.number(number));
  const unfixed = suggestion.warnings.some((warning) => !warning.fixed);
  return (
    <>
      <section data-fix-warnings aria-labelledby={warningsId} className="flex flex-col gap-2 rounded-md border border-line-strong p-4">
        <h3 id={warningsId} className="text-lg font-semibold">
          {t('seatingAi.fix.warningsHeading', { count: suggestion.warnings.length })}
        </h3>
        <ul className="flex flex-col gap-1">
          {suggestion.warnings.map((warning) => (
            <li key={`${warning.kind}:${warning.tableId}:${warning.guestId ?? ''}`} data-fixed={warning.fixed} className="flex flex-wrap items-baseline gap-x-2">
              <span className={warning.fixed ? 'font-semibold text-success-fg' : 'font-semibold text-warning-fg'}>
                <span aria-hidden="true">{warning.fixed ? '✓ ' : '! '}</span>
                {warning.fixed ? t('seatingAi.fix.fixed') : t('seatingAi.fix.notFixed')}:
              </span>{' '}
              <span>
                <WarningText warning={warning} guestName={guestName} />
              </span>
            </li>
          ))}
        </ul>
        {unfixed && <p className="text-sm text-fg-muted">{t('seatingAi.fix.notFixedHint')}</p>}
      </section>
      <section data-fix-moves aria-labelledby={movesId} className="flex flex-col gap-2">
        <h3 id={movesId} className="text-lg font-semibold">
          {t('seatingAi.fix.movesHeading', { count: suggestion.moves.length })}
        </h3>
        {suggestion.moves.length === 0 ? (
          <p className="text-fg-muted">{t('seatingAi.fix.none')}</p>
        ) : (
          <ul className="flex flex-col gap-2 ps-5">
            {suggestion.moves.map((move) => (
              <li key={move.guestId} className="list-disc">
                <bdi className="font-medium">{guestName(move.guestId)}</bdi>
                {': '}
                <span>
                  {move.toTableId === null
                    ? t('seatingAi.fix.unseat', { from: table(move.fromTableNumber) })
                    : t('seatingAi.fix.move', { from: table(move.fromTableNumber), to: table(move.toTableNumber) })}
                </span>
                <span className="block text-sm text-fg-muted">{t(`seatingAi.fix.reason.${move.reason}`)}</span>
                {move.note !== null && (
                  <span dir="auto" className="block text-sm text-fg-muted italic">
                    {move.note}
                  </span>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>
    </>
  );
}

const chipBase = 'max-w-full rounded-full px-2 text-sm';
const chipKept = `${chipBase} border border-line-strong`;
const chipChanged = `${chipBase} border-2 border-dashed border-accent bg-selected`;

/** The key to the draft's table cards; the changes are marked by outline and text, not colour alone. */
function Legend({ tableChanges }: { tableChanges: { added: boolean; removed: boolean; enlarged: boolean } }) {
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
      {tableChanges.added && (
        <div className="flex items-center gap-2">
          <dt className={badgeNew}>{t('seatingAi.table.new')}</dt>
          <dd>{t('seatingAi.legend.newTable')}</dd>
        </div>
      )}
      {tableChanges.removed && (
        <div className="flex items-center gap-2">
          <dt className={`${badgeBase} border border-dashed border-line-strong text-fg-muted line-through`}>{t('seatingAi.legend.removedSample')}</dt>
          <dd>{t('seatingAi.legend.removed')}</dd>
        </div>
      )}
      {tableChanges.enlarged && (
        <div className="flex items-center gap-2">
          <dt className={badgeRaise} dir="ltr">
            {t('seatingAi.legend.enlargedSample')}
          </dt>
          <dd>{t('seatingAi.legend.enlarged')}</dd>
        </div>
      )}
    </dl>
  );
}

const badgeBase = 'rounded-full px-2 text-sm font-semibold';
const badgeNew = `${badgeBase} border-2 border-dashed border-accent bg-selected`;
const badgeRaise = `${badgeBase} border border-accent`;

/** A table of the draft, read-only, in the seating page's `TableCard` style (UX.md §6.10). */
function DraftTableCard({ entry, tables, guestName }: { entry: DraftTable; tables: readonly SeatingTable[]; guestName: (guestId: string) => string }) {
  const { t, rich } = useI18n();
  const labels = useTableLabels();
  const { table } = entry;
  const label = labels.label(table);
  const over = table.seatsTaken > table.capacity;
  const added = entry.change === 'added';
  return (
    <section
      aria-label={added ? t('seatingAi.table.newLabel', { table: label }) : label}
      data-draft-table={entry.change}
      className={`flex flex-col gap-2 border-2 bg-canvas p-3 ${table.shape === 'ROUND' ? 'rounded-lg' : 'rounded-sm'} ${
        over ? 'border-warning-fg' : added ? 'border-dashed border-accent' : 'border-line-strong'
      }`}
    >
      <h4 className="flex flex-col">
        <span className="flex flex-wrap items-center gap-2">
          <span className="text-2xl font-semibold whitespace-nowrap">{labels.number(table.number)}</span>
          {added && <span className={badgeNew}>{t('seatingAi.table.new')}</span>}
        </span>
        {table.nameSource !== 'NUMBER' && (
          // D-120: the name the table has after the apply (computed from the draft's seats), set
          // apart from the guest list as a name.
          <>
            <span className="sr-only"> · </span>
            <span data-table-name className="text-sm font-normal break-words text-fg-muted">
              {rich('seatingAi.table.name', { name: labels.name(table) })}
            </span>
          </>
        )}
      </h4>
      {added && table.shape === 'RECT' && <p className="text-sm text-fg-muted">{t('seatingAi.table.rect')}</p>}
      <div className="flex flex-wrap items-center gap-2 text-sm">
        <span dir="ltr">
          <span className="sr-only">{t('seating.table.seatsLabel', { taken: table.seatsTaken, capacity: table.capacity })}</span>
          <span aria-hidden="true">
            {table.seatsTaken} / {table.capacity}
          </span>
        </span>
        {entry.newCount > 0 && <span className="rounded-full bg-info-subtle px-2 font-medium text-info-fg">{t('seatingAi.draft.newBadge', { count: entry.newCount })}</span>}
      </div>
      {entry.raise !== null && !added && (
        <p data-raise className="flex flex-col text-sm">
          <span className={`${badgeRaise} self-start`}>{t('seatingAi.table.raise', { from: entry.raise.from, to: entry.raise.to })}</span>
          <span className="text-fg-muted">{t(`seatingAi.raise.${entry.raise.reason}`)}</span>
        </p>
      )}
      {entry.raise !== null && added && <p className="text-sm text-fg-muted">{t(`seatingAi.raise.${entry.raise.reason}`)}</p>}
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

type UndoState = { kind: 'idle' } | { kind: 'working' } | { kind: 'done'; skipped: number } | { kind: 'conflict' };

function AppliedResult({
  result,
  mode,
  command,
  plan,
  canEdit,
  history,
  refetchSeating,
}: {
  result: AppliedSeatingSuggestion;
  mode: SeatingSuggestionMode;
  command: SeatingCommand | undefined;
  plan: SeatingPlan;
  canEdit: boolean;
  history: SeatingHistory;
  refetchSeating: () => Promise<unknown>;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const personName = usePersonName();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const heading = useRef<HTMLHeadingElement>(null);
  const [undo, setUndo] = useState<UndoState>({ kind: 'idle' });
  const historyState = useHistoryState(history);
  // Apply removed the button that had focus: the result takes it (its text is announced too).
  useEffect(() => {
    heading.current?.focus();
  }, []);
  const name = (guestId: string) => {
    const guest = plan.guests.find((candidate) => candidate.guestId === guestId);
    return guest === undefined ? t('seatingAi.guestUnknown') : personName(guest);
  };
  // Offered while this apply is the latest step of the wedding's history (nothing done after it).
  const canUndo = canEdit && command !== undefined && historyState.undo === command && undo.kind === 'idle';
  // SEAT-23: undoing a fix puts nobody back over capacity and seats no declined guest
  // (restoreSeating's TABLE_FULL and NOT_ATTENDING), so its texts say that instead of "changed meanwhile".
  const fix = mode === 'FIX_WARNINGS';
  const skippedText = (count: number) => t(fix ? 'seatingAi.undo.skippedFix' : 'seatingAi.undo.skipped', { count });
  const runUndo = () => {
    if (command === undefined || history.nextUndo !== command || history.busy) return;
    setUndo({ kind: 'working' });
    history
      .undo()
      .then((step) => {
        if (step.status === 'done') {
          setUndo({ kind: 'done', skipped: step.outcome.skipped });
          announce(
            step.outcome.skipped > 0 ? `${t('seatingAi.undo.done')} ${skippedText(step.outcome.skipped)}` : t('seatingAi.undo.done'),
          );
        } else if (step.status === 'conflict') {
          setUndo({ kind: 'conflict' });
          announce(t('seatingAi.undo.conflict'), 'assertive');
        } else {
          setUndo({ kind: 'idle' });
        }
      })
      .catch((error: unknown) => {
        setUndo({ kind: 'idle' });
        onActionError(error);
      })
      .finally(() => {
        void refetchSeating();
      });
  };
  if (undo.kind === 'done' || undo.kind === 'conflict') {
    return (
      <div data-undone className="flex flex-col gap-3 rounded-md border-2 border-line-strong bg-surface p-4">
        {/* Announced once through the live announcer when the undo ends (not a live region too). */}
        <p className={undo.kind === 'conflict' ? 'text-warning-fg' : 'font-semibold'}>
          {undo.kind === 'conflict' ? t('seatingAi.undo.conflict') : t('seatingAi.undo.done')}
          {undo.kind === 'done' && undo.skipped > 0 && ` ${skippedText(undo.skipped)}`}
        </p>
        <Link to={`/weddings/${wedding.id}/seating`} className={`${primaryLink} self-start`}>
          {t('seatingAi.apply.open')}
        </Link>
      </div>
    );
  }
  return (
    <div role="status" data-applied className="flex flex-col gap-3 rounded-md border-2 border-success-fg bg-success-subtle p-4">
      <h3 ref={heading} tabIndex={-1} className="text-xl font-semibold">
        <span aria-hidden="true">✓ </span>
        {t('seatingAi.apply.heading')}
      </h3>
      <p className="font-semibold">{appliedText(t, result, mode)}</p>
      {result.skipped.length > 0 && (
        <div className="flex flex-col gap-1">
          <p>{mode === 'FIX_WARNINGS' ? t('seatingAi.apply.keptHeading') : t('seatingAi.apply.skippedHeading')}</p>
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
      <div className="flex flex-wrap items-center gap-3">
        <Link to={`/weddings/${wedding.id}/seating`} className={primaryLink}>
          {t('seatingAi.apply.open')}
        </Link>
        {(canUndo || undo.kind === 'working') && (
          <Button isPending={undo.kind === 'working'} onPress={runUndo} className={secondaryButton}>
            {undo.kind === 'working' ? t('seatingAi.undo.working') : t('seatingAi.undo.button')}
          </Button>
        )}
      </div>
      {canUndo && <p className="text-sm text-fg-muted">{fix ? t('seatingAi.undo.hintFix') : t('seatingAi.undo.hint')}</p>}
    </div>
  );
}
