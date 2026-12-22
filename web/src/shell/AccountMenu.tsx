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
import { menuCheckClass, menuHeaderClass, menuItemClass as itemClass, menuSeparatorClass, popoverClass } from '../components/surfaces';
import { CheckIcon, UserIcon } from './icons';
import { SignOutForm } from './SignOutForm';

const DEFAULT_LANGUAGE_KEY = 'default';

function firstKey(selection: Selection): string | undefined {
  if (selection === 'all') return undefined;
  const [key] = selection;
  return key === undefined ? undefined : String(key);
}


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
          className="wf-press inline-flex size-control shrink-0 items-center justify-center rounded-full border border-line bg-canvas text-fg-muted shadow-1 data-hovered:text-fg data-pressed:bg-surface"
        >
          <UserIcon />
        </Button>
        <Popover placement="bottom end" className={popoverClass}>
          <Menu className="outline-none" aria-label={t('shell.account.button')}>
            <MenuItem href="/account" className={itemClass}>
              {t('shell.account.account')}
            </MenuItem>
            <Separator className={menuSeparatorClass} />
            <MenuSection
              selectionMode="single"
              selectedKeys={[theme]}
              disallowEmptySelection
              onSelectionChange={(selection) => {
                const key = firstKey(selection);
                if (key !== undefined) setTheme(key as ThemePreference);
              }}
            >
              <Header className={menuHeaderClass}>{t('shell.theme.label')}</Header>
              {THEME_PREFERENCES.map((preference) => (
                <MenuItem key={preference} id={preference} className={itemClass}>
                  {t(`shell.theme.${preference}`)}
                  <span aria-hidden="true" className={menuCheckClass}>
                    <CheckIcon />
                  </span>
                </MenuItem>
              ))}
            </MenuSection>
            <Separator className={menuSeparatorClass} />
            <MenuSection
              selectionMode="single"
              selectedKeys={[override ?? DEFAULT_LANGUAGE_KEY]}
              disallowEmptySelection
              onSelectionChange={(selection) => {
                const key = firstKey(selection);
                setOverride(key === DEFAULT_LANGUAGE_KEY ? undefined : key);
              }}
            >
              <Header className={menuHeaderClass}>{t('shell.language.label')}</Header>
              <MenuItem id={DEFAULT_LANGUAGE_KEY} className={itemClass}>
                {t('shell.language.default')}
                <span aria-hidden="true" className={menuCheckClass}>
                  <CheckIcon />
                </span>
              </MenuItem>
              {SUPPORTED_LOCALES.map((locale) => (
                <MenuItem key={locale} id={locale} lang={locale} className={itemClass}>
                  {LOCALE_LABELS[locale] ?? locale}
                  <span aria-hidden="true" className={menuCheckClass}>
                    <CheckIcon />
                  </span>
                </MenuItem>
              ))}
            </MenuSection>
            <Separator className={menuSeparatorClass} />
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
