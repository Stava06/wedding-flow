import { Outlet, useLocation } from 'react-router';
import { useI18n } from '../i18n/I18nProvider';
import { RingsMark } from './icons';
import { MAIN_ID, SkipLink } from './SkipLink';

/**
 * Minimal shell for public pages (`/`, `/rsvp`, `/invite`, `/signed-out`, not found; UX.md §3):
 * product name and content, no portal navigation or account menu. The guest language toggle and
 * the privacy footer arrive with the RSVP slice.
 */
export function PublicLayout() {
  const { t } = useI18n();
  // The landing page is the one wide public page (a hero with screenshots); the rest stay narrow.
  const wide = useLocation().pathname === '/';
  return (
    <div className="flex min-h-dvh flex-col bg-app text-fg">
      <SkipLink />
      <header className="flex h-topbar items-center border-b border-line-subtle px-4 lg:px-6">
        <span className="inline-flex items-center gap-2 font-display text-xl font-medium tracking-tight">
          <span className="text-fg-accent">
            <RingsMark />
          </span>
          {t('app.name')}
        </span>
      </header>
      <main id={MAIN_ID} tabIndex={-1} className={`mx-auto w-full flex-1 px-4 py-8 sm:py-12 ${wide ? 'max-w-content lg:px-6' : 'max-w-narrow'}`}>
        <Outlet />
      </main>
    </div>
  );
}
