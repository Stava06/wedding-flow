// The public RSVP endpoints of the in-memory BFF (slice 7.5; API.md §B7, contracts/openapi.yaml):
// `GET`/`PUT /api/v1/public/rsvp` with `Authorization: Invitation <token>`, one household page per
// token. Every unusable token gets the same 404 `invalid-invitation` (RSVP-7). Synthetic data only.
import type { Request } from '@playwright/test';
import type { RsvpPage, RsvpPlusOneInput, RsvpSubmission } from '../src/api/generated/model';
import { invalidBody, newId, problem, type Reply, type Shape } from './fakeBff';

const SUBMISSION: Shape<RsvpSubmission> = { answers: 'required', plusOnes: 'optional', rsvpVersion: 'required' };

/** A valid RSVP token (43 base64url characters) for the default household. */
export const RSVP_TOKEN = 'E2eRsvpGuestToken0123456789abcdefghijklmnop';

export function rsvpPageFixture(overrides: Partial<RsvpPage> = {}): RsvpPage {
  return {
    wedding: {
      displayName: 'Dana & Alex',
      partner1Name: 'Dana',
      partner2Name: 'Alex',
      eventDate: '2027-06-12',
      startTime: '18:00',
      timeZone: 'Europe/Lisbon',
      venueName: 'Quinta do Mar',
      venueAddress: 'Rua das Flores 1\nLisboa',
      locale: 'en',
      invitationMessage: 'We would love to celebrate with you.\nDress code: summer.',
    },
    closed: false,
    deadline: '2027-04-30',
    householdName: 'The Levi family',
    scope: 'HOUSEHOLD',
    plusOneAllowance: 1,
    rsvpVersion: 1,
    members: [
      { guestId: '0190a1b2-0000-7000-8000-00000000a001', firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: null },
      { guestId: '0190a1b2-0000-7000-8000-00000000a002', firstName: 'Dan', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: null },
    ],
    mealOptions: [
      { id: '0190a1b2-0000-7000-8000-00000000b001', name: 'Fish', retired: false },
      { id: '0190a1b2-0000-7000-8000-00000000b002', name: 'Vegetarian', retired: false },
    ],
    confirmationEmailSent: null,
    ...overrides,
  };
}

export class FakeRsvp {
  /** Token → its household's page. */
  readonly pages = new Map<string, RsvpPage>([[RSVP_TOKEN, rsvpPageFixture()]]);
  /** Every Authorization header the public endpoints saw (the token must be sent only there). */
  readonly authorizations: (string | undefined)[] = [];
  readonly submissions: RsvpSubmission[] = [];
  /** Token → what a save also changes elsewhere (D-106: a personal link's plus-ones join the guest list). */
  readonly onSave = new Map<string, (submission: RsvpSubmission) => void>();

  handle(method: string, body: unknown, request: Request): Reply | undefined {
    const authorization = request.headers().authorization;
    this.authorizations.push(authorization);
    const token = /^Invitation ([A-Za-z0-9_-]{43})$/.exec(authorization ?? '')?.[1];
    const page = token === undefined ? undefined : this.pages.get(token);
    if (token === undefined || page === undefined) return problem(404, 'INVALID_INVITATION');
    if (method === 'GET') return { status: 200, body: page };
    if (method !== 'PUT') return undefined;
    const refused = invalidBody(body, SUBMISSION);
    if (refused !== undefined) return refused;
    const submission = body as RsvpSubmission;
    if (page.closed) return problem(409, 'RSVP_CLOSED', { deadline: page.deadline });
    if (submission.rsvpVersion !== page.rsvpVersion) return problem(409, 'STALE_RSVP');
    this.submissions.push(submission);
    this.onSave.get(token)?.(submission);
    const plusOnes = (submission.plusOnes ?? []).map((input: RsvpPlusOneInput) => ({
      guestId: input.existingId ?? newId(),
      firstName: input.firstName,
      lastName: input.lastName ?? null,
      ageGroup: input.ageGroup,
      origin: 'PLUS_ONE' as const,
      plusOneAllowance: 0,
      broughtByGuestId: input.broughtByGuestId ?? null,
      answer: { attending: input.attending, mealOptionId: input.mealOptionId ?? null, dietaryNotes: input.dietaryNotes ?? null },
    }));
    const saved: RsvpPage = {
      ...page,
      rsvpVersion: page.rsvpVersion + 1,
      confirmationEmailSent: true,
      members: [
        ...page.members
          .filter((member) => member.origin !== 'PLUS_ONE')
          .map((member) => {
            const answer = submission.answers.find((a) => a.guestId === member.guestId);
            return answer === undefined
              ? member
              : { ...member, answer: { attending: answer.attending, mealOptionId: answer.mealOptionId ?? null, dietaryNotes: answer.dietaryNotes ?? null } };
          }),
        ...plusOnes,
      ],
    };
    this.pages.set(token, saved);
    return { status: 200, body: { ...saved } };
  }

  /** Someone else in the household saved meanwhile (the version moves on). */
  saveAsOther(token: string, change: (page: RsvpPage) => RsvpPage): void {
    const page = this.pages.get(token);
    if (page === undefined) throw new Error('no page');
    this.pages.set(token, { ...change(page), rsvpVersion: page.rsvpVersion + 1 });
  }
}
