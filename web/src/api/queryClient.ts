import { QueryClient } from '@tanstack/react-query';
import { ApiProblemError } from './http/problem';

/** Statuses worth retrying for a read (UX.md §7 "Network error", §8.2). 4xx answers won't change. */
function isRetryableRead(error: unknown): boolean {
  if (!(error instanceof ApiProblemError)) return true; // network error
  return error.status >= 500 || error.status === 408;
}

export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        // Reads: TanStack's default 3 attempts with backoff, but only for transient failures.
        retry: (failureCount, error) => failureCount < 3 && isRetryableRead(error),
        // Polling (A-11, D-58) runs only while the tab is visible (UX.md §4).
        refetchIntervalInBackground: false,
        refetchOnWindowFocus: true,
      },
      mutations: {
        // Writes are never auto-retried here; the fetch wrapper does the single D-36 retry on 503.
        retry: false,
      },
    },
  });
}
