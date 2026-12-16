import { Link } from 'react-router';
import { useI18n } from '../i18n/I18nProvider';
import { Page } from '../shell/Page';

/** Unknown routes and 404 `not-found` on a wedding share this page (UX.md §2.2 `*`, IAM-5). */
export function NotFoundPage() {
  const { t } = useI18n();
  return (
    <Page titleKey="notFound.title">
      <p>{t('notFound.body')}</p>
      <p>
        <Link to="/weddings" className="text-fg-accent underline">
          {t('notFound.link')}
        </Link>
      </p>
    </Page>
  );
}

export function SignedOutPage() {
  const { t } = useI18n();
  return (
    <Page titleKey="signedOut.title">
      <p>{t('signedOut.body')}</p>
    </Page>
  );
}
