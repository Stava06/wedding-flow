// Cache helpers for the wedding screens (UX.md §8.4: after a successful write, the affected
// queries are invalidated at once, so the writer sees the result and the partner within a poll).
import { useQueryClient } from '@tanstack/react-query';
import { useCallback, useMemo } from 'react';
import { getGetMeQueryKey } from './generated/endpoints/wedding/wedding';

export function weddingPath(weddingId: string, sub = ''): string {
  return `/weddings/${weddingId}${sub === '' ? '' : `/${sub}`}`;
}

function isWeddingQuery(queryKey: readonly unknown[], weddingId: string): boolean {
  const first = queryKey[0];
  const prefix = `/api/v1/weddings/${weddingId}`;
  return typeof first === 'string' && (first === prefix || first.startsWith(`${prefix}/`));
}

export function useRefresh() {
  const queryClient = useQueryClient();
  /** Every query of one wedding (details, members, invites, meal options). */
  const wedding = useCallback(
    (weddingId: string) => queryClient.invalidateQueries({ predicate: (query) => isWeddingQuery(query.queryKey, weddingId) }),
    [queryClient],
  );
  /** `getMe`: its wedding list changes on create, delete, leave, accept and status changes. */
  const me = useCallback(() => queryClient.invalidateQueries({ queryKey: getGetMeQueryKey() }), [queryClient]);
  /** A deleted or left wedding: drop its cached data so nothing stale is shown again. */
  const forget = useCallback(
    (weddingId: string) => {
      queryClient.removeQueries({ predicate: (query) => isWeddingQuery(query.queryKey, weddingId) });
    },
    [queryClient],
  );
  return useMemo(() => ({ wedding, me, forget }), [wedding, me, forget]);
}
