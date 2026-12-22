// The public RSVP page (`/rsvp#<token>`, UX.md §6.15, §6.17, §10.4; API.md §B7; D-22). The token
// leaves the URL at once and lives only in memory; it is sent only as `Authorization: Invitation`.
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { RsvpPage, RsvpSubmission } from '../api/generated/model';
import { DAN, FISH, RUTH, rsvpPage, VEG } from '../rsvp/fixtures';
import { RsvpApp } from '../rsvp/RsvpApp';
import { captureRsvpToken, resetRsvpTokenForTests } from '../rsvp/token';
import { api, callsTo, json, problem } from './api';
import { isolated, plain } from './text';

const TOKEN = 'RsvpTokenAbCdEfGhIjKlMnOpQrStUvWxYz0123456_';
const GET = 'GET /api/v1/public/rsvp';
const PUT = 'PUT /api/v1/public/rsvp';

function openRsvp(fragment: string = TOKEN) {
  window.history.replaceState(null, '', `/rsvp#${fragment}`);
  const token = captureRsvpToken();
  return render(<RsvpApp token={token} />);
}

function authorizations(): (string | null)[] {
  return api.fetch.mock.calls.map(([, init]) => new Headers(init?.headers).get('Authorization'));
}

let saved: RsvpPage;
let submissions: RsvpSubmission[];

beforeEach(() => {
  resetRsvpTokenForTests();
  saved = rsvpPage();
  submissions = [];
  api.routes.set(GET, () => json(saved));
  api.routes.set(PUT, ({ init }) => {
    const body = JSON.parse(init.body as string) as RsvpSubmission;
    submissions.push(body);
    saved = {
      ...saved,
      rsvpVersion: saved.rsvpVersion + 1,
      confirmationEmailSent: true,
      members: saved.members.map((member) => {
        const answer = body.answers.find((a) => a.guestId === member.guestId);
        return answer === undefined
          ? member
          : { ...member, answer: { attending: answer.attending, mealOptionId: answer.mealOptionId ?? null, dietaryNotes: answer.dietaryNotes ?? null } };
      }),
    };
    return json(saved);
  });
});

afterEach(() => {
  window.history.replaceState(null, '', '/');
  resetRsvpTokenForTests();
});

describe('the public RSVP page', () => {
  it('strips the token from the URL at once, and sends it only in the Authorization header', async () => {
    openRsvp();
    expect(window.location.href).not.toContain(TOKEN);
    expect(window.location.hash).toBe('');
    expect(await screen.findByRole('heading', { level: 1, name: plain('Dana & Alex') })).toBeInTheDocument();
    expect(authorizations()).toEqual([`Invitation ${TOKEN}`]);
    expect(api.fetch.mock.calls.every(([input]) => typeof input === 'string' && !input.includes(TOKEN))).toBe(true);
    expect(sessionStorage.length).toBe(0);
    expect(Object.keys(localStorage).map((key) => localStorage.getItem(key)).join()).not.toContain(TOKEN);
    expect(screen.getByText('Please answer by Friday, April 30, 2027.')).toBeInTheDocument();
    // The title is set by an effect, which can run after the commit that showed the heading (findBy*
    // sees the DOM change first; under load the effect comes later), so wait for it.
    await waitFor(() => {
      expect(document.title).toBe('Dana & Alex');
    });
  });

  it('answers per member, with a meal only when attending, then confirms and focuses the confirmation', async () => {
    const user = userEvent.setup();
    openRsvp();
    await screen.findByRole('heading', { level: 2, name: plain('For The Levi family') });

    await user.click(screen.getByRole('button', { name: 'Send answers' }));
    const summary = await screen.findByRole('alert');
    expect(summary).toHaveFocus();
    expect(summary).toHaveTextContent(isolated('Ruth Levi: Choose Yes or No.'));
    expect(callsTo(PUT)).toBe(0);

    expect(screen.getByRole('group', { name: plain('Will Ruth Levi attend?') })).toBeInTheDocument();
    await user.click(screen.getAllByRole('radio', { name: 'Yes' })[0] as HTMLElement);
    await user.click(screen.getByRole('radio', { name: 'Fish' }));
    await user.type(screen.getByRole('textbox', { name: 'Dietary notes (optional)' }), 'No nuts');
    await user.click(screen.getAllByRole('radio', { name: 'No' })[1] as HTMLElement);
    await user.click(screen.getByRole('button', { name: 'Send answers' }));

    const heading = await screen.findByRole('heading', { name: 'Thank you, your answers are saved.' });
    expect(heading).toHaveFocus();
    expect(submissions).toEqual([
      {
        rsvpVersion: 3,
        answers: [
          { guestId: RUTH, attending: true, mealOptionId: FISH, dietaryNotes: 'No nuts' },
          { guestId: DAN, attending: false },
        ],
        plusOnes: [],
      },
    ]);
    expect(screen.getByText("We'll email you a summary.")).toBeInTheDocument();
    expect(authorizations().every((value) => value === `Invitation ${TOKEN}`)).toBe(true);

    await user.click(screen.getByRole('button', { name: 'Change answers' }));
    expect(screen.getByRole('radio', { name: 'Fish' })).toBeChecked();
  });

  it('a solo guest (D-112) is asked as "you", by name only in the heading, and never about a household', async () => {
    const user = userEvent.setup();
    saved = rsvpPage({
      householdName: 'Ruth Levi',
      members: [
        { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', answer: null, plusOneAllowance: 0, broughtByGuestId: null },
        // A plus-one Ruth named earlier: still Ruth's own invitation.
        { guestId: DAN, firstName: 'Dan', lastName: null, ageGroup: 'ADULT', origin: 'PLUS_ONE', answer: { attending: true, mealOptionId: null, dietaryNotes: null }, plusOneAllowance: 0, broughtByGuestId: null },
      ],
    });
    openRsvp();
    await screen.findByRole('heading', { level: 2, name: plain('For Ruth Levi') });
    expect(screen.getByRole('group', { name: 'Will you attend?' })).toBeInTheDocument();
    expect(screen.queryByRole('group', { name: plain('Will Ruth Levi attend?') })).toBeNull();
    expect(screen.getByRole('group', { name: plain('Will Dan attend?') })).toBeInTheDocument();
    await user.click(screen.getAllByRole('radio', { name: 'Yes' })[0] as HTMLElement);
    expect(screen.getByRole('group', { name: 'Your meal' })).toBeInTheDocument();
    expect(document.body).not.toHaveTextContent(/household/i);

    api.routes.set(PUT, () => problem(409, 'STALE_RSVP'));
    await user.click(screen.getByRole('button', { name: 'Send answers' }));
    expect(await screen.findByText('Your answers were just changed from another window or device. Please check and send again.')).toBeInTheDocument();
    expect(document.body).not.toHaveTextContent(/household/i);
  });

  it('adds plus-ones up to the allowance, and says why Add is unavailable at the limit', async () => {
    const user = userEvent.setup();
    openRsvp();
    await screen.findByText('You can bring up to 1 guest.');
    await user.click(screen.getByRole('button', { name: 'Add a guest' }));
    expect(screen.getByRole('textbox', { name: 'First name' })).toHaveFocus();
    expect(screen.getByRole('button', { name: 'Add a guest' })).toHaveAttribute('aria-disabled', 'true');
    expect(screen.getByText("You've added the 1 guest you can bring.")).toBeInTheDocument();
    await user.type(screen.getByRole('textbox', { name: 'First name' }), 'Sam');
    await user.click(screen.getByRole('button', { name: plain('Remove Sam') }));
    expect(screen.queryByRole('textbox', { name: 'First name' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Add a guest' })).toHaveFocus();
  });

  it('D-106: on the household link a new guest says whose guest they are, within that person’s own allowance', async () => {
    const user = userEvent.setup();
    saved = rsvpPage({
      plusOneAllowance: 0,
      members: [
        { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 1, broughtByGuestId: null, answer: null },
        { guestId: DAN, firstName: 'Dan', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 1, broughtByGuestId: null, answer: null },
      ],
    });
    openRsvp();
    await screen.findByText('You can bring up to 2 guests.');
    expect(screen.getByText(plain('Ruth: 1 guest'))).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Add a guest' }));
    const whose = screen.getByRole('combobox', { name: 'Whose guest is this?' });
    expect(whose).toHaveDisplayValue('Ruth');
    await user.selectOptions(whose, 'Dan');
    await user.type(screen.getByRole('textbox', { name: 'First name' }), 'Gil');
    await user.click(screen.getAllByRole('radio', { name: 'Yes' })[0] as HTMLElement);
    await user.click(screen.getAllByRole('radio', { name: 'Yes' })[1] as HTMLElement);
    await user.click(screen.getAllByRole('radio', { name: 'Yes' })[2] as HTMLElement);
    await user.click(screen.getByRole('button', { name: 'Send answers' }));
    await screen.findByRole('heading', { name: 'Thank you, your answers are saved.' });
    expect(submissions[0]?.plusOnes).toEqual([{ firstName: 'Gil', ageGroup: 'ADULT', attending: true, broughtByGuestId: DAN }]);
  });

  it('D-106: a personal link shows only the person and their own guests, up to their own allowance', async () => {
    const user = userEvent.setup();
    saved = rsvpPage({
      scope: 'PERSONAL',
      householdName: 'Ruth Levi',
      plusOneAllowance: 1,
      members: [{ guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 1, broughtByGuestId: null, answer: null }],
    });
    openRsvp();
    await screen.findByRole('heading', { level: 2, name: plain('For Ruth Levi') });
    expect(screen.getByRole('group', { name: 'Will you attend?' })).toBeInTheDocument();
    expect(screen.getByText('You can bring up to 1 guest.')).toBeInTheDocument();
    expect(document.body).not.toHaveTextContent(/Dan Levi/);
    await user.click(screen.getByRole('button', { name: 'Add a guest' }));
    // The server attributes the guest to the link's person: no "whose guest" question.
    expect(screen.queryByRole('combobox', { name: 'Whose guest is this?' })).toBeNull();
    await user.type(screen.getByRole('textbox', { name: 'First name' }), 'Gil');
    for (const yes of screen.getAllByRole('radio', { name: 'Yes' })) await user.click(yes);
    await user.click(screen.getByRole('button', { name: 'Send answers' }));
    await screen.findByRole('heading', { name: 'Thank you, your answers are saved.' });
    expect(submissions[0]).toEqual({
      rsvpVersion: 3,
      answers: [{ guestId: RUTH, attending: true }],
      plusOnes: [{ firstName: 'Gil', ageGroup: 'ADULT', attending: true }],
    });
    expect(document.body).not.toHaveTextContent(/household/i);
  });

  it('stale-rsvp: reloads the saved answers and keeps the unsaved choice beside them (currentRsvpVersion optional)', async () => {
    const user = userEvent.setup();
    openRsvp();
    await screen.findByRole('heading', { level: 2, name: plain('For The Levi family') });
    // Someone else saved meanwhile: Ruth isn't coming.
    saved = {
      ...saved,
      rsvpVersion: 4,
      members: saved.members.map((member) => ({ ...member, answer: { attending: false, mealOptionId: null, dietaryNotes: null } })),
    };
    api.routes.set(PUT, () => problem(409, 'STALE_RSVP'));
    const yes = screen.getAllByRole('radio', { name: 'Yes' });
    const no = screen.getAllByRole('radio', { name: 'No' });
    await user.click(yes[0] as HTMLElement);
    await user.click(no[1] as HTMLElement);
    await user.click(screen.getByRole('button', { name: 'Send answers' }));

    const banner = await screen.findByText('Someone else in your household just saved answers. Please check and send again.');
    expect(banner.closest('[role=alert]')).toHaveFocus();
    expect(screen.getAllByRole('radio', { name: 'No' })[0]).toBeChecked();
    expect(screen.getByText('Your unsaved choice: Attending')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Use my choice' }));
    expect(screen.getAllByRole('radio', { name: 'Yes' })[0]).toBeChecked();
    expect(callsTo(GET)).toBe(2);
  });

  it('rsvp-closed: switches to the read-only summary', async () => {
    const user = userEvent.setup();
    openRsvp();
    await screen.findByRole('heading', { level: 2, name: plain('For The Levi family') });
    saved = { ...saved, closed: true };
    api.routes.set(PUT, () => problem(409, 'RSVP_CLOSED', { deadline: '2027-04-30' }));
    for (const radio of screen.getAllByRole('radio', { name: 'No' })) await user.click(radio);
    await user.click(screen.getByRole('button', { name: 'Send answers' }));
    expect(await screen.findByText('Answers closed on Friday, April 30, 2027. Contact the couple to make changes.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Send answers' })).not.toBeInTheDocument();
  });

  it('a 400 maps errors[] to the fields', async () => {
    const user = userEvent.setup();
    openRsvp();
    await screen.findByRole('heading', { level: 2, name: plain('For The Levi family') });
    api.routes.set(PUT, () =>
      problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/answers/0/mealOptionId', code: 'MEAL_NOT_ACTIVE', detail: 'x' }] }),
    );
    await user.click(screen.getAllByRole('radio', { name: 'Yes' })[0] as HTMLElement);
    await user.click(screen.getByRole('radio', { name: 'Fish' }));
    await user.click(screen.getAllByRole('radio', { name: 'No' })[1] as HTMLElement);
    await user.click(screen.getByRole('button', { name: 'Send answers' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(isolated('Ruth Levi: This meal is no longer offered. Please choose another.'));
    expect(screen.getByRole('radio', { name: 'Fish' })).toHaveAttribute('aria-invalid', 'true');
  });

  it('keeps a retired meal selected for whoever chose it, and offers it to nobody else (WED-5)', async () => {
    const user = userEvent.setup();
    saved = rsvpPage({
      members: [
        { guestId: RUTH, firstName: 'Ruth', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: { attending: true, mealOptionId: FISH, dietaryNotes: null } },
        { guestId: DAN, firstName: 'Dan', lastName: 'Levi', ageGroup: 'ADULT', origin: 'MANUAL', plusOneAllowance: 0, broughtByGuestId: null, answer: null },
      ],
      mealOptions: [
        { id: FISH, name: 'Fish', retired: true },
        { id: VEG, name: 'Vegetarian', retired: false },
      ],
    });
    openRsvp();
    await screen.findByRole('heading', { level: 2, name: plain('For The Levi family') });

    const ruthMeal = screen.getByRole('group', { name: plain('Meal for Ruth Levi') });
    expect(within(ruthMeal).getByRole('radio', { name: 'Fish (no longer offered)' })).toBeChecked();
    await user.click(screen.getAllByRole('radio', { name: 'Yes' })[1] as HTMLElement);
    const danMeal = screen.getByRole('group', { name: plain('Meal for Dan Levi') });
    expect(within(danMeal).getAllByRole('radio').map((radio) => radio.closest('label')?.textContent)).toEqual(['Vegetarian']);

    await user.click(screen.getByRole('button', { name: 'Send answers' }));
    await screen.findByRole('heading', { name: 'Thank you, your answers are saved.' });
    expect(submissions[0]?.answers).toEqual([
      { guestId: RUTH, attending: true, mealOptionId: FISH },
      { guestId: DAN, attending: true },
    ]);
  });

  it('404 invalid-invitation: the generic invalid-link page, with no wedding name and no retry', async () => {
    api.routes.set(GET, () => problem(404, 'INVALID_INVITATION'));
    openRsvp();
    expect(await screen.findByRole('heading', { name: "This link isn't valid" })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Try again' })).not.toBeInTheDocument();
  });

  it('a malformed fragment is rejected without a request; no fragment asks to open the link again', async () => {
    openRsvp('not-a-token');
    expect(await screen.findByRole('heading', { name: "This link isn't valid" })).toBeInTheDocument();
    expect(window.location.hash).toBe('');
    expect(callsTo(GET)).toBe(0);
  });

  it('without a token (a reload) asks to open the link again', async () => {
    window.history.replaceState(null, '', '/rsvp');
    render(<RsvpApp token={captureRsvpToken()} />);
    expect(await screen.findByRole('heading', { name: 'Open your invitation link' })).toBeInTheDocument();
    expect(callsTo(GET)).toBe(0);
  });

  it('429: waits out Retry-After, then offers Try again', async () => {
    api.routes.set(GET, () => new Response(JSON.stringify({ type: 'x/rate-limited', status: 429, code: 'RATE_LIMITED', title: 'x' }), {
      status: 429,
      headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '1' },
    }));
    openRsvp();
    expect(await screen.findByText('Too many attempts. Please wait a minute and try again.')).toBeInTheDocument();
    expect(screen.getByText('You can try again in 1 second.')).toBeInTheDocument();
    api.routes.set(GET, () => json(saved));
    const retry = await screen.findByRole('button', { name: 'Try again' }, { timeout: 3000 });
    await userEvent.setup().click(retry);
    expect(await screen.findByRole('heading', { level: 1, name: plain('Dana & Alex') })).toBeInTheDocument();
  });

  it("takes the wedding's language (Hebrew, RTL), and the guest's toggle is remembered", async () => {
    const user = userEvent.setup();
    saved = rsvpPage({ wedding: { ...rsvpPage().wedding, locale: 'he' } });
    openRsvp();
    expect(await screen.findByRole('button', { name: 'שליחת התשובות' })).toBeInTheDocument();
    await waitFor(() => {
      expect(document.documentElement).toHaveAttribute('dir', 'rtl');
    });
    expect(document.documentElement).toHaveAttribute('lang', 'he');
    await user.click(screen.getByRole('button', { name: 'English' }));
    expect(await screen.findByRole('button', { name: 'Send answers' })).toBeInTheDocument();
    expect(document.documentElement).toHaveAttribute('dir', 'ltr');
    expect(localStorage.getItem('wf.rsvp.locale')).toBe('en');
  });
});
