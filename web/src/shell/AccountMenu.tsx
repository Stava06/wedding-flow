import { useRef, useState } from 'react';
import {
  Button,
  Header,
  Menu,
  MenuItem,
  MenuSection,
  MenuTrigger,
  Popover,
  Separator,
  type Selection,
} from 'react-aria-components';
import { ApiProblemError } from '../api/http/problem';
import { ensureCsrfCookie } from '../api/me';
import { useI18n } from '../i18n/I18nProvider';
import { LOCALE_LABELS, SUPPORTED_LOCALES } from '../i18n/locale';
import { THEME_PREFERENCES, useThemePreference, type ThemePreference } from '../theme/theme';
import { UserIcon } from './icons';
import { SignOutForm } from './SignOutForm';

const DEFAULT_LANGUAGE_KEY = 'default';

function firstKey(selection: Selection): string | undefined {
  if (selection === 'all') return undefined;
  const [key] = selection;
  return key === undefined ? undefined : String(key);
}

const itemClass =
  'flex min-h-target-min cursor-default items-center gap-2 rounded-sm px-3 py-2 text-sm outline-none data-focused:bg-selected data-selected:font-semibold';

/** Account menu (UX.md §3): Account, Theme, Language, Sign out. */
export function AccountMenu() {
  const { t, override, setOverride } = useI18n();
  const [theme, setTheme] = useThemePreference();
  const signOutForm = useRef<HTMLFormElement>(null);
  const [signOutFailed, setSignOutFailed] = useState(false);

  return (
    <>
      <MenuTrigger>
        <Button
          aria-label={t('shell.account.button')}
          className="inline-flex size-control items-center justify-center rounded-md text-fg data-hovered:bg-surface data-pressed:bg-sunken"
        >
          <UserIcon />
        </Button>
        <Popover placement="bottom end" className="z-(--wf-z-popover) min-w-sidebar rounded-md border border-line-strong bg-canvas p-1 shadow-2">
          <Menu className="outline-none" aria-label={t('shell.account.button')}>
            <MenuItem href="/account" className={itemClass}>
              {t('shell.account.account')}
            </MenuItem>
            <Separator className="my-1 border-t border-line-subtle" />
            <MenuSection
              selectionMode="single"
              selectedKeys={[theme]}
              disallowEmptySelection
              onSelectionChange={(selection) => {
                const key = firstKey(selection);
                if (key !== undefined) setTheme(key as ThemePreference);
              }}
            >
              <Header className="px-3 py-1 text-xs font-semibold text-fg-muted">{t('shell.theme.label')}</Header>
              {THEME_PREFERENCES.map((preference) => (
                <MenuItem key={preference} id={preference} className={itemClass}>
                  {t(`shell.theme.${preference}`)}
                </MenuItem>
              ))}
            </MenuSection>
            <Separator className="my-1 border-t border-line-subtle" />
            <MenuSection
              selectionMode="single"
              selectedKeys={[override ?? DEFAULT_LANGUAGE_KEY]}
              disallowEmptySelection
              onSelectionChange={(selection) => {
                const key = firstKey(selection);
                setOverride(key === DEFAULT_LANGUAGE_KEY ? undefined : key);
              }}
            >
              <Header className="px-3 py-1 text-xs font-semibold text-fg-muted">{t('shell.language.label')}</Header>
              <MenuItem id={DEFAULT_LANGUAGE_KEY} className={itemClass}>
                {t('shell.language.default')}
              </MenuItem>
              {SUPPORTED_LOCALES.map((locale) => (
                <MenuItem key={locale} id={locale} lang={locale} className={itemClass}>
                  {LOCALE_LABELS[locale] ?? locale}
                </MenuItem>
              ))}
            </MenuSection>
            <Separator className="my-1 border-t border-line-subtle" />
            <MenuItem
              className={itemClass}
              onAction={() => {
                // The form posts the CSRF cookie's value (D-62); getMe sets the cookie if it's missing.
                setSignOutFailed(false);
                void ensureCsrfCookie().then(
                  () => signOutForm.current?.requestSubmit(),
                  (error: unknown) => {
                    // A 401 starts the session-expiry handling (sign in again); anything else is shown.
                    if (!(error instanceof ApiProblemError && error.status === 401)) setSignOutFailed(true);
                  },
                );
              }}
            >
              {t('shell.account.signOut')}
            </MenuItem>
          </Menu>
        </Popover>
      </MenuTrigger>
      <SignOutForm ref={signOutForm} />
      {signOutFailed && (
        <p role="alert" className="text-sm text-danger-fg">
          {t('shell.account.signOutFailed')}
        </p>
      )}
    </>
  );
}
