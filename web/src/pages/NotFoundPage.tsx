import { Link } from 'react-router';
import { linkClass } from '../components/buttons';
import { useI18n } from '../i18n/I18nProvider';
import { Page } from '../shell/Page';

/** Unknown routes and 404 `not-found` on a wedding share this page (UX.md §2.2 `*`, IAM-5). */
export function NotFoundPage() {
  const { t } = useI18n();
  return (
    <Page titleKey="notFound.title">
      <p>{t('notFound.body')}</p>
      <p>
        <Link to="/weddings" className={linkClass}>
          {t('notFound.link')}
        </Link>
      </p>
    </Page>
  );
}
