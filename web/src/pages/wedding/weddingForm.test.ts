import { describe, expect, it } from 'vitest';
import { weddingDetail } from '../../test/api';
import {
  changedFields,
  emptyValues,
  mergeValues,
  suggestedDisplayName,
  toCreateRequest,
  toPatch,
  validateWedding,
  valuesOf,
  type WeddingValues,
} from './weddingForm';

const NOW = new Date('2026-12-17T12:00:00Z');

function valid(overrides: Partial<WeddingValues> = {}): WeddingValues {
  return {
    ...emptyValues({ timeZone: 'Europe/Lisbon', currency: 'EUR' }),
    partner1Name: 'Dana',
    displayName: 'Dana & Noa',
    eventDate: '2027-06-20',
    ...overrides,
  };
}

describe('wedding form validation (API.md §B3, PROBLEM_TYPES §5)', () => {
  it('accepts the minimum', () => {
    expect(validateWedding(valid(), { creating: true, now: NOW })).toEqual({});
  });

  it('requires the required fields', () => {
    const errors = validateWedding(emptyValues({ timeZone: 'Europe/Lisbon', currency: undefined }), { creating: true, now: NOW });
    expect(errors).toEqual({ partner1Name: 'REQUIRED', displayName: 'REQUIRED', eventDate: 'REQUIRED', currency: 'REQUIRED' });
  });

  it('checks dates, deadline, lengths, numbers and control characters with the server codes', () => {
    const errors = validateWedding(
      valid({
        eventDate: '2026-12-16',
        rsvpDeadline: '2027-01-01',
        displayName: 'x'.repeat(201),
        expectedGuestCount: '5001',
        currency: 'euro',
        partner2Name: 'No\u0007a',
      }),
      { creating: true, now: NOW },
    );
    expect(errors).toEqual({
      eventDate: 'DATE_IN_PAST',
      rsvpDeadline: 'DEADLINE_AFTER_EVENT',
      displayName: 'TOO_LONG',
      expectedGuestCount: 'OUT_OF_RANGE',
      currency: 'INVALID_CURRENCY',
      partner2Name: 'INVALID_CHARACTERS',
    });
    expect(validateWedding(valid({ rsvpDeadline: '2027-06-21' }), { creating: true, now: NOW })).toEqual({
      rsvpDeadline: 'DEADLINE_AFTER_EVENT',
    });
    expect(validateWedding(valid({ expectedGuestCount: '12.5' }), { creating: true, now: NOW })).toEqual({
      expectedGuestCount: 'INVALID_FORMAT',
    });
  });

  it('only checks "not in the past" on create, in the wedding zone', () => {
    expect(validateWedding(valid({ eventDate: '2026-01-01' }), { creating: false, now: NOW })).toEqual({});
    // 23:30 UTC on 17 Dec is 18 Dec in Jerusalem: the 17th is already past there.
    const late = new Date('2026-12-17T23:30:00Z');
    expect(validateWedding(valid({ eventDate: '2026-12-17', timeZone: 'Asia/Jerusalem' }), { creating: true, now: late })).toEqual({
      eventDate: 'DATE_IN_PAST',
    });
    expect(validateWedding(valid({ eventDate: '2026-12-17', timeZone: 'America/New_York' }), { creating: true, now: late })).toEqual({});
  });

  it('checks the couple contact email like the server (D-85: a Reply-To header)', () => {
    for (const ok of ['couple@example.test', ' Dana.Noa@Example.test ', "o'brien+wedding@mail.example.co.il"]) {
      expect(validateWedding(valid({ contactEmail: ok }), { creating: true, now: NOW })).toEqual({});
    }
    for (const bad of ['couple', 'couple@localhost', 'a b@example.test', 'x@example.test, y@example.test', 'a..b@example.test', 'x(y)@example.test', 'dana@דוגמה.test']) {
      expect(validateWedding(valid({ contactEmail: bad }), { creating: true, now: NOW }), bad).toEqual({ contactEmail: 'INVALID_EMAIL' });
    }
  });

  it('keeps line breaks in the invitation message only', () => {
    expect(validateWedding(valid({ invitationMessage: 'Line 1\nLine 2' }), { creating: true, now: NOW })).toEqual({});
    expect(validateWedding(valid({ venueName: 'A\nB' }), { creating: true, now: NOW })).toEqual({ venueName: 'INVALID_CHARACTERS' });
  });
});

describe('request bodies', () => {
  it('creates with trimmed values, numbers as numbers and no empty optionals', () => {
    expect(toCreateRequest(valid({ partner1Name: '  Dana ', expectedGuestCount: '120', currency: 'eur' }))).toEqual({
      partner1Name: 'Dana',
      displayName: 'Dana & Noa',
      eventDate: '2027-06-20',
      timeZone: 'Europe/Lisbon',
      locale: 'en',
      currency: 'EUR',
      expectedGuestCount: 120,
    });
  });

  it('patches only changed fields with the version; an emptied optional becomes null (merge patch)', () => {
    const base = valuesOf(weddingDetail());
    const mine = { ...base, venueName: '', displayName: 'Dana & Noa Levi', partner1Name: '' };
    expect(toPatch(base, mine, 3)).toEqual({ version: 3, venueName: null, displayName: 'Dana & Noa Levi' });
    expect(toPatch(base, base, 3)).toEqual({ version: 3 });
    expect(changedFields(base, { ...base, venueName: ' Quinta do Mar ' })).toEqual([]);
  });

  it('sets, trims and clears the contact email', () => {
    const base = valuesOf(weddingDetail());
    expect(base.contactEmail).toBe('');
    expect(toPatch(base, { ...base, contactEmail: ' couple@example.test ' }, 3)).toEqual({ version: 3, contactEmail: 'couple@example.test' });
    const set = valuesOf(weddingDetail({ contactEmail: 'couple@example.test' }));
    expect(toPatch(set, { ...set, contactEmail: '' }, 4)).toEqual({ version: 4, contactEmail: null });
    expect(toCreateRequest(valid({ contactEmail: 'couple@example.test' }))).toMatchObject({ contactEmail: 'couple@example.test' });
    expect(toCreateRequest(valid())).not.toHaveProperty('contactEmail');
  });

  it('suggests the display name from the partner names', () => {
    expect(suggestedDisplayName('Dana', 'Noa')).toBe('Dana & Noa');
    expect(suggestedDisplayName(' Dana ', '')).toBe('Dana');
  });
});

describe('409 merge (UX.md §8.1)', () => {
  const base = valuesOf(weddingDetail());

  it('keeps mine, takes theirs silently, and flags fields both changed differently', () => {
    const mine = { ...base, venueName: 'Mine', displayName: 'Same', startTime: '19:00' };
    const theirs = { ...base, venueName: 'Theirs', displayName: 'Same', rsvpDeadline: '2027-05-01' };
    const result = mergeValues(base, mine, theirs);
    expect(result.conflicts).toEqual(['venueName']);
    expect(result.values).toMatchObject({ venueName: 'Mine', displayName: 'Same', startTime: '19:00', rsvpDeadline: '2027-05-01' });
  });

  it('has no conflicts when nobody else changed anything', () => {
    expect(mergeValues(base, { ...base, venueName: 'Mine' }, base)).toEqual({ values: { ...base, venueName: 'Mine' }, conflicts: [] });
  });
});
