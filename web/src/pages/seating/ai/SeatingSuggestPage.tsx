import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useMemo } from 'react';
import { Link } from 'react-router';
import {
  getGetSeatingPlanQueryKey,
  getGetSeatingPreferencesQueryKey,
  getSeatingPlan,
  getSeatingPreferences,
} from '../../../api/generated/endpoints/seating/seating';
import { getListTagsQueryKey, listTags } from '../../../api/generated/endpoints/guest/guest';
import { sortTables } from '../../../api/seating';
import { linkClass } from '../../../components/buttons';
import { useI18n } from '../../../i18n/I18nProvider';
import { ErrorPanel } from '../../../shell/ErrorPanel';
import { Page } from '../../../shell/Page';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { PreferencesSection } from './PreferencesSection';
import { SuggestSection } from './SuggestSection';

/** Editing needs 768 px or more, as on the seating page (PRD §6). */
const EDIT_MIN_WIDTH = '(min-width: 48rem)';

function useWide(): boolean {
  return typeof window.matchMedia === 'function' ? window.matchMedia(EDIT_MIN_WIDTH).matches : true;
}

/**
 * The AI seating assistant (`/weddings/:wid/seating/suggest`, UX.md §6.10a, SEAT-18…22,
 * D-101…D-104). Owner request, 2026-12-21: "I want AI agent that suggest the first seating by all
 * data he has from owners. then, they can change and work on his suggestion." Two parts, side by
 * side at 1024 px and wider: the couple's **preferences** (rules, pins, instructions) and
 * **suggest** (mode, progress, the draft's preview, apply or discard, recent runs). Nothing is
 * written to the seating plan before "Apply" (D-103). Guest names come from the plan, never from
 * the suggestion (D-102). VIEWERs see everything read-only.
 */
export function SeatingSuggestPage() {
  const { t, locale } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const wide = useWide();
  const canEdit = permissions.canEdit && wide;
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

  const failed = (plan.isError && plan.data === undefined) || (preferences.isError && preferences.data === undefined);
  if (failed) {
    return (
      <Page titleKey="seatingAi.title">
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
      <Page titleKey="seatingAi.title">
        <p aria-busy="true" className="text-fg-muted">
          {t('seating.loading')}
        </p>
      </Page>
    );
  }

  return (
    <Page titleKey="seatingAi.title">
      <p>
        <Link to={`/weddings/${wedding.id}/seating`} className={linkClass}>
          {t('seatingSetup.back')}
        </Link>
      </p>
      <p className="max-w-content">{t('seatingAi.intro')}</p>
      <div className="grid gap-8 lg:grid-cols-[minmax(18rem,26rem)_1fr]">
        <PreferencesSection
          preferences={preferences.data}
          plan={plan.data}
          tables={tables}
          tags={tags.data ?? []}
          canEdit={canEdit}
          refetch={refetchPreferences}
        />
        <SuggestSection
          available={preferences.data.aiSuggestionsAvailable}
          plan={plan.data}
          tables={tables}
          canEdit={canEdit}
          refetchSeating={refetchSeating}
        />
      </div>
    </Page>
  );
}
