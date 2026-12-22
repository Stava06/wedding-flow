// A small vCard reader for "Add from contacts" (D-119, UX.md §6.5c): iPhone and desktop users
// export contacts as a `.vcf` file, which is read here, in the browser, and never uploaded.
// Handles vCard 2.1, 3.0 (RFC 2426) and 4.0 (RFC 6350) as address books export them: folded lines,
// `FN` and `N`, `TEL` and `EMAIL` with their types, quoted-printable and base64 text with a
// charset (Android's 2.1 exports write Hebrew names as `=D7=93…`), backslash escapes, `item1.`
// groups and many cards per file. Everything else (photos, addresses, notes) is skipped.
// No dependency; pure functions, unit tested (vcard.test.ts).

/** One phone number or email address of a card, in the card's order, with its lower-cased types. */
export interface VCardValue {
  value: string;
  types: string[];
  pref: boolean;
}

export interface VCard {
  /** `FN`, or the name built from `N`. */
  fullName: string;
  firstName: string;
  lastName: string;
  /** Preferred first (`PREF`/`TYPE=pref`), then mobile numbers, then the card's order. */
  phones: VCardValue[];
  emails: VCardValue[];
}

export type VCardStatus = 'OK' | 'EMPTY' | 'NOT_VCARD';

export interface VCardResult {
  cards: VCard[];
  /** `EMPTY`: a vCard file with no usable contact; `NOT_VCARD`: no `BEGIN:VCARD` at all. */
  status: VCardStatus;
  /** More than {@link VCARD_MAX_CARDS} cards: the rest were left out. */
  truncated: boolean;
}

/** A whole phone book with photos can be large; the parse is linear, so this is only a sanity cap. */
export const VCARD_MAX_BYTES = 20 * 1024 * 1024;
export const VCARD_MAX_CARDS = 2000;

interface ContentLine {
  name: string;
  params: Map<string, string[]>;
  value: string;
}

const QP_HEAD = /(^|;)\s*(ENCODING\s*=\s*)?QUOTED-PRINTABLE\s*(;|$)/i;
const CARD_BOUNDARY = /^(BEGIN|END)\s*:\s*VCARD\s*$/i;

/** The part of a line before its first `:` outside double quotes (the name and parameters). */
function splitHead(line: string): [head: string, value: string] | undefined {
  let quoted = false;
  for (let i = 0; i < line.length; i++) {
    const c = line[i];
    if (c === '"') quoted = !quoted;
    else if (c === ':' && !quoted) return [line.slice(0, i), line.slice(i + 1)];
  }
  return undefined;
}

/**
 * Physical lines to logical ones: a line starting with a space or tab continues the previous one
 * (RFC 6350 §3.2: the line break and that one character are removed). A quoted-printable value
 * (vCard 2.1) ending in `=` continues on the next line (a soft line break), except onto a card's
 * `BEGIN:`/`END:` line: a malformed export ending a value in `=` right before it keeps the card end.
 */
export function unfold(text: string): string[] {
  const physical = text.split(/\r\n|\r|\n/);
  const logical: string[] = [];
  for (let i = 0; i < physical.length; i++) {
    const line = physical[i] ?? '';
    if ((line.startsWith(' ') || line.startsWith('\t')) && logical.length > 0) {
      logical[logical.length - 1] = `${logical[logical.length - 1] ?? ''}${line.slice(1)}`;
      continue;
    }
    let current = line;
    const head = splitHead(current)?.[0] ?? '';
    if (QP_HEAD.test(head)) {
      while (current.endsWith('=') && i + 1 < physical.length && !CARD_BOUNDARY.test(physical[i + 1] ?? '')) {
        i++;
        current = current.slice(0, -1) + (physical[i] ?? '').replace(/^[ \t]+/, '');
      }
    }
    logical.push(current);
  }
  return logical;
}

/** Splits on `sep` outside double quotes, keeping backslash escapes for the caller. */
function splitUnquoted(text: string, sep: string): string[] {
  const parts: string[] = [];
  let quoted = false;
  let start = 0;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (c === '"') quoted = !quoted;
    else if (c === sep && !quoted) {
      parts.push(text.slice(start, i));
      start = i + 1;
    }
  }
  parts.push(text.slice(start));
  return parts;
}

/** vCard 2.1 bare parameters: `TEL;CELL;PREF:` and `FN;QUOTED-PRINTABLE:`. */
const ENCODINGS = new Set(['QUOTED-PRINTABLE', 'BASE64', 'B', '8BIT', '7BIT']);

function parseLine(line: string): ContentLine | undefined {
  const split = splitHead(line);
  if (split === undefined) return undefined;
  const [head, value] = split;
  const [rawName = '', ...rawParams] = splitUnquoted(head, ';');
  // "item1.TEL": the group prefix is dropped.
  const name = rawName.slice(rawName.lastIndexOf('.') + 1).trim().toUpperCase();
  const params = new Map<string, string[]>();
  const add = (key: string, values: string[]) => {
    params.set(key, [...(params.get(key) ?? []), ...values]);
  };
  for (const raw of rawParams) {
    const eq = raw.indexOf('=');
    if (eq < 0) {
      const bare = raw.trim().toUpperCase();
      if (bare === '') continue;
      if (ENCODINGS.has(bare)) add('ENCODING', [bare]);
      else add('TYPE', [bare]);
      continue;
    }
    const key = raw.slice(0, eq).trim().toUpperCase();
    const values = splitUnquoted(raw.slice(eq + 1), ',').map((v) => v.trim().replace(/^"(.*)"$/, '$1'));
    add(key, values);
  }
  return { name, params, value };
}

function decodeBytes(bytes: Uint8Array, charset: string | undefined): string {
  try {
    return new TextDecoder(charset ?? 'utf-8').decode(bytes);
  } catch {
    // An unknown charset label: UTF-8 is what modern exporters write anyway.
    return new TextDecoder('utf-8').decode(bytes);
  }
}

/** Quoted-printable (RFC 2045 §6.7) to bytes; `=XX` is a byte, anything else is itself. */
export function decodeQuotedPrintable(value: string, charset?: string): string {
  const bytes: number[] = [];
  const encoder = new TextEncoder();
  for (let i = 0; i < value.length; i++) {
    const c = value[i] ?? '';
    const hex = value.slice(i + 1, i + 3);
    if (c === '=' && /^[0-9A-Fa-f]{2}$/.test(hex)) {
      bytes.push(Number.parseInt(hex, 16));
      i += 2;
    } else {
      bytes.push(...encoder.encode(c));
    }
  }
  return decodeBytes(Uint8Array.from(bytes), charset);
}

function decodeBase64(value: string, charset?: string): string {
  try {
    const binary = atob(value.replace(/\s+/g, ''));
    return decodeBytes(Uint8Array.from(binary, (c) => c.charCodeAt(0)), charset);
  } catch {
    return '';
  }
}

/** The value as text: transfer encoding undone, in its charset. */
function decodeValue(line: ContentLine): string {
  const encoding = line.params.get('ENCODING')?.[0]?.toUpperCase();
  const charset = line.params.get('CHARSET')?.[0];
  if (encoding === 'QUOTED-PRINTABLE') return decodeQuotedPrintable(line.value, charset);
  if (encoding === 'B' || encoding === 'BASE64') return decodeBase64(line.value, charset);
  return line.value;
}

/** Text escapes (RFC 6350 §3.4): `\,` `\;` `\\` and `\n` (a newline becomes a space in a name). */
export function unescapeText(value: string): string {
  return value.replace(/\\([\\,;nN:])/g, (_, c: string) => (c === 'n' || c === 'N' ? ' ' : c));
}

/** Splits a structured value (`N`) on `;` that isn't escaped. */
function splitStructured(value: string): string[] {
  const parts: string[] = [];
  let current = '';
  for (let i = 0; i < value.length; i++) {
    const c = value[i] ?? '';
    if (c === '\\' && i + 1 < value.length) {
      current += c + (value[i + 1] ?? '');
      i++;
    } else if (c === ';') {
      parts.push(current);
      current = '';
    } else {
      current += c;
    }
  }
  parts.push(current);
  return parts.map((part) => clean(unescapeText(part)));
}

function clean(value: string): string {
  return value.replace(/\s+/g, ' ').trim();
}

function typesOf(line: ContentLine): { types: string[]; pref: boolean } {
  const types = (line.params.get('TYPE') ?? []).flatMap((type) => type.split(',')).map((type) => type.trim().toLowerCase()).filter((type) => type !== '');
  return { types: types.filter((type) => type !== 'pref'), pref: types.includes('pref') || line.params.has('PREF') };
}

/** `tel:+1-555-0100;ext=12` → `+1-555-0100`; a plain number stays as written. */
function phoneValue(value: string): string {
  return clean(value.replace(/^tel:/i, '').split(';')[0] ?? '');
}

function emailValue(value: string): string {
  return clean(value.replace(/^mailto:/i, ''));
}

const rank = (item: VCardValue) => (item.pref ? 0 : item.types.includes('cell') || item.types.includes('mobile') ? 1 : 2);

interface Draft {
  fn: string;
  n: string[] | undefined;
  phones: VCardValue[];
  emails: VCardValue[];
}

function finish(draft: Draft): VCard | undefined {
  const [family = '', given = ''] = draft.n ?? [];
  let firstName = given;
  let lastName = family;
  if (firstName === '' && lastName === '' && draft.fn !== '') {
    const [first = '', ...rest] = draft.fn.split(' ');
    firstName = first;
    lastName = rest.join(' ');
  } else if (firstName === '' && lastName !== '') {
    // Only a family name (some exports put a one-word name there): it becomes the first name.
    firstName = lastName;
    lastName = '';
  }
  const fullName = draft.fn !== '' ? draft.fn : clean(`${firstName} ${lastName}`);
  const dedupe = (items: VCardValue[], key: (value: string) => string) => {
    const seen = new Set<string>();
    return items.filter((item) => {
      const k = key(item.value);
      if (item.value === '' || seen.has(k)) return false;
      seen.add(k);
      return true;
    });
  };
  // A stable sort: the preferred, then mobile numbers, then the card's own order.
  const phones = dedupe(draft.phones, (value) => value.replace(/[^0-9+]/g, '')).sort((a, b) => rank(a) - rank(b));
  const emails = dedupe(draft.emails, (value) => value.toLowerCase()).sort((a, b) => Number(b.pref) - Number(a.pref));
  if (fullName === '' && phones.length === 0 && emails.length === 0) return undefined;
  return { fullName, firstName, lastName, phones, emails };
}

/**
 * Reads every card of a `.vcf` file's text. A card without a name, phone or email is skipped; a
 * file without any `BEGIN:VCARD` is `NOT_VCARD`, and one whose cards are all empty is `EMPTY`.
 */
export function parseVCards(text: string): VCardResult {
  const body = text.replace(/^\uFEFF/, '');
  let sawCard = false;
  let truncated = false;
  const cards: VCard[] = [];
  let draft: Draft | undefined;
  for (const raw of unfold(body)) {
    const line = parseLine(raw);
    if (line === undefined) continue;
    if (line.name === 'BEGIN' && line.value.trim().toUpperCase() === 'VCARD') {
      sawCard = true;
      draft = { fn: '', n: undefined, phones: [], emails: [] };
      continue;
    }
    if (line.name === 'END' && line.value.trim().toUpperCase() === 'VCARD') {
      const card = draft === undefined ? undefined : finish(draft);
      draft = undefined;
      if (card === undefined) continue;
      if (cards.length >= VCARD_MAX_CARDS) {
        truncated = true;
        break;
      }
      cards.push(card);
      continue;
    }
    if (draft === undefined) continue;
    switch (line.name) {
      case 'FN':
        if (draft.fn === '') draft.fn = clean(unescapeText(decodeValue(line)));
        break;
      case 'N':
        draft.n ??= splitStructured(decodeValue(line));
        break;
      case 'TEL':
        draft.phones.push({ value: phoneValue(decodeValue(line)), ...typesOf(line) });
        break;
      case 'EMAIL':
        draft.emails.push({ value: emailValue(unescapeText(decodeValue(line))), ...typesOf(line) });
        break;
      default:
        break;
    }
  }
  const status: VCardStatus = !sawCard ? 'NOT_VCARD' : cards.length === 0 ? 'EMPTY' : 'OK';
  return { cards, status, truncated };
}
