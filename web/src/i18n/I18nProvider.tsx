import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { I18nProvider as AriaI18nProvider } from 'react-aria-components';
import { IntlProvider, useIntl, type IntlConfig } from 'react-intl';
import {
  applyDocumentLocale,
  catalogFor,
  DEFAULT_LOCALE,
  directionOf,
  readLocaleOverride,
  resolveLocale,
  storeLocaleOverride,
  type MessageKey,
} from './locale';
import { useMe } from '../api/me';
import { PLAIN_TAGS, RICH_TAGS, type MessageValues, type RichValues } from './richTags';

export interface I18nContextValue {
  locale: string;
  direction: 'ltr' | 'rtl';
  /** The browser-local override (D-55), or undefined when following the account/browser. */
  override: string | undefined;
  setOverride: (locale: string | undefined) => void;
  /**
   * A plain-text message (document title, aria-label, …). Tags are always supplied (`<bdi>` → Unicode
   * isolates), so a tagged message never renders as raw ICU source.
   */
  t: (key: MessageKey, values?: MessageValues) => string;
  /**
   * A message with rich-text tags mapped to React elements: `<bdi>` around every interpolated user
   * value (ACCESSIBILITY_AND_I18N §3.4) and `<b>`. Never HTML strings (TM-I6).
   */
  rich: (key: MessageKey, values?: RichValues) => ReactNode;
}

const I18nContext = createContext<I18nContextValue | null>(null);

/**
 * Formatting errors (react-intl renders the raw message source for them) seen in tests. The test
 * setup fails any test that leaves one here, so a missing argument or a malformed message can't
 * reach production unnoticed.
 */
export const intlErrorsInTests: string[] = [];

/** Missing messages or arguments are bugs: they fail tests, are logged in development, silent in production. */
const onIntlError: IntlConfig['onError'] = (error) => {
  if (import.meta.env.MODE === 'test') intlErrorsInTests.push(`${error.code}: ${error.message}`);
  else if (import.meta.env.DEV) console.error(error);
};

function I18nBridge({
  children,
  override,
  setOverride,
}: {
  children: ReactNode;
  override: string | undefined;
  setOverride: (locale: string | undefined) => void;
}) {
  const intl = useIntl();
  const value = useMemo<I18nContextValue>(
    () => ({
      locale: intl.locale,
      direction: directionOf(intl.locale),
      override,
      setOverride,
      t: (key, values) => intl.formatMessage({ id: key }, { ...PLAIN_TAGS, ...values }),
      rich: (key, values) => intl.formatMessage({ id: key }, { ...RICH_TAGS, ...values }),
    }),
    [intl, override, setOverride],
  );
  return <I18nContext value={value}>{children}</I18nContext>;
}

/** react-intl (D-60) with the English catalog; the locale follows D-55. Needs a QueryClientProvider above it. */
export function I18nProvider({ children }: { children: ReactNode }) {
  const [override, setOverrideState] = useState(readLocaleOverride);
  // The account's locale (D-55) from getMe, once the portal has loaded it; this only reads the cache.
  const accountLocale = useMe({ enabled: false }).data?.user.locale;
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

export function useI18n(): I18nContextValue {
  const context = useContext(I18nContext);
  if (context === null) throw new Error('useI18n must be used inside <I18nProvider>');
  return context;
}
