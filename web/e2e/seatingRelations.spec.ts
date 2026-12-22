// D-121: relation colours on the seating page against the built SPA: the legend's two levels
// (relations, the couple's own types and "Not set"; then a highlighted relation's sides),
// highlighting a relation and narrowing it to a side by pointer and keyboard, the rings on the tables
// in every view, "Clear", the URL (old side-key links too), the phone layout, and axe with both
// levels on in English and Hebrew, light and dark.
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import type { FakeSeating } from './fakeSeating';
import { expect, isolated, test } from './fixtures';

const SEATING = `/weddings/${WEDDING_ID}/seating`;
const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];
const ARMY = { id: '0190a1b2-0000-7000-8000-0000000000f1', name: 'Army friends' };

/** Two tables and guests of three relations (one of them the couple's own type) on three sides, plus one without either. */
function seed(bff: FakeBff) {
  bff.addWedding();
  const seating = bff.seating.get(WEDDING_ID) as FakeSeating;
  const garden = seating.addTable('Garden', 10, 'ROUND', { number: 2 });
  const terrace = seating.addTable('Terrace', 6, 'RECT', { number: 4 });
  const ruth = seating.addGuest('Ruth', 'Levi', 'The Levi family', { side: 'BRIDE', relation: 'FAMILY' });
  seating.addGuest('Noa', 'Levi', 'The Levi family', { side: 'BRIDE', relation: 'FAMILY' });
  const dana = seating.addGuest('Dana', 'Peretz', 'Dana Peretz', { side: 'BRIDE', relation: 'FRIENDS' });
  const eli = seating.addGuest('Eli', 'Mizrahi', 'Eli Mizrahi', { side: 'BRIDE', relation: 'FRIENDS', relationType: ARMY });
  const avi = seating.addGuest('Avi', 'Cohen', 'The Cohens', { side: 'GROOM', relation: 'FAMILY' });
  const yael = seating.addGuest('Yael', 'Bar', 'Yael Bar', { side: 'BOTH', relation: 'FRIENDS' });
  seating.addGuest('Tom', 'Shalev', 'Tom Shalev');
  // Apart on the floor map (the seed puts every table at 0, 0).
  const stored = seating.tables.get(terrace);
  if (stored !== undefined) seating.tables.set(terrace, { ...stored, posX: 300 });
  seating.seat(avi, garden);
  seating.seat(yael, garden);
  seating.seat(dana, terrace);
  seating.seat(eli, terrace);
  return { seating, ruth, garden, terrace };
}

const legend = (page: Page) => page.getByRole('toolbar', { name: /^(Relations|קשרים)$/ });
/** A chip by its accessible name ("Bride · Family 2 guests"), whatever the spacing between its parts. */
const loose = (name: string) => new RegExp(`^${name.split(/\s+/).map((word) => isolated(word).source).join('\\s*')}$`);
const legendChip = (page: Page, name: string) => legend(page).getByRole('button', { name: loose(name) });
const table = (page: Page, name: string) => page.getByRole('region', { name: isolated(name) });

test('highlights a relation on every side, narrows it to a side by pointer and keyboard, rings its tables, and clears', async ({ page, bff }) => {
  seed(bff);
  await page.goto(SEATING);
  await expect(legend(page).getByRole('button')).toHaveText([loose('Family 3 guests'), loose('Friends 2 guests'), loose('Army friends 1 guest'), loose('Not set 1 guest')]);

  // "Just the friends": every side at once.
  await legendChip(page, 'Friends 2 guests').click();
  await expect(page).toHaveURL(/highlight=FRIENDS$/);
  await expect(page.getByRole('status').filter({ hasText: 'Highlighting' })).toHaveText('Highlighting Friends: 2 guests. Its sides follow it in the legend.');
  await expect(page.locator('[data-relation-state="hit"]')).toHaveCount(2);
  await expect(table(page, 'Garden')).toHaveAttribute('data-relation-table', 'hit');
  await expect(table(page, 'Terrace')).toHaveAttribute('data-relation-table', 'hit');
  // Its sides follow it.
  const sides = legend(page).getByRole('group', { name: 'Friends by side' });
  await expect(sides.getByRole('button')).toHaveText([loose('Bride 1 guest, Friends'), loose('Both sides 1 guest, Friends')]);

  // The keyboard: the arrow keys move along the chips and into the sides, Space narrows to a side.
  await legendChip(page, 'Friends 2 guests').focus();
  await page.keyboard.press('ArrowRight');
  await expect(legendChip(page, 'Bride 1 guest, Friends')).toBeFocused();
  await page.keyboard.press('Space');
  await expect(page).toHaveURL(/highlight=BRIDE\.FRIENDS$/);
  await expect(legendChip(page, 'Bride 1 guest, Friends')).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByRole('status').filter({ hasText: 'Highlighting' })).toHaveText(isolated('Highlighting Bride · Friends: 1 guest.'));
  await expect(table(page, 'Terrace')).toContainText('1 highlighted');
  await expect(table(page, 'Garden')).toHaveAttribute('data-relation-table', 'dim');

  // A second relation alongside.
  await legendChip(page, 'Family 3 guests').click();
  await expect(table(page, 'Garden')).toHaveAttribute('data-relation-table', 'hit');
  await expect(table(page, 'Garden')).toContainText('1 highlighted');

  // The list and the floor map keep the highlight (it lives in the URL).
  await page.getByRole('radio', { name: 'Map' }).click();
  const map = page.getByRole('region', { name: 'Floor map' });
  await expect(map.getByRole('button', { name: /Garden.*1 highlighted guest/ })).toHaveAttribute('data-relation-table', 'hit');
  await expect(map.getByRole('button', { name: /Terrace/ })).toHaveAttribute('title', isolated('Bride · Friends, Bride · Army friends'));

  // The relation chip again turns it off, sides and all.
  await legendChip(page, 'Friends 2 guests').click();
  await expect(sides).toHaveCount(0);
  await page.getByRole('button', { name: 'Clear the highlight' }).click();
  await expect(page).not.toHaveURL(/highlight=/);
  await expect(page.locator('[data-relation-table]')).toHaveCount(0);
});

test('on a phone the legend scrolls sideways and the page does not', async ({ page, bff }) => {
  seed(bff);
  await page.setViewportSize({ width: 390, height: 844 });
  // An old D-121 link (a side key) opens narrowed to that side.
  await page.goto(`${SEATING}?highlight=BRIDE.FRIENDS`);
  await expect(legendChip(page, 'Friends 2 guests')).toHaveAttribute('aria-pressed', 'true');
  await expect(legendChip(page, 'Bride 1 guest, Friends')).toHaveAttribute('aria-pressed', 'true');
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(0);
  const scrolls = await legend(page).evaluate((node) => node.scrollWidth > node.clientWidth && getComputedStyle(node).overflowX === 'auto');
  expect(scrolls).toBe(true);
});

for (const locale of ['en', 'he'] as const) {
  for (const theme of ['light', 'dark'] as const) {
    test(`axe with both legend levels on, ${locale}, ${theme} theme`, async ({ page, bff }) => {
      seed(bff);
      await page.addInitScript(
        ([lang, value]) => {
          localStorage.setItem('wf.locale', lang);
          localStorage.setItem('wf.theme', value);
        },
        [locale, theme] as const,
      );
      // Family narrowed to two sides, Friends on every side.
      await page.goto(`${SEATING}?highlight=BRIDE.FAMILY,GROOM.FAMILY,FRIENDS`);
      await expect(page.locator('html')).toHaveAttribute('dir', locale === 'he' ? 'rtl' : 'ltr');
      await expect(page.locator('[data-relation-state="hit"]')).toHaveCount(5);
      await expect(legend(page).locator('[data-relation-sides]')).toHaveCount(2);
      await expect(page.locator('[data-relation-state="dim"]').first()).toBeVisible();
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
      expect(overflow).toBeLessThanOrEqual(0);
      for (const view of ['canvas', 'map'] as const) {
        if (view === 'map') await page.getByRole('radio', { name: locale === 'he' ? 'מפת אולם' : 'Map' }).click();
        const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).analyze();
        const violations = results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => `${n.target.join(' ')}: ${n.failureSummary ?? ''}`) }));
        expect(violations, view).toEqual([]);
      }
    });
  }
}
