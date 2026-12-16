import { LOGIN_PATH } from '../api/session';
import { useI18n } from '../i18n/I18nProvider';
import { Page } from '../shell/Page';

/**
 * `/` (UX.md §6.1). Sign-in links are plain anchors: the BFF login start must be a top-level
 * navigation (API.md §A1), not a client-side route. The `getMe` probe that redirects signed-in
 * users to `/app` arrives with the generated client.
 */
export function LandingPage() {
  const { t } = useI18n();
  const linkClass = 'inline-flex min-h-target items-center rounded-md px-4 font-medium';
  return (
    <Page titleKey="landing.title">
      <div className="flex flex-wrap gap-3">
        <a href={LOGIN_PATH} className={`${linkClass} bg-accent text-on-accent hover:bg-accent-hover`}>
          {t('landing.signIn')}
        </a>
        <a href={LOGIN_PATH} className={`${linkClass} border border-line-strong text-fg-accent`}>
          {t('landing.createAccount')}
        </a>
      </div>
    </Page>
  );
}
