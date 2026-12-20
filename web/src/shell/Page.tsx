import { useEffect, useRef, type ReactNode } from 'react';
import { useLocation } from 'react-router';
import { useI18n } from '../i18n/I18nProvider';
import type { MessageKey } from '../i18n/locale';
import { useAnnounce } from './LiveRegions';
import { useIsInitialLocation } from './navigation';

/**
 * A page: sets `document.title` (2.4.2) and, after a client-side navigation, moves focus to the
 * `<h1>` and announces the title politely (ACCESSIBILITY_AND_I18N §1 "Route changes").
 */
export function Page({ titleKey, title: titleText, children }: { titleKey: MessageKey; title?: string | undefined; children?: ReactNode }) {
  const { t } = useI18n();
  // `title` overrides the catalog text with a record's name (a household); `titleKey` is the fallback.
  const title = titleText ?? t(titleKey);
  const heading = useRef<HTMLHeadingElement>(null);
  const announce = useAnnounce();
  const isInitial = useIsInitialLocation();
  const { pathname } = useLocation();

  useEffect(() => {
    document.title = t('document.title', { page: title });
  }, [t, title]);

  useEffect(() => {
    if (isInitial) return;
    heading.current?.focus();
    announce(title);
    // Only a path change is a navigation; query-string changes (filters) must not move focus.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pathname]);

  return (
    <div className="flex flex-col gap-4">
      <h1 ref={heading} tabIndex={-1} className="text-2xl font-semibold">
        {title}
      </h1>
      {children}
    </div>
  );
}

export function PlaceholderPage({ titleKey }: { titleKey: MessageKey }) {
  const { t } = useI18n();
  return (
    <Page titleKey={titleKey}>
      <p className="text-fg-muted">{t('placeholder.body')}</p>
    </Page>
  );
}
