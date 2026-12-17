import { Link, NavLink } from 'react-router';
import { weddingPath } from '../../api/weddings';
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
      <ul className="flex flex-wrap gap-2 border-b border-line-subtle pb-2">
        {items.map((item) => (
          <li key={item.to}>
            <NavLink
              to={item.to}
              end={item.end}
              className={({ isActive }) =>
                `inline-flex min-h-target-min items-center rounded-md px-3 ${isActive ? 'bg-selected font-semibold text-fg-accent' : 'text-fg hover:bg-sunken'}`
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
      <ol className="flex flex-wrap items-center gap-2 text-sm text-fg-muted">
        <li>
          <Link to={weddingPath(wedding.id, 'settings')} className="text-fg-accent underline">
            {t('settings.title')}
          </Link>
        </li>
        <li aria-hidden="true" data-mirror="">
          ›
        </li>
        <li aria-current="page">{t(current)}</li>
      </ol>
    </nav>
  );
}
