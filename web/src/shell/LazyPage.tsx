import { Suspense, type ReactNode } from 'react';
import { useI18n } from '../i18n/I18nProvider';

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
