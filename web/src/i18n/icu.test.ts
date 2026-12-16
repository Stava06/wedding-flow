import { describe, expect, it } from 'vitest';
import en from './en.json';
import { formatMessage, parseMessage } from './icu';

const guests = '{count, plural, =0 {No guests} one {# guest} other {# guests}}';

describe('ICU subset', () => {
  it('formats English plurals with an exact match, one and other', () => {
    expect(formatMessage(guests, { count: 0 })).toBe('No guests');
    expect(formatMessage(guests, { count: 1 })).toBe('1 guest');
    expect(formatMessage(guests, { count: 1234 })).toBe('1,234 guests');
  });

  it('uses CLDR categories of the locale (Hebrew has "two")', () => {
    const message = '{n, plural, one {one} two {two} other {other}}';
    expect(formatMessage(message, { n: 2 }, 'he')).toBe('two');
    expect(formatMessage(message, { n: 2 }, 'en')).toBe('other');
  });

  it('formats arguments, numbers, select and nesting', () => {
    expect(formatMessage('{page} · WeddingFlow', { page: 'Guests' })).toBe('Guests · WeddingFlow');
    expect(formatMessage('{n, number} bytes', { n: 1048576 })).toBe('1,048,576 bytes');
    expect(
      formatMessage('{role, select, OWNER {{n, plural, one {# owner} other {# owners}}} other {members}}', { role: 'OWNER', n: 2 }),
    ).toBe('2 owners');
    expect(formatMessage('{role, select, OWNER {x} other {members}}', { role: 'NEW_ENUM' })).toBe('members');
  });

  it('honours ICU apostrophe quoting', () => {
    expect(formatMessage("You're signed out")).toBe("You're signed out");
    expect(formatMessage("Use '{braces}' and ''quotes''")).toBe("Use {braces} and 'quotes'");
  });

  it('rejects plural or select without other, and unsupported syntax', () => {
    expect(() => parseMessage('{n, plural, one {x}}')).toThrow(SyntaxError);
    expect(() => parseMessage('{d, date, short}')).toThrow(SyntaxError);
    expect(() => parseMessage('{n, plural, offset:1 other {x}}')).toThrow(SyntaxError);
  });

  it('parses every message of the English catalog', () => {
    for (const [key, message] of Object.entries(en)) {
      expect(() => parseMessage(message), key).not.toThrow();
    }
  });
});
