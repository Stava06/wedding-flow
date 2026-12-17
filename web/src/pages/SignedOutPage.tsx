import { LOGIN_PATH } from '../api/session';
import { useI18n } from '../i18n/I18nProvider';
import { Page } from '../shell/Page';

/**
 * `/signed-out` (UX.md §2.2, D-68): the fixed `post_logout_redirect_uri` target, also shown in other
 * tabs when one tab signs out (`wf.signedOut`, §8.3). It makes no API call and never redirects on its
 * own, even if a session still exists: the user just signed out and decides what happens next.
 * "Sign in again" is a top-level navigation to the BFF login start (API.md §A1).
 */
export function SignedOutPage() {
  const { t } = useI18n();
  return (
    <Page titleKey="signedOut.title">
      <p>{t('signedOut.body')}</p>
      <p>
        <a
          href={LOGIN_PATH}
          className="inline-flex min-h-target items-center rounded-md bg-accent px-4 font-medium text-on-accent hover:bg-accent-hover"
        >
          {t('signedOut.signIn')}
        </a>
      </p>
    </Page>
  );
}
