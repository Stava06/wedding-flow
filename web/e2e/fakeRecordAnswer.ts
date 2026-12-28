// D-125 in the in-memory BFF: `getRecordedRsvp`, `recordRsvp` and the RSVP history
// (`listRsvpSubmissions`) of one household invitation, built from the guest store. The couple's save
// keeps each member's answer here and adds a history entry "Recorded by" the signed-in user.
// Synthetic data only.
import type { RsvpAnswer, RsvpPage, RsvpSubmission, RsvpSubmissionView } from '../src/api/generated/model';
import { invalidBody, ME_ID, newId, problem, type Reply, type Shape } from './fakeBff';
import type { FakeGuests } from './fakeGuests';
import type { InvitationRequestContext } from './fakeInvitations';
import { rsvpPageFixture } from './fakeRsvp';

const SUBMISSION: Shape<RsvpSubmission> = { answers: 'required', plusOnes: 'optional', rsvpVersion: 'required' };
const NOW = '2026-12-17T10:00:00Z';

export class FakeRecordAnswers {
  /** Invitation id → its form version. */
  private readonly versions = new Map<string, number>();
  /** Invitation id → its history, newest first. */
  readonly history = new Map<string, RsvpSubmissionView[]>();
  readonly submissions: RsvpSubmission[] = [];
  /** Guest id → the answer recorded for them. */
  readonly answers = new Map<string, RsvpAnswer>();

  constructor(private readonly guests: FakeGuests) {}

  handle(context: InvitationRequestContext, invitationId: string, householdId: string, action: string): Reply | undefined {
    const { method, body } = context;
    if (action === 'submissions' && method === 'GET') {
      const items = this.history.get(invitationId) ?? [];
      return { status: 200, body: { items, page: 0, size: 20, totalItems: items.length } };
    }
    if (action !== 'rsvp') return undefined;
    if (method === 'GET') return context.requireRole('EDITOR') ?? { status: 200, body: this.page(invitationId, householdId) };
    if (method !== 'PUT') return undefined;
    const refused =
      invalidBody(body, SUBMISSION) ??
      context.requireRole('EDITOR') ??
      context.requireWritable() ??
      (context.wedding.status === 'PLANNING' ? undefined : problem(409, 'WEDDING_NOT_PLANNING', { weddingStatus: context.wedding.status }));
    if (refused !== undefined) return refused;
    const submission = body as RsvpSubmission;
    const version = this.versions.get(invitationId) ?? 0;
    if (submission.rsvpVersion !== version) return problem(409, 'STALE_RSVP', { currentRsvpVersion: version });
    this.submissions.push(submission);
    for (const answer of submission.answers) {
      this.answers.set(answer.guestId, { attending: answer.attending, mealOptionId: answer.mealOptionId ?? null, dietaryNotes: answer.dietaryNotes ?? null });
    }
    this.versions.set(invitationId, version + 1);
    const entry: RsvpSubmissionView = {
      id: newId(),
      submittedAt: NOW,
      tokenGeneration: 1,
      personalGuestId: null,
      recordedBy: { userId: ME_ID, displayName: 'Dana Levi', formerMember: false },
      changes: submission.answers.map((answer) => ({ guestId: answer.guestId, field: 'attending', from: null, to: String(answer.attending) })),
    };
    this.history.set(invitationId, [entry, ...(this.history.get(invitationId) ?? [])]);
    return { status: 200, body: { ...this.page(invitationId, householdId), confirmationEmailSent: false }, headers: { 'Cache-Control': 'no-store' } };
  }

  private page(invitationId: string, householdId: string): RsvpPage {
    const household = this.guests.households.get(householdId);
    const members = [...this.guests.guests.values()].filter((guest) => guest.householdId === householdId);
    return rsvpPageFixture({
      householdName: household?.displayName ?? '',
      plusOneAllowance: household?.plusOneAllowance ?? 0,
      rsvpVersion: this.versions.get(invitationId) ?? 0,
      closed: true,
      deadline: '2026-12-01',
      members: members.map((guest) => ({
        guestId: guest.id,
        firstName: guest.firstName,
        lastName: guest.lastName,
        ageGroup: guest.ageGroup,
        origin: guest.origin,
        plusOneAllowance: guest.plusOneAllowance,
        broughtByGuestId: guest.broughtByGuestId,
        answer: this.answers.get(guest.id) ?? null,
      })),
      mealOptions: [],
    });
  }
}
