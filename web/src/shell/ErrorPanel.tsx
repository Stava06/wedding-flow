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
export function ErrorPanel({
  error,
  onRetry,
  messageKey,
}: {
  error: unknown;
  onRetry: () => void;
  /** Overrides the message chosen from the error. */
  messageKey?: MessageKey;
}) {
  const { t, rich } = useI18n();
  const traceId = error instanceof ApiProblemError ? error.problem.traceId : undefined;
  return (
    <div className="flex flex-col items-start gap-3 rounded-md border border-line-strong bg-danger-subtle p-4">
      {/* Only the message is announced, not the button and the reference. */}
      <p role="alert" className="text-danger-fg">
        {t(messageKey ?? messageKeyFor(error))}
      </p>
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
