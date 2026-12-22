import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useId, useMemo, useState } from 'react';
import { Button } from 'react-aria-components';
import {
  getGetSeatingPlanQueryKey,
  getGetSeatingPreferencesQueryKey,
  getSeatingPlan,
  getSeatingPreferences,
} from '../../../api/generated/endpoints/seating/seating';
import { getListTagsQueryKey, listTags } from '../../../api/generated/endpoints/guest/guest';
import type { SeatingPlan, SeatingPreferences, SeatingTable, Tag } from '../../../api/generated/model';
import { sortTables } from '../../../api/seating';
import { isActive, planHasWarnings, type SuggestionMode } from '../../../api/seatingAi';
import { secondaryButton } from '../../../components/buttons';
import { useI18n } from '../../../i18n/I18nProvider';
import { ErrorPanel } from '../../../shell/ErrorPanel';
import { BackLink } from '../../../components/BackLink';
import { Page } from '../../../shell/Page';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { CreateStep } from './CreateStep';
import { HistoryDisclosure } from './HistoryDisclosure';
import { PreferencesSection } from './PreferencesSection';
import { hasPreferences, preferencesSummary } from './preferencesSummary';
import { ReviewStep } from './ReviewStep';
import { AWAY, StepSection, type StepState } from './StepSection';
import { useSuggestionFlow } from './useSuggestionFlow';
import type { SeatingHistory } from '../history';
import { useSeatingHistory } from '../historyStore';

/**
 * The AI seating assistant (`/weddings/:wid/seating/suggest`, UX.md §6.10a, SEAT-18…22,
 * D-101…D-104), laid out as a guided flow after the owner's feedback (D-114, 2026-12-21: "its hard
 * to understand how to use this page"): a one-sentence header, then three numbered steps, one of
 * them current: **1 Tell it what matters** (optional, closed by default, with a summary line),
 * **2 Create a draft** (the mode as two radio cards and the one primary button; progress; failure),
 * **3 Review and apply** (the draft as table cards, Apply and Discard in a sticky bar, the result),
 * and the history closed at the bottom. Nothing is written to the seating plan before "Apply"
 * (D-103). Guest names come from the plan, never from the suggestion (D-102). VIEWERs see
 * everything read-only. No drag and drop here, so editors can use it at any width.
 */
export function SeatingSuggestPage() {
  const { t, locale } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const canEdit = permissions.canEdit;
  const plan = useQuery({ queryKey: getGetSeatingPlanQueryKey(wedding.id), queryFn: ({ signal }) => getSeatingPlan(wedding.id, { signal }) });
  const preferences = useQuery({
    queryKey: getGetSeatingPreferencesQueryKey(wedding.id),
    queryFn: ({ signal }) => getSeatingPreferences(wedding.id, { signal }),
  });
  const tags = useQuery({ queryKey: getListTagsQueryKey(wedding.id), queryFn: ({ signal }) => listTags(wedding.id, { signal }) });
  const tables = useMemo(() => sortTables(plan.data?.tables ?? [], locale), [plan.data?.tables, locale]);

  /** Every seating query of this wedding: the plan, attention, preferences and suggestions. */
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
  const refetchPreferences = useCallback(
    () => queryClient.invalidateQueries({ queryKey: getGetSeatingPreferencesQueryKey(wedding.id) }),
    [queryClient, wedding.id],
  );
  const flow = useSuggestionFlow(refetchSeating);
  // The wedding's undo history (D-110), shared with the seating page: an AI apply is one step of it.
  const history = useSeatingHistory(wedding.id);

  const failed = (plan.isError && plan.data === undefined) || (preferences.isError && preferences.data === undefined);
  if (failed) {
    return (
      <Page titleKey="seatingAi.title" back={<BackLink to={`/weddings/${wedding.id}/seating`}>{t('seatingSetup.back')}</BackLink>}>
        <ErrorPanel
          error={plan.error ?? preferences.error}
          onRetry={() => {
            void plan.refetch();
            void preferences.refetch();
          }}
        />
      </Page>
    );
  }
  if (plan.data === undefined || preferences.data === undefined) {
    return (
      <Page titleKey="seatingAi.title" back={<BackLink to={`/weddings/${wedding.id}/seating`}>{t('seatingSetup.back')}</BackLink>}>
        <p aria-busy="true" className="text-fg-muted">
          {t('seating.loading')}
        </p>
      </Page>
    );
  }
  return (
    <Page
      titleKey="seatingAi.title"
      back={<BackLink to={`/weddings/${wedding.id}/seating`}>{t('seatingSetup.back')}</BackLink>}
      description={
        <>
          {t('seatingAi.intro')} <strong className="font-semibold text-fg">{t('seatingAi.safe')}</strong>
        </>
      }
    >
      <Steps
        flow={flow}
        plan={plan.data}
        preferences={preferences.data}
        tables={tables}
        tags={tags.data ?? []}
        canEdit={canEdit}
        refetchPreferences={refetchPreferences}
        refetchSeating={refetchSeating}
        history={history}
      />
    </Page>
  );
}

function Steps({
  flow,
  plan,
  preferences,
  tables,
  tags,
  canEdit,
  refetchPreferences,
  refetchSeating,
  history,
}: {
  flow: ReturnType<typeof useSuggestionFlow>;
  plan: SeatingPlan;
  preferences: SeatingPreferences;
  tables: readonly SeatingTable[];
  tags: readonly Tag[];
  canEdit: boolean;
  refetchPreferences: () => Promise<unknown>;
  refetchSeating: () => Promise<unknown>;
  history: SeatingHistory;
}) {
  const { t } = useI18n();
  const panelId = useId();
  const [prefsOpen, setPrefsOpen] = useState(false);
  // Fill empty seats when someone is already seated, Start over when no one is.
  const [mode, setMode] = useState<SuggestionMode>(() => (plan.guests.some((guest) => guest.tableId !== null) ? 'FILL_EMPTY' : 'START_OVER'));
  const available = preferences.aiSuggestionsAvailable;
  const running = flow.current !== undefined && isActive(flow.current.status);
  // Step 1 is current only while it's open and nothing is running or waiting for review.
  const current: 1 | 2 | 3 = flow.step === 3 ? 3 : prefsOpen && !running ? 1 : 2;
  const state = (step: 1 | 2 | 3): StepState => {
    if (step === current) return 'current';
    if (step === 1) return hasPreferences(preferences) ? 'done' : 'upcoming';
    return step < current ? 'done' : 'upcoming';
  };
  // Focus follows the flow: to step 3 when a draft is ready, to step 2 when a run starts, ends
  // without a draft (failed, cancelled) or the draft is discarded.
  // Loading the suggestion of a reload or a link moves nothing.
  const focus2 = flow.loading ? null : flow.step === 2 ? (running ? 'running' : 'idle') : AWAY;
  const focus3 = flow.loading ? null : flow.step === 3 ? 'here' : AWAY;
  const summary = preferencesSummary(t, preferences);

  return (
    <>
      {flow.gone && (
        <p role="alert" className="rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
          {t('seatingAi.gone')}
        </p>
      )}
      <ol aria-label={t('seatingAi.steps')} className="flex flex-col gap-4">
        <StepSection
          number={1}
          title={t('seatingAi.prefs.heading')}
          state={state(1)}
          optional
          aside={
            <Button
              aria-expanded={prefsOpen}
              aria-controls={panelId}
              onPress={() => {
                setPrefsOpen((open) => !open);
              }}
              className={secondaryButton}
            >
              {prefsOpen ? t('seatingAi.prefs.hide') : canEdit ? t('seatingAi.prefs.show') : t('seatingAi.prefs.showReadOnly')}
            </Button>
          }
        >
          {!prefsOpen && (
            <p data-prefs-summary className="text-fg-muted">
              {summary}
            </p>
          )}
          <div id={panelId} hidden={!prefsOpen}>
            <PreferencesSection preferences={preferences} plan={plan} tables={tables} tags={tags} canEdit={canEdit} refetch={refetchPreferences} />
          </div>
        </StepSection>
        <StepSection number={2} title={t('seatingAi.create.heading')} state={state(2)} focusKey={focus2}>
          <CreateStep flow={flow} available={available} canEdit={canEdit} mode={mode} onMode={setMode} warnings={planHasWarnings(plan)} />
        </StepSection>
        <StepSection number={3} title={t('seatingAi.review.heading')} state={state(3)} focusKey={focus3}>
          <ReviewStep flow={flow} plan={plan} tables={tables} canEdit={canEdit} refetchSeating={refetchSeating} history={history} />
        </StepSection>
      </ol>
      <HistoryDisclosure items={flow.history} currentId={flow.current?.id ?? null} onOpen={flow.show} />
    </>
  );
}
