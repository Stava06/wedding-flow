import { Link, Outlet, useLocation } from 'react-router';
import { useI18n } from '../i18n/I18nProvider';
import { RingsMark } from './icons';
import { MAIN_ID, SkipLink } from './SkipLink';

/**
 * Shell for the public pages (`/invite`, `/signed-out`, not found; UX.md §3): the product name and
 * the content, no portal navigation or account menu. It shares the public site's look (the landing
 * page's header and footer on the D-117 tokens): a hairline header with the name on the content's
 * left line, the page in a narrow column on that same line, and the name and year at the foot.
 *
 * The landing page (`/`) is the public product site and draws its own header, sections and footer,
 * so here it gets the outlet alone.
 */
export function PublicLayout() {
  const { t } = useI18n();
  if (useLocation().pathname === '/') return <Outlet />;
  return (
    <div className="flex min-h-dvh flex-col bg-app text-fg">
      <SkipLink />
      <header className="border-b border-line-subtle">
        <div className="mx-auto flex h-[72px] w-[min(100%-3rem,72rem)] items-center">
          <Link
            to="/"
            className="inline-flex min-h-target items-center gap-2 rounded-sm font-display text-[1.25rem] tracking-tight text-fg"
          >
            <span className="text-fg-accent">
              <RingsMark />
            </span>
            {t('app.name')}
          </Link>
        </div>
      </header>
      <main id={MAIN_ID} tabIndex={-1} className="mx-auto w-[min(100%-3rem,72rem)] flex-1 py-12 sm:py-16">
        <div className="max-w-narrow">
          <Outlet />
        </div>
      </main>
      <footer className="border-t border-line-subtle">
        <div className="mx-auto flex min-h-16 w-[min(100%-3rem,72rem)] items-center text-sm text-fg-muted">
          <p>{t('public.footer', { year: new Date().getFullYear() })}</p>
        </div>
      </footer>
    </div>
  );
}
