import { describe, expect, it } from 'vitest';
import { guestKeys, pointerTarget } from '../batch/batch';
import { emptyRow, type EnteredRow, enteredDuplicates, fillFromPaste, parsePastedPeople, rowErrors, rowIds, toBatchPeople } from './several';

const row = (id: string, values: Partial<EnteredRow> = {}): EnteredRow => ({ ...emptyRow(id), ...values });

describe('parsePastedPeople', () => {
  it('reads a name a line, the first word as the first name', () => {
    expect(parsePastedPeople('Dana Levi\r\n\n  Noa  \nYael Bar Cohen\n')).toEqual([
      { firstName: 'Dana', lastName: 'Levi', email: '', phone: '' },
      { firstName: 'Noa', lastName: '', email: '', phone: '' },
      { firstName: 'Yael', lastName: 'Bar Cohen', email: '', phone: '' },
    ]);
  });

  it('reads spreadsheet columns: first, last, email, phone', () => {
    expect(parsePastedPeople('Dana\tLevi\tdana@example.test\t+972500000101\nNoa\t\t\t')).toEqual([
      { firstName: 'Dana', lastName: 'Levi', email: 'dana@example.test', phone: '+972500000101' },
      { firstName: 'Noa', lastName: '', email: '', phone: '' },
    ]);
  });

  it('leaves a single line to the normal paste', () => {
    expect(parsePastedPeople('Dana Levi')).toBeUndefined();
    expect(parsePastedPeople('Dana Levi\n\n')).toBeUndefined();
  });
});

describe('fillFromPaste', () => {
  it('fills the row pasted into and the blank rows after it, skips filled ones, then adds rows', () => {
    const newId = rowIds();
    const rows = [row('a', { firstName: 'Kept' }), row('b', { email: 'mine@example.test' }), row('c', { firstName: 'Also kept' }), row('d')];
    const people = ['One', 'Two', 'Three'].map((firstName) => ({ firstName, lastName: '', email: '', phone: '' }));
    const filled = fillFromPaste(rows, 1, people, newId);
    expect(filled.map((entry) => [entry.id, entry.firstName, entry.email])).toEqual([
      ['a', 'Kept', ''],
      ['b', 'One', 'mine@example.test'],
      ['c', 'Also kept', ''],
      ['d', 'Two', ''],
      ['row-0', 'Three', ''],
    ]);
  });
});

describe('rowErrors', () => {
  it('skips blank rows and needs a first name in any other', () => {
    expect(rowErrors(row('a'), undefined)).toEqual({});
    expect(rowErrors(row('a', { lastName: 'Levi' }), undefined)).toEqual({ firstName: 'REQUIRED' });
    expect(rowErrors(row('a', { firstName: 'Dana', lastName: 'x'.repeat(101) }), undefined)).toEqual({ lastName: 'TOO_LONG' });
  });

  it('checks the email and the phone, a local number only with the wedding country code', () => {
    expect(rowErrors(row('a', { firstName: 'Dana', email: 'nope', phone: '050-000-0101' }), undefined)).toEqual({ email: 'INVALID_EMAIL', phone: 'INVALID_PHONE' });
    expect(rowErrors(row('a', { firstName: 'Dana', email: 'dana@example.test', phone: '050-000-0101' }), '972')).toEqual({});
  });
});

describe('enteredDuplicates and toBatchPeople', () => {
  it('flags a match with a guest or an earlier row, and sends the filled rows normalized', () => {
    const existing = guestKeys([{ email: 'Dana@Example.test', phone: null, name: 'Dana Levi' }]);
    const rows = [
      row('a', { firstName: 'Dana', email: 'dana@example.test' }),
      row('b', { firstName: 'Noa', phone: '050-000-0102' }),
      row('c'),
      row('d', { firstName: 'Noa B', phone: '+972 50 000 0102' }),
    ];
    const duplicates = enteredDuplicates(rows, existing, '972');
    expect([...duplicates]).toEqual([
      ['a', { kind: 'GUEST', name: 'Dana Levi' }],
      ['d', { kind: 'LIST' }],
    ]);
    expect(toBatchPeople(rows, '972')).toEqual([
      { id: 'a', firstName: 'Dana', lastName: '', email: 'dana@example.test', phone: '' },
      { id: 'b', firstName: 'Noa', lastName: '', email: '', phone: '+972500000102' },
      { id: 'd', firstName: 'Noa B', lastName: '', email: '', phone: '+972500000102' },
    ]);
  });
});

describe('pointerTarget', () => {
  it('maps /guests/<i>/<field> to the i-th person sent', () => {
    const people = toBatchPeople([row('a', { firstName: 'A' }), row('b'), row('c', { firstName: 'C' })], undefined);
    expect(pointerTarget('/guests/1/email', people)).toEqual({ id: 'c', field: 'email' });
    expect(pointerTarget('/guests/2/email', people)).toBeUndefined();
    expect(pointerTarget('/guests/0/tagIds', people)).toBeUndefined();
    expect(pointerTarget('/guests', people)).toBeUndefined();
  });
});
