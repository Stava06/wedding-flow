import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { I18nProvider as AriaI18nProvider } from 'react-aria-components';
import { IntlProvider } from 'react-intl';
import { I18nBridge, onIntlError } from './core';
import { applyDocumentLocale, catalogFor, DEFAULT_LOCALE, readLocaleOverride, resolveLocale, storeLocaleOverride } from './locale';

export { intlErrorsInTests, useI18n, type I18nContextValue } from './core';

/**
 * The portal's react-intl provider (D-60) with both bundled catalogs; the locale follows D-55. The
 * account's locale comes in as a prop, so this provider doesn't depend on TanStack Query. The RSVP
 * entry (D-63) doesn't use it: it has its own provider over `core.tsx` that loads one locale's keys.
 */
export function I18nProvider({ children, accountLocale }: { children: ReactNode; accountLocale?: string | undefined }) {
  const [override, setOverrideState] = useState(readLocaleOverride);
  const locale = override ?? resolveLocale(accountLocale);

  const setOverride = useCallback((next: string | undefined) => {
    storeLocaleOverride(next);
    setOverrideState(next);
  }, []);

  // `<html lang dir>` follows the active locale (main.tsx already set it before the first render).
  useEffect(() => {
    applyDocumentLocale(locale);
  }, [locale]);

  return (
    <IntlProvider locale={locale} defaultLocale={DEFAULT_LOCALE} messages={catalogFor(locale)} onError={onIntlError}>
      {/* React Aria's own strings, keyboard direction and formatting follow the UI locale. (The en-XB
          pseudo-locale is RTL only in the document; React Aria treats it as LTR English.) */}
      <AriaI18nProvider locale={locale}>
        <I18nBridge override={override} setOverride={setOverride}>
          {children}
        </I18nBridge>
      </AriaI18nProvider>
    </IntlProvider>
  );
}
