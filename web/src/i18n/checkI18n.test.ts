import { describe, expect, it } from 'vitest';
import { checkCatalogs } from '../../scripts/check-i18n';
import en from './en.json';
import he from './he.json';

const check = (source: Record<string, string>, target: Record<string, string>) => checkCatalogs(source, 'en', target, 'he');

describe('the i18n catalog check (pnpm check:i18n)', () => {
  it('passes for the committed catalogs', () => {
    expect(check(en, he)).toEqual([]);
  });

  it('passes when keys, arguments and tags match, even if argument types differ', () => {
    expect(
      check(
        { a: 'Hi <bdi>{name}</bdi>', b: '{count, number} more' },
        { a: 'שלום <bdi>{name}</bdi>', b: 'ועוד {count, plural, one {אחד} two {שניים} other {#}}' },
      ),
    ).toEqual([]);
  });

  it('reports keys missing on either side', () => {
    expect(check({ a: 'A', b: 'B' }, { a: 'א', c: 'ג' })).toEqual(['he: c: not in the en catalog', 'he: b: missing']);
  });

  it('reports messages that do not parse, in either catalog', () => {
    expect(check({ a: 'Hi {name' }, { a: 'שלום {name}' })).toEqual([expect.stringMatching(/^en: a: invalid ICU message/)]);
    expect(check({ a: 'Hi {name}' }, { a: 'שלום {name' })).toEqual([expect.stringMatching(/^he: a: invalid ICU message/)]);
    expect(check({ a: '<b>bold</b>' }, { a: '<b>מודגש' })).toEqual([expect.stringMatching(/^he: a: invalid ICU message/)]);
  });

  it('requires an other clause in every plural', () => {
    expect(check({ a: '{n, plural, one {#} other {#}}' }, { a: '{n, plural, one {#} two {#}}' })).toEqual([
      expect.stringMatching(/^he: a: invalid ICU message/),
    ]);
  });

  it('reports different arguments or tags', () => {
    expect(check({ a: 'Hi {name}' }, { a: 'שלום {nmae}' })).toEqual(['he: a: placeholders differ (en: {name}; he: {nmae})']);
    expect(check({ a: 'Hi <bdi>{name}</bdi>' }, { a: 'שלום {name}' })).toEqual([
      'he: a: placeholders differ (en: <bdi> {name}; he: {name})',
    ]);
    expect(check({ a: '{n, plural, one {# of {total}} other {# of {total}}}' }, { a: '{n, number}' })).toEqual([
      'he: a: placeholders differ (en: {n} {total}; he: {n})',
    ]);
    expect(check({ a: 'Saved' }, { a: 'נשמר {time}' })).toEqual(['he: a: placeholders differ (en: none; he: {time})']);
  });

  it('reports plural categories the locale does not have', () => {
    expect(check({ a: '{n, plural, one {#} other {#}}' }, { a: '{n, plural, one {#} many {#} other {#}}' })).toEqual([
      "he: a: plural categories many don't exist in he",
    ]);
    expect(check({ a: '{n, plural, =0 {none} one {#} two {#} other {#}}' }, { a: '{n, plural, =0 {אין} one {#} other {#}}' })).toEqual([
      "en: a: plural categories two don't exist in en",
    ]);
  });
});
