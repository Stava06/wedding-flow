import { useEffect, useRef, type ReactNode } from 'react';
import { useLocation } from 'react-router';
import { useI18n } from '../i18n/I18nProvider';
import type { MessageKey } from '../i18n/locale';
import { useAnnounce } from './LiveRegions';
import { useIsInitialLocation } from './navigation';

/**
 * A page: sets `document.title` (2.4.2) and, after a client-side navigation, moves focus to the
 * `<h1>` and announces the title politely (ACCESSIBILITY_AND_I18N §1 "Route changes").
 *
 * The page header pattern (D-117, design part B): an optional way back (`back`: a breadcrumb or a
 * "Back to …" link) above the title, the title in the display face, an optional one-line description,
 * and the page's actions at the end of the header row, the primary one first (full width on a phone). A hairline separates the
 * header from the content on every page, so each screen starts the same way. The title and the
 * content rise in once when the page mounts (`wf-enter`, styles/motion.css).
 */
export function Page({
  titleKey,
  title: titleText,
  description,
  actions,
  back,
  children,
}: {
  titleKey: MessageKey;
  title?: string | undefined;
  description?: ReactNode;
  actions?: ReactNode;
  /** A breadcrumb or a back link, shown above the title. */
  back?: ReactNode;
  children?: ReactNode;
}) {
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
    <div className="wf-enter flex flex-col gap-6">
      <div className="flex flex-col gap-3 border-b border-line-subtle pb-5">
        {back}
        <div className="flex flex-wrap items-end justify-between gap-x-6 gap-y-4">
          <div className="flex min-w-0 flex-col gap-1">
            <h1 ref={heading} tabIndex={-1} className="font-display text-2xl font-medium tracking-tight text-balance sm:text-3xl">
              {title}
            </h1>
            {description !== undefined && <p className="max-w-measure text-fg-muted text-pretty">{description}</p>}
          </div>
          {actions !== undefined && <div className="flex w-full flex-wrap items-center gap-2 sm:w-auto">{actions}</div>}
        </div>
      </div>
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
