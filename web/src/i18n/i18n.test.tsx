import { render } from '@testing-library/react';
import { createIntl, type IntlConfig } from 'react-intl';
import { describe, expect, it } from 'vitest';
import en from './en.json';
import { RICH_TAGS } from './richTags';

function intlFor(locale: string, messages: Record<string, string> = en) {
  const errors: string[] = [];
  const onError: IntlConfig['onError'] = (error) => errors.push(error.code);
  return { intl: createIntl({ locale, defaultLocale: 'en', messages, onError }), errors };
}

const guests = '{count, plural, =0 {No guests} one {# guest} other {# guests}}';

describe('ICU messages through react-intl (D-60)', () => {
  it('formats English plurals with an exact match, one and other', () => {
    const { intl } = intlFor('en', { guests });
    expect(intl.formatMessage({ id: 'guests' }, { count: 0 })).toBe('No guests');
    expect(intl.formatMessage({ id: 'guests' }, { count: 1 })).toBe('1 guest');
    expect(intl.formatMessage({ id: 'guests' }, { count: 1234 })).toBe('1,234 guests');
  });

  it('uses the CLDR categories of the locale (Hebrew has "two")', () => {
    const messages = { m: '{n, plural, one {one} two {two} other {other}}' };
    expect(intlFor('he', messages).intl.formatMessage({ id: 'm' }, { n: 2 })).toBe('two');
    expect(intlFor('en', messages).intl.formatMessage({ id: 'm' }, { n: 2 })).toBe('other');
  });

  it('formats arguments, numbers, select and nesting', () => {
    const { intl } = intlFor('en', {
      title: '{page} · WeddingFlow',
      bytes: '{n, number} bytes',
      role: '{role, select, OWNER {{n, plural, one {# owner} other {# owners}}} other {members}}',
    });
    expect(intl.formatMessage({ id: 'title' }, { page: 'Guests' })).toBe('Guests · WeddingFlow');
    expect(intl.formatMessage({ id: 'bytes' }, { n: 1048576 })).toBe('1,048,576 bytes');
    expect(intl.formatMessage({ id: 'role' }, { role: 'OWNER', n: 2 })).toBe('2 owners');
    expect(intl.formatMessage({ id: 'role' }, { role: 'NEW_ENUM', n: 2 })).toBe('members');
  });

  it('honours ICU apostrophe quoting', () => {
    const { intl } = intlFor('en', { a: "You're signed out", b: "Use '{braces}' and ''quotes''" });
    expect(intl.formatMessage({ id: 'a' })).toBe("You're signed out");
    expect(intl.formatMessage({ id: 'b' })).toBe("Use {braces} and 'quotes'");
  });

  it('reports a missing argument instead of rendering silently', () => {
    const { intl, errors } = intlFor('en', { guests });
    intl.formatMessage({ id: 'guests' });
    expect(errors).toContain('FORMAT_ERROR');
  });

  it('wraps user values in <bdi> through rich-text tags, as text (no HTML)', () => {
    const { intl } = intlFor('en');
    const { container } = render(
      <p>
        {intl.formatMessage(
          { id: 'seating.assigned' },
          { ...RICH_TAGS, guest: 'רות לוי', table: '<img src=x onerror=alert(1)>', taken: 7, capacity: 10 },
        )}
      </p>,
    );
    const isolated = container.querySelectorAll('bdi');
    expect([...isolated].map((node) => node.textContent)).toEqual(['רות לוי', '<img src=x onerror=alert(1)>']);
    expect(container.querySelector('img')).toBeNull();
    expect(container.textContent).toBe('רות לוי seated at <img src=x onerror=alert(1)>. 7 of 10 seats taken.');
  });

  it('parses and formats every message of the English catalog', () => {
    const { intl, errors } = intlFor('en');
    const values = { page: 'P', count: 2, guest: 'G', table: 'T', taken: 1, capacity: 2, ...RICH_TAGS };
    const formatted = Object.keys(en).map((key) => intl.formatMessage({ id: key }, values));
    expect(formatted).toHaveLength(Object.keys(en).length);
    expect(errors).toEqual([]);
  });
});
