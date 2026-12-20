// The catalog-free half of the i18n layer: the context, `t`/`rich`, direction and `<html lang dir>`.
// Both entries use it: the portal (I18nProvider, both catalogs bundled) and the separate RSVP entry
// (D-63), which loads only the active locale's RSVP keys (src/rsvp/catalog.ts). Nothing here may
// import a catalog, or the RSVP page would bundle every message of the app.
import { createContext, useContext, useMemo, type ReactNode } from 'react';
import { useIntl, type IntlConfig } from 'react-intl';
import type en from './en.json';
import { PLAIN_TAGS, RICH_TAGS, type MessageValues, type RichValues } from './richTags';

export type MessageKey = keyof typeof en;
export type Catalog = Record<MessageKey, string>;

const RTL_LANGUAGES = new Set(['ar', 'fa', 'he', 'ur', 'yi']);

export function directionOf(locale: string): 'ltr' | 'rtl' {
  if (locale === 'en-XB') return 'rtl';
  const language = locale.split('-')[0]?.toLowerCase() ?? '';
  return RTL_LANGUAGES.has(language) ? 'rtl' : 'ltr';
}

/** `<html lang dir>` from the active locale, set before first render (ACCESSIBILITY_AND_I18N §1, §3.1). */
export function applyDocumentLocale(locale: string): void {
  document.documentElement.lang = locale;
  document.documentElement.dir = directionOf(locale);
}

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
export const onIntlError: IntlConfig['onError'] = (error) => {
  if (import.meta.env.MODE === 'test') intlErrorsInTests.push(`${error.code}: ${error.message}`);
  else if (import.meta.env.DEV) console.error(error);
};

/** Exposes react-intl's `intl` as `t`/`rich` (inside an `IntlProvider`). */
export function I18nBridge({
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

export function useI18n(): I18nContextValue {
  const context = useContext(I18nContext);
  if (context === null) throw new Error('useI18n must be used inside <I18nProvider>');
  return context;
}
