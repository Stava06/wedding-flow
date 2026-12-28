// The invitation detail page (`/invitations/:invitationId`, UX.md §6.9): the state with its times in
// the wedding's zone, and the RSVP history (`listRsvpSubmissions`, RSVP-9) in words.
import { screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { HouseholdMemberDetail, Invitation } from '../api/generated/model';
import { api, json, WEDDING_ID } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const I1 = '0190a1b2-0000-7000-8000-0000000000i1';
const H1 = '0190a1b2-0000-7000-8000-0000000000h1';
const RUTH = '0190a1b2-0000-7000-8000-0000000000g1';
const DAN = '0190a1b2-0000-7000-8000-0000000000g2';
const GONE = '0190a1b2-0000-7000-8000-0000000000g9';
const FISH = '0190a1b2-0000-7000-8000-0000000000m1';
const VEG = '0190a1b2-0000-7000-8000-0000000000m2';

const INVITATION: Invitation = {
  id: I1,
  householdId: H1,
  householdName: 'The Levi family',
  hasContactEmail: true,
  displayState: 'RESPONDED',
  deliveryStatus: 'SENT',
  lastSentAt: '2027-06-03T09:00:00Z',
  lastFailureCode: null,
  firstOpenedAt: '2027-06-04T09:00:00Z',
  lastRespondedAt: '2027-06-05T13:02:00Z',
  revokedAt: null,
  tokenGeneration: 2,
  memberCount: 2,
  attendingCount: 1,
  anonymized: false,
  personalLinks: false,
  personalInvitations: [],
};

function member(id: string, firstName: string): HouseholdMemberDetail {
  return {
    id,
    householdId: H1,
    firstName,
    lastName: 'Levi',
    ageGroup: 'ADULT',
    side: null,
    relation: null,
    relationTypeId: null,
    relationTypeName: null,
    closeness: null,
    anonymized: false,
    email: null,
    phone: null,
    needsSeat: true,
    notes: null,
    origin: 'MANUAL',
    rsvp: null,
    tags: [],
    plusOneAllowance: 0,
    broughtByGuestId: null,
    broughtByName: null,
    version: 1,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
  };
}

function setUp(invitation: Invitation = INVITATION) {
  api.routes.set(`GET ${BASE}/invitations/${I1}`, () => json(invitation));
  api.routes.set(`GET ${BASE}/households/${H1}`, () =>
    json({
      id: H1,
      displayName: 'The Levi family',
      contactEmail: null,
      contactPhone: null,
      plusOneAllowance: 0,
      notes: null,
      memberCount: 2,
      anonymized: false,
      version: 1,
      createdAt: '2026-12-01T10:00:00Z',
      updatedAt: '2026-12-01T10:00:00Z',
      members: [member(RUTH, 'Ruth'), member(DAN, 'Dan')],
    }),
  );
  api.routes.set(`GET ${BASE}/meal-options`, () =>
    json([
      { id: FISH, name: 'Fish', retired: false, sortOrder: 1, version: 1 },
      { id: VEG, name: 'Vegetarian', retired: true, sortOrder: 2, version: 1 },
    ]),
  );
  api.routes.set(`GET ${BASE}/invitations/${I1}/submissions`, () =>
    json({
      items: [
        {
          id: 's2',
          submittedAt: '2027-06-05T13:02:00Z',
          tokenGeneration: 2,
          personalGuestId: null,
          recordedBy: null,
          changes: [
            { guestId: RUTH, field: 'attending', from: 'true', to: 'false' },
            { guestId: DAN, field: 'mealOptionId', from: FISH, to: VEG },
            { guestId: GONE, field: 'attending', from: null, to: 'true' },
          ],
        },
        { id: 's1', submittedAt: '2027-06-04T10:00:00Z', tokenGeneration: 1, personalGuestId: null, recordedBy: null, changes: null },
      ],
      page: 0,
      size: 20,
      totalItems: 2,
    }),
  );
}

describe('invitation detail and RSVP history (UX.md §6.9)', () => {
  it('D-106: says which personal link an answer came through, and whose guest a plus-one is', async () => {
    setUp();
    const GIL = '0190a1b2-0000-7000-8000-0000000000g3';
    api.routes.set(`GET ${BASE}/households/${H1}`, () =>
      json({
        id: H1,
        displayName: 'The Levi family',
        contactEmail: null,
        contactPhone: null,
        plusOneAllowance: 0,
        notes: null,
        memberCount: 3,
        anonymized: false,
        version: 1,
        createdAt: '2026-12-01T10:00:00Z',
        updatedAt: '2026-12-01T10:00:00Z',
        members: [
          member(RUTH, 'Ruth'),
          member(DAN, 'Dan'),
          { ...member(GIL, 'Gil'), origin: 'PLUS_ONE', broughtByGuestId: RUTH, broughtByName: 'Ruth Levi' },
        ],
      }),
    );
    api.routes.set(`GET ${BASE}/invitations/${I1}/submissions`, () =>
      json({
        items: [
          {
            id: 's3',
            submittedAt: '2027-06-06T10:00:00Z',
            tokenGeneration: 1,
            personalGuestId: RUTH,
            recordedBy: null,
            changes: [
              { guestId: GIL, field: 'attending', from: null, to: 'true' },
              { guestId: GIL, field: 'broughtByGuestId', from: null, to: RUTH },
            ],
          },
        ],
        page: 0,
        size: 20,
        totalItems: 1,
      }),
    );
    renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    const history = await screen.findByRole('region', { name: 'RSVP history' });
    expect(await within(history).findByText(isolated("via Ruth Levi's link"))).toBeInTheDocument();
    expect(within(history).getByText(isolated("Gil Levi (Ruth Levi's guest): — → attending"))).toBeInTheDocument();
    expect(within(history).getByText(isolated("Gil Levi (Ruth Levi's guest): brought by — → Ruth Levi"))).toBeInTheDocument();
  });

  it('lists the submissions newest first, in words, in the wedding zone', async () => {
    setUp();
    renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    expect(await screen.findByRole('heading', { level: 1, name: isolated('Invitation for The Levi family') })).toBeInTheDocument();
    const history = await screen.findByRole('region', { name: 'RSVP history' });
    const entries = await within(history).findAllByRole('listitem');
    // Lisbon is UTC+1 in June.
    expect(within(history).getByText('Jun 5, 2027, 2:02 PM · link version 2')).toBeInTheDocument();
    expect(within(history).getByText(isolated('Ruth Levi: attending → not attending'))).toBeInTheDocument();
    expect(within(history).getByText(isolated('Dan Levi: meal Fish → Vegetarian'))).toBeInTheDocument();
    expect(within(history).getByText(isolated('a former member: — → attending'))).toBeInTheDocument();
    expect(within(history).getByText('Details removed (erasure)')).toBeInTheDocument();
    expect(entries.length).toBeGreaterThan(2);
  });

  it('D-86 on the detail page: Regenerate, unless the link is anonymized', async () => {
    setUp({ ...INVITATION, displayState: 'FAILED', deliveryStatus: 'FAILED', lastFailureCode: 'LINK_UNREADABLE', lastRespondedAt: null, firstOpenedAt: null });
    const { unmount } = renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    expect(await screen.findByText(/Failed: link needs regenerating/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: isolated('Regenerate link for The Levi family') })).toBeInTheDocument();
    unmount();

    setUp({ ...INVITATION, displayState: 'FAILED', deliveryStatus: 'FAILED', lastFailureCode: 'LINK_UNREADABLE', anonymized: true, lastRespondedAt: null, firstOpenedAt: null });
    renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    expect(await screen.findByText(/Failed: link needs regenerating/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Regenerate/ })).not.toBeInTheDocument();
  });
});
