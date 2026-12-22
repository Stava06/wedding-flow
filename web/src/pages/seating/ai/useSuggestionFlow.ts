import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router';
import {
  createSeatingSuggestion,
  discardSeatingSuggestion,
  getGetSeatingSuggestionQueryKey,
  getListSeatingSuggestionsQueryKey,
  getSeatingSuggestion,
  listSeatingSuggestions,
} from '../../../api/generated/endpoints/seating/seating';
import type { AppliedSeatingSuggestion, SeatingSuggestion, SeatingSuggestionSummary } from '../../../api/generated/model';
import { ApiProblemError } from '../../../api/http/problem';
import { failureKey, isActive, pollInterval, SUGGESTIONS_PER_DAY, type SuggestionMode } from '../../../api/seatingAi';
import { useI18n } from '../../../i18n/I18nProvider';
import { useAnnounce } from '../../../shell/LiveRegions';
import { useActionError } from '../../../shell/useActionError';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import type { SeatingCommand } from '../history';

/** What the page shows next to a draft that could not be applied or was applied. */
export type Outcome = { kind: 'applied'; result: AppliedSeatingSuggestion; command?: SeatingCommand | undefined } | { kind: 'outdated' } | { kind: 'gone' };

/** The guided flow's steps (UX.md §6.10a): 1 preferences (optional), 2 create a draft, 3 review and apply. */
export type Step = 1 | 2 | 3;

export interface SuggestionFlow {
  /** The suggestion in the URL (`?suggestion=<id>`), once loaded. */
  current: SeatingSuggestion | undefined;
  /** The suggestion in the URL no longer exists (404). */
  gone: boolean;
  outcome: Outcome | undefined;
  setOutcome: (outcome: Outcome | undefined) => void;
  history: readonly SeatingSuggestionSummary[];
  refetchHistory: () => void;
  refetchCurrent: () => void;
  starting: boolean;
  startError: string | undefined;
  start: (mode: SuggestionMode) => void;
  discard: (target: SeatingSuggestion, message: string) => void;
  show: (id: string | null) => void;
  /** Step 3 when there is a draft to review or a result to show; step 2 otherwise. */
  step: 2 | 3;
  /** The suggestion in the URL is still loading (a reload or a link). */
  loading: boolean;
}

/**
 * The suggestion's state for the AI seating assistant (UX.md §6.10a, SEAT-20…22): the suggestion in
 * the URL (polled while it runs), the latest runs, create, discard, and what happened on apply.
 * The API calls, the polling and every 409 message are the ones of the first web PR (#91).
 */
export function useSuggestionFlow(refetchSeating: () => Promise<unknown>): SuggestionFlow {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const queryClient = useQueryClient();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const [search, setSearch] = useSearchParams();
  const suggestionId = search.get('suggestion');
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

  // Announce a run's end once, and only for the run that was running: opening a past draft while
  // another run is in progress must not say "ready" (PR #91 review follow-up).
  const last = useRef<{ id: string; status: SeatingSuggestion['status'] } | undefined>(undefined);
  const refetchList = history.refetch;
  useEffect(() => {
    if (current === undefined) return;
    const before = last.current;
    if (before !== undefined && before.id === current.id && isActive(before.status) && !isActive(current.status)) {
      if (current.status === 'READY') announce(t('seatingAi.progress.ready'));
      else if (current.status === 'FAILED') announce(t(failureKey(current.errorCode)), 'assertive');
      void refetchList();
    }
    last.current = { id: current.id, status: current.status };
  }, [current, announce, t, refetchList]);

  const start = (mode: SuggestionMode) => {
    setStartError(undefined);
    setOutcome(undefined);
    setStarting(true);
    createSeatingSuggestion(wedding.id, { mode })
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
        show(null);
        queryClient.removeQueries({ queryKey: getGetSeatingSuggestionQueryKey(wedding.id, target.id) });
        announce(message);
        void history.refetch();
      })
      .catch(onActionError);
  };

  const step: 2 | 3 = outcome?.kind === 'applied' || current?.status === 'READY' || current?.status === 'APPLIED' ? 3 : 2;
  return {
    current,
    gone,
    outcome,
    setOutcome,
    history: history.data?.items ?? [],
    refetchHistory: () => {
      void history.refetch();
    },
    refetchCurrent: () => {
      void suggestion.refetch();
    },
    starting,
    startError,
    start,
    discard,
    show,
    step,
    loading: suggestionId !== null && current === undefined && !gone && !suggestion.isError,
  };
}
