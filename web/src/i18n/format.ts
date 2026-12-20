// Dates and times (ACCESSIBILITY_AND_I18N §4.4). Two kinds of values come from the API:
// wedding-local values (`LocalDate`, `LocalTime` + the wedding's `timeZone`), shown as they are, and
// instants (UTC), shown in the wedding's time zone so both partners see the same time.

const LOCAL_DATE = /^(\d{4})-(\d{2})-(\d{2})$/;

/**
 * A `LocalDate` (`YYYY-MM-DD`) formatted for the UI locale. Built in UTC and formatted in UTC, so a
 * viewer west of UTC doesn't see the previous day (§4.4). Returns the input if it isn't a date.
 */
export function formatLocalDate(
  locale: string,
  value: string,
  style: Intl.DateTimeFormatOptions['dateStyle'] = 'long',
): string {
  const match = LOCAL_DATE.exec(value);
  if (match === null) return value;
  const date = new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3])));
  return new Intl.DateTimeFormat(locale, { dateStyle: style, timeZone: 'UTC' }).format(date);
}

/** An instant formatted as a date in the wedding's time zone (`expiresAt`, `cancelledAt`, …). */
export function formatInstantDate(
  locale: string,
  instant: string,
  timeZone: string,
  style: Intl.DateTimeFormatOptions['dateStyle'] = 'medium',
): string {
  const date = new Date(instant);
  if (Number.isNaN(date.getTime())) return instant;
  try {
    return new Intl.DateTimeFormat(locale, { dateStyle: style, timeZone }).format(date);
  } catch {
    return new Intl.DateTimeFormat(locale, { dateStyle: style }).format(date);
  }
}

/** An instant as date and time in the wedding's time zone (the RSVP history, UX.md §6.9). */
export function formatInstantDateTime(locale: string, instant: string, timeZone: string): string {
  const date = new Date(instant);
  if (Number.isNaN(date.getTime())) return instant;
  const options: Intl.DateTimeFormatOptions = { dateStyle: 'medium', timeStyle: 'short' };
  try {
    return new Intl.DateTimeFormat(locale, { ...options, timeZone }).format(date);
  } catch {
    return new Intl.DateTimeFormat(locale, options).format(date);
  }
}

/** Today's date (`YYYY-MM-DD`) in a time zone; the browser's zone if the id isn't valid. */
export function todayIn(timeZone: string, now: Date = new Date()): string {
  const format = (zone: string | undefined) =>
    new Intl.DateTimeFormat('en-CA', { timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit' }).format(now);
  try {
    return format(timeZone);
  } catch {
    return format(undefined);
  }
}

/** The instant's calendar date (`YYYY-MM-DD`) in a time zone. */
export function instantDateIn(instant: string, timeZone: string): string {
  return todayIn(timeZone, new Date(instant));
}

/** `YYYY-MM-DD` plus whole months (clamped to the month's last day). */
export function addMonths(value: string, months: number): string {
  const match = LOCAL_DATE.exec(value);
  if (match === null) return value;
  const year = Number(match[1]);
  const month = Number(match[2]) - 1 + months;
  const day = Number(match[3]);
  const lastDay = new Date(Date.UTC(year, month + 1, 0)).getUTCDate();
  return new Date(Date.UTC(year, month, Math.min(day, lastDay))).toISOString().slice(0, 10);
}

/** The browser's IANA zone (the default for a new wedding, §4.4). */
export function browserTimeZone(): string {
  return Intl.DateTimeFormat().resolvedOptions().timeZone;
}

/** IANA region ids the browser knows, for the time-zone combobox. Fixed offsets aren't offered (API.md §A4). */
export function timeZoneIds(): string[] {
  const zones = Intl.supportedValuesOf('timeZone').filter((zone) => zone.includes('/'));
  const browser = browserTimeZone();
  // The browser's own zone is always offered (it may be a canonical id such as "UTC").
  return zones.includes(browser) ? zones : [browser, ...zones];
}

/** "UTC+01:00" for a zone right now (shown next to the id in the combobox). */
export function utcOffsetLabel(timeZone: string, now: Date = new Date()): string {
  try {
    const part = new Intl.DateTimeFormat('en-US', { timeZone, timeZoneName: 'longOffset' })
      .formatToParts(now)
      .find((p) => p.type === 'timeZoneName')?.value;
    return part === undefined || part === 'GMT' ? 'UTC+00:00' : part.replace('GMT', 'UTC');
  } catch {
    return '';
  }
}

/** ISO 4217 codes the browser knows. */
export function currencyCodes(): string[] {
  return Intl.supportedValuesOf('currency');
}

/** The currency's name in the UI locale ("Israeli New Shekel"), or the code. */
export function currencyName(locale: string, code: string): string {
  try {
    return new Intl.DisplayNames([locale], { type: 'currency' }).of(code) ?? code;
  } catch {
    return code;
  }
}

/**
 * The default currency from the browser locale's region, where the mapping is known (UX.md §6.3);
 * otherwise undefined and the field stays required. There is no Intl API for region → currency.
 */
const REGION_CURRENCY: Record<string, string> = {
  US: 'USD', GB: 'GBP', IL: 'ILS', CA: 'CAD', AU: 'AUD', NZ: 'NZD', CH: 'CHF', JP: 'JPY', IN: 'INR',
  SE: 'SEK', NO: 'NOK', DK: 'DKK', PL: 'PLN', CZ: 'CZK', HU: 'HUF', RO: 'RON', BR: 'BRL', MX: 'MXN',
  ZA: 'ZAR', SG: 'SGD', HK: 'HKD', KR: 'KRW', CN: 'CNY', TR: 'TRY', AE: 'AED',
  AT: 'EUR', BE: 'EUR', CY: 'EUR', DE: 'EUR', EE: 'EUR', ES: 'EUR', FI: 'EUR', FR: 'EUR', GR: 'EUR',
  HR: 'EUR', IE: 'EUR', IT: 'EUR', LT: 'EUR', LU: 'EUR', LV: 'EUR', MT: 'EUR', NL: 'EUR', PT: 'EUR',
  SI: 'EUR', SK: 'EUR',
};

export function defaultCurrency(languages: readonly string[] = navigator.languages): string | undefined {
  for (const language of languages) {
    try {
      const region = new Intl.Locale(language).maximize().region;
      if (region !== undefined && region in REGION_CURRENCY) return REGION_CURRENCY[region];
    } catch {
      // not a valid tag: try the next one
    }
  }
  return undefined;
}
