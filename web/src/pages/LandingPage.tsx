import { useEffect } from 'react';
import { useNavigate } from 'react-router';
import { useMe } from '../api/me';
import { APP_ENTRY_PATH, LOGIN_PATH } from '../api/session';
import { primaryLink, secondaryLink } from '../components/buttons';
import { useI18n } from '../i18n/I18nProvider';
import { Page } from '../shell/Page';

/**
 * `/` (UX.md §6.1). Sign-in links are plain anchors: the BFF login start must be a top-level
 * navigation (API.md §A1), not a client-side route. A `getMe` probe sends signed-in users to `/app`
 * (UX.md §2.2); for everyone else it answers 401, which is expected here (no retry, no redirect).
 */
export function LandingPage() {
  const { t } = useI18n();
  const signedIn = useMe({ retry: false }).isSuccess;
  const navigate = useNavigate();
  useEffect(() => {
    if (signedIn) void navigate(APP_ENTRY_PATH, { replace: true });
  }, [signedIn, navigate]);
  return (
    <Page titleKey="landing.title">
      <div className="flex flex-wrap gap-3">
        <a href={LOGIN_PATH} className={`${primaryLink} min-h-target`}>
          {t('landing.signIn')}
        </a>
        <a href={LOGIN_PATH} className={`${secondaryLink} min-h-target`}>
          {t('landing.createAccount')}
        </a>
      </div>
    </Page>
  );
}
