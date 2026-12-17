import { Button } from 'react-aria-components';
import { ApiNetworkError, ApiProblemError } from '../api/http/problem';
import { useI18n } from '../i18n/I18nProvider';
import type { MessageKey } from '../i18n/locale';

function messageKeyFor(error: unknown): MessageKey {
  if (error instanceof ApiNetworkError) return 'error.network';
  if (error instanceof ApiProblemError && error.status >= 500) return 'error.server';
  return 'error.generic';
}

/**
 * The page-level error state of UX.md §4: a message chosen by the error (never the Problem's
 * `title`/`detail`, §7), "Try again", and the `traceId` for support.
 */
export function ErrorPanel({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const { t, rich } = useI18n();
  const traceId = error instanceof ApiProblemError ? error.problem.traceId : undefined;
  return (
    <div role="alert" className="flex flex-col items-start gap-3 rounded-md border border-line-strong bg-danger-subtle p-4">
      <p className="text-danger-fg">{t(messageKeyFor(error))}</p>
      <Button
        onPress={onRetry}
        className="min-h-control rounded-md bg-accent px-4 font-medium text-on-accent data-hovered:bg-accent-hover"
      >
        {t('error.tryAgain')}
      </Button>
      {traceId !== undefined && <p className="font-mono text-xs text-fg-muted">{rich('error.reference', { traceId })}</p>}
    </div>
  );
}
