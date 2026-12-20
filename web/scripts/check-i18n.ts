/// <reference types="node" />
// The catalog completeness check (ACCESSIBILITY_AND_I18N §4.1). `pnpm check:i18n` fails when:
// - a key of the English catalog (the source of truth) is missing from another catalog, or the
//   other catalog has a key English doesn't;
// - a message doesn't parse as ICU MessageFormat (with an `other` clause in every plural/select);
// - a translation uses different arguments or rich-text tags (`<bdi>`, `<b>`) than the English one;
// - a plural uses a category the locale doesn't have in CLDR (Hebrew: one, two, other).
// Argument *types* may differ: a translation can use `{count, plural, …}` where English has
// `{count, number}`. Runs with Node's type stripping, so only erasable TypeScript syntax here.
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parse, TYPE, type MessageFormatElement } from '@formatjs/icu-messageformat-parser';

export type Catalog = Record<string, string>;

/** The argument names and tag names a message uses, e.g. `{count}` and `<bdi>`. */
function collect(elements: MessageFormatElement[], into: Set<string>, pluralKeys: Set<string>): void {
  for (const element of elements) {
    switch (element.type) {
      case TYPE.argument:
      case TYPE.number:
      case TYPE.date:
      case TYPE.time:
        into.add(`{${element.value}}`);
        break;
      case TYPE.select:
        into.add(`{${element.value}}`);
        for (const option of Object.values(element.options)) collect(option.value, into, pluralKeys);
        break;
      case TYPE.plural:
        into.add(`{${element.value}}`);
        for (const [key, option] of Object.entries(element.options)) {
          if (!key.startsWith('=')) pluralKeys.add(key);
          collect(option.value, into, pluralKeys);
        }
        break;
      case TYPE.tag:
        into.add(`<${element.value}>`);
        collect(element.children, into, pluralKeys);
        break;
      default:
        break;
    }
  }
}

interface Parsed {
  placeholders: Set<string>;
  pluralKeys: Set<string>;
}

function parseMessage(message: string): Parsed {
  const placeholders = new Set<string>();
  const pluralKeys = new Set<string>();
  collect(parse(message, { requiresOtherClause: true }), placeholders, pluralKeys);
  return { placeholders, pluralKeys };
}

const sorted = (set: Set<string>) => [...set].sort().join(' ');

/**
 * Compares a translated catalog with the source catalog and returns one line per problem (empty
 * when the translation is complete and consistent).
 */
export function checkCatalogs(
  source: Catalog,
  sourceLocale: string,
  target: Catalog,
  targetLocale: string,
): string[] {
  const problems: string[] = [];
  const categories = {
    [sourceLocale]: new Set<string>(new Intl.PluralRules(sourceLocale).resolvedOptions().pluralCategories),
    [targetLocale]: new Set<string>(new Intl.PluralRules(targetLocale).resolvedOptions().pluralCategories),
  };

  const parseOrReport = (locale: string, key: string, message: unknown): Parsed | undefined => {
    if (typeof message !== 'string') {
      problems.push(`${locale}: ${key}: the message isn't a string`);
      return undefined;
    }
    try {
      const parsed = parseMessage(message);
      const unknown = [...parsed.pluralKeys].filter((category) => !categories[locale]?.has(category));
      if (unknown.length > 0) problems.push(`${locale}: ${key}: plural categories ${unknown.join(', ')} don't exist in ${locale}`);
      return parsed;
    } catch (error) {
      problems.push(`${locale}: ${key}: invalid ICU message (${error instanceof Error ? error.message : String(error)})`);
      return undefined;
    }
  };

  for (const key of Object.keys(target)) {
    if (!Object.hasOwn(source, key)) problems.push(`${targetLocale}: ${key}: not in the ${sourceLocale} catalog`);
  }
  for (const [key, sourceMessage] of Object.entries(source)) {
    const sourceParsed = parseOrReport(sourceLocale, key, sourceMessage);
    if (!Object.hasOwn(target, key)) {
      problems.push(`${targetLocale}: ${key}: missing`);
      continue;
    }
    const targetParsed = parseOrReport(targetLocale, key, target[key]);
    if (sourceParsed === undefined || targetParsed === undefined) continue;
    const expected = sorted(sourceParsed.placeholders);
    const actual = sorted(targetParsed.placeholders);
    if (expected !== actual) {
      problems.push(`${targetLocale}: ${key}: placeholders differ (${sourceLocale}: ${expected || 'none'}; ${targetLocale}: ${actual || 'none'})`);
    }
  }
  return problems;
}

/** Every catalog in src/i18n is checked against en.json. */
const TRANSLATIONS = ['he'];

function main(): void {
  const dir = join(dirname(fileURLToPath(import.meta.url)), '../src/i18n');
  const read = (locale: string) => JSON.parse(readFileSync(join(dir, `${locale}.json`), 'utf8')) as Catalog;
  const en = read('en');
  const problems = TRANSLATIONS.flatMap((locale) => checkCatalogs(en, 'en', read(locale), locale));
  if (problems.length > 0) {
    console.error(`i18n check failed (${problems.length.toString()}):\n${problems.map((p) => `  ${p}`).join('\n')}`);
    process.exit(1);
  }
  console.log(`i18n check passed: ${Object.keys(en).length.toString()} keys in en and ${TRANSLATIONS.join(', ')}.`);
}

if (import.meta.main) main();
