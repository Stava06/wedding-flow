import { describe, expect, it } from 'vitest';
import { applyChoice, draftFromPage, mealChoices, mergeStale, newPlusOne, plusOneLimits, roomLeft, toSubmission, validate } from './draft';
import { DAN, FISH, PLUS, RUTH, rsvpPage, VEG } from './fixtures';

describe('the RSVP draft', () => {
  it('starts from the saved answers; plus-ones are listed apart, with their ids', () => {
    const page = rsvpPage({
      members: [
        { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: { attending: true, mealOptionId: FISH, dietaryNotes: 'No nuts' } },
        { guestId: PLUS, firstName: 'Sam', lastName: null, ageGroup: 'CHILD', origin: 'PLUS_ONE', plusOneAllowance: 0, broughtByGuestId: null, answer: { attending: false, mealOptionId: null, dietaryNotes: null } },
      ],
    });
    const draft = draftFromPage(page);
    expect(draft.members).toEqual([{ guestId: RUTH, attending: true, mealOptionId: FISH, dietaryNotes: 'No nuts' }]);
    expect(draft.plusOnes).toEqual([
      { key: PLUS, existingId: PLUS, firstName: 'Sam', lastName: '', ageGroup: 'CHILD', broughtByGuestId: null, attending: false, mealOptionId: '', dietaryNotes: '' },
    ]);
  });

  it('offers a retired meal only to the person whose saved answer has it (WED-5)', () => {
    const page = rsvpPage({
      members: [
        { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: { attending: true, mealOptionId: FISH, dietaryNotes: null } },
        { guestId: DAN, firstName: 'Dan', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: null },
      ],
      mealOptions: [
        { id: FISH, name: 'Fish', retired: true },
        { id: VEG, name: 'Vegetarian', retired: false },
      ],
    });
    expect(mealChoices(page, RUTH).map((meal) => meal.id)).toEqual([FISH, VEG]);
    expect(mealChoices(page, DAN).map((meal) => meal.id)).toEqual([VEG]);
    expect(mealChoices(page, undefined).map((meal) => meal.id)).toEqual([VEG]);
    expect(toSubmission(draftFromPage(page), 3).answers[0]).toEqual({ guestId: RUTH, attending: true, mealOptionId: FISH });
  });

  it('sends meal and notes only when attending, trimmed, and leaves blanks out', () => {
    const draft = {
      members: [
        { guestId: RUTH, attending: true, mealOptionId: FISH, dietaryNotes: '  No nuts ' },
        { guestId: DAN, attending: false, mealOptionId: FISH, dietaryNotes: 'kept locally' },
      ],
      plusOnes: [{ ...newPlusOne(), firstName: ' Sam ', lastName: ' ', mealOptionId: '' }],
    };
    expect(toSubmission(draft, 7)).toEqual({
      rsvpVersion: 7,
      answers: [
        { guestId: RUTH, attending: true, mealOptionId: FISH, dietaryNotes: 'No nuts' },
        { guestId: DAN, attending: false },
      ],
      plusOnes: [{ firstName: 'Sam', ageGroup: 'ADULT', attending: true }],
    });
  });

  it('validates with the server codes and pointers', () => {
    const draft = draftFromPage(rsvpPage());
    draft.members[1] = { guestId: DAN, attending: true, mealOptionId: '', dietaryNotes: 'x'.repeat(501) };
    draft.plusOnes = [{ ...newPlusOne(), firstName: ' ' }, newPlusOne()];
    expect(validate(draft, 1)).toEqual({
      '/answers/0/attending': 'REQUIRED',
      '/answers/1/dietaryNotes': 'TOO_LONG',
      '/plusOnes': 'TOO_MANY_PLUS_ONES',
      '/plusOnes/0/firstName': 'REQUIRED',
      '/plusOnes/1/firstName': 'REQUIRED',
    });
  });

  describe('after a stale-rsvp', () => {
    it("takes the saved answers and keeps the guest's differing choices beside them", () => {
      const before = rsvpPage();
      const mine = draftFromPage(before);
      mine.members[0] = { guestId: RUTH, attending: true, mealOptionId: FISH, dietaryNotes: '' };
      mine.members[1] = { guestId: DAN, attending: false, mealOptionId: '', dietaryNotes: '' };
      const latest = rsvpPage({
        rsvpVersion: 4,
        members: [
          { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: { attending: false, mealOptionId: null, dietaryNotes: null } },
          { guestId: DAN, firstName: 'Dan', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: { attending: false, mealOptionId: null, dietaryNotes: null } },
        ],
      });
      const merge = mergeStale(before, mine, latest);
      expect(merge.draft.members[0]?.attending).toBe(false);
      expect(merge.unsaved).toEqual({ [RUTH]: { guestId: RUTH, attending: true, mealOptionId: FISH, dietaryNotes: '' } });
      expect(merge.gone).toEqual([]);
      expect(merge.identical).toBe(false);
      expect(applyChoice(merge.draft, RUTH, { attending: true, mealOptionId: FISH, dietaryNotes: '' }).members[0]).toMatchObject({ attending: true, mealOptionId: FISH });
    });

    it('names a member the couple moved out, and keeps a new plus-one within the allowance', () => {
      const before = rsvpPage();
      const mine = draftFromPage(before);
      mine.members = mine.members.map((member) => ({ ...member, attending: true }));
      mine.plusOnes = [{ ...newPlusOne(), firstName: 'Sam' }];
      const latest = rsvpPage({ members: [{ guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: null }] });
      const merge = mergeStale(before, mine, latest);
      expect(merge.gone).toEqual(['Dan Levi']);
      expect(merge.draft.plusOnes.map((plusOne) => plusOne.firstName)).toEqual(['Sam']);
    });

    it('a replayed save with a new plus-one matches the saved plus-one instead of adding a duplicate', () => {
      const before = rsvpPage();
      const mine = draftFromPage(before);
      mine.members = mine.members.map((member) => ({ ...member, attending: false }));
      mine.plusOnes = [{ ...newPlusOne(), firstName: ' Sam ', lastName: 'Levi', ageGroup: 'CHILD', attending: false }];
      const latest = rsvpPage({
        rsvpVersion: 4,
        members: [
          ...before.members.map((member) => ({ ...member, answer: { attending: false, mealOptionId: null, dietaryNotes: null } })),
          { guestId: PLUS, firstName: 'Sam', lastName: 'Levi', ageGroup: 'CHILD', origin: 'PLUS_ONE', plusOneAllowance: 0, broughtByGuestId: null, answer: { attending: false, mealOptionId: null, dietaryNotes: null } },
        ],
      });
      const merge = mergeStale(before, mine, latest);
      expect(merge.draft.plusOnes).toHaveLength(1);
      expect(merge.draft.plusOnes[0]?.existingId).toBe(PLUS);
      expect(merge.identical).toBe(true);

      // A different new guest isn't mistaken for Sam. With the allowance used up by Sam it can't be
      // added (pre-existing `room` rule), so the merge reports a change instead of being identical.
      const other = { ...mine, plusOnes: [{ ...newPlusOne(), firstName: 'Noa' }] };
      const second = mergeStale(before, other, latest);
      expect(second.draft.plusOnes.map((plusOne) => plusOne.firstName)).toEqual(['Sam']);
      expect(second.identical).toBe(false);
    });

    it('is identical when the saved state already is what the guest sent (a replayed save)', () => {
      const before = rsvpPage();
      const mine = draftFromPage(before);
      mine.members = mine.members.map((member) => ({ ...member, attending: false }));
      const latest = rsvpPage({
        rsvpVersion: 4,
        members: before.members.map((member) => ({ ...member, answer: { attending: false, mealOptionId: null, dietaryNotes: null } })),
      });
      expect(mergeStale(before, mine, latest).identical).toBe(true);
    });
  });

  describe('D-106: plus-ones per person', () => {
    const page = () =>
      rsvpPage({
        plusOneAllowance: 1,
        members: [
          { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 2, broughtByGuestId: null, answer: null },
          { guestId: DAN, firstName: 'Dan', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: null },
        ],
      });

    it('on the household link: the pool plus each member’s own allowance, members first', () => {
      const limits = plusOneLimits(page());
      expect(limits.total).toBe(3);
      expect(roomLeft(limits, [newPlusOne(RUTH)])).toEqual([
        { bringer: RUTH, room: 1 },
        { bringer: null, room: 1 },
      ]);
    });

    it('on a personal link: only the person’s own allowance, with no bringers to choose', () => {
      const limits = plusOneLimits(rsvpPage({ scope: 'PERSONAL', plusOneAllowance: 2 }));
      expect(limits).toEqual({ total: 2, pool: 2, own: new Map() });
      expect(roomLeft(limits, [newPlusOne()])).toEqual([{ bringer: null, room: 1 }]);
    });

    it('refuses more guests for one bringer than they may bring, even under the total', () => {
      const draft = draftFromPage(page());
      const answered = { ...draft, members: draft.members.map((member) => ({ ...member, attending: false })) };
      const named = (bringer: string | null) => ({ ...newPlusOne(bringer), firstName: 'Gil' });
      expect(validate({ ...answered, plusOnes: [named(RUTH), named(RUTH)] }, plusOneLimits(page()))).toEqual({});
      expect(validate({ ...answered, plusOnes: [named(null), named(null)] }, plusOneLimits(page()))).toEqual({ '/plusOnes': 'TOO_MANY_PLUS_ONES' });
    });

    it('counts a saved guest whose bringer has no allowance only toward the total', () => {
      // Dan's allowance is 0, so he isn't in `own`; his saved guest (from before) takes no bucket.
      const limits = plusOneLimits(page());
      const dans = { ...newPlusOne(DAN), existingId: 'saved', firstName: 'Gil' };
      expect(roomLeft(limits, [dans])).toEqual([
        { bringer: RUTH, room: 2 },
        { bringer: null, room: 1 },
      ]);
      const draft = draftFromPage(page());
      const answered = { ...draft, members: draft.members.map((member) => ({ ...member, attending: false })) };
      const named = (bringer: string | null) => ({ ...newPlusOne(bringer), firstName: 'Noa' });
      expect(validate({ ...answered, plusOnes: [dans, named(RUTH), named(RUTH)] }, limits)).toEqual({});
      expect(validate({ ...answered, plusOnes: [dans, named(RUTH), named(RUTH), named(null)] }, limits)).toEqual({ '/plusOnes': 'TOO_MANY_PLUS_ONES' });
    });

    it('sends the bringer of a new guest only', () => {
      const draft = { ...draftFromPage(page()), plusOnes: [{ ...newPlusOne(RUTH), firstName: 'Gil' }] };
      expect(toSubmission(draft, 3).plusOnes).toEqual([{ firstName: 'Gil', ageGroup: 'ADULT', attending: true, broughtByGuestId: RUTH }]);
    });
  });
});
