import { Outlet } from 'react-router';
import { useI18n } from '../i18n/I18nProvider';
import { MAIN_ID, SkipLink } from './SkipLink';

/**
 * Minimal shell for public pages (`/`, `/rsvp`, `/invite`, `/signed-out`, not found; UX.md §3):
 * product name and content, no portal navigation or account menu. The guest language toggle and
 * the privacy footer arrive with the RSVP slice.
 */
export function PublicLayout() {
  const { t } = useI18n();
  return (
    <div className="flex min-h-dvh flex-col bg-canvas text-fg">
      <SkipLink />
      <header className="flex h-topbar items-center border-b border-line-subtle px-4">
        <span className="text-lg font-semibold">{t('app.name')}</span>
      </header>
      <main id={MAIN_ID} tabIndex={-1} className="mx-auto w-full max-w-narrow flex-1 p-4">
        <Outlet />
      </main>
    </div>
  );
}
