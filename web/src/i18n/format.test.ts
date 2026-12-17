import { describe, expect, it } from 'vitest';
import { addMonths, defaultCurrency, formatInstantDate, formatLocalDate, instantDateIn, todayIn, utcOffsetLabel } from './format';

describe('wedding-local dates (ACCESSIBILITY_AND_I18N §4.4)', () => {
  it('formats a LocalDate without shifting it by the viewer zone', () => {
    expect(formatLocalDate('en', '2027-06-20')).toBe('June 20, 2027');
    expect(formatLocalDate('en', '2027-01-01', 'medium')).toBe('Jan 1, 2027');
    expect(formatLocalDate('en', 'not-a-date')).toBe('not-a-date');
  });

  it('formats an instant as a date in the wedding zone', () => {
    // 23:30 UTC on 22 Dec is already 23 Dec in Jerusalem, still 22 Dec in Lisbon.
    expect(formatInstantDate('en', '2026-12-22T23:30:00Z', 'Asia/Jerusalem')).toBe('Dec 23, 2026');
    expect(formatInstantDate('en', '2026-12-22T23:30:00Z', 'Europe/Lisbon')).toBe('Dec 22, 2026');
    expect(instantDateIn('2026-12-22T23:30:00Z', 'Asia/Jerusalem')).toBe('2026-12-23');
  });

  it('knows today in a zone', () => {
    const now = new Date('2026-12-17T23:30:00Z');
    expect(todayIn('Asia/Jerusalem', now)).toBe('2026-12-18');
    expect(todayIn('America/New_York', now)).toBe('2026-12-17');
  });

  it('adds months, clamping to the end of a shorter month', () => {
    expect(addMonths('2027-06-20', 12)).toBe('2028-06-20');
    expect(addMonths('2027-01-31', 1)).toBe('2027-02-28');
    expect(addMonths('2028-02-29', 12)).toBe('2029-02-28');
  });

  it('labels a zone with its offset now', () => {
    expect(utcOffsetLabel('Asia/Tokyo', new Date('2026-12-17T12:00:00Z'))).toBe('UTC+09:00');
    expect(utcOffsetLabel('UTC', new Date('2026-12-17T12:00:00Z'))).toBe('UTC+00:00');
  });
});

describe('defaultCurrency (UX.md §6.3)', () => {
  it('maps the browser region where the mapping is known, else nothing (the field stays required)', () => {
    expect(defaultCurrency(['he-IL'])).toBe('ILS');
    expect(defaultCurrency(['pt-PT', 'en'])).toBe('EUR');
    expect(defaultCurrency(['en-US'])).toBe('USD');
    expect(defaultCurrency(['xx-ZZ'])).toBeUndefined();
    expect(defaultCurrency([])).toBeUndefined();
  });
});
