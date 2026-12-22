// Synthetic RSVP pages for the unit and component tests (no real personal data).
import type { RsvpPage } from '../api/generated/model';

export const RUTH = '0190a1b2-0000-7000-8000-00000000a001';
export const DAN = '0190a1b2-0000-7000-8000-00000000a002';
export const PLUS = '0190a1b2-0000-7000-8000-00000000a003';
export const FISH = '0190a1b2-0000-7000-8000-00000000b001';
export const VEG = '0190a1b2-0000-7000-8000-00000000b002';

export function rsvpPage(overrides: Partial<RsvpPage> = {}): RsvpPage {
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
      invitationMessage: 'We would love to see you.',
    },
    closed: false,
    deadline: '2027-04-30',
    householdName: 'The Levi family',
    scope: 'HOUSEHOLD',
    plusOneAllowance: 1,
    rsvpVersion: 3,
    members: [
      { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: null },
      { guestId: DAN, firstName: 'Dan', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: null },
    ],
    mealOptions: [
      { id: FISH, name: 'Fish', retired: false },
      { id: VEG, name: 'Vegetarian', retired: false },
    ],
    confirmationEmailSent: null,
    ...overrides,
  };
}
