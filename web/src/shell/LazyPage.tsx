import { Suspense, type ReactNode } from 'react';
import { useLocation } from 'react-router';
import { useI18n } from '../i18n/I18nProvider';
import { PortalMain } from './PortalMain';

/** Shown while a lazily loaded route's code arrives (the rarely visited screens are split out). */
function RouteLoading() {
  const { t } = useI18n();
  return (
    <div aria-busy="true" className="flex flex-col gap-3">
      <p className="text-fg-muted">{t('shell.loadingPage')}</p>
      <div aria-hidden="true" className="h-8 w-full max-w-narrow rounded-md bg-sunken" />
    </div>
  );
}

/** Wraps a `React.lazy` page in a Suspense boundary with the loading skeleton. */
export function LazyPage({ children }: { children: ReactNode }) {
  return <Suspense fallback={<RouteLoading />}>{children}</Suspense>;
}

/**
 * The root route's fallback while the first route's lazy chunks load (app/routes.tsx). On `/` it is
 * the landing page's empty canvas (the page has no chrome of its own until it arrives, so nothing
 * jumps); elsewhere it is the portal's frame, a top bar's height and the loading skeleton in the
 * main column, where the top bar and the page then draw.
 */
export function RouteHydrateFallback() {
  const { t } = useI18n();
  if (useLocation().pathname === '/') {
    return (
      <div aria-busy="true" className="min-h-dvh bg-app">
        <p className="sr-only">{t('shell.loadingPage')}</p>
      </div>
    );
  }
  return (
    <div className="flex min-h-dvh flex-col bg-app text-fg">
      <div aria-hidden="true" className="h-topbar shrink-0 border-b border-line-subtle" />
      <PortalMain>
        <RouteLoading />
      </PortalMain>
    </div>
  );
}
