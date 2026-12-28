// D-125 (amends D-54): "Record answer" on the invitation detail page and the household's
// invitation section, against the mocked BFF (src/test/api.ts); and "Recorded by" in the history.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { beforeEach, describe, expect, it } from 'vitest';
import type { Invitation, RsvpPage, RsvpSubmission } from '../api/generated/model';
import { api, callsTo, json, problem, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const I1 = '0190a1b2-0000-7000-8000-0000000000i1';
const H1 = '0190a1b2-0000-7000-8000-0000000000h1';
const RUTH = '0190a1b2-0000-7000-8000-0000000000g1';
const DAN = '0190a1b2-0000-7000-8000-0000000000g2';
const FISH = '0190a1b2-0000-7000-8000-0000000000m1';
const EDITOR = '0190a1b2-0000-7000-8000-0000000000u2';

const INVITATION: Invitation = {
  id: I1,
  householdId: H1,
  householdName: 'The Levi family',
  hasContactEmail: true,
  displayState: 'SENT',
  deliveryStatus: 'SENT',
  lastSentAt: '2027-06-03T09:00:00Z',
  lastFailureCode: null,
  firstOpenedAt: null,
  lastRespondedAt: null,
  revokedAt: null,
  tokenGeneration: 1,
  memberCount: 2,
  attendingCount: 0,
  anonymized: false,
  personalLinks: false,
  personalInvitations: [],
};

function rsvpPage(overrides: Partial<RsvpPage> = {}): RsvpPage {
  return {
    wedding: {
      displayName: 'Dana & Noa',
      partner1Name: 'Dana',
      partner2Name: 'Noa',
      eventDate: '2027-06-28',
      startTime: '19:30',
      timeZone: 'Europe/Lisbon',
      venueName: null,
      venueAddress: null,
      locale: 'en',
      invitationMessage: null,
    },
    closed: false,
    deadline: null,
    householdName: 'The Levi family',
    plusOneAllowance: 1,
    rsvpVersion: 3,
    members: [
      { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', answer: null, plusOneAllowance: 0, broughtByGuestId: null },
      { guestId: DAN, firstName: 'Dan', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', answer: { attending: true, mealOptionId: FISH, dietaryNotes: null }, plusOneAllowance: 0, broughtByGuestId: null },
    ],
    mealOptions: [{ id: FISH, name: 'Fish' }],
    confirmationEmailSent: null,
    scope: 'HOUSEHOLD',
    ...overrides,
  };
}

function setUp(page: RsvpPage = rsvpPage()) {
  api.routes.set(`GET ${BASE}/invitations/${I1}`, () => json(INVITATION));
  api.routes.set(`GET ${BASE}/households/${H1}`, () =>
    json({
      id: H1,
      displayName: 'The Levi family',
      contactEmail: null,
      contactPhone: null,
      plusOneAllowance: 1,
      notes: null,
      memberCount: 2,
      anonymized: false,
      version: 1,
      createdAt: '2026-12-01T10:00:00Z',
      updatedAt: '2026-12-01T10:00:00Z',
      members: [],
    }),
  );
  api.routes.set(`GET ${BASE}/meal-options`, () => json([{ id: FISH, name: 'Fish', retired: false, sortOrder: 1, version: 1 }]));
  api.routes.set(`GET ${BASE}/invitations/${I1}/submissions`, () =>
    json({
      items: [
        { id: 's3', submittedAt: '2027-06-07T10:00:00Z', tokenGeneration: 1, personalGuestId: null, recordedBy: { userId: EDITOR, displayName: 'Noa Cohen', formerMember: false }, changes: [] },
        { id: 's2', submittedAt: '2027-06-06T10:00:00Z', tokenGeneration: 1, personalGuestId: null, recordedBy: { userId: 'u9', displayName: null, formerMember: true }, changes: [] },
        { id: 's1', submittedAt: '2027-06-05T10:00:00Z', tokenGeneration: 1, personalGuestId: null, recordedBy: null, changes: [] },
      ],
      page: 0,
      size: 20,
      totalItems: 3,
    }),
  );
  api.routes.set(`GET ${BASE}/invitations/${I1}/rsvp`, () => json(page));
}

beforeEach(() => {
  api.setCsrfCookie();
});

describe('Record answer (D-125)', () => {
  it('shows in the history who entered each answer', async () => {
    setUp();
    renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    const history = await screen.findByRole('region', { name: 'RSVP history' });
    expect(await within(history).findByText(isolated('Recorded by Noa Cohen'))).toBeInTheDocument();
    expect(within(history).getByText('Recorded by a former member of the wedding')).toBeInTheDocument();
    expect(within(history).getByText('Answered by the guest')).toBeInTheDocument();
  });

  it('records the household answers after the deadline and sends the form version, no email', async () => {
    const user = userEvent.setup();
    setUp(rsvpPage({ closed: true, deadline: '2027-06-01' }));
    let body: RsvpSubmission | undefined;
    api.routes.set(`PUT ${BASE}/invitations/${I1}/rsvp`, ({ init }) => {
      body = JSON.parse(init.body as string) as RsvpSubmission;
      return json({ ...rsvpPage(), rsvpVersion: 4, confirmationEmailSent: false });
    });
    renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    await user.click(await screen.findByRole('button', { name: 'Record answer…' }));
    const dialog = await screen.findByRole('dialog', { name: isolated('Record the answer for The Levi family') });
    expect(within(dialog).getByText(/The RSVP deadline has passed/)).toBeInTheDocument();
    expect(within(dialog).getByText(/No email is sent to the guests/)).toBeInTheDocument();
    const results = await axe.run(dialog, { rules: { 'color-contrast': { enabled: false } } });
    expect(results.violations.map((violation) => violation.id)).toEqual([]);

    // Client validation first: Ruth has no answer yet.
    await user.click(within(dialog).getByRole('button', { name: 'Save answer' }));
    expect(await within(dialog).findAllByText('Choose Attending or Not attending.')).not.toHaveLength(0);
    expect(callsTo(`PUT ${BASE}/invitations/${I1}/rsvp`)).toBe(0);

    const ruth = within(dialog).getByRole('radiogroup', { name: isolated('Is Ruth Levi coming?') });
    await user.click(within(ruth).getByRole('radio', { name: 'Not attending' }));
    await user.click(within(dialog).getByRole('button', { name: 'Add a plus-one' }));
    await waitFor(() => {
      expect(within(dialog).getByRole('textbox', { name: 'First name' })).toHaveFocus();
    });
    await user.keyboard('Avi');
    await user.click(within(dialog).getByRole('button', { name: 'Save answer' }));

    await waitFor(() => {
      expect(body).toBeDefined();
    });
    expect(body).toEqual({
      rsvpVersion: 3,
      answers: [
        { guestId: RUTH, attending: false },
        { guestId: DAN, attending: true, mealOptionId: FISH },
      ],
      plusOnes: [{ firstName: 'Avi', ageGroup: 'ADULT', attending: true }],
    });
    expect(await screen.findAllByText(isolated('Answer recorded for The Levi family.'))).not.toHaveLength(0);
    await waitFor(() => {
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });
  });

  it('on stale-rsvp loads the latest answers into the form and says so', async () => {
    const user = userEvent.setup();
    setUp();
    let loads = 0;
    api.routes.set(`GET ${BASE}/invitations/${I1}/rsvp`, () => {
      loads += 1;
      const [ruth, dan] = rsvpPage().members;
      if (loads === 1 || ruth === undefined || dan === undefined) return json(rsvpPage());
      return json(rsvpPage({ rsvpVersion: 5, members: [{ ...ruth, answer: { attending: true, mealOptionId: null, dietaryNotes: null } }, dan] }));
    });
    api.routes.set(`PUT ${BASE}/invitations/${I1}/rsvp`, () => problem(409, 'STALE_RSVP', { currentRsvpVersion: 5 }));
    renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    await user.click(await screen.findByRole('button', { name: 'Record answer…' }));
    const dialog = await screen.findByRole('dialog', { name: isolated('Record the answer for The Levi family') });
    const ruth = within(dialog).getByRole('radiogroup', { name: isolated('Is Ruth Levi coming?') });
    await user.click(within(ruth).getByRole('radio', { name: 'Not attending' }));
    await user.click(within(dialog).getByRole('button', { name: 'Save answer' }));
    expect(await within(dialog).findByText(/These answers were changed while you were editing/)).toBeInTheDocument();
    expect(within(ruth).getByRole('radio', { name: 'Attending' })).toBeChecked();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('is offered on the household page to an EDITOR, and to nobody on a VIEWER or completed wedding', async () => {
    setUp();
    api.routes.set(`GET ${BASE}/invitations`, () => json({ items: [INVITATION], page: 0, size: 1, totalItems: 1 }));
    api.routes.set(`GET ${BASE}/guests`, () => json({ items: [], page: 0, size: 100, totalItems: 0 }));
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'EDITOR' })));
    const { unmount } = renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    const section = await screen.findByRole('region', { name: 'Invitation' });
    expect(await within(section).findByRole('button', { name: 'Record answer…' })).toBeInTheDocument();
    unmount();

    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    const viewer = renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    expect(await screen.findByRole('region', { name: 'RSVP history' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Record answer…' })).not.toBeInTheDocument();
    viewer.unmount();

    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ status: 'COMPLETED' })));
    renderApp(`/weddings/${WEDDING_ID}/invitations/${I1}`);
    expect(await screen.findByRole('region', { name: 'RSVP history' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Record answer…' })).not.toBeInTheDocument();
  });
});
