import { render } from '@testing-library/react';
import { createIntl, type IntlConfig } from 'react-intl';
import { describe, expect, it } from 'vitest';
import en from './en.json';
import { I18nProvider, intlErrorsInTests, useI18n, type I18nContextValue } from './I18nProvider';
import type { MessageKey } from './locale';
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

});

/**
 * A sample for every argument name the catalog uses. A message with an argument that's missing here
 * fails with FORMAT_ERROR: add a sample of the right type (number for plural/number, string otherwise).
 */
const SAMPLE_VALUES = {
  page: 'Guests',
  count: 2,
  builtIn: 'Family, Friends, Work, Other',
  groups: 'Bride · Family, Friends',
  category: 'Friends',
  guest: 'רות לוי',
  table: 'Table 4',
  taken: 7,
  capacity: 10,
  name: 'Dana Levi',
  traceId: '4bf92f3577b34da6',
  text: 'Invite sent.',
  max: 200,
  min: 0,
  seconds: 30,
  role: 'Owner',
  date: '23 Dec 2026',
  zone: 'Europe/Lisbon',
  value: 'Cohen family',
  email: 'jo@example.test',
  wedding: 'Dana & Alex',
  step: 1,
  angle: 90,
  total: 2,
  time: '14:02',
  field: 'Wedding name',
  message: 'Enter a value.',
  first: 'Ruth',
  last: 'Levi',
  state: 'Seated',
  names: 'Ruth Levi, Dan Levi',
  current: 1,
  pages: 3,
  rows: 1214,
  ready: 1202,
  errors: 12,
  duplicates: 9,
  guests: 1201,
  households: 412,
  column: 'phone',
  row: 41,
  attempt: 2,
  attempts: 3,
  number: 2,
  columns: 'household, first_name',
  generation: 2,
  attending: 1,
  partner1: 'Dana',
  partner2: 'Alex',
  household: 'The Levi family',
  answer: 'Attending, Fish',
  mark: 'New',
  label: 'Who',
  meal: 'Fish',
  couple: 'Dana & Alex',
  when: 'Jun 5, 2027, 2:02 PM',
  from: 'Fish',
  to: 'Vegetarian',
  details: 'child',
  free: 3,
  // D-123: the household move's drag hint and refusal.
  key: 'Alt',
  needed: 5,
  n: 118,
  minutes: 3,
  rate: 0.62,
  done: 3,
  responded: 31,
  invited: 50,
  days: 12,
  seated: 96,
  fixed: 2,
  second: 'Levi',
  group: 'School friends',
  // D-121: a relation group's label parts.
  side: 'Bride',
  relation: 'Friends',
  tag: 'School friends',
  tables: 2,
  tableList: 'Table 5, Table 6',
  seats: 324,
  short: 34,
  expected: 290,
  awaiting: 50,
  waiting: 1,
  item: 'Dance floor',
  kind: 'Stage',
  shape: 'Round',
  bringer: 'Dana Levi',
  type: 'household',
  rule: 'Keep Ruth Levi and School friends together',
  subject: 'Ruth Levi (guest)',
  target: 'Table 1 · Family',
  pin: 'Ruth Levi (guest) at Table 1',
  mode: 'Fill empty seats',
  status: 'Ready',
  added: 12,
  moved: 3,
  unplaced: 4,
  repaired: 5,
  setting: 'WF_SEATING_AI_PROVIDER',
  claude: 'claude',
  ollama: 'ollama',
  selected: 1,
  position: 2,
  preset: "Bride's side · Friends",
  year: 2026,
};

/** ICU syntax that must never reach the screen (react-intl's fallback renders the message source). */
const ICU_SOURCE = /[{}<>]/;

function withI18n(): I18nContextValue {
  let captured: I18nContextValue | undefined;
  function Probe() {
    captured = useI18n();
    return null;
  }
  render(
    <I18nProvider>
      <Probe />
    </I18nProvider>,
  );
  if (captured === undefined) throw new Error('I18nProvider did not render');
  return captured;
}

const KEYS = Object.keys(en) as MessageKey[];

describe('the English catalog through useI18n()', () => {
  it.each(KEYS)('t("%s") formats to plain text without ICU source', (key) => {
    const { t } = withI18n();
    const text = t(key, SAMPLE_VALUES);
    expect(typeof text).toBe('string');
    expect(text).not.toMatch(ICU_SOURCE);
    expect(intlErrorsInTests).toEqual([]);
  });

  it.each(KEYS)('rich("%s") formats to React nodes without ICU source', (key) => {
    const { rich } = withI18n();
    const { container } = render(<p>{rich(key, SAMPLE_VALUES)}</p>);
    expect(container.textContent).not.toMatch(ICU_SOURCE);
    expect(intlErrorsInTests).toEqual([]);
  });

  it('t() isolates <bdi> values with Unicode isolates instead of showing the tag', () => {
    const { t } = withI18n();
    expect(t('shell.account.signedInAs', { name: 'רות לוי' })).toBe('Signed in as \u2068רות לוי\u2069');
  });

  it('rich() wraps the value in a <bdi> element', () => {
    const { rich } = withI18n();
    const { container } = render(<p>{rich('shell.account.signedInAs', { name: 'רות לוי' })}</p>);
    expect(container.querySelector('bdi')?.textContent).toBe('רות לוי');
    expect(container.textContent).toBe('Signed in as רות לוי');
  });

  it('records a missing argument, which fails the test that caused it (setup.ts)', () => {
    const { t } = withI18n();
    t('guests.count');
    expect(intlErrorsInTests.splice(0)).toEqual([expect.stringContaining('FORMAT_ERROR')]);
  });
});
