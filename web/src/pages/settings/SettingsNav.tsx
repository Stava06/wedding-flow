import { Link, NavLink } from 'react-router';
import { weddingPath } from '../../api/weddings';
import { breadcrumbLinkClass, breadcrumbListClass } from '../../components/BackLink';
import { useI18n } from '../../i18n/I18nProvider';
import type { MessageKey } from '../../i18n/locale';
import { useCurrentWedding } from '../../shell/WeddingContext';

/** Links between the settings pages; "Cancel or delete" only for owners (UX.md §2.2: hidden for E and V). */
export function SettingsNav() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const items: { to: string; label: MessageKey; end: boolean }[] = [
    { to: weddingPath(wedding.id, 'settings'), label: 'settings.nav.details', end: true },
    { to: weddingPath(wedding.id, 'settings/members'), label: 'settings.nav.members', end: false },
  ];
  if (permissions.canSeeDanger) items.push({ to: weddingPath(wedding.id, 'settings/danger'), label: 'settings.nav.danger', end: false });
  return (
    <nav aria-label={t('settings.nav.label')}>
      {/* A segmented control (D-117): one track, the current page raised, so it reads apart from the tabs below. */}
      <ul className="inline-flex max-w-full flex-wrap gap-1 rounded-md bg-sunken p-1">
        {items.map((item) => (
          <li key={item.to}>
            <NavLink
              to={item.to}
              end={item.end}
              className={({ isActive }) =>
                `wf-press inline-flex min-h-target-row items-center rounded-sm px-3 text-sm font-medium ${isActive ? 'bg-canvas text-fg shadow-1' : 'text-fg-muted hover:text-fg'}`
              }
            >
              {t(item.label)}
            </NavLink>
          </li>
        ))}
      </ul>
    </nav>
  );
}

/** "Settings › Members" (UX.md §3: breadcrumbs on second-level pages). */
export function SettingsBreadcrumb({ current }: { current: MessageKey }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  return (
    <nav aria-label={t('breadcrumb.label')}>
      <ol className={breadcrumbListClass}>
        <li>
          <Link to={weddingPath(wedding.id, 'settings')} className={breadcrumbLinkClass}>
            {t('settings.title')}
          </Link>
        </li>
        <li aria-hidden="true" className="text-line-strong">
          ›
        </li>
        <li aria-current="page" className="text-fg">
          {t(current)}
        </li>
      </ol>
    </nav>
  );
}
