import { useCallback } from 'react';
import { ApiProblemError } from '../api/http/problem';
import { actionErrorMessage, traceIdOf } from '../api/problemMessages';
import { useRefresh } from '../api/weddings';
import { useI18n } from '../i18n/I18nProvider';
import { useToast } from './Toasts';

/**
 * The common reaction to a failed action (UX.md §7), after the screen handled its own codes:
 * an error toast with the catalog text (and the `traceId` for 5xx), plus a refetch where the
 * answer means our data is stale: 403 `ROLE` (the role may have changed), 409 `wedding-archived`
 * (switch to read-only, §5.2), 404 (deleted meanwhile). A 401 is the session handler's (§8.3).
 */
export function useActionError(weddingId?: string) {
  const { t } = useI18n();
  const toast = useToast();
  const refresh = useRefresh();
  return useCallback(
    (error: unknown) => {
      if (error instanceof ApiProblemError && error.status === 401) return;
      const message = actionErrorMessage(error);
      const traceId = error instanceof ApiProblemError && error.status >= 500 ? traceIdOf(error) : undefined;
      toast('error', t(message.key, message.values), { traceId });
      if (error instanceof ApiProblemError && ['ROLE', 'WEDDING_ARCHIVED', 'WEDDING_NOT_PLANNING', 'NOT_FOUND'].includes(error.code)) {
        if (weddingId !== undefined) void refresh.wedding(weddingId);
        void refresh.me();
      }
    },
    [t, toast, refresh, weddingId],
  );
}
