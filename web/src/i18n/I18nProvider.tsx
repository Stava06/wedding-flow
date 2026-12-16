import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { I18nProvider as AriaI18nProvider } from 'react-aria-components';
import { formatMessage, type MessageValues } from './icu';
import {
  applyDocumentLocale,
  catalogFor,
  directionOf,
  readLocaleOverride,
  resolveLocale,
  storeLocaleOverride,
  type MessageKey,
} from './locale';

export interface I18nContextValue {
  locale: string;
  direction: 'ltr' | 'rtl';
  /** The browser-local override (D-55), or undefined when following the account/browser. */
  override: string | undefined;
  setOverride: (locale: string | undefined) => void;
  t: (key: MessageKey, values?: MessageValues) => string;
}

const I18nContext = createContext<I18nContextValue | null>(null);

export function I18nProvider({ children }: { children: ReactNode }) {
  const [override, setOverrideState] = useState(readLocaleOverride);
  const locale = override ?? resolveLocale();

  const setOverride = useCallback((next: string | undefined) => {
    storeLocaleOverride(next);
    setOverrideState(next);
  }, []);

  // `<html lang dir>` follows the active locale (main.tsx already set it before the first render).
  useEffect(() => {
    applyDocumentLocale(locale);
  }, [locale]);

  const value = useMemo<I18nContextValue>(() => {
    const catalog = catalogFor(locale);
    return {
      locale,
      direction: directionOf(locale),
      override,
      setOverride,
      t: (key, values) => formatMessage(catalog[key], values, locale),
    };
  }, [locale, override, setOverride]);

  return (
    <I18nContext value={value}>
      {/* React Aria's own strings, keyboard direction and formatting follow the UI locale. (The en-XB
          pseudo-locale is RTL only in the document; React Aria treats it as LTR English.) */}
      <AriaI18nProvider locale={locale}>{children}</AriaI18nProvider>
    </I18nContext>
  );
}

export function useI18n(): I18nContextValue {
  const context = useContext(I18nContext);
  if (context === null) throw new Error('useI18n must be used inside <I18nProvider>');
  return context;
}
