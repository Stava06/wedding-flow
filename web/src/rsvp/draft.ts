// The RSVP form's state, validation and submission (UX.md §6.15, §10.4; API.md §B7). Pure functions,
// so the rules are unit-tested without rendering.
import type { RsvpAnswer, RsvpMealOption, RsvpPage, RsvpSubmission } from '../api/generated/model';
import type { FieldError } from '../api/http/problem';

export const NOTES_MAX = 500;
export const NAME_MAX = 100;
export const AGE_GROUPS = ['ADULT', 'CHILD', 'INFANT'] as const;
export type AgeGroup = (typeof AGE_GROUPS)[number];

export interface AnswerDraft {
  /** null = not answered yet. */
  attending: boolean | null;
  /** '' = no meal chosen. */
  mealOptionId: string;
  dietaryNotes: string;
}

export interface MemberDraft extends AnswerDraft {
  guestId: string;
}

export interface PlusOneDraft extends AnswerDraft {
  /** Stable React key: the guest id of an existing plus-one, a local id for a new one. */
  key: string;
  /** An existing PLUS_ONE member's guest id; undefined for a plus-one added in this form. */
  existingId: string | undefined;
  firstName: string;
  lastName: string;
  ageGroup: AgeGroup;
  /**
   * D-106: the member who brings this guest ("Dana +1"), or null for the household's pool. Fixed once
   * saved; chosen on the household link for a new guest, set by the server on a personal link.
   */
  broughtByGuestId: string | null;
}

export interface RsvpDraft {
  /** The household's members except plus-ones, in the page's order (`answers[i]` of the submission). */
  members: MemberDraft[];
  /** The full desired set of plus-ones (`plusOnes[i]`). */
  plusOnes: PlusOneDraft[];
}

/** Field errors by JSON Pointer into the submission (`/answers/0/attending`, `/plusOnes`), one code each. */
export type FieldErrors = Record<string, string>;

function answerDraft(answer: RsvpAnswer | null): AnswerDraft {
  if (answer === null) return { attending: null, mealOptionId: '', dietaryNotes: '' };
  return { attending: answer.attending, mealOptionId: answer.mealOptionId ?? '', dietaryNotes: answer.dietaryNotes ?? '' };
}

function ageGroup(value: string): AgeGroup {
  return (AGE_GROUPS as readonly string[]).includes(value) ? (value as AgeGroup) : 'ADULT';
}

/** The form for a page: the saved answers, or empty ones. */
export function draftFromPage(page: RsvpPage): RsvpDraft {
  return {
    members: page.members
      .filter((member) => member.origin !== 'PLUS_ONE')
      .map((member) => ({ guestId: member.guestId, ...answerDraft(member.answer) })),
    plusOnes: page.members
      .filter((member) => member.origin === 'PLUS_ONE')
      .map((member) => ({
        key: member.guestId,
        existingId: member.guestId,
        firstName: member.firstName,
        lastName: member.lastName ?? '',
        ageGroup: ageGroup(member.ageGroup),
        broughtByGuestId: member.broughtByGuestId,
        ...answerDraft(member.answer),
      })),
  };
}

/**
 * WED-5: the meals one person may pick. The active options, plus a retired one only when it is that
 * person's saved meal (`savedGuestId`: a member, or an existing plus-one): they may keep it, but
 * nobody else is offered it, and the server refuses it as a new choice.
 */
export function mealChoices(page: RsvpPage, savedGuestId: string | undefined): RsvpMealOption[] {
  const saved = savedGuestId === undefined ? undefined : page.members.find((member) => member.guestId === savedGuestId)?.answer?.mealOptionId;
  return page.mealOptions.filter((meal) => !meal.retired || meal.id === saved);
}

/**
 * D-106 plus-one limits. On a personal link, one allowance: the person's own. On the household link,
 * the household's pool (`plusOneAllowance`) for guests nobody in particular brings, plus each
 * member's own allowance for the guests that member brings.
 */
export interface PlusOneLimits {
  /** Every guest the form may hold. */
  total: number;
  /** The pool, for guests with no bringer. */
  pool: number;
  /** Member guest id → their own allowance (members with one only). Empty on a personal link. */
  own: Map<string, number>;
}

export function plusOneLimits(page: RsvpPage): PlusOneLimits {
  if (page.scope === 'PERSONAL') return { total: page.plusOneAllowance, pool: page.plusOneAllowance, own: new Map() };
  const own = new Map(
    page.members.filter((member) => member.origin !== 'PLUS_ONE' && member.plusOneAllowance > 0).map((member) => [member.guestId, member.plusOneAllowance]),
  );
  return { total: page.plusOneAllowance + [...own.values()].reduce((sum, value) => sum + value, 0), pool: page.plusOneAllowance, own };
}

/**
 * How many more guests each bringer may add (`null` = the pool), in the order a new guest takes them.
 *
 * On the household link, a saved guest whose bringer isn't in `limits.own` (their allowance is now
 * 0, or they are no longer an adult) counts against no bucket here, only toward `total`, which
 * `validate` checks too. The form can't go over the overall limit, and the server's check under L3
 * stays the real guard: this corner can only show another `TOO_MANY_PLUS_ONES` outcome than the
 * server would (PR #98 review).
 */
export function roomLeft(limits: PlusOneLimits, plusOnes: readonly PlusOneDraft[]): { bringer: string | null; room: number }[] {
  const used = (bringer: string | null) => plusOnes.filter((plusOne) => (limits.own.size === 0 ? true : plusOne.broughtByGuestId === bringer)).length;
  if (limits.own.size === 0) return [{ bringer: null, room: Math.max(0, limits.pool - used(null)) }];
  return [
    ...[...limits.own].map(([bringer, allowance]) => ({ bringer, room: Math.max(0, allowance - used(bringer)) })),
    { bringer: null, room: Math.max(0, limits.pool - used(null)) },
  ];
}

let nextKey = 0;

/** A plus-one added in the form. Attending by default: a guest is added to come. */
export function newPlusOne(broughtByGuestId: string | null = null): PlusOneDraft {
  nextKey += 1;
  return {
    key: `new-${String(nextKey)}`,
    existingId: undefined,
    firstName: '',
    lastName: '',
    ageGroup: 'ADULT',
    broughtByGuestId,
    attending: true,
    mealOptionId: '',
    dietaryNotes: '',
  };
}

/** Meal and notes only when attending (DB CHECKs, `ONLY_WHEN_ATTENDING`); blanks are left out. */
function attendingExtras(answer: AnswerDraft): { mealOptionId?: string; dietaryNotes?: string } {
  if (answer.attending !== true) return {};
  const notes = answer.dietaryNotes.trim();
  return {
    ...(answer.mealOptionId === '' ? {} : { mealOptionId: answer.mealOptionId }),
    ...(notes === '' ? {} : { dietaryNotes: notes }),
  };
}

/** The `PUT` body. Call it only after `validate` found nothing. */
export function toSubmission(draft: RsvpDraft, rsvpVersion: number): RsvpSubmission {
  return {
    rsvpVersion,
    answers: draft.members.map((member) => ({ guestId: member.guestId, attending: member.attending === true, ...attendingExtras(member) })),
    plusOnes: draft.plusOnes.map((plusOne) => {
      const lastName = plusOne.lastName.trim();
      return {
        ...(plusOne.existingId === undefined ? {} : { existingId: plusOne.existingId }),
        // A new guest names their bringer (D-106); a saved guest's bringer never changes.
        ...(plusOne.existingId === undefined && plusOne.broughtByGuestId !== null ? { broughtByGuestId: plusOne.broughtByGuestId } : {}),
        firstName: plusOne.firstName.trim(),
        ...(lastName === '' ? {} : { lastName }),
        ageGroup: plusOne.ageGroup,
        attending: plusOne.attending === true,
        ...attendingExtras(plusOne),
      };
    }),
  };
}

function validateAnswer(answer: AnswerDraft, pointer: string, errors: FieldErrors): void {
  if (answer.attending === null) errors[`${pointer}/attending`] = 'REQUIRED';
  if (answer.attending === true && answer.dietaryNotes.trim().length > NOTES_MAX) errors[`${pointer}/dietaryNotes`] = 'TOO_LONG';
}

/**
 * Client-side rules first (UX.md §7 rule 1), with the server's codes so the wording is the same.
 * `limits`: a number is one shared allowance; `PlusOneLimits` also checks each bringer (D-106).
 */
export function validate(draft: RsvpDraft, limits: number | PlusOneLimits): FieldErrors {
  const errors: FieldErrors = {};
  const checked: PlusOneLimits = typeof limits === 'number' ? { total: limits, pool: limits, own: new Map() } : limits;
  draft.members.forEach((member, index) => {
    validateAnswer(member, `/answers/${String(index)}`, errors);
  });
  // Saved guests already counted against their bringer; only the totals per bringer matter here.
  if (draft.plusOnes.length > checked.total || roomLeft(checked, []).some(({ bringer, room }) => draft.plusOnes.filter((p) => checked.own.size === 0 || p.broughtByGuestId === bringer).length > room)) {
    errors['/plusOnes'] = 'TOO_MANY_PLUS_ONES';
  }
  draft.plusOnes.forEach((plusOne, index) => {
    const pointer = `/plusOnes/${String(index)}`;
    const firstName = plusOne.firstName.trim();
    if (firstName === '') errors[`${pointer}/firstName`] = 'REQUIRED';
    else if (firstName.length > NAME_MAX) errors[`${pointer}/firstName`] = 'TOO_LONG';
    if (plusOne.lastName.trim().length > NAME_MAX) errors[`${pointer}/lastName`] = 'TOO_LONG';
    validateAnswer(plusOne, pointer, errors);
  });
  return errors;
}

/** A `validation-failed` response's `errors[]` (first code per pointer). */
export function serverFieldErrors(errors: FieldError[] | undefined): FieldErrors {
  const result: FieldErrors = {};
  for (const error of errors ?? []) {
    result[error.pointer] ??= error.code;
  }
  return result;
}

function sameAnswer(a: AnswerDraft, b: AnswerDraft): boolean {
  if (a.attending !== b.attending) return false;
  if (a.attending !== true) return true; // meal and notes don't count when not attending
  return a.mealOptionId === b.mealOptionId && a.dietaryNotes.trim() === b.dietaryNotes.trim();
}

export interface StaleMerge {
  /** The refetched answers, plus the plus-ones the guest added and hadn't saved (within the allowance). */
  draft: RsvpDraft;
  /** Guest id → the guest's unsaved choice, where it differs from the saved answer ("Use my choice"). */
  unsaved: Record<string, AnswerDraft>;
  /** Names of members on the guest's form who are no longer in the household (moved by the couple). */
  gone: string[];
  /** Nothing to show: the saved state already equals what the guest sent (e.g. a replayed save). */
  identical: boolean;
}

/**
 * `409 stale-rsvp` (UX.md §10.4): the refetched page becomes the form; the guest's differing input
 * stays visible beside it. `currentRsvpVersion` isn't needed (and not always present): the
 * refetched page carries the version.
 */
export function mergeStale(previous: RsvpPage, mine: RsvpDraft, latest: RsvpPage): StaleMerge {
  const draft = draftFromPage(latest);
  const unsaved: Record<string, AnswerDraft> = {};
  const gone: string[] = [];
  const latestIds = new Set(latest.members.map((member) => member.guestId));
  const nameOf = (guestId: string) => {
    const member = previous.members.find((candidate) => candidate.guestId === guestId);
    return member === undefined ? '' : [member.firstName, member.lastName ?? ''].join(' ').trim();
  };
  const compare = (guestId: string, answer: AnswerDraft, saved: AnswerDraft | undefined) => {
    if (!latestIds.has(guestId)) gone.push(nameOf(guestId));
    else if (saved !== undefined && !sameAnswer(answer, saved) && answer.attending !== null) unsaved[guestId] = answer;
  };
  for (const member of mine.members) {
    compare(member.guestId, member, draft.members.find((candidate) => candidate.guestId === member.guestId));
  }
  for (const plusOne of mine.plusOnes) {
    if (plusOne.existingId === undefined) continue;
    compare(plusOne.existingId, plusOne, draft.plusOnes.find((candidate) => candidate.existingId === plusOne.existingId));
  }
  // Plus-ones saved since the form loaded (by someone else, or by a replay of this very save after
  // a lost response). A new plus-one of the guest's that matches one by name and age group is that
  // saved one, not another guest: adding it again would create a duplicate.
  const previousIds = new Set(previous.members.map((member) => member.guestId));
  const unmatched = draft.plusOnes.filter((plusOne) => plusOne.existingId !== undefined && !previousIds.has(plusOne.existingId));
  const fresh = unmatched.length;
  const added = mine.plusOnes.filter((plusOne) => {
    if (plusOne.existingId !== undefined) return false;
    const index = unmatched.findIndex(
      (saved) => saved.firstName.trim() === plusOne.firstName.trim() && saved.lastName.trim() === plusOne.lastName.trim() && saved.ageGroup === plusOne.ageGroup,
    );
    if (index < 0) return true;
    const [match] = unmatched.splice(index, 1);
    if (match?.existingId !== undefined && plusOne.attending !== null && !sameAnswer(plusOne, match)) unsaved[match.existingId] = plusOne;
    return false;
  });
  const matched = fresh - unmatched.length;
  const room = Math.max(0, plusOneLimits(latest).total - draft.plusOnes.length);
  draft.plusOnes.push(...added.slice(0, room));
  const plusOnesChanged =
    added.length > 0 ||
    mine.plusOnes.some(
      (plusOne) =>
        plusOne.existingId !== undefined &&
        draft.plusOnes.some(
          (saved) =>
            saved.existingId === plusOne.existingId &&
            (saved.firstName !== plusOne.firstName.trim() || saved.lastName !== plusOne.lastName.trim() || saved.ageGroup !== plusOne.ageGroup),
        ),
    ) ||
    draft.plusOnes.filter((plusOne) => plusOne.existingId !== undefined).length !==
      mine.plusOnes.filter((plusOne) => plusOne.existingId !== undefined).length + matched;
  const identical = Object.keys(unsaved).length === 0 && gone.length === 0 && !plusOnesChanged;
  return { draft, unsaved, gone, identical };
}

/** Applies "Use my choice" to one member or plus-one. */
export function applyChoice(draft: RsvpDraft, guestId: string, choice: AnswerDraft): RsvpDraft {
  return {
    members: draft.members.map((member) => (member.guestId === guestId ? { ...member, ...choice } : member)),
    plusOnes: draft.plusOnes.map((plusOne) => (plusOne.existingId === guestId ? { ...plusOne, ...choice } : plusOne)),
  };
}
