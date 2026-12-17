import { Link, Outlet, useMatch } from 'react-router';
import { displayNameOf, useMe } from '../api/me';
import { useI18n } from '../i18n/I18nProvider';
import { AccountMenu } from './AccountMenu';
import { PortalMain } from './PortalMain';
import { SkipLink } from './SkipLink';
import { WeddingNavDrawer } from './WeddingLayout';

/**
 * Couple-portal chrome (UX.md §3): top bar with the product mark, the signed-in user's name and the
 * account menu. Its `getMe` checks the session on every portal page (a 401 signs in again, §8.3)
 * and bootstraps the CSRF cookie (API.md §A10) before any write or sign-out.
 */
export function PortalLayout() {
  const { t, rich } = useI18n();
  const me = useMe();
  const name = me.data === undefined ? undefined : displayNameOf(me.data);
  const weddingId = useMatch('/weddings/:weddingId/*')?.params.weddingId;
  const inWedding = weddingId !== undefined && weddingId !== 'new';
  return (
    <div className="flex min-h-dvh flex-col bg-canvas text-fg">
      <SkipLink />
      <header className="sticky top-0 z-(--wf-z-nav) flex h-topbar items-center gap-3 border-b border-line-subtle bg-canvas px-4">
        {inWedding && <WeddingNavDrawer weddingId={weddingId} />}
        <Link to="/weddings" className="rounded-sm text-lg font-semibold" aria-label={t('shell.home')}>
          {t('app.name')}
        </Link>
        {/* The wedding switcher (UX.md §3) appears here once Me.weddings is available (getMe). */}
        <div className="ms-auto flex min-w-0 items-center gap-2">
          {name !== undefined && (
            <p className="min-w-0 truncate text-sm text-fg-muted">{rich('shell.account.signedInAs', { name })}</p>
          )}
          <AccountMenu />
        </div>
      </header>
      <Outlet />
    </div>
  );
}

/** Portal pages outside a wedding (`/app`, `/weddings`, `/account`, …). */
export function PortalPageLayout() {
  return (
    <PortalMain>
      <Outlet />
    </PortalMain>
  );
}
