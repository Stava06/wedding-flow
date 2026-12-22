import { afterEach, describe, expect, it, vi } from 'vitest';
import { emptyPreset } from '../groupPreset';
import { buildRows, defaultCountryCode, fromPicker, guestKeys, isContactPickerSupported, rowError, splitName, toE164, toNewGuests } from './contacts';

// Synthetic contacts only.
describe('toE164', () => {
  it('keeps international numbers, dropping what people type between digits', () => {
    expect(toE164('+1 (555) 010-0101')).toBe('+15550100101');
    expect(toE164('+972 50-000-0101')).toBe('+972500000101');
    expect(toE164('00972 50 000 0101')).toBe('+972500000101');
    expect(toE164('\u202A+972-50-000-0101\u202C')).toBe('+972500000101');
  });

  it('adds the wedding country code to a local number, and only with one', () => {
    expect(toE164('050-000-0101', '972')).toBe('+972500000101');
    expect(toE164('050-000-0101')).toBeUndefined();
    expect(toE164('*1234', '972')).toBeUndefined();
    expect(toE164('', '972')).toBeUndefined();
  });

  it('defaultCountryCode: +972 for Hebrew weddings only', () => {
    expect(defaultCountryCode('he')).toBe('972');
    expect(defaultCountryCode('en')).toBeUndefined();
  });
});

describe('sources', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('splits a picked contact name and keeps its numbers and addresses', () => {
    expect(fromPicker({ name: ['', 'Dana Ruth Levi'], tel: ['+1 555 0101'], email: ['dana@example.test'] })).toEqual({
      firstName: 'Dana',
      lastName: 'Ruth Levi',
      phones: ['+1 555 0101'],
      emails: ['dana@example.test'],
    });
    expect(fromPicker({})).toEqual({ firstName: '', lastName: '', phones: [], emails: [] });
    expect(splitName('  נועה   כהן ')).toEqual({ firstName: 'נועה', lastName: 'כהן' });
  });

  it('detects the Contact Picker only when both navigator.contacts and ContactsManager exist', () => {
    expect(isContactPickerSupported()).toBe(false);
    vi.stubGlobal('ContactsManager', {});
    expect(isContactPickerSupported()).toBe(false);
    Object.defineProperty(navigator, 'contacts', { value: { select: vi.fn() }, configurable: true });
    expect(isContactPickerSupported()).toBe(true);
    Reflect.deleteProperty(navigator, 'contacts');
  });
});

describe('buildRows', () => {
  const existing = guestKeys([
    { name: 'Ruth Cohen', email: 'Ruth@Example.test', phone: null },
    { name: 'Ron Levi', email: null, phone: '+972500000102' },
  ]);

  it('chooses the first valid phone and email, and counts the numbers it had to leave out', () => {
    const [row] = buildRows([{ firstName: 'Dana', lastName: 'Levi', phones: ['12', '+1 555 0101', '+1-555-0101', '050-000-0101'], emails: ['not-an-email', 'dana@example.test'] }], new Map());
    expect(row).toMatchObject({ checked: true, phones: ['+15550101'], droppedPhones: 2, phone: '+15550101', emails: ['dana@example.test'], email: 'dana@example.test', duplicate: undefined });
  });

  it('flags and unchecks guests already on the list by normalized email or phone, and repeats within the list', () => {
    const rows = buildRows(
      [
        { firstName: 'Ruth', lastName: '', phones: [], emails: [' ruth@example.TEST '] },
        { firstName: 'Ronnie', lastName: '', phones: ['050-000-0102'], emails: [] },
        { firstName: 'Gil', lastName: '', phones: ['+1 555 0103'], emails: [] },
        { firstName: 'Gil', lastName: 'again', phones: ['+15550103'], emails: [] },
      ],
      existing,
      '972',
    );
    expect(rows.map((row) => [row.checked, row.duplicate])).toEqual([
      [false, { kind: 'GUEST', name: 'Ruth Cohen' }],
      [false, { kind: 'GUEST', name: 'Ron Levi' }],
      [true, undefined],
      [false, { kind: 'LIST' }],
    ]);
  });

  it('leaves a contact without a first name unchecked, and cuts names to 100 characters', () => {
    const [nameless, long] = buildRows(
      [
        { firstName: '', lastName: '', phones: ['+15550104'], emails: [] },
        { firstName: 'A'.repeat(120), lastName: '', phones: [], emails: [] },
      ],
      new Map(),
    );
    expect(nameless?.checked).toBe(false);
    expect(nameless && rowError(nameless)).toBe('REQUIRED');
    expect(long?.firstName).toHaveLength(100);
  });
});

describe('toNewGuests', () => {
  it('sends the checked rows only, each with the preset', () => {
    const rows = buildRows(
      [
        { firstName: 'Dana', lastName: 'Levi', phones: ['+15550101'], emails: ['dana@example.test'] },
        { firstName: 'Noa', lastName: '', phones: [], emails: [] },
        { firstName: 'Skip', lastName: 'Me', phones: [], emails: [] },
      ],
      new Map(),
    ).map((row) => (row.firstName === 'Skip' ? { ...row, checked: false } : row));
    expect(toNewGuests(rows, { side: 'BRIDE', relation: 'type:rt-1', tagIds: 't1,t2' })).toEqual([
      { firstName: 'Dana', lastName: 'Levi', email: 'dana@example.test', phone: '+15550101', side: 'BRIDE', relationTypeId: 'rt-1', tagIds: ['t1', 't2'] },
      { firstName: 'Noa', side: 'BRIDE', relationTypeId: 'rt-1', tagIds: ['t1', 't2'] },
    ]);
    expect(toNewGuests(rows, emptyPreset())[1]).toEqual({ firstName: 'Noa' });
  });
});
