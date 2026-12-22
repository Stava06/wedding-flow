import { describe, expect, it } from 'vitest';
import { decodeQuotedPrintable, parseVCards, unescapeText, unfold, VCARD_MAX_CARDS } from './vcard';

// Synthetic contacts only (CLAUDE.md): example.test addresses and 555 / 050-000 numbers.
const crlf = (...lines: string[]) => `${lines.join('\r\n')}\r\n`;

describe('parseVCards', () => {
  it('reads a vCard 3.0 card: N for the name parts, FN for the full name, TEL and EMAIL with types', () => {
    const { cards, status } = parseVCards(
      crlf(
        'BEGIN:VCARD',
        'VERSION:3.0',
        'N:Levi;Dana;Ruth;Dr.;',
        'FN:Dr. Dana Ruth Levi',
        'TEL;TYPE=HOME,VOICE:+1 555 0100',
        'TEL;TYPE=CELL:+1 (555) 0101',
        'EMAIL;TYPE=INTERNET:dana@example.test',
        'END:VCARD',
      ),
    );
    expect(status).toBe('OK');
    expect(cards).toEqual([
      {
        fullName: 'Dr. Dana Ruth Levi',
        firstName: 'Dana',
        lastName: 'Levi',
        // The mobile number first.
        phones: [
          { value: '+1 (555) 0101', types: ['cell'], pref: false },
          { value: '+1 555 0100', types: ['home', 'voice'], pref: false },
        ],
        emails: [{ value: 'dana@example.test', types: ['internet'], pref: false }],
      },
    ]);
  });

  it('reads vCard 4.0: tel: URIs, PREF parameters, quoted type lists and groups', () => {
    const { cards } = parseVCards(
      crlf(
        'BEGIN:VCARD',
        'VERSION:4.0',
        'FN:Ron Cohen',
        'N:Cohen;Ron;;;',
        'TEL;VALUE=uri;TYPE="voice,cell":tel:+1-555-0102',
        'item1.TEL;VALUE=uri;PREF=1;TYPE=work:tel:+1-555-0103;ext=7',
        'item1.X-ABLabel:Office',
        'EMAIL;TYPE=work:ron@work.example.test',
        'EMAIL;PREF=1:mailto:ron@example.test',
        'END:VCARD',
      ),
    );
    expect(cards[0]?.phones.map((phone) => phone.value)).toEqual(['+1-555-0103', '+1-555-0102']);
    expect(cards[0]?.phones[0]).toEqual({ value: '+1-555-0103', types: ['work'], pref: true });
    expect(cards[0]?.emails.map((email) => email.value)).toEqual(['ron@example.test', 'ron@work.example.test']);
  });

  it('unfolds long lines (a space or tab starts a continuation)', () => {
    const { cards } = parseVCards(crlf('BEGIN:VCARD', 'VERSION:3.0', 'FN:Avigail Bat-', ' Sheva Mizrahi', 'N:Mizrahi;Avigail;;;', 'EMAIL:avigail.bat-sheva', '\t@example.test', 'END:VCARD'));
    expect(cards[0]?.fullName).toBe('Avigail Bat-Sheva Mizrahi');
    expect(cards[0]?.emails[0]?.value).toBe('avigail.bat-sheva@example.test');
  });

  it('decodes vCard 2.1 quoted-printable UTF-8 (Hebrew names), soft line breaks included', () => {
    // "דנה לוי" as UTF-8 bytes, the way Android exports it, split by a soft line break.
    const { cards } = parseVCards(
      crlf(
        'BEGIN:VCARD',
        'VERSION:2.1',
        'N;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=D7=9C=D7=95=D7=99;=D7=93=D7=A0=D7=94;;;',
        'FN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=D7=93=D7=A0=D7=94=20=D7=9C=',
        '=D7=95=D7=99',
        'TEL;CELL;PREF:050-000-0101',
        'TEL;HOME:03-000-0102',
        'END:VCARD',
      ),
    );
    expect(cards[0]).toMatchObject({ fullName: 'דנה לוי', firstName: 'דנה', lastName: 'לוי' });
    expect(cards[0]?.phones).toEqual([
      { value: '050-000-0101', types: ['cell'], pref: true },
      { value: '03-000-0102', types: ['home'], pref: false },
    ]);
  });

  it('reads raw UTF-8 Hebrew and bare 2.1 QUOTED-PRINTABLE parameters', () => {
    const { cards } = parseVCards(
      crlf('BEGIN:VCARD', 'VERSION:3.0', 'FN:נועה כהן', 'N:כהן;נועה;;;', 'END:VCARD', 'BEGIN:VCARD', 'VERSION:2.1', 'FN;QUOTED-PRINTABLE:Gil=20Peretz', 'END:VCARD'),
    );
    expect(cards.map((card) => [card.firstName, card.lastName])).toEqual([
      ['נועה', 'כהן'],
      ['Gil', 'Peretz'],
    ]);
  });

  it('decodes base64 text in another charset', () => {
    // "Zoë" in ISO-8859-1, base64.
    const { cards } = parseVCards(crlf('BEGIN:VCARD', 'VERSION:3.0', 'FN;ENCODING=b;CHARSET=ISO-8859-1:Wm/r', 'END:VCARD'));
    expect(cards[0]?.firstName).toBe('Zoë');
  });

  it('reads many cards, LF or CR line ends and a byte-order mark, and skips other properties', () => {
    const text = '\uFEFFBEGIN:VCARD\nVERSION:3.0\nFN:Tal\nPHOTO;ENCODING=b;TYPE=JPEG:AAAA\n BBBB\nADR:;;1 Example St;;;;\nEND:VCARD\rBEGIN:VCARD\rVERSION:3.0\rFN:Omer\rTEL:+15550104\rEND:VCARD\r';
    const { cards, status } = parseVCards(text);
    expect(status).toBe('OK');
    expect(cards.map((card) => card.fullName)).toEqual(['Tal', 'Omer']);
    expect(cards[0]?.phones).toEqual([]);
  });

  it('splits a full name when N is missing, and uses a lone family name as the first name', () => {
    const { cards } = parseVCards(crlf('BEGIN:VCARD', 'FN:Maya Ben David', 'END:VCARD', 'BEGIN:VCARD', 'N:Shira;;;;', 'END:VCARD'));
    expect(cards.map((card) => [card.firstName, card.lastName])).toEqual([
      ['Maya', 'Ben David'],
      ['Shira', ''],
    ]);
  });

  it('unescapes text and keeps an escaped semicolon inside a name part', () => {
    const { cards } = parseVCards(crlf('BEGIN:VCARD', 'N:Levi\\; Cohen;Dana\\, Jr.;;;', 'FN:Dana\\, Jr. Levi\\; Cohen', 'END:VCARD'));
    expect(cards[0]).toMatchObject({ firstName: 'Dana, Jr.', lastName: 'Levi; Cohen', fullName: 'Dana, Jr. Levi; Cohen' });
  });

  it('drops duplicate numbers and addresses within a card', () => {
    const { cards } = parseVCards(crlf('BEGIN:VCARD', 'FN:Eli', 'TEL:+1 555 0105', 'TEL;TYPE=cell:+1-555-0105', 'EMAIL:ELI@example.test', 'EMAIL:eli@example.test', 'END:VCARD'));
    expect(cards[0]?.phones).toHaveLength(1);
    expect(cards[0]?.emails).toHaveLength(1);
  });

  it('reports an empty file, a file without cards, and cards without anything usable', () => {
    expect(parseVCards('')).toEqual({ cards: [], status: 'NOT_VCARD', truncated: false });
    expect(parseVCards('first_name,last_name\nDana,Levi\n').status).toBe('NOT_VCARD');
    expect(parseVCards(crlf('BEGIN:VCARD', 'VERSION:3.0', 'NOTE:nothing else', 'END:VCARD')).status).toBe('EMPTY');
    // Malformed lines are skipped; an unterminated card is dropped.
    expect(parseVCards(crlf('BEGIN:VCARD', 'garbage without a colon', 'FN:Kept', 'END:VCARD', 'BEGIN:VCARD', 'FN:Never ended')).cards.map((card) => card.fullName)).toEqual(['Kept']);
  });

  it(`stops after ${String(VCARD_MAX_CARDS)} cards`, () => {
    const card = crlf('BEGIN:VCARD', 'FN:Guest', 'END:VCARD');
    const result = parseVCards(card.repeat(VCARD_MAX_CARDS + 1));
    expect(result.cards).toHaveLength(VCARD_MAX_CARDS);
    expect(result.truncated).toBe(true);
  });
});

describe('helpers', () => {
  it('unfold never joins a quoted-printable value ending in "=" with the card end', () => {
    expect(unfold('FN;QUOTED-PRINTABLE:Gil=20Peretz=\r\nEND:VCARD\r\nBEGIN:VCARD')).toEqual(['FN;QUOTED-PRINTABLE:Gil=20Peretz=', 'END:VCARD', 'BEGIN:VCARD']);
    const { cards } = parseVCards(
      crlf('BEGIN:VCARD', 'VERSION:2.1', 'FN;QUOTED-PRINTABLE:Gil=20Peretz=', 'END:VCARD', 'BEGIN:VCARD', 'VERSION:2.1', 'FN:Noa Cohen', 'END:VCARD'),
    );
    expect(cards.map((card) => card.firstName)).toEqual(['Gil', 'Noa']);
  });

  it('unfold keeps a non-quoted-printable value that ends in "="', () => {
    expect(unfold('NOTE:a=\r\nFN:b')).toEqual(['NOTE:a=', 'FN:b']);
  });

  it('decodeQuotedPrintable falls back to UTF-8 for an unknown charset', () => {
    expect(decodeQuotedPrintable('=D7=A9=D7=9C=D7=95=D7=9D', 'x-unknown')).toBe('שלום');
    expect(decodeQuotedPrintable('=E9', 'ISO-8859-1')).toBe('é');
  });

  it('unescapeText turns \\n into a space', () => {
    expect(unescapeText('a\\nb\\\\c')).toBe('a b\\c');
  });
});
