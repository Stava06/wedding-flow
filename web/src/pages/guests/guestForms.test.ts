import { describe, expect, it } from 'vitest';
import {
  emptyGuest,
  emptyHousehold,
  guestPatch,
  guestValues,
  householdPatch,
  isSolo,
  mapHouseholdErrors,
  mapSoloErrors,
  mergeValues,
  GUEST_FIELDS,
  tagNameCode,
  toCreateHousehold,
  toCreateSoloGuest,
  validateGuest,
  validateSoloGuest,
  validateHousehold,
  withAgeGroup,
} from './guestForms';

describe('household validation (API.md §B4)', () => {
  it('requires a display name and checks email, phone and the allowance', () => {
    expect(validateHousehold(emptyHousehold())).toEqual({ displayName: 'REQUIRED' });
    expect(
      validateHousehold({ displayName: 'x'.repeat(201), contactEmail: 'nope', contactPhone: '0790', plusOneAllowance: '11', notes: '' }),
    ).toEqual({ displayName: 'TOO_LONG', contactEmail: 'INVALID_EMAIL', contactPhone: 'INVALID_PHONE', plusOneAllowance: 'OUT_OF_RANGE' });
    expect(validateHousehold({ ...emptyHousehold(), displayName: 'The Levis', plusOneAllowance: '1.5' })).toEqual({ plusOneAllowance: 'INVALID_FORMAT' });
  });

  it('accepts a phone typed with spaces and sends it as E.164', () => {
    const values = { ...emptyHousehold(), displayName: ' The Levis ', contactPhone: '+44 7700 900-123', plusOneAllowance: '2' };
    expect(validateHousehold(values)).toEqual({});
    expect(toCreateHousehold(values, [])).toEqual({ displayName: 'The Levis', contactPhone: '+447700900123', plusOneAllowance: 2 });
  });
});

describe('guest validation (D-19)', () => {
  it('requires a first name; adults and children need a seat', () => {
    expect(validateGuest(emptyGuest())).toEqual({ firstName: 'REQUIRED' });
    expect(validateGuest({ ...emptyGuest(), firstName: 'Ruth', needsSeat: 'false' })).toEqual({ needsSeat: 'NEEDS_SEAT_REQUIRED' });
    expect(validateGuest({ ...withAgeGroup(emptyGuest(), 'INFANT'), firstName: 'Noa' })).toEqual({});
  });

  it('resets "needs a seat" to the age group default', () => {
    expect(withAgeGroup(emptyGuest(), 'INFANT').needsSeat).toBe('false');
    expect(withAgeGroup({ ...emptyGuest(), ageGroup: 'INFANT', needsSeat: 'false' }, 'CHILD').needsSeat).toBe('true');
  });
});

describe('merge patches', () => {
  const guest = {
    firstName: 'Ruth',
    lastName: 'Levi',
    ageGroup: 'ADULT' as const,
    needsSeat: true,
    email: null,
    phone: null,
    notes: null,
    tags: [{ id: 'b', name: 'B' }, { id: 'a', name: 'A' }],
  };

  it('sends only the changed fields, null to clear, tags as a list', () => {
    const base = guestValues(guest);
    expect(base.tagIds).toBe('a,b');
    expect(guestPatch(base, { ...base, lastName: '', tagIds: 'a' }, 4)).toEqual({ version: 4, lastName: null, tagIds: ['a'] });
  });

  it('sends needsSeat with a changed age group', () => {
    const base = guestValues(guest);
    expect(guestPatch(base, withAgeGroup(base, 'INFANT'), 1)).toEqual({ version: 1, ageGroup: 'INFANT', needsSeat: false });
  });

  it('patches a household allowance as a number', () => {
    const base = { ...emptyHousehold(), displayName: 'The Levis' };
    expect(householdPatch(base, { ...base, plusOneAllowance: '3', notes: ' hi ' }, 7)).toEqual({ version: 7, plusOneAllowance: 3, notes: 'hi' });
  });
});

describe('409 merge (UX.md §8.1)', () => {
  it('keeps mine, takes theirs, and flags fields both changed', () => {
    const base = guestValues({ firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', needsSeat: true, email: null, phone: null, notes: null, tags: [] });
    const mine = { ...base, firstName: 'Rut', email: 'ruth@example.test' };
    const theirs = { ...base, lastName: 'Cohen', email: 'r@example.test' };
    const merged = mergeValues(GUEST_FIELDS, base, mine, theirs);
    expect(merged.values).toMatchObject({ firstName: 'Rut', lastName: 'Cohen', email: 'ruth@example.test' });
    expect(merged.conflicts).toEqual(['email']);
  });
});

describe('createHousehold pointers (UX.md §7 rule 2)', () => {
  it('maps /guests/<i>/<field> to the member and the rest to the summary', () => {
    const mapped = mapHouseholdErrors([
      { pointer: '/displayName', code: 'TOO_LONG' },
      { pointer: '/guests/1/email', code: 'INVALID_EMAIL' },
      { pointer: '/guests', code: 'TOO_MANY_ITEMS' },
    ]);
    expect(mapped.household).toEqual({ displayName: 'TOO_LONG' });
    expect(mapped.members.get(1)).toEqual({ email: 'INVALID_EMAIL' });
    expect(mapped.other).toEqual([{ pointer: '/guests', code: 'TOO_MANY_ITEMS' }]);
  });
});

describe('tag names (D-73)', () => {
  it('refuses empty, long, `;` and control characters', () => {
    expect(tagNameCode(' ')).toBe('REQUIRED');
    expect(tagNameCode('x'.repeat(51))).toBe('TOO_LONG');
    expect(tagNameCode('Family;Friends')).toBe('INVALID_CHARACTERS');
    expect(tagNameCode('Tab\there')).toBe('INVALID_CHARACTERS');
    expect(tagNameCode('University')).toBeUndefined();
  });
});

describe('solo guests (D-112)', () => {
  it('sends one guest without a display name; their email and phone are the contact details', () => {
    const guest = { ...emptyGuest(), firstName: ' Dana ', lastName: 'Levi', email: 'dana@example.test', phone: '+44 7700 900123' };
    expect(toCreateSoloGuest(guest, '2')).toEqual({
      plusOneAllowance: 2,
      contactEmail: 'dana@example.test',
      contactPhone: '+447700900123',
      guests: [{ firstName: 'Dana', lastName: 'Levi', ageGroup: 'ADULT', needsSeat: true, email: 'dana@example.test', phone: '+447700900123' }],
    });
    expect(toCreateSoloGuest({ ...emptyGuest(), firstName: 'Ron' }, '0')).toEqual({ plusOneAllowance: 0, guests: [{ firstName: 'Ron', ageGroup: 'ADULT', needsSeat: true }] });
  });

  it('validates the person and the allowance, and maps the server\'s pointers to the person', () => {
    expect(validateSoloGuest(emptyGuest(), '11')).toEqual({ firstName: 'REQUIRED', plusOneAllowance: 'OUT_OF_RANGE' });
    expect(
      mapSoloErrors([
        { pointer: '/guests/0/email', code: 'INVALID_EMAIL' },
        { pointer: '/contactPhone', code: 'INVALID_PHONE' },
        { pointer: '/plusOneAllowance', code: 'OUT_OF_RANGE' },
        { pointer: '/displayName', code: 'TOO_LONG' },
      ]),
    ).toEqual({
      fields: { email: 'INVALID_EMAIL', phone: 'INVALID_PHONE', plusOneAllowance: 'OUT_OF_RANGE' },
      other: [{ pointer: '/displayName', code: 'TOO_LONG' }],
    });
  });

  it('a group of exactly one is solo', () => {
    expect(isSolo(1)).toBe(true);
    expect(isSolo(0)).toBe(false);
    expect(isSolo(2)).toBe(false);
  });
});
