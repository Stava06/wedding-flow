import { Button } from 'react-aria-components';
import { useRouteError } from 'react-router';
import { primaryButton } from '../components/buttons';
import { useI18n } from '../i18n/I18nProvider';
import { Page } from './Page';

/**
 * A lazily loaded route's code didn't arrive. Typical after a deploy: an open tab still runs the old
 * main chunk and asks for chunk hashes that no longer exist. Browsers word it differently.
 */
export function isChunkLoadError(error: unknown): boolean {
  if (!(error instanceof Error)) return false;
  return /dynamically imported module|Importing a module script failed|Loading chunk|module script/i.test(error.message);
}

function RouteErrorBody() {
  const { t } = useI18n();
  const error = useRouteError();
  return (
    <div className="flex flex-col items-start gap-3 rounded-lg border border-danger-fg/30 bg-danger-subtle p-5">
      {/* Never the error's own text or stack: it's internal and not translated (UX.md §4). */}
      <p role="alert" className="text-danger-fg">
        {t(isChunkLoadError(error) ? 'routeError.chunk' : 'routeError.other')}
      </p>
      <Button
        className={primaryButton}
        onPress={() => {
          window.location.reload();
        }}
      >
        {t('routeError.reload')}
      </Button>
    </div>
  );
}

/** `errorElement` of a page route: rendered inside the shell, in place of the page. */
export function RouteError() {
  return (
    <Page titleKey="routeError.title">
      <RouteErrorBody />
    </Page>
  );
}

/**
 * `errorElement` of the root route, the last resort: outside the shell's providers, so it renders
 * its own landmark and heading instead of `Page`.
 */
export function RootRouteError() {
  const { t } = useI18n();
  return (
    <main className="mx-auto flex max-w-content flex-col gap-4 p-6">
      <h1 className="font-display text-2xl font-medium tracking-tight">{t('routeError.title')}</h1>
      <RouteErrorBody />
    </main>
  );
}
