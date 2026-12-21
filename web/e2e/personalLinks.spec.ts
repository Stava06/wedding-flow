// D-106 end to end against the built SPA: the couple turns on "Each adult answers separately", copies
// Dana's personal link, Dana answers on it for herself with a guest of her own (PQ-106: only
// herself), and the couple then sees "Dana Levi +1" on the guest list. Axe in English and Hebrew.
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import { expect, isolated, test } from './fixtures';

const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

/** The Levi family: Dana (may bring one guest), Alex and their child Noa. Returns the household id. */
function seed(bff: FakeBff): string {
  bff.addWedding();
  const store = bff.guests.get(WEDDING_ID);
  if (store === undefined) throw new Error('no guest store');
  const id = store.addHousehold('The Levi family', [{ firstName: 'Dana', lastName: 'Levi' }, { firstName: 'Alex', lastName: 'Levi' }, { firstName: 'Noa', lastName: 'Levi' }]);
  for (const guest of store.guests.values()) {
    if (guest.firstName === 'Dana') guest.plusOneAllowance = 1;
    if (guest.firstName === 'Noa') guest.ageGroup = 'CHILD';
  }
  return id;
}

async function expectNoAxeViolations(page: Page) {
  const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).analyze();
  expect(results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => n.target.join(' ')) }))).toEqual([]);
}

test('Dana answers on her own link with a guest, and the couple sees "Dana Levi +1"', async ({ page, bff, context }) => {
  await context.grantPermissions(['clipboard-read', 'clipboard-write']);
  const household = seed(bff);
  await page.goto(`/weddings/${WEDDING_ID}/households/${household}`);

  const section = page.getByRole('region', { name: 'Invitation' });
  const toggle = section.getByRole('switch', { name: 'Each adult answers separately' });
  await expect(toggle).not.toBeChecked();
  // The keyboard path: Space on the focused switch.
  await toggle.focus();
  await page.keyboard.press('Space');
  const adults = section.getByRole('list', { name: 'Adults with their own link' });
  await expect(adults.getByRole('listitem')).toHaveCount(2);
  await expect(section).toContainText('Answer through the household link:');
  await expect(toggle).toBeChecked();
  await expectNoAxeViolations(page);

  await adults.getByRole('button', { name: isolated('Copy link for Dana Levi') }).click();
  const dialog = page.getByRole('dialog', { name: isolated('Link for Dana Levi') });
  const field = dialog.getByRole('textbox', { name: 'Invitation link' });
  await expect(field).toHaveValue(/\/rsvp#/);
  const url = await field.inputValue();
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(url);
  await dialog.getByRole('button', { name: 'Close' }).click();

  // Dana opens her link: only she and her own guest (PQ-106), nobody else in the family.
  const token = new URL(url).hash.slice(1);
  await page.goto(`/rsvp#${token}`);
  await expect(page.getByRole('heading', { level: 2, name: isolated('For Dana Levi') })).toBeVisible();
  await expect(page.getByRole('group', { name: 'Will you attend?' })).toBeVisible();
  await expect(page.getByText('You can bring up to 1 guest.')).toBeVisible();
  await expect(page.locator('main')).not.toContainText('Alex Levi');
  await expect(page.locator('main')).not.toContainText('Noa');
  await page.getByRole('radio', { name: 'Yes' }).first().check();
  await page.getByRole('button', { name: 'Add a guest' }).click();
  await page.getByRole('textbox', { name: 'First name' }).fill('Gil');
  await page.getByRole('textbox', { name: 'Last name (optional)' }).fill('Bar');
  await page.getByRole('button', { name: 'Send answers' }).click();
  await expect(page.getByRole('heading', { name: 'Thank you, your answers are saved.' })).toBeFocused();
  expect(bff.rsvp.submissions.at(-1)?.plusOnes).toEqual([{ firstName: 'Gil', lastName: 'Bar', ageGroup: 'ADULT', attending: true }]);

  // The couple's guest list: Gil is Dana's guest.
  await page.goto(`/weddings/${WEDDING_ID}/guests`);
  const gil = page.getByRole('rowheader', { name: isolated('Bar, Gil') });
  await expect(gil).toContainText(isolated('Dana Levi +1'));
  // And on the household page, the link shows Dana answered.
  await page.goto(`/weddings/${WEDDING_ID}/households/${household}`);
  await expect(page.getByRole('row', { name: isolated('Gil Bar') })).toContainText(isolated('Dana Levi +1'));
  await expect(page.getByRole('list', { name: 'Adults with their own link' }).getByRole('listitem').first()).toContainText('Responded');
});

test('the personal links section and the invitations list in Hebrew have no axe violations', async ({ page, bff }) => {
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
  const household = seed(bff);
  await page.goto(`/weddings/${WEDDING_ID}/households/${household}`);
  // The pointer path: the switch's visible label.
  await page.getByText('כל מבוגר/ת עונה בנפרד', { exact: true }).click();
  await expect(page.getByRole('list', { name: 'מבוגרים עם קישור משלהם' }).getByRole('listitem')).toHaveCount(2);
  await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
  await expectNoAxeViolations(page);

  await page.goto(`/weddings/${WEDDING_ID}/invitations`);
  await expect(page.getByRole('row', { name: isolated('Dana Levi') })).toBeVisible();
  await expectNoAxeViolations(page);

  // Turning it off asks first.
  await page.goto(`/weddings/${WEDDING_ID}/households/${household}`);
  await page.getByText('כל מבוגר/ת עונה בנפרד', { exact: true }).click();
  const confirm = page.getByRole('alertdialog', { name: 'לכבות את הקישורים האישיים?' });
  await expect(confirm).toBeVisible();
  await expectNoAxeViolations(page);
  await confirm.getByRole('button', { name: 'כיבוי' }).click();
  await expect(page.getByRole('list', { name: 'מבוגרים עם קישור משלהם' })).toHaveCount(0);
});
