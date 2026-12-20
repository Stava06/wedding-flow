// UI locale resolution (ACCESSIBILITY_AND_I18N §3.1, D-55).
import en from './en.json';
import he from './he.json';

export type MessageKey = keyof typeof en;
export type Catalog = Record<MessageKey, string>;

/**
 * Locales with a catalog (`pnpm check:i18n` keeps them complete). `en-XB` is the RTL pseudo-locale
 * (English text, RTL direction; ACCESSIBILITY_AND_I18N §3.5), offered only in development to
 * catch physical CSS before real translations exist.
 */
export const SUPPORTED_LOCALES: readonly string[] = import.meta.env.DEV ? ['en', 'he', 'en-XB'] : ['en', 'he'];
export const DEFAULT_LOCALE = 'en';

// Typed as Catalog, so a key missing from he.json is also a compile error.
const heCatalog: Catalog = he;
const CATALOGS: Record<string, Catalog> = { en, he: heCatalog, 'en-XB': en };

/** Each language labelled in its own language (§3.1). */
export const LOCALE_LABELS: Record<string, string> = {
  en: 'English',
  he: 'עברית',
  'en-XB': 'English (RTL pseudo-locale)',
};

const RTL_LANGUAGES = new Set(['ar', 'fa', 'he', 'ur', 'yi']);

/** Browser-local override of the account's locale (D-55). No PII. */
export const LOCALE_STORAGE_KEY = 'wf.locale';

export function catalogFor(locale: string): Catalog {
  return CATALOGS[locale] ?? en;
}

export function directionOf(locale: string): 'ltr' | 'rtl' {
  if (locale === 'en-XB') return 'rtl';
  const language = locale.split('-')[0]?.toLowerCase() ?? '';
  return RTL_LANGUAGES.has(language) ? 'rtl' : 'ltr';
}

function matchSupported(candidate: string | null | undefined): string | undefined {
  if (!candidate) return undefined;
  if (SUPPORTED_LOCALES.includes(candidate)) return candidate;
  const language = candidate.split('-')[0]?.toLowerCase();
  return SUPPORTED_LOCALES.find((supported) => supported === language);
}

export function readLocaleOverride(): string | undefined {
  try {
    return matchSupported(localStorage.getItem(LOCALE_STORAGE_KEY));
  } catch {
    return undefined;
  }
}

export function storeLocaleOverride(locale: string | undefined): void {
  if (locale === undefined) localStorage.removeItem(LOCALE_STORAGE_KEY);
  else localStorage.setItem(LOCALE_STORAGE_KEY, locale);
}

/**
 * The browser-local override wins, then the account's locale (`Me.user.locale` from getMe), then
 * the browser's languages, then English.
 */
export function resolveLocale(accountLocale?: string): string {
  return (
    readLocaleOverride() ??
    matchSupported(accountLocale) ??
    navigator.languages.map(matchSupported).find((locale) => locale !== undefined) ??
    DEFAULT_LOCALE
  );
}

/** `<html lang dir>` from the active locale, set before first render (§1, §3.1). */
export function applyDocumentLocale(locale: string): void {
  document.documentElement.lang = locale;
  document.documentElement.dir = directionOf(locale);
}

/** For keys built at run time (`fieldError.${code}`): true if the English catalog has it. */
export function isMessageKey(key: string): key is MessageKey {
  return Object.hasOwn(en, key);
}
