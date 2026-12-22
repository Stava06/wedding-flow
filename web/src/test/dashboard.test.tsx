// Slice 7.7 dashboard (UX.md §6.4, API.md §B8) against the mocked BFF (src/test/api.ts): the
// figures, the getting-started checklist, the empty, error and stale states, polling, the
// read-only and COMPLETED variants, recent activity (DSH-5), Hebrew in RTL, and axe (jsdom; contrast runs in e2e/a11y.spec.ts).
import { act, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DASHBOARD_POLL_MS } from '../api/dashboard';
import type { ActivityItem, Dashboard } from '../api/generated/model';
import { LOCALE_STORAGE_KEY } from '../i18n/locale';
import { api, callsTo, dashboard, json, problem, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const DASHBOARD = `GET ${BASE}/dashboard`;
const ACTIVITY = `GET ${BASE}/dashboard/activity`;
const PAGE_PATH = `/weddings/${WEDDING_ID}`;

/** A wedding in full swing (synthetic). */
function busy(overrides: Partial<Dashboard> = {}): Dashboard {
  return dashboard({
    guests: { invited: 180, attending: 118, declined: 14, noAnswer: 48 },
    attendingByAgeGroup: { adult: 104, child: 11, infant: 3 },
    meals: [
      { mealOptionId: '0190a1b2-0000-7000-8000-0000000000m1', name: 'Meat', retired: false, count: 61 },
      { mealOptionId: '0190a1b2-0000-7000-8000-0000000000m2', name: 'Fish', retired: true, count: 35 },
      { mealOptionId: '0190a1b2-0000-7000-8000-0000000000m3', name: 'Vegan', retired: false, count: 0 },
    ],
    attendingWithoutMeal: 3,
    households: { invited: 50, responded: 31 },
    responseRate: 0.62,
    rsvpDeadline: '2027-05-30',
    daysUntilDeadline: 12,
    invitations: { NOT_SENT: 5, SENDING: 0, SENT: 14, OPENED: 8, RESPONDED: 31, FAILED: 2, REVOKED: 1 },
    seating: { attendingSeated: 96, attendingUnseated: 22, needsAttention: 2, seatsTaken: 102, totalCapacity: 140 },
    ...overrides,
  });
}

function withDashboard(value: Dashboard) {
  api.routes.set(DASHBOARD, () => json(value));
}

/** One activity entry (DSH-5); the n-th is n minutes before noon, so the list is newest first. */
function activityItem(n: number, overrides: Partial<ActivityItem> = {}): ActivityItem {
  const id = String(n).padStart(4, '0');
  return {
    submissionId: `0190a1b2-0000-7000-8000-00000000${id}`,
    invitationId: `0190a1b2-0000-7000-9000-00000000${id}`,
    householdId: `0190a1b2-0000-7000-a000-00000000${id}`,
    householdName: `House ${String(n)}`,
    personalGuestId: null,
    personName: null,
    submittedAt: new Date(Date.UTC(2027, 4, 1, 12, 0) - n * 60_000).toISOString(),
    changes: { attending: 1, declined: 0, plusOnesAdded: 0, plusOnesRemoved: 0, mealChanges: 0 },
    ...overrides,
  };
}

/** Serves `total` entries, answering each request with its `size` (the "Show more" protocol). */
function withActivity(items: ActivityItem[]) {
  api.routes.set(ACTIVITY, ({ search }) => {
    const size = Number(new URLSearchParams(search).get('size') ?? '20');
    return json({ items: items.slice(0, size), page: 0, size, totalItems: items.length });
  });
}

async function axeViolations(): Promise<string[]> {
  const results = await axe.run(document.documentElement, { rules: { 'color-contrast': { enabled: false } } });
  return results.violations.map((violation) => violation.id);
}

beforeEach(() => {
  api.setCsrfCookie();
  localStorage.clear();
});

afterEach(() => {
  vi.useRealTimers();
});

describe('dashboard /weddings/:wid (UX.md §6.4)', () => {
  it('shows guest totals, response rate and deadline, headcount, meals, invitations and seating', async () => {
    withDashboard(busy());
    renderApp(PAGE_PATH);

    await screen.findByRole('heading', { level: 1, name: 'Dashboard' });
    const cards = await screen.findByText('Attending');
    const headline = cards.closest('dl');
    if (headline === null) throw new Error('no headline list');
    for (const [label, value] of [
      ['Attending', '118'],
      ['Declined', '14'],
      ['No answer', '48'],
      ['Invited', '180'],
      ['Response rate', '62%'],
    ] as const) {
      const term = within(headline).getByText(label, { selector: 'dt' });
      expect(term.nextElementSibling).toHaveTextContent(value);
    }
    expect(screen.getByText(/31 of 50 invitations answered/)).toBeInTheDocument();
    expect(screen.getByText(/RSVP deadline in 12 days/)).toBeInTheDocument();
    expect(screen.getByText(/May 30, 2027/)).toBeInTheDocument();

    const headcount = screen.getByRole('region', { name: 'Headcount (attending)' });
    expect(headcount).toHaveTextContent('Adults104');
    expect(headcount).toHaveTextContent('Children11');
    expect(headcount).toHaveTextContent('Infants3');

    // Every option, retired ones marked, zero counts included, plus "without a meal choice" (DSH-2).
    const meals = screen.getByRole('region', { name: 'Meals' });
    const items = within(meals).getAllByRole('listitem');
    expect(items.map((item) => item.textContent)).toEqual(['Meat61', expect.stringMatching(/Fish.* \(retired\)35/), 'Vegan0']);
    expect(within(meals).getByRole('link', { name: '3 attending guests without a meal choice' })).toHaveAttribute(
      'href',
      `/weddings/${WEDDING_ID}/guests?rsvpStatus=ATTENDING`,
    );

    // Each legend item opens the filtered invitations list; empty states are left out.
    const invitations = screen.getByRole('region', { name: 'Invitations' });
    expect(within(invitations).getByRole('link', { name: 'Failed 2' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/invitations?state=FAILED`);
    expect(within(invitations).getByRole('link', { name: 'Responded 31' })).toBeInTheDocument();
    expect(within(invitations).queryByRole('link', { name: /Sending/ })).not.toBeInTheDocument();

    const seating = screen.getByRole('region', { name: 'Seating' });
    expect(seating).toHaveTextContent('96 of 118 attending guests seated');
    expect(seating).toHaveTextContent('102 of 140 seats taken');
    expect(seating).toHaveTextContent('2 seats need attention');
    expect(within(seating).getByRole('link', { name: 'Open seating' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/seating`);

    expect(screen.getByText(/Updated (just now|\d+ seconds? ago)/)).toBeInTheDocument();
    expect(await axeViolations()).toEqual([]);
  });

  it('says how long ago a passed deadline was, and "today" on the day', async () => {
    withDashboard(busy({ daysUntilDeadline: -3 }));
    const { unmount } = renderApp(PAGE_PATH);
    expect(await screen.findByText(/RSVP deadline passed 3 days ago/)).toBeInTheDocument();
    unmount();

    withDashboard(busy({ daysUntilDeadline: 0 }));
    renderApp(PAGE_PATH);
    expect(await screen.findByText(/RSVP deadline is today/)).toBeInTheDocument();
  });

  it('hides the deadline when the wedding has none', async () => {
    withDashboard(busy({ rsvpDeadline: null, daysUntilDeadline: null }));
    renderApp(PAGE_PATH);
    await screen.findByText(/31 of 50 invitations answered/);
    expect(screen.queryByText(/RSVP deadline/)).not.toBeInTheDocument();
  });

  it('with no guests: the checklist leads, the cards read "—", and Add household / Import are offered', async () => {
    const user = userEvent.setup();
    renderApp(PAGE_PATH);

    const checklist = await screen.findByRole('region', { name: 'Getting started (0 of 5)' });
    expect(within(checklist).getByRole('link', { name: 'Add meal options' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/settings`);
    expect(within(checklist).getByRole('link', { name: 'Send invitations' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/invitations?state=NOT_SENT`);
    expect(within(checklist).getByRole('link', { name: 'Invite your partner' })).toBeInTheDocument();
    expect(screen.getByText('No guests yet. Add a guest or a family, or import a CSV.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Add guest' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/guests/new`);
    expect(screen.getByRole('link', { name: 'Add family / group' })).toHaveAttribute('href', `/weddings/${WEDDING_ID}/households/new`);
    const rate = screen.getByText('Response rate', { selector: 'dt' });
    expect(rate.nextElementSibling).toHaveTextContent('—');
    expect(screen.queryByText('0%')).not.toBeInTheDocument();
    expect(screen.getByText('No meal options yet.')).toBeInTheDocument();
    expect(screen.getByText('No invitations yet.')).toBeInTheDocument();
    expect(screen.getByText('No tables yet.')).toBeInTheDocument();
    expect(await axeViolations()).toEqual([]);

    // Dismissal is stored per wedding (localStorage) and survives a reload.
    await user.click(within(checklist).getByRole('button', { name: 'Dismiss' }));
    expect(screen.queryByRole('region', { name: /Getting started/ })).not.toBeInTheDocument();
    expect(localStorage.getItem(`wf.checklist.dismissed.${WEDDING_ID}`)).toBe('1');
  });

  it('marks done steps and hides the checklist once every step is done', async () => {
    withDashboard(busy({ seating: { attendingSeated: 0, attendingUnseated: 118, needsAttention: 0, seatsTaken: 0, totalCapacity: 0 } }));
    const { unmount } = renderApp(PAGE_PATH);
    // The default member list has one member (the caller), so "Invite your partner" is open too.
    const checklist = await screen.findByRole('region', { name: 'Getting started (3 of 5)' });
    expect(within(checklist).getByText(/Add guests/)).toHaveTextContent('Add guests (done)');
    expect(within(checklist).getByRole('link', { name: 'Create tables' })).toBeInTheDocument();
    unmount();

    api.routes.set(`GET ${BASE}/members`, () =>
      json([
        { userId: '0190a1b2-0000-7000-8000-0000000000aa', displayName: 'Dana Levi', email: 'dana@example.test', role: 'OWNER', joinedAt: '2026-12-01T10:00:00Z', version: 1 },
        { userId: '0190a1b2-0000-7000-8000-0000000000cc', displayName: 'Alex Cohen', email: 'alex@example.test', role: 'EDITOR', joinedAt: '2026-12-01T10:00:00Z', version: 1 },
      ]),
    );
    withDashboard(busy());
    renderApp(PAGE_PATH);
    await screen.findByText(/31 of 50 invitations answered/);
    expect(screen.queryByRole('region', { name: /Getting started/ })).not.toBeInTheDocument();
  });

  it('gives a VIEWER the figures without the checklist or add links', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ myRole: 'VIEWER' })));
    renderApp(PAGE_PATH);
    expect(await screen.findByText('No guests yet.')).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: /Getting started/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Add family / group' })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Add guest' })).not.toBeInTheDocument();
    expect(callsTo(`GET ${BASE}/members`)).toBe(0);
  });

  it('on a COMPLETED wedding says when it archives (eventDate + 30 days, WED-4)', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ status: 'COMPLETED', completedAt: '2027-06-21T00:00:00Z' })));
    withDashboard(busy());
    renderApp(PAGE_PATH);
    expect(await screen.findByText('The wedding has taken place. It archives on July 20, 2027.')).toBeInTheDocument();
  });

  it('shows the error panel when the first load fails, and recovers on "Try again"', async () => {
    const user = userEvent.setup();
    let fail = true;
    api.routes.set(DASHBOARD, () => (fail ? problem(404, 'NOT_FOUND') : json(busy())));
    renderApp(PAGE_PATH);
    expect(await screen.findByText('Something went wrong.')).toHaveAttribute('role', 'alert');
    fail = false;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText(/31 of 50 invitations answered/)).toBeInTheDocument();
  });

  it('polls every 15 s; a failed poll keeps the figures and says they may be out of date', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let fail = false;
    api.routes.set(DASHBOARD, () => (fail ? problem(400, 'BAD_REQUEST') : json(busy())));
    renderApp(PAGE_PATH);
    await screen.findByText(/31 of 50 invitations answered/);
    const before = callsTo(DASHBOARD);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(DASHBOARD_POLL_MS);
    });
    await waitFor(() => {
      expect(callsTo(DASHBOARD)).toBe(before + 1);
    });

    fail = true;
    await act(async () => {
      await vi.advanceTimersByTimeAsync(DASHBOARD_POLL_MS);
    });
    expect(await screen.findByText("We couldn't refresh the figures. They may be out of date.")).toBeInTheDocument();
    expect(screen.getByText(/31 of 50 invitations answered/)).toBeInTheDocument();

    fail = false;
    await act(async () => {
      await vi.advanceTimersByTimeAsync(DASHBOARD_POLL_MS);
    });
    await waitFor(() => {
      expect(screen.queryByText(/They may be out of date/)).not.toBeInTheDocument();
    });
  });

  it('"Updated N seconds ago · Refresh" refetches and announces "Updated"', async () => {
    const user = userEvent.setup();
    withDashboard(busy({ generatedAt: new Date(Date.now() - 42_000).toISOString() }));
    renderApp(PAGE_PATH);
    expect(await screen.findByText(/Updated 4\d seconds ago/)).toBeInTheDocument();
    const before = callsTo(DASHBOARD);
    withDashboard(busy());
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => {
      expect(callsTo(DASHBOARD)).toBe(before + 1);
    });
    expect(await screen.findByText(/Updated (just now|[0-9] seconds? ago)/)).toBeInTheDocument();
    await waitFor(() => {
      expect(screen.getAllByText('Updated').length).toBeGreaterThan(0);
    });
  });

  it('a failed Refresh announces that the figures may be out of date, not "Updated"', async () => {
    const user = userEvent.setup();
    withDashboard(busy());
    renderApp(PAGE_PATH);
    await screen.findByText(/31 of 50 invitations answered/);
    const before = callsTo(DASHBOARD);
    api.routes.set(DASHBOARD, () => problem(400, 'BAD_REQUEST'));
    await user.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => {
      expect(callsTo(DASHBOARD)).toBe(before + 1);
    });
    const status = document.querySelector('[role="status"][aria-live="polite"]');
    await waitFor(() => {
      expect(status).toHaveTextContent("We couldn't refresh the figures. They may be out of date.");
    });
    expect(status).not.toHaveTextContent(/^Updated$/);
    expect(screen.getByText(/31 of 50 invitations answered/)).toBeInTheDocument();
  });

  it('lists recent activity newest first, as counts that link to the invitation, and shows more (DSH-5)', async () => {
    const user = userEvent.setup();
    withDashboard(busy());
    const items = Array.from({ length: 25 }, (_, n) => activityItem(n));
    items[0] = activityItem(0, {
      householdName: 'The Levis',
      changes: { attending: 2, declined: 1, plusOnesAdded: 1, plusOnesRemoved: 0, mealChanges: 2 },
    });
    items[1] = activityItem(1, { householdName: 'The Cohens', personalGuestId: '0190a1b2-0000-7000-8000-0000000000c1', personName: 'Avi Cohen' });
    items[2] = activityItem(2, { changes: null });
    items[3] = activityItem(3, { changes: { attending: 0, declined: 0, plusOnesAdded: 0, plusOnesRemoved: 1, mealChanges: 0 } });
    items[4] = activityItem(4, { changes: { attending: 0, declined: 0, plusOnesAdded: 0, plusOnesRemoved: 0, mealChanges: 0 } });
    withActivity(items);
    renderApp(PAGE_PATH);

    const region = await screen.findByRole('region', { name: 'Recent activity' });
    const list = await within(region).findByRole('list', { name: '' });
    const entries = within(list).getAllByRole('listitem').filter((item) => item.parentElement === list);
    expect(entries).toHaveLength(20);
    const levis = within(entries[0] as HTMLElement).getByRole('link', { name: isolated('The Levis') });
    expect(levis).toHaveAttribute('href', `/weddings/${WEDDING_ID}/invitations/${items[0].invitationId}`);
    expect(within(entries[0] as HTMLElement).getByRole('list', { name: 'What changed' })).toHaveTextContent(
      '2 attending1 declined1 plus-one added2 meal choices',
    );
    expect(entries[0]).toHaveTextContent('May 1, 2027, 1:00 PM'); // noon UTC in the wedding's zone (Lisbon, summer time)
    expect(within(entries[1] as HTMLElement).getByRole('link', { name: isolated('Avi Cohen (The Cohens)') })).toBeInTheDocument();
    expect(entries[2]).toHaveTextContent('Details removed (erasure)');
    expect(entries[3]).toHaveTextContent('1 plus-one removed');
    expect(entries[4]).toHaveTextContent('Saved again with no attendance, plus-one or meal changes');

    await user.click(within(region).getByRole('button', { name: 'Show more' }));
    await waitFor(() => {
      expect(within(list).getAllByRole('listitem').filter((item) => item.parentElement === list)).toHaveLength(25);
    });
    expect(within(region).queryByRole('button', { name: 'Show more' })).not.toBeInTheDocument();
    expect(api.fetch.mock.calls.some(([input]) => (typeof input === 'string' ? input : input instanceof URL ? input.href : input.url).includes('/dashboard/activity?size=40'))).toBe(true);
  });

  it('says there is no activity yet, and polls it with the figures', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    withDashboard(busy());
    renderApp(PAGE_PATH);
    expect(await screen.findByText('No answers yet. When guests RSVP, their answers show up here.')).toBeInTheDocument();
    const before = callsTo(ACTIVITY);
    withActivity([activityItem(0, { householdName: 'The Levis' })]);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(DASHBOARD_POLL_MS);
    });
    expect(callsTo(ACTIVITY)).toBeGreaterThan(before);
    expect(await screen.findByRole('link', { name: isolated('The Levis') })).toBeInTheDocument();
  });

  it('renders in Hebrew, right to left, with no axe violations', async () => {
    localStorage.setItem(LOCALE_STORAGE_KEY, 'he');
    withActivity([activityItem(0, { householdName: 'משפחת לוי', changes: { attending: 2, declined: 0, plusOnesAdded: 1, plusOnesRemoved: 0, mealChanges: 1 } })]);
    withDashboard(busy());
    renderApp(PAGE_PATH);
    await screen.findByRole('heading', { level: 1, name: 'לוח בקרה' });
    expect(await screen.findByText(/31 מתוך 50 הזמנות נענו/)).toBeInTheDocument();
    expect(screen.getByText(/המועד האחרון לאישור הגעה בעוד 12 ימים/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: isolated('נכשלה 2') })).toBeInTheDocument();
    const activity = await screen.findByRole('region', { name: 'פעילות אחרונה' });
    expect(within(activity).getByRole('link', { name: isolated('משפחת לוי') })).toBeInTheDocument();
    expect(within(activity).getByText('2 מגיעים')).toBeInTheDocument();
    expect(document.documentElement).toHaveAttribute('dir', 'rtl');
    expect(await axeViolations()).toEqual([]);
  });
});
