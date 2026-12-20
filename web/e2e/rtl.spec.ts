// The RTL layout check (ACCESSIBILITY_AND_I18N §3.5) with the `en-XB` pseudo-locale: English text,
// right-to-left direction. Runs on the dev server, the only build that offers `en-XB` (see the config).
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import { expect, test } from './fixtures';
import { WEDDING_ID } from './fakeBff';

async function useRtl(page: Page) {
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'en-XB');
  });
}

/** Nothing sticks out sideways: an RTL bug (a physical margin, a fixed left offset) usually does. */
async function expectNoHorizontalOverflow(page: Page) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(0);
}

const SCREENS = [
  { name: 'create wedding', path: '/weddings/new', heading: 'Create a wedding', sideNav: false },
  { name: 'dashboard', path: `/weddings/${WEDDING_ID}`, heading: 'Dashboard', sideNav: true },
  { name: 'settings', path: `/weddings/${WEDDING_ID}/settings`, heading: 'Settings', sideNav: true },
  { name: 'members', path: `/weddings/${WEDDING_ID}/settings/members`, heading: 'Members', sideNav: true },
  { name: 'cancel or delete', path: `/weddings/${WEDDING_ID}/settings/danger`, heading: 'Cancel or delete wedding', sideNav: true },
];

for (const screen of SCREENS) {
  test(`${screen.name} lays out right-to-left without breaking`, async ({ page, bff }) => {
    bff.addWedding();
    await useRtl(page);
    await page.goto(screen.path);
    await expect(page.getByRole('heading', { level: 1, name: screen.heading })).toBeVisible();
    await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
    await expect(page.locator('html')).toHaveAttribute('lang', 'en-XB');
    await expectNoHorizontalOverflow(page);

    if (screen.sideNav) {
      // The wedding's side navigation sits on the right (the start side in RTL), the content on its left.
      const nav = await page.getByRole('navigation', { name: 'Wedding', exact: true }).boundingBox();
      const heading = await page.getByRole('heading', { level: 1 }).boundingBox();
      expect(nav).not.toBeNull();
      expect(heading).not.toBeNull();
      if (nav !== null && heading !== null) expect(nav.x).toBeGreaterThan(heading.x);
    }

    const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
    expect(results.violations.map((v) => v.id)).toEqual([]);
  });
}

test('the create form keeps its labels before their inputs in RTL', async ({ page }) => {
  await useRtl(page);
  await page.goto('/weddings/new');
  const label = await page.getByText('Partner 1 name', { exact: false }).first().boundingBox();
  const input = await page.getByRole('textbox', { name: /^Partner 1 name/ }).boundingBox();
  expect(label).not.toBeNull();
  expect(input).not.toBeNull();
  // Label and input are start-aligned: in RTL their right edges line up.
  if (label !== null && input !== null) expect(Math.abs(label.x + label.width - (input.x + input.width))).toBeLessThan(2);
});

// The real Hebrew catalog (he): a smoke render of a few screens, right to left, with axe in a real
// browser (colour contrast included). Hebrew is a production locale, unlike en-XB.
const HEBREW_SCREENS = [
  { name: 'create wedding', path: '/weddings/new', heading: 'יצירת חתונה', guests: false },
  { name: 'members', path: `/weddings/${WEDDING_ID}/settings/members`, heading: 'חברי צוות', guests: false },
  { name: 'guest list', path: `/weddings/${WEDDING_ID}/guests`, heading: 'אורחים', guests: true },
];

for (const screen of HEBREW_SCREENS) {
  test(`${screen.name} renders in Hebrew, right to left, with no axe violations`, async ({ page, bff }) => {
    bff.addWedding();
    if (screen.guests) {
      const store = bff.guests.get(WEDDING_ID);
      const family = store?.addTag('משפחה');
      store?.addHousehold('משפחת לוי', [
        { firstName: 'רות', lastName: 'לוי', tagIds: family === undefined ? [] : [family] },
        { firstName: 'Dan', lastName: 'Levi' },
      ]);
    }
    await page.addInitScript(() => {
      localStorage.setItem('wf.locale', 'he');
    });
    await page.goto(screen.path);
    await expect(page.getByRole('heading', { level: 1, name: screen.heading })).toBeVisible();
    await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
    await expect(page.locator('html')).toHaveAttribute('lang', 'he');
    if (screen.guests) await expect(page.getByRole('table')).toContainText('לוי');
    await expectNoHorizontalOverflow(page);

    const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
    expect(results.violations.map((v) => v.id)).toEqual([]);
  });
}
