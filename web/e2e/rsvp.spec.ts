// The public RSVP page in the production build (`vite preview` with the production CSP), at phone
// width (UX.md §6.15: mobile-first). The guest isn't signed in; the token is in the fragment (D-22).
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import { expect, test } from './fixtures';
import type { FakeBff } from './fakeBff';
import { RSVP_TOKEN, rsvpPageFixture } from './fakeRsvp';

const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

test.use({ viewport: { width: 360, height: 740 }, hasTouch: true });

function asGuest(bff: FakeBff, locale: 'en' | 'he' = 'en') {
  bff.signedIn = false;
  bff.rsvp.pages.set(RSVP_TOKEN, rsvpPageFixture({ wedding: { ...rsvpPageFixture().wedding, locale } }));
}

async function expectNoAxeViolations(page: Page) {
  const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).analyze();
  expect(results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => n.target.join(' ')) }))).toEqual([]);
}

async function expectNoHorizontalOverflow(page: Page) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(0);
}

test('a guest answers on a phone; the token leaves the URL and goes only in the Authorization header', async ({ page, bff }) => {
  asGuest(bff);
  await page.goto(`/rsvp#${RSVP_TOKEN}`);
  await expect(page.getByRole('heading', { level: 1, name: 'Dana & Alex' })).toBeVisible();
  expect(page.url()).not.toContain(RSVP_TOKEN);
  expect(new URL(page.url()).hash).toBe('');
  await expect(page).toHaveTitle('Dana & Alex');
  await expect(page.getByText('Please answer by Friday, April 30, 2027.')).toBeVisible();
  await expectNoHorizontalOverflow(page);

  await page.getByRole('radio', { name: 'Yes' }).first().check();
  await page.getByRole('radio', { name: 'Fish' }).check();
  await page.getByRole('radio', { name: 'No' }).nth(1).check();
  await page.getByRole('button', { name: 'Add a guest' }).click();
  await expect(page.getByRole('textbox', { name: 'First name' })).toBeFocused();
  await page.getByRole('textbox', { name: 'First name' }).fill('Sam');
  await page.getByRole('button', { name: 'Send answers' }).click();

  await expect(page.getByRole('heading', { name: 'Thank you, your answers are saved.' })).toBeFocused();
  await expect(page.getByText("We'll email you a summary.")).toBeVisible();
  expect(bff.rsvp.submissions).toHaveLength(1);
  expect(bff.rsvp.submissions[0]?.plusOnes).toEqual([{ firstName: 'Sam', ageGroup: 'ADULT', attending: true }]);
  expect(bff.rsvp.authorizations.every((value) => value === `Invitation ${RSVP_TOKEN}`)).toBe(true);
  expect(bff.requests.every((request) => !request.path.includes(RSVP_TOKEN))).toBe(true);
  const stored = await page.evaluate(() =>
    [localStorage, sessionStorage].flatMap((storage) => Object.keys(storage).map((key) => `${key}=${storage.getItem(key) ?? ''}`)).join('\n'),
  );
  expect(stored).not.toContain(RSVP_TOKEN);
});

test('stale-rsvp: the latest answers load, with my unsaved choice beside them', async ({ page, bff }) => {
  asGuest(bff);
  await page.goto(`/rsvp#${RSVP_TOKEN}`);
  await page.getByRole('radio', { name: 'Yes' }).first().check();
  await page.getByRole('radio', { name: 'No' }).nth(1).check();
  bff.rsvp.saveAsOther(RSVP_TOKEN, (current) => ({
    ...current,
    members: current.members.map((member) => ({ ...member, answer: { attending: false, mealOptionId: null, dietaryNotes: null } })),
  }));
  await page.getByRole('button', { name: 'Send answers' }).click();
  await expect(page.getByText('Someone else in your household just saved answers. Please check and send again.')).toBeVisible();
  await expect(page.getByText('Your unsaved choice: Attending')).toBeVisible();
  await page.getByRole('button', { name: 'Use my choice' }).click();
  await page.getByRole('button', { name: 'Send answers' }).click();
  await expect(page.getByRole('heading', { name: 'Thank you, your answers are saved.' })).toBeVisible();
});

test('an unknown link gets the generic invalid-link page', async ({ page, bff }) => {
  asGuest(bff);
  await page.goto('/rsvp#E2eUnknownToken0123456789abcdefghijklmnopq');
  await expect(page.getByRole('heading', { name: "This link isn't valid" })).toBeVisible();
  await expectNoAxeViolations(page);
});

test("Hebrew wedding: the page is in Hebrew, right-to-left, and the guest's toggle switches language", async ({ page, bff }) => {
  asGuest(bff, 'he');
  await page.goto(`/rsvp#${RSVP_TOKEN}`);
  await expect(page.getByRole('button', { name: 'שליחת התשובות' })).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
  await expect(page.locator('html')).toHaveAttribute('lang', 'he');
  await expectNoHorizontalOverflow(page);
  await page.getByRole('button', { name: 'English' }).click();
  await expect(page.getByRole('button', { name: 'Send answers' })).toBeVisible();
  await expect(page.locator('html')).toHaveAttribute('dir', 'ltr');
});

for (const locale of ['en', 'he'] as const) {
  for (const theme of ['light', 'dark'] as const) {
    test(`axe: the RSVP form and the confirmation, ${locale}, ${theme} theme`, async ({ page, bff }) => {
      asGuest(bff, locale);
      await page.addInitScript((value) => {
        localStorage.setItem('wf.theme', value);
      }, theme);
      await page.goto(`/rsvp#${RSVP_TOKEN}`);
      await expect(page.getByRole('heading', { level: 1, name: 'Dana & Alex' })).toBeVisible();
      const text = locale === 'en' ? { add: 'Add a guest', first: 'First name', yes: 'Yes', no: 'No' } : { add: 'הוספת אורח', first: 'שם פרטי', yes: 'כן', no: 'לא' };
      await page.getByRole('radio', { name: text.yes }).first().check(); // shows the meal and notes fields
      await page.getByRole('button', { name: text.add }).click();
      await page.getByRole('textbox', { name: text.first }).fill('Sam');
      await expectNoAxeViolations(page);
      for (const radio of await page.getByRole('radio', { name: text.no }).all()) await radio.check();
      await page.locator('button[type=submit]').click();
      await expect(page.locator('#rsvp-confirmation')).toBeFocused();
      await expectNoAxeViolations(page);
    });
  }
}
