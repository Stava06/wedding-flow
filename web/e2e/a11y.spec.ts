// axe-core on every slice 7.2, 7.3, 7.4 and 7.7 route, in the light and the dark theme (D-70), in a real browser so
// colour contrast is checked too (jsdom can't compute it; src/test/weddings.a11y.test.tsx covers
// the rest without contrast).
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import { expect, isolated, test } from './fixtures';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';

const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

interface Screen {
  name: string;
  path: string;
  setup?: (bff: FakeBff) => void;
  /** Brings the screen to the state under test and waits for it, so axe checks real content. */
  ready: (page: Page, bff: FakeBff) => Promise<void>;
}

/** A wedding with two households, a tag and an import preview (slice 7.3). */
function withGuests(bff: FakeBff, overrides: Parameters<FakeBff['addWedding']>[0] = {}): void {
  bff.addWedding(overrides);
  const store = bff.guests.get(WEDDING_ID);
  const family = store?.addTag('Family');
  store?.addHousehold('The Levi family', [
    { firstName: 'Ruth', lastName: 'Levi', tagIds: family === undefined ? [] : [family] },
    { firstName: 'Dan', lastName: 'Levi' },
  ]);
  store?.addHousehold('The Cohens', [{ firstName: 'Avi', lastName: 'Cohen' }]);
}

const SCREENS: Screen[] = [
  {
    name: 'dashboard',
    path: `/weddings/${WEDDING_ID}`,
    setup: (bff) => {
      withGuests(bff);
      bff.meals.set(WEDDING_ID, [{ id: '0190a1b2-0000-7000-8000-0000000000m1', name: 'Fish', sortOrder: 10, retired: true, version: 2 }]);
      bff.dashboards.set(WEDDING_ID, {
        guests: { invited: 3, attending: 2, declined: 1, noAnswer: 0 },
        attendingByAgeGroup: { adult: 2, child: 0, infant: 0 },
        meals: [{ mealOptionId: '0190a1b2-0000-7000-8000-0000000000m1', name: 'Fish', retired: true, count: 1 }],
        attendingWithoutMeal: 1,
        invitations: { NOT_SENT: 0, SENDING: 0, SENT: 0, OPENED: 0, RESPONDED: 1, FAILED: 1, REVOKED: 0 },
        // No tables yet, so the getting-started checklist still shows (4 of 5 done).
        seating: { attendingSeated: 0, attendingUnseated: 2, needsAttention: 1, seatsTaken: 0, totalCapacity: 0, waitingForSeat: 0 },
      });
    },
    ready: async (page) => {
      await expect(page.getByRole('region', { name: 'Getting started (4 of 5)' })).toBeVisible();
      await expect(page.getByRole('link', { name: '1 attending guest without a meal choice' })).toBeVisible();
    },
  },
  {
    name: 'dashboard (empty, viewer)',
    path: `/weddings/${WEDDING_ID}`,
    setup: (bff) => {
      bff.addWedding({ myRole: 'VIEWER' });
    },
    ready: (page) => expect(page.getByText('No guests yet.')).toBeVisible(),
  },
  {
    name: 'guest list',
    path: `/weddings/${WEDDING_ID}/guests`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      await expect(page.getByRole('row', { name: isolated('Levi, Ruth') })).toBeVisible();
      await page.getByRole('button', { name: 'Filters' }).click();
      await page.getByRole('checkbox', { name: isolated('Select Levi, Ruth') }).check();
      await expect(page.getByRole('region', { name: 'Bulk actions' })).toBeVisible();
    },
  },
  {
    name: 'guest list (viewer, archived)',
    path: `/weddings/${WEDDING_ID}/guests`,
    setup: (bff) => {
      withGuests(bff, { myRole: 'VIEWER', status: 'ARCHIVED', archivedAt: '2027-07-21T00:00:00Z' });
    },
    ready: (page) => expect(page.getByRole('row', { name: isolated('Levi, Ruth') })).toBeVisible(),
  },
  {
    name: 'guest list: move dialog',
    path: `/weddings/${WEDDING_ID}/guests`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      await page.getByRole('checkbox', { name: isolated('Select Cohen, Avi') }).check();
      await page.getByRole('button', { name: 'Move to household…' }).click();
      await expect(page.getByRole('radio', { name: 'The Levi family' })).toBeAttached();
    },
  },
  {
    name: 'new household',
    path: `/weddings/${WEDDING_ID}/households/new`,
    setup: (bff) => bff.addWedding(),
    ready: async (page) => {
      await page.getByRole('button', { name: 'Create household' }).click();
      await expect(page.getByRole('heading', { name: /problems? to fix/ })).toBeVisible();
    },
  },
  {
    name: 'new solo guest (D-112)',
    path: `/weddings/${WEDDING_ID}/guests/new`,
    setup: (bff) => bff.addWedding(),
    ready: async (page) => {
      await page.getByRole('button', { name: 'Add guest' }).click();
      await expect(page.getByRole('heading', { name: /problems? to fix/ })).toBeVisible();
    },
  },
  {
    name: 'household editor with the guest panel',
    path: `/weddings/${WEDDING_ID}/guests`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      await page.getByRole('row', { name: isolated('Levi, Ruth') }).getByRole('link', { name: 'The Levi family' }).click();
      await expect(page.getByRole('heading', { level: 1, name: 'The Levi family' })).toBeVisible();
      await page.getByRole('button', { name: isolated('Edit Ruth Levi') }).click();
      await expect(page.getByRole('dialog')).toBeVisible();
    },
  },
  {
    name: 'invitations with a selection',
    path: `/weddings/${WEDDING_ID}/invitations`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      await expect(page.getByRole('row', { name: isolated('The Levi family') })).toContainText('Not sent');
      await page.getByRole('checkbox', { name: isolated('Select The Cohens') }).check();
      await expect(page.getByRole('region', { name: 'Bulk actions' })).toBeVisible();
    },
  },
  {
    name: 'invitations: send dialog',
    path: `/weddings/${WEDDING_ID}/invitations`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      await page.getByRole('checkbox', { name: 'Select all 2 on this page' }).check();
      await page.getByRole('button', { name: 'Send email…' }).click();
      await expect(page.getByRole('dialog', { name: 'Send invitation emails' })).toContainText('2 have no email');
    },
  },
  {
    name: 'invitations (viewer, completed)',
    path: `/weddings/${WEDDING_ID}/invitations`,
    setup: (bff) => {
      withGuests(bff, { myRole: 'VIEWER', status: 'COMPLETED', completedAt: '2026-12-16T00:00:00Z' });
    },
    ready: (page) => expect(page.getByRole('row', { name: isolated('The Levi family') })).toContainText('Not sent'),
  },
  {
    name: 'settings: tags',
    path: `/weddings/${WEDDING_ID}/settings`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      await page.getByRole('tab', { name: 'Tags' }).click();
      await expect(page.getByText('1 guest')).toBeVisible();
    },
  },
  {
    name: 'settings: relations (D-116)',
    path: `/weddings/${WEDDING_ID}/settings`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      await page.getByRole('tab', { name: 'Relations' }).click();
      await expect(page.getByRole('textbox', { name: 'New relation' })).toBeVisible();
    },
  },
  {
    name: 'guests: set relation dialog (D-116)',
    path: `/weddings/${WEDDING_ID}/guests`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      await page.getByRole('checkbox', { name: isolated('Select Levi, Ruth') }).check();
      await page.getByRole('button', { name: 'Set relation' }).click();
      await expect(page.getByRole('dialog', { name: 'Set the relation of 1 guest' })).toBeVisible();
    },
  },
  {
    name: 'import: upload',
    path: `/weddings/${WEDDING_ID}/import`,
    setup: (bff) => bff.addWedding(),
    ready: (page) => expect(page.getByRole('heading', { name: 'Columns' })).toBeVisible(),
  },
  {
    name: 'import: preview',
    path: `/weddings/${WEDDING_ID}/import`,
    setup: (bff) => {
      withGuests(bff);
    },
    ready: async (page) => {
      const csv = 'household,first_name,last_name,phone\nThe Levis,Ruth,Levi,\nThe Levis,,Levi,123\n';
      await page.getByLabel('CSV file').setInputFiles({ name: 'guests.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) });
      await page.getByRole('button', { name: 'Upload and check' }).click();
      await expect(page.getByRole('checkbox', { name: 'Row 2 excluded' })).toBeVisible();
    },
  },
  {
    name: 'wedding list (empty)',
    path: '/weddings',
    ready: (page) => expect(page.getByText("You don't have a wedding yet")).toBeVisible(),
  },
  {
    name: 'wedding list',
    path: '/weddings',
    setup: (bff) => bff.addWedding(),
    ready: (page) => expect(page.getByRole('link', { name: /Dana & Noa/ }).first()).toBeVisible(),
  },
  {
    name: 'create wedding',
    path: '/weddings/new',
    ready: (page) => expect(page.getByRole('heading', { level: 2, name: 'The basics' })).toBeVisible(),
  },
  {
    name: 'settings: details',
    path: `/weddings/${WEDDING_ID}/settings`,
    setup: (bff) => bff.addWedding(),
    ready: (page) => expect(page.getByRole('textbox', { name: /^Venue name/ })).toHaveValue('Quinta do Mar'),
  },
  {
    name: 'settings: meal options',
    path: `/weddings/${WEDDING_ID}/settings`,
    setup: (bff) => {
      bff.addWedding();
      bff.meals.set(WEDDING_ID, [
        { id: '0190a1b2-0000-7000-8000-0000000000m1', name: 'Fish', sortOrder: 10, retired: false, version: 1 },
        { id: '0190a1b2-0000-7000-8000-0000000000m2', name: 'Vegan', sortOrder: 20, retired: false, version: 1 },
        { id: '0190a1b2-0000-7000-8000-0000000000m3', name: 'Beef', sortOrder: 30, retired: true, version: 2 },
      ]);
    },
    ready: async (page) => {
      await page.getByRole('tab', { name: 'Meal options' }).click();
      await expect(page.getByText('Vegan')).toBeVisible();
    },
  },
  {
    name: 'settings: details (viewer, cancelled)',
    path: `/weddings/${WEDDING_ID}/settings`,
    setup: (bff) => bff.addWedding({ myRole: 'VIEWER', status: 'CANCELLED', cancelledAt: '2026-12-10T10:00:00Z' }),
    ready: (page) => expect(page.getByText('Quinta do Mar')).toBeVisible(),
  },
  {
    name: 'members (owner, with a pending invite)',
    path: `/weddings/${WEDDING_ID}/settings/members`,
    setup: (bff) => {
      bff.addWedding();
      bff.invites.set(WEDDING_ID, [
        {
          id: '0190a1b2-0000-7000-8000-0000000000i1',
          email: 'jo@example.test',
          role: 'EDITOR',
          status: 'PENDING',
          expiresAt: '2026-12-23T10:00:00Z',
          createdAt: '2026-12-16T10:00:00Z',
          invitedByUserId: '0190a1b2-0000-7000-8000-0000000000aa',
        },
      ]);
    },
    ready: (page) => expect(page.getByText('jo@example.test')).toBeVisible(),
  },
  {
    name: 'members (editor)',
    path: `/weddings/${WEDDING_ID}/settings/members`,
    setup: (bff) => bff.addWedding({ myRole: 'EDITOR' }),
    ready: (page) => expect(page.getByRole('button', { name: 'Leave…' })).toBeVisible(),
  },
  {
    name: 'cancel or delete',
    path: `/weddings/${WEDDING_ID}/settings/danger`,
    setup: (bff) => bff.addWedding(),
    ready: (page) => expect(page.getByRole('button', { name: 'Delete wedding' })).toBeVisible(),
  },
  {
    name: 'create wedding, step 2',
    path: '/weddings/new',
    ready: async (page) => {
      await page.getByRole('textbox', { name: /^Partner 1 name/ }).fill('Dana');
      await page.getByLabel(/^Wedding date/).fill('2027-06-20');
      await page.getByRole('button', { name: 'Next' }).click();
      await expect(page.getByRole('heading', { level: 2, name: 'Details for guests' })).toBeVisible();
    },
  },
  {
    name: 'settings: 409 conflict',
    path: `/weddings/${WEDDING_ID}/settings`,
    setup: (bff) => bff.addWedding(),
    ready: async (page, bff) => {
      const venue = page.getByRole('textbox', { name: /^Venue name/ });
      await expect(venue).toHaveValue('Quinta do Mar');
      await venue.fill('Casa Azul');
      bff.editAsPartner(WEDDING_ID, { venueName: 'Quinta Velha' }); // a co-owner saves meanwhile
      await page.getByRole('button', { name: 'Save changes' }).click();
      await expect(page.getByRole('button', { name: 'Keep mine' })).toBeVisible();
    },
  },
  {
    name: 'members: open confirmation dialog',
    path: `/weddings/${WEDDING_ID}/settings/members`,
    setup: (bff) => bff.addWedding(),
    ready: async (page) => {
      await page.getByRole('button', { name: /Remove .*Alex Cohen/ }).click();
      await expect(page.getByRole('alertdialog')).toBeVisible();
    },
  },
  {
    name: 'archived wedding banner',
    path: `/weddings/${WEDDING_ID}/settings`,
    setup: (bff) => bff.addWedding({ status: 'ARCHIVED', archivedAt: '2027-07-21T00:00:00Z', myRole: 'EDITOR' }),
    ready: (page) => expect(page.getByText(/This wedding was archived on .* and is read-only\./).first()).toBeVisible(),
  },
  {
    name: 'ownerless read-only wedding',
    path: `/weddings/${WEDDING_ID}/settings/members`,
    // Both remaining members are editors: the last owner has left (D-47).
    setup: (bff) => bff.addWedding({ status: 'CANCELLED', cancelledAt: '2026-12-10T10:00:00Z', myRole: 'EDITOR' }),
    ready: (page) => expect(page.getByText(/This wedding has no owner\./).first()).toBeVisible(),
  },
  {
    name: 'invite (signed out)',
    path: '/invite#AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
    setup: (bff) => {
      bff.signedIn = false;
    },
    ready: (page) => expect(page.getByRole('button', { name: 'Sign in' })).toBeVisible(),
  },
  {
    name: 'invite (not valid)',
    path: '/invite#AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
    ready: (page) => expect(page.getByText(/This invite can't be used with this account/)).toBeVisible(),
  },
];

for (const theme of ['light', 'dark'] as const) {
  test.describe(`axe, ${theme} theme`, () => {
    for (const screen of SCREENS) {
      test(screen.name, async ({ page, bff }) => {
        screen.setup?.(bff);
        await page.addInitScript((value) => {
          localStorage.setItem('wf.theme', value);
        }, theme);
        await page.goto(screen.path);
        await screen.ready(page, bff);
        await expect(page.locator('html')).toHaveAttribute('data-theme', theme);

        const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).analyze();
        const violations = results.violations.map((v) => ({
          id: v.id,
          impact: v.impact,
          nodes: v.nodes.map((n) => `${n.target.join(' ')}: ${n.failureSummary ?? ''}`),
        }));
        expect(violations).toEqual([]);
      });
    }
  });
}
