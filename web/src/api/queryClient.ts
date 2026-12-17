import { QueryClient } from '@tanstack/react-query';
import { ApiProblemError } from './http/problem';

/**
 * Whether TanStack Query retries a failed read (UX.md §7 "Network error", §8.2): up to 3 attempts
 * for network errors and transient 5xx. Never for 4xx (the answer won't change) and never for 503:
 * apiFetch already did the single D-36 retry, or the server asked for a longer wait.
 */
export function shouldRetryRead(failureCount: number, error: unknown): boolean {
  if (failureCount >= 3) return false;
  if (!(error instanceof ApiProblemError)) return true; // network error
  if (error.status === 408) return true;
  return error.status >= 500 && error.status !== 501 && error.status !== 503;
}

export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        // Reads: TanStack's backoff, only for transient failures.
        retry: shouldRetryRead,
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
