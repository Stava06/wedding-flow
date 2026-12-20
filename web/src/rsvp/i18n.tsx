// The RSVP page's language (RSVP-10, ACCESSIBILITY_AND_I18N §3.1): the wedding's locale, unless the
// guest chose another with the toggle (kept on this device in `wf.rsvp.locale`, no PII). Only the
// active locale's `rsvp.*` keys are loaded (vite.config.ts `rsvpCatalogs()`), one chunk each.
import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { IntlProvider } from 'react-intl';
import { applyDocumentLocale, I18nBridge, onIntlError, useI18n, type I18nContextValue, type MessageKey } from '../i18n/core';
import type { MessageValues, RichValues } from '../i18n/richTags';

export const RSVP_LOCALES = ['en', 'he'] as const;
export type RsvpLocale = (typeof RSVP_LOCALES)[number];
export const RSVP_LOCALE_KEY = 'wf.rsvp.locale';

/** Each language in its own language (§3.1). */
export const RSVP_LOCALE_LABELS: Record<RsvpLocale, string> = { en: 'English', he: 'עברית' };

type Messages = Record<string, string>;

const LOADERS: Record<RsvpLocale, () => Promise<{ default: Messages }>> = {
  en: () => import('virtual:rsvp-catalog/en'),
  he: () => import('virtual:rsvp-catalog/he'),
};

export function asRsvpLocale(value: string | null | undefined): RsvpLocale | undefined {
  if (!value) return undefined;
  const language = value.split('-')[0]?.toLowerCase();
  return RSVP_LOCALES.find((locale) => locale === language);
}

export function readRsvpLocale(): RsvpLocale | undefined {
  try {
    return asRsvpLocale(localStorage.getItem(RSVP_LOCALE_KEY));
  } catch {
    return undefined;
  }
}

function storeRsvpLocale(locale: RsvpLocale): void {
  try {
    localStorage.setItem(RSVP_LOCALE_KEY, locale);
  } catch {
    // Storage disabled: the choice lasts for this page only.
  }
}

/** Before the page has loaded: the guest's choice, else the browser's languages, else English. */
export function initialRsvpLocale(): RsvpLocale {
  return readRsvpLocale() ?? navigator.languages.map(asRsvpLocale).find((locale) => locale !== undefined) ?? 'en';
}

export type RsvpKey = Extract<MessageKey, `rsvp.${string}`>;

export interface RsvpI18n extends Omit<I18nContextValue, 't' | 'rich'> {
  t: (key: RsvpKey, values?: MessageValues) => string;
  rich: (key: RsvpKey, values?: RichValues) => ReactNode;
}

/** `useI18n` narrowed to the RSVP page's keys: the only ones this entry loads. */
export function useRsvpI18n(): RsvpI18n {
  return useI18n();
}

/**
 * Renders `children` once the active locale's messages are loaded (`ready` tells the caller). While
 * a newly chosen locale loads, the previous one stays on screen.
 */
export function RsvpI18nProvider({
  weddingLocale,
  children,
}: {
  weddingLocale: string | undefined;
  /** `ready`: messages are loaded; `settled`: they are the wanted locale's (not a previous one's). */
  children: (state: { ready: boolean; settled: boolean }) => ReactNode;
}) {
  const [override, setOverrideState] = useState(readRsvpLocale);
  const wanted: RsvpLocale = override ?? asRsvpLocale(weddingLocale) ?? initialRsvpLocale();
  const [loaded, setLoaded] = useState<{ locale: RsvpLocale; messages: Messages; fallback?: true }>();

  useEffect(() => {
    let current = true;
    LOADERS[wanted]().then(
      (module) => {
        if (current) setLoaded({ locale: wanted, messages: module.default });
      },
      () => {
        // A chunk that can't load (offline): fall back to English if that isn't the one failing.
        if (current && wanted !== 'en') {
          void LOADERS.en().then((module) => {
            if (current) setLoaded({ locale: 'en', messages: module.default, fallback: true });
          });
        }
      },
    );
    return () => {
      current = false;
    };
  }, [wanted]);

  useEffect(() => {
    if (loaded !== undefined) applyDocumentLocale(loaded.locale);
  }, [loaded]);

  const setOverride = useCallback((next: string | undefined) => {
    const locale = asRsvpLocale(next);
    if (locale === undefined) return;
    storeRsvpLocale(locale);
    setOverrideState(locale);
  }, []);

  if (loaded === undefined) return <>{children({ ready: false, settled: false })}</>;
  const settled = loaded.locale === wanted || loaded.fallback === true;
  return (
    <IntlProvider locale={loaded.locale} defaultLocale="en" messages={loaded.messages} onError={onIntlError}>
      <I18nBridge override={override} setOverride={setOverride}>
        {children({ ready: true, settled })}
      </I18nBridge>
    </IntlProvider>
  );
}
