import { useEffect, useState } from 'react';
import { Button, Label, ProgressBar, RadioButton, RadioField, RadioGroup, Text } from 'react-aria-components';
import { Link } from 'react-router';
import type { SeatingSuggestion } from '../../../api/generated/model';
import { failureKey, isActive, retryable, SLOW_RUN_AFTER_MS, SUGGESTION_MODES, SUGGESTIONS_PER_DAY, type SuggestionMode } from '../../../api/seatingAi';
import { primaryButton, secondaryButton, secondaryLink } from '../../../components/buttons';
import { useI18n } from '../../../i18n/I18nProvider';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import type { SuggestionFlow } from './useSuggestionFlow';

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
 * Step 2, "Create a draft" (UX.md §6.10a): the modes as radio cards ("Fix warnings", SEAT-23, only
 * while the plan has warnings), the one primary button,
 * the running job with Cancel, or the failed run with "Try again". When the server has no AI
 * provider it says how to turn it on instead. Once there is a draft (step 3) it shrinks to one
 * line, with a button to make another one.
 */
export function CreateStep({
  flow,
  available,
  canEdit,
  mode,
  onMode,
  warnings,
}: {
  flow: SuggestionFlow;
  available: boolean;
  canEdit: boolean;
  mode: SuggestionMode;
  onMode: (mode: SuggestionMode) => void;
  /** SEAT-23: the plan has warnings, so "Fix warnings" is offered. */
  warnings: boolean;
}) {
  const { t } = useI18n();
  const { current, step } = flow;
  // "Create another draft" opens the chooser for the draft on show; a new draft closes it again.
  const [anotherFor, setAnotherFor] = useState<string>();
  const another = current !== undefined && anotherFor === current.id;
  const running = current !== undefined && isActive(current.status);

  if (running) {
    return (
      <Progress
        suggestion={current}
        canEdit={canEdit}
        onCancel={() => {
          flow.discard(current, t('seatingAi.progress.cancelled'));
        }}
      />
    );
  }
  const failed =
    current?.status === 'FAILED' ? (
      <Failed
        suggestion={current}
        canRetry={canEdit && available}
        onRetry={() => {
          flow.start(current.mode);
        }}
      />
    ) : null;
  const startError =
    flow.startError === undefined ? null : (
      <p role="alert" className="text-danger-fg">
        {flow.startError}
      </p>
    );
  if (!available) {
    return (
      <div className="flex flex-col gap-4">
        {failed}
        <div className="flex flex-col gap-2 rounded-md bg-info-subtle p-4 text-info-fg">
          <p className="font-semibold">{t('seatingAi.offPage.heading')}</p>
          <p>{t('seatingAi.offPage.body')}</p>
          <p className="text-sm">{t('seatingAi.offPage.owner', { setting: 'WF_SEATING_AI_PROVIDER', claude: 'claude', ollama: 'ollama' })}</p>
        </div>
        {startError}
      </div>
    );
  }
  if (!canEdit) {
    return (
      <div className="flex flex-col gap-4">
        {failed}
        <p className="text-fg-muted">{t('seatingAi.create.viewOnly')}</p>
        {startError}
      </div>
    );
  }
  if (step === 3 && !another) {
    return (
      <div className="flex flex-col gap-3">
        <div className="flex flex-col items-start gap-3 sm:flex-row sm:items-center">
          <p className="min-w-0 flex-1 text-fg-muted">
            {flow.outcome?.kind === 'applied' || current?.status === 'APPLIED' ? t('seatingAi.create.applied') : t('seatingAi.create.made')}
          </p>
          <Button
            onPress={() => {
              setAnotherFor(current?.id);
            }}
            className={secondaryButton}
          >
            {t('seatingAi.create.another')}
          </Button>
        </div>
        {startError}
      </div>
    );
  }
  const modes = warnings ? SUGGESTION_MODES : SUGGESTION_MODES.filter((value) => value !== 'FIX_WARNINGS');
  // A mode no longer offered (the warnings were fixed meanwhile) falls back to Fill empty seats.
  const chosen = modes.includes(mode) ? mode : 'FILL_EMPTY';
  return (
    <div className="flex flex-col gap-4">
      {failed}
      <ModeChooser
        modes={modes}
        mode={chosen}
        onMode={onMode}
        starting={flow.starting}
        onStart={() => {
          flow.start(chosen);
        }}
      />
      {startError}
    </div>
  );
}

function ModeChooser({
  modes,
  mode,
  onMode,
  starting,
  onStart,
}: {
  modes: readonly SuggestionMode[];
  mode: SuggestionMode;
  onMode: (mode: SuggestionMode) => void;
  starting: boolean;
  onStart: () => void;
}) {
  const { t } = useI18n();
  return (
    <div className="flex flex-col gap-4">
      <RadioGroup
        value={mode}
        onChange={(value) => {
          onMode(modes.find((candidate) => candidate === value) ?? 'FILL_EMPTY');
        }}
        className="flex flex-col gap-2"
      >
        <Label className="font-medium">{t('seatingAi.mode.label')}</Label>
        <div className={`grid gap-3 md:grid-cols-2 ${modes.length > 2 ? 'lg:grid-cols-3' : ''}`}>
          {modes.map((value) => (
            <RadioField
              key={value}
              value={value}
              className="flex flex-col gap-1 rounded-md border-2 border-line-strong p-3 has-checked:border-accent has-checked:bg-selected sm:p-4"
            >
              <RadioButton className="group flex min-h-target-min cursor-default items-center gap-3 text-lg font-semibold">
                <span
                  aria-hidden="true"
                  className="inline-flex size-5 shrink-0 items-center justify-center rounded-full border-2 border-line-strong bg-canvas group-data-selected:border-accent"
                >
                  <span className="hidden size-2 rounded-full bg-accent group-data-selected:inline-block" />
                </span>
                {t(`seatingAi.mode.${value}`)}
              </RadioButton>
              <Text slot="description" className="flex flex-col gap-1 ps-8 text-sm sm:text-md">
                <span>{t(`seatingAi.mode.${value}.help`)}</span>
                <span className="hidden text-sm text-fg-muted sm:inline">{t(`seatingAi.mode.${value}.when`)}</span>
              </Text>
            </RadioField>
          ))}
        </div>
      </RadioGroup>
      <div className="flex flex-wrap items-center gap-3">
        <Button isPending={starting} onPress={onStart} className={primaryButton}>
          {starting ? t('form.working') : t('seatingAi.start.button')}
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
    <div className="flex flex-col gap-3 rounded-md border border-line-strong bg-surface p-4">
      <ProgressBar isIndeterminate aria-label={t('seatingAi.progress.label')} className="flex flex-col gap-2">
        <div className="h-2 w-full overflow-hidden rounded-full bg-sunken">
          <div className="h-full w-1/3 animate-pulse rounded-full bg-accent" />
        </div>
      </ProgressBar>
      <p aria-live="polite" className="text-lg font-semibold">
        {label}
        {elapsed >= SLOW_RUN_AFTER_MS && <span className="block text-md font-regular">{t('seatingAi.progress.slow')}</span>}
      </p>
      <p>{t('seatingAi.progress.wait')}</p>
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

function Failed({ suggestion, canRetry, onRetry }: { suggestion: SeatingSuggestion; canRetry: boolean; onRetry: () => void }) {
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
        {canRetry && retryable(suggestion.errorCode) && (
          <Button onPress={onRetry} className={secondaryButton}>
            {t('seatingAi.failed.retry', { mode: t(`seatingAi.mode.${suggestion.mode}`) })}
          </Button>
        )}
      </div>
    </div>
  );
}
