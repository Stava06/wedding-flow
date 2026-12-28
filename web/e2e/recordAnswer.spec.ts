// D-125 end to end against the built SPA: after the RSVP deadline, the couple records the answers a
// household gave by phone, from the household page; the invitation's history then says "Recorded by
// Dana Levi". Axe on the dialog in English and in Hebrew (right to left).
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import { expect, isolated, test } from './fixtures';

const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

function seed(bff: FakeBff): string {
  bff.addWedding();
  const store = bff.guests.get(WEDDING_ID);
  if (store === undefined) throw new Error('no guest store');
  return store.addHousehold('The Levi family', [{ firstName: 'Ruth', lastName: 'Levi' }, { firstName: 'Dan', lastName: 'Levi' }]);
}

async function expectNoAxeViolations(page: Page) {
  const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).analyze();
  expect(results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => n.target.join(' ')) }))).toEqual([]);
}

test('the couple records a phone answer after the deadline and the history names them', async ({ page, bff }) => {
  const household = seed(bff);
  await page.goto(`/weddings/${WEDDING_ID}/households/${household}`);

  const section = page.getByRole('region', { name: 'Invitation' });
  await section.getByRole('button', { name: 'Record answer…' }).click();
  const dialog = page.getByRole('dialog', { name: isolated('Record the answer for The Levi family') });
  await expect(dialog).toContainText('The RSVP deadline has passed');
  await expect(dialog).toContainText('No email is sent to the guests');
  await expectNoAxeViolations(page);

  await dialog.getByRole('radiogroup', { name: isolated('Is Ruth Levi coming?') }).getByRole('radio', { name: 'Attending', exact: true }).check({ force: true });
  await dialog.getByRole('radiogroup', { name: isolated('Is Dan Levi coming?') }).getByRole('radio', { name: 'Not attending' }).check({ force: true });
  await dialog.getByRole('textbox', { name: isolated('Dietary notes for Ruth Levi (optional)') }).fill('No nuts');
  await dialog.getByRole('button', { name: 'Save answer' }).click();
  await expect(dialog).toBeHidden();
  await expect(page.getByText(isolated('Answer recorded for The Levi family.')).first()).toBeVisible();

  const invitations = bff.invitations.get(WEDDING_ID);
  expect(invitations?.recorded.submissions.at(-1)?.rsvpVersion).toBe(0);
  expect(invitations?.recorded.submissions.at(-1)?.answers.map((answer) => [answer.attending, answer.dietaryNotes ?? null])).toEqual([
    [true, 'No nuts'],
    [false, null],
  ]);

  await section.getByRole('link', { name: 'RSVP history' }).click();
  const history = page.getByRole('region', { name: 'RSVP history' });
  await expect(history.getByText(isolated('Recorded by Dana Levi'))).toBeVisible();
  await expect(history.getByText(isolated('Ruth Levi: — → attending'))).toBeVisible();
});

test('the dialog is right to left and axe-clean in Hebrew', async ({ page, bff }) => {
  const household = seed(bff);
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
  await page.goto(`/weddings/${WEDDING_ID}/households/${household}`);
  await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
  await page.getByRole('button', { name: 'רישום תשובה…' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText('המועד האחרון לאישור הגעה עבר');
  await expectNoAxeViolations(page);
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(0);
});
