import { Link } from 'react-router';
import { useMe } from '../api/me';
import { useEnumLabel, WeddingStatusBadge } from '../components/badges';
import { primaryLink } from '../components/buttons';
import { formatLocalDate } from '../i18n/format';
import { useI18n } from '../i18n/I18nProvider';
import { ErrorPanel } from '../shell/ErrorPanel';
import { Page } from '../shell/Page';

/**
 * `/weddings`, the wedding picker (UX.md §6.2): cards from `Me.weddings` (already sorted by event
 * date, then id), each with name, wedding-local date, status badge, my role and "Shared with you"
 * when it lives in someone else's workspace. Empty state: create the first wedding.
 */
export function WeddingsPage() {
  const { t, locale } = useI18n();
  const label = useEnumLabel();
  const me = useMe();

  return (
    <Page titleKey="weddings.title">
      {me.isError ? (
        <ErrorPanel error={me.error} onRetry={() => void me.refetch()} />
      ) : me.data === undefined ? (
        <div aria-busy="true" className="flex flex-col gap-3">
          <p className="text-fg-muted">{t('weddings.loading')}</p>
          <div aria-hidden="true" className="h-16 w-full rounded-md bg-sunken" />
        </div>
      ) : me.data.weddings.length === 0 ? (
        <div className="flex flex-col items-start gap-3">
          <p>{t('weddings.empty')}</p>
          <Link to="/weddings/new" className={primaryLink}>
            {t('weddings.create')}
          </Link>
        </div>
      ) : (
        <>
          <div>
            <Link to="/weddings/new" className={primaryLink}>
              {t('weddings.create')}
            </Link>
          </div>
          <ul className="grid gap-3 md:grid-cols-2">
            {me.data.weddings.map((wedding) => (
              <li key={wedding.id}>
                <Link
                  to={`/weddings/${wedding.id}`}
                  className="flex h-full flex-col gap-2 rounded-lg border border-line-strong bg-canvas p-4 hover:bg-surface"
                >
                  <span dir="auto" className="text-lg font-semibold text-fg-accent">
                    {wedding.displayName}
                  </span>
                  <span className="text-fg-muted">{formatLocalDate(locale, wedding.eventDate)}</span>
                  <span className="flex flex-wrap items-center gap-2 text-sm">
                    <WeddingStatusBadge status={wedding.status} />
                    <span>{t('weddings.myRole', { role: label('role', wedding.role) })}</span>
                    {!wedding.inMyWorkspace && <span className="text-fg-muted">{t('weddings.sharedWithYou')}</span>}
                  </span>
                </Link>
              </li>
            ))}
          </ul>
        </>
      )}
    </Page>
  );
}
