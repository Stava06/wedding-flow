// The AI seating assistant against the built SPA (UX.md §6.10a; API.md §B9a; SEAT-18…22,
// D-101…D-104, D-114): from the seating toolbar, through the three steps (add a rule, create a
// draft, review and apply it, the result); the same at 390 px; the disabled entry and the AI-off
// page; axe on every state, the rule dialog included, in English and Hebrew. The fake's "AI" is deterministic (e2e/fakeSeatingAi.ts).
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import type { FakeSeating } from './fakeSeating';
import { expect, isolated, test } from './fixtures';

const SEATING = `/weddings/${WEDDING_ID}/seating`;
const API = `/api/v1/weddings/${WEDDING_ID}/seating`;
const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

function seating(bff: FakeBff): FakeSeating {
  bff.addWedding();
  return bff.seating.get(WEDDING_ID) as FakeSeating;
}

/** The Levis (3) and the Cohens (2) attending and unseated; Avi Peretz already at Table 1; two tables of 6. */
function hall(store: FakeSeating) {
  const one = store.addTable(null, 6);
  store.addTable(null, 6);
  for (const first of ['Ruth', 'Noa', 'Dan']) store.addGuest(first, 'Levi', 'The Levi family');
  store.addGuest('Tamar', 'Cohen', 'The Cohens');
  store.addGuest('Yossi', 'Cohen', 'The Cohens');
  store.seat(store.addGuest('Avi', 'Peretz', 'The Peretz family'), one);
}

async function axe(page: Page, include?: string) {
  // React Aria's live announcer keeps a `role="img"` node for a closed dialog's title; it isn't ours.
  const builder = new AxeBuilder({ page }).withTags(WCAG_TAGS).exclude('[data-live-announcer]');
  const results = await (include === undefined ? builder : builder.include(include)).analyze();
  return results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => `${n.target.join(' ')}: ${n.html} ${n.failureSummary ?? ''}`) }));
}

async function pick(page: Page, label: RegExp, option: string) {
  const box = page.getByRole('dialog').getByRole('combobox', { name: label });
  await box.fill(option.slice(0, 4));
  await page.getByRole('option', { name: isolated(option) }).click();
}

test('open the assistant, add a rule, create a draft, review and apply it', async ({ page, bff }) => {
  const store = seating(bff);
  hall(store);
  await page.goto(SEATING);
  await page.getByRole('link', { name: /AI seating assistant/ }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'AI seating assistant' })).toBeVisible();
  await expect(page.getByText('Nothing changes until you apply the draft.')).toBeVisible();
  // The one primary action is on screen without scrolling; step 1 is closed with its summary.
  await expect(page.getByRole('button', { name: 'Create a seating draft' })).toBeInViewport();
  await expect(page.getByText('Nothing yet. You can skip this step.')).toBeVisible();
  expect(await axe(page)).toEqual([]);

  // Step 1: a keep-together rule between the Levis and Tamar Cohen.
  await page.getByRole('button', { name: 'Add or edit' }).click();
  await expect(page.getByText(/sent to our AI provider, as written/)).toBeVisible();
  await page.getByRole('button', { name: 'Add rule' }).click();
  await pick(page, /^Keep/, 'The Levi family (household)');
  await pick(page, /^And/, 'Tamar Cohen (guest)');
  await expect(page.getByRole('dialog').getByText(isolated('Keep The Levi family and Tamar Cohen together'))).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.getByRole('dialog').getByRole('button', { name: 'Add rule' }).click();
  await expect(page.getByText(isolated('Keep The Levi family and Tamar Cohen together'))).toBeVisible();
  const rule = bff.calls('POST', `${API}/rules`)[0]?.body as { kind: string; a: { type: string }; b: { type: string } };
  expect(rule).toMatchObject({ kind: 'TOGETHER', a: { type: 'HOUSEHOLD' }, b: { type: 'GUEST' } });
  expect(store.ai.rules.size).toBe(1);
  await page.getByRole('button', { name: 'Close' }).click();
  await expect(page.getByText('1 rule', { exact: true })).toBeVisible();

  // Step 2: Fill empty seats (someone is seated already) → RUNNING → READY over two polls.
  await expect(page.getByRole('radio', { name: 'Fill empty seats' })).toBeChecked();
  await page.getByRole('button', { name: 'Create a seating draft' }).click();
  await expect(page.getByText('Creating your draft…')).toBeVisible();

  // Step 3: the review, focused, with the summary first.
  const review = page.getByRole('region', { name: /Review and apply/ });
  await expect(review.getByText('Seats 6 of 6 guests')).toBeVisible({ timeout: 10_000 });
  await expect(review.getByRole('heading', { level: 2 })).toBeFocused();
  await expect(review).toContainText('Families stay together');
  await expect(review).toContainText(isolated('“Fill empty seats” · 5 newly seated · 0 moves'));
  const one = review.getByRole('region', { name: isolated('Table 1') });
  await expect(one).toContainText('+5 new');
  await expect(one.getByText(isolated('Avi Peretz'))).toBeVisible();
  expect(await axe(page)).toEqual([]);

  await review.getByRole('button', { name: 'Apply draft' }).click();
  await expect(page.getByRole('heading', { name: /Seating applied/ })).toBeFocused();
  await expect(page.getByRole('main').getByText(isolated('5 guests seated.'))).toBeVisible();
  expect([...store.guests.values()].filter((guest) => guest.tableId !== null)).toHaveLength(6);
  expect(await axe(page)).toEqual([]);
  await page.getByRole('link', { name: 'Go to the seating plan' }).click();
  await expect(page.getByText(/6 of 6 attending guests seated/)).toBeVisible();
});

test('works at 390 px: create, review and apply a draft', async ({ page, bff }) => {
  const store = seating(bff);
  hall(store);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(`${SEATING}/suggest`);
  await expect(page.getByRole('button', { name: 'Create a seating draft' })).toBeInViewport();
  await page.getByRole('button', { name: 'Create a seating draft' }).click();
  const review = page.getByRole('region', { name: /Review and apply/ });
  await expect(review.getByText('Seats 6 of 6 guests')).toBeVisible({ timeout: 10_000 });
  await expect(page.getByRole('button', { name: 'Apply draft' })).toBeInViewport();
  expect(await axe(page)).toEqual([]);
  await page.getByRole('button', { name: 'Apply draft' }).click();
  await expect(page.getByRole('heading', { name: /Seating applied/ })).toBeVisible();
});

test('the entry stays visible but disabled when the server has no AI key; the page says how to turn it on', async ({ page, bff }) => {
  const store = seating(bff);
  hall(store);
  store.ai.available = false;
  await page.goto(SEATING);
  const button = page.getByRole('button', { name: /AI seating assistant/ });
  await expect(button).toHaveAttribute('aria-disabled', 'true');
  await expect(page.getByText('AI suggestions are off on this server.')).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.goto(`${SEATING}/suggest`);
  await expect(page.getByText('AI drafts are turned off on this server.')).toBeVisible();
  await expect(page.getByText(/WF_SEATING_AI_PROVIDER/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Create a seating draft' })).toHaveCount(0);
  expect(await axe(page)).toEqual([]);
});

test('axe in Hebrew: the assistant, the rule dialog, a draft and the result', async ({ page, bff }) => {
  const store = seating(bff);
  hall(store);
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
  await page.goto(`${SEATING}/suggest`);
  await expect(page.getByRole('heading', { level: 1, name: 'עוזר הושבה חכם' })).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.getByRole('button', { name: 'הוספה או עריכה' }).click();
  await page.getByRole('button', { name: 'הוספת כלל' }).click();
  await expect(page.getByRole('dialog')).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: 'סגירה' }).click();
  await page.locator('label', { hasText: 'התחלה מחדש' }).click();
  await expect(page.getByRole('radio', { name: 'התחלה מחדש' })).toBeChecked();
  await page.getByRole('button', { name: 'יצירת טיוטת הושבה' }).click();
  const review = page.getByRole('region', { name: /בדיקה והחלה/ });
  await expect(review.locator('[data-draft]')).toBeVisible({ timeout: 10_000 });
  expect(await axe(page)).toEqual([]);
  await review.getByRole('button', { name: 'החלת הטיוטה' }).click();
  await page.getByRole('alertdialog').getByRole('button', { name: 'החלת הטיוטה' }).click();
  await expect(page.getByRole('heading', { name: /ההושבה הוחלה/ })).toBeVisible();
  expect(await axe(page)).toEqual([]);
});
