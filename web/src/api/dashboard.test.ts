import { describe, expect, it } from 'vitest';
import { dashboard } from '../test/api';
import { activityParts, addDays, checklistOf, invitationsSent, percentOf, secondsSince } from './dashboard';

describe('dashboard helpers (UX.md §6.4)', () => {
  it('counts sent invitations as SENT + OPENED + RESPONDED', () => {
    expect(invitationsSent({ NOT_SENT: 4, SENDING: 2, SENT: 3, OPENED: 1, RESPONDED: 5, FAILED: 6, REVOKED: 7 })).toBe(9);
  });

  it('builds the checklist in order, with the partner step for owners only', () => {
    const empty = dashboard();
    expect(checklistOf(empty, 1)).toEqual([
      { step: 'meals', done: false },
      { step: 'guests', done: false },
      { step: 'partner', done: false },
      { step: 'invitations', done: false },
      { step: 'tables', done: false },
    ]);
    expect(checklistOf(empty, undefined).map((item) => item.step)).toEqual(['meals', 'guests', 'invitations', 'tables']);

    const done = dashboard({
      meals: [{ mealOptionId: 'm', name: 'Fish', retired: true, count: 0 }],
      guests: { invited: 1, attending: 0, declined: 0, noAnswer: 1 },
      invitations: { NOT_SENT: 0, SENDING: 0, SENT: 0, OPENED: 1, RESPONDED: 0, FAILED: 0, REVOKED: 0 },
      seating: { attendingSeated: 0, attendingUnseated: 0, needsAttention: 0, seatsTaken: 0, totalCapacity: 8 },
    });
    expect(checklistOf(done, 2).every((item) => item.done)).toBe(true);
  });

  it('turns a share into a 0–100 bar width, 0 for an empty total', () => {
    expect(percentOf(1, 4)).toBe(25);
    expect(percentOf(5, 0)).toBe(0);
    expect(percentOf(9, 4)).toBe(100);
  });

  it('measures whole seconds since an instant, never negative', () => {
    const now = Date.parse('2027-01-01T10:00:42Z');
    expect(secondsSince('2027-01-01T10:00:00Z', now)).toBe(42);
    expect(secondsSince('2027-01-01T10:01:00Z', now)).toBe(0);
    expect(secondsSince('not a date', now)).toBe(0);
  });

  it('adds days to a LocalDate across month ends', () => {
    expect(addDays('2027-06-20', 30)).toBe('2027-07-20');
    expect(addDays('2027-12-15', 30)).toBe('2028-01-14');
    expect(addDays('nope', 30)).toBe('nope');
  });

  it('lists the changed parts of an activity summary in display order, and none for a no-op save', () => {
    expect(activityParts({ attending: 2, declined: 0, plusOnesAdded: 1, plusOnesRemoved: 0, mealChanges: 2 })).toEqual([
      { part: 'attending', count: 2 },
      { part: 'plusOnesAdded', count: 1 },
      { part: 'mealChanges', count: 2 },
    ]);
    expect(activityParts({ attending: 0, declined: 0, plusOnesAdded: 0, plusOnesRemoved: 0, mealChanges: 0 })).toEqual([]);
  });
});
