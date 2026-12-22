// The slice 7.7 dashboard against the built SPA (D-70; UX.md §6.4, API.md §B8): the figures, the
// legend links into the invitations list whose filter chips carry the same counts, recent activity
// (DSH-5) linking to the invitation's history, Refresh, the stale
// state after a failed refresh, and Hebrew right to left with the bars filling from the start side.
import AxeBuilder from '@axe-core/playwright';
import type { FakeBff } from './fakeBff';
import { problem, WEDDING_ID } from './fakeBff';
import { expect, isolated, test } from './fixtures';

const DASHBOARD = `/weddings/${WEDDING_ID}`;
const FISH = '0190a1b2-0000-7000-8000-0000000000m1';
const VEGAN = '0190a1b2-0000-7000-8000-0000000000m2';

/** Three households (one invitation each) and two meal options; the RSVP figures come from `dashboards`. */
function seed(bff: FakeBff) {
  bff.addWedding({ rsvpDeadline: '2026-12-29' });
  const store = bff.guests.get(WEDDING_ID);
  if (store === undefined) throw new Error('no guest store');
  const levi = store.addHousehold('The Levi family', [{ firstName: 'Ruth', lastName: 'Levi' }, { firstName: 'Dan', lastName: 'Levi' }]);
  store.addHousehold('The Cohens', [{ firstName: 'Avi', lastName: 'Cohen' }]);
  store.addHousehold('The Smiths', [{ firstName: 'Jo', lastName: 'Smith' }]);
  bff.meals.set(WEDDING_ID, [
    { id: FISH, name: 'Fish', sortOrder: 10, retired: true, version: 2 },
    { id: VEGAN, name: 'Vegan', sortOrder: 20, retired: false, version: 1 },
  ]);
  bff.dashboards.set(WEDDING_ID, {
    guests: { invited: 4, attending: 2, declined: 1, noAnswer: 1 },
    attendingByAgeGroup: { adult: 1, child: 1, infant: 0 },
    meals: [
      { mealOptionId: FISH, name: 'Fish', retired: true, count: 1 },
      { mealOptionId: VEGAN, name: 'Vegan', retired: false, count: 0 },
    ],
    attendingWithoutMeal: 1,
    households: { invited: 3, responded: 2 },
    responseRate: 2 / 3,
    seating: { attendingSeated: 1, attendingUnseated: 1, needsAttention: 1, seatsTaken: 1, totalCapacity: 10 },
  });
  return { levi };
}

test('shows the figures; a legend item opens the invitations list, whose chips carry the same counts', async ({ page, bff }) => {
  const { levi } = seed(bff);
  // One household's link revoked: the counts come from the invitation store.
  const invitation = bff.invitations.get(WEDDING_ID)?.of(levi);
  if (invitation !== undefined) invitation.revokedAt = '2026-12-16T10:00:00Z';

  await page.goto(DASHBOARD);
  await expect(page.getByRole('heading', { level: 1, name: 'Dashboard' })).toBeVisible();
  await expect(page.getByText('2 of 3 invitations answered')).toBeVisible();
  await expect(page.getByText(/RSVP deadline in 12 days/)).toBeVisible();
  const headline = page.locator('dl').first();
  await expect(headline).toContainText('Attending2');
  await expect(headline).toContainText('No answer1');
  await expect(headline).toContainText('Response rate67%');
  await expect(page.getByRole('region', { name: 'Headcount (attending)' })).toContainText('Children1');
  const meals = page.getByRole('region', { name: 'Meals' });
  await expect(meals.getByRole('listitem')).toHaveText([/Fish.*\(retired\)1/, 'Vegan0']);
  await expect(meals.getByRole('link', { name: '1 attending guest without a meal choice' })).toBeVisible();
  await expect(page.getByRole('region', { name: 'Seating' })).toContainText('1 seat needs attention');

  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
  expect(results.violations.map((v) => v.id)).toEqual([]);

  const legend = page.getByRole('region', { name: 'Invitations' });
  await expect(legend.getByRole('link', { name: 'Not sent 2' })).toBeVisible();
  await legend.getByRole('link', { name: 'Revoked 1' }).click();
  await expect(page).toHaveURL(/\/invitations\?state=REVOKED$/);
  await expect(page.getByRole('checkbox', { name: isolated('Revoked 1') })).toBeChecked();
  await expect(page.getByRole('checkbox', { name: isolated('Not sent 2') })).not.toBeChecked();
  await expect(page.getByRole('row', { name: isolated('The Levi family') })).toContainText('Revoked');
  expect(bff.calls('GET', `/api/v1/weddings/${WEDDING_ID}/dashboard`).length).toBeGreaterThanOrEqual(1);
});

test('recent activity lists the latest answers and links to the invitation history (DSH-5)', async ({ page, bff }) => {
  const { levi } = seed(bff);
  const invitation = bff.invitations.get(WEDDING_ID)?.of(levi);
  if (invitation === undefined) throw new Error('no invitation');
  bff.activity.set(WEDDING_ID, [
    {
      submissionId: '0190a1b2-0000-7000-8000-0000000000a1',
      invitationId: invitation.id,
      householdId: levi,
      householdName: 'The Levi family',
      personalGuestId: null,
      personName: null,
      submittedAt: '2026-12-16T10:00:00Z',
      changes: { attending: 2, declined: 0, plusOnesAdded: 1, plusOnesRemoved: 0, mealChanges: 2 },
    },
  ]);

  await page.goto(DASHBOARD);
  const activity = page.getByRole('region', { name: 'Recent activity' });
  await expect(activity.getByRole('list', { name: 'What changed' })).toHaveText(/2 attending.*1 plus-one added.*2 meal choices/);
  await expect(activity.getByRole('button', { name: 'Show more' })).toBeHidden();
  await activity.getByRole('link', { name: isolated('The Levi family') }).click();
  await expect(page).toHaveURL(new RegExp(`/invitations/${invitation.id}$`));
  await expect(page.getByRole('heading', { name: 'RSVP history' })).toBeVisible();
  expect(bff.calls('GET', `/api/v1/weddings/${WEDDING_ID}/dashboard/activity`).length).toBeGreaterThanOrEqual(1);
});

test('Refresh picks up new figures; a failed refresh keeps them and says they may be out of date', async ({ page, bff }) => {
  seed(bff);
  await page.goto(DASHBOARD);
  await expect(page.getByText('2 of 3 invitations answered')).toBeVisible();
  await expect(page.getByText(/Updated just now/)).toBeVisible();

  const current = bff.dashboards.get(WEDDING_ID);
  bff.dashboards.set(WEDDING_ID, { ...current, households: { invited: 3, responded: 3 }, responseRate: 1 });
  await page.getByRole('button', { name: 'Refresh' }).click();
  await expect(page.getByText('3 of 3 invitations answered')).toBeVisible();

  // A 4xx isn't retried (queryClient.ts), so the stale state shows at once.
  bff.dashboardFailure = problem(400, 'BAD_REQUEST');
  await page.getByRole('button', { name: 'Refresh' }).click();
  await expect(page.locator('#main').getByText("We couldn't refresh the figures. They may be out of date.")).toBeVisible();
  // Announced as a failure, not "Updated" (refetch() resolves even when it fails).
  await expect(page.locator('.sr-only[role="status"][aria-live="polite"]')).toHaveText("We couldn't refresh the figures. They may be out of date.");
  await expect(page.getByText('3 of 3 invitations answered')).toBeVisible();

  bff.dashboardFailure = undefined;
  await page.getByRole('button', { name: 'Try again' }).click();
  await expect(page.locator('#main').getByText(/They may be out of date/)).toBeHidden();
});

test('renders in Hebrew, right to left, with the bars filling from the right', async ({ page, bff }) => {
  seed(bff);
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
  await page.goto(DASHBOARD);
  await expect(page.getByRole('heading', { level: 1, name: 'לוח בקרה' })).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
  await expect(page.getByText('2 מתוך 3 הזמנות נענו')).toBeVisible();

  // The seating bar (1 of 2 seated, 50 %) starts at the inline start, the right edge in RTL.
  const track = page.getByRole('region', { name: 'הושבה' }).locator('[aria-hidden="true"]').filter({ has: page.locator('div') }).first();
  const fill = track.locator('div').first();
  const [trackBox, fillBox] = [await track.boundingBox(), await fill.boundingBox()];
  expect(trackBox).not.toBeNull();
  expect(fillBox).not.toBeNull();
  if (trackBox !== null && fillBox !== null) {
    expect(Math.abs(fillBox.x + fillBox.width - (trackBox.x + trackBox.width))).toBeLessThan(1);
    expect(fillBox.width).toBeLessThan(trackBox.width);
  }

  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
  expect(results.violations.map((v) => v.id)).toEqual([]);
});
