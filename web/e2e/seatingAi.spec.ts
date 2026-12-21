// The AI seating assistant against the built SPA (UX.md §6.10a; API.md §B9a; SEAT-18…22,
// D-101…D-104): from the seating toolbar, add a rule, ask for a draft, review it and apply it; the
// disabled entry when the server has no API key; axe on the page, the rule dialog and the draft in
// English and Hebrew. The fake's "AI" is deterministic (e2e/fakeSeatingAi.ts).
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

test('open the assistant, add a rule, generate, review and apply the draft', async ({ page, bff }) => {
  const store = seating(bff);
  hall(store);
  await page.goto(SEATING);
  await page.getByRole('link', { name: /AI seating assistant/ }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'AI seating assistant' })).toBeVisible();
  await expect(page.getByText(/sent to our AI provider, as written/)).toBeVisible();

  // A keep-together rule between the Levis and Tamar Cohen.
  await page.getByRole('button', { name: 'Add rule' }).click();
  await pick(page, /^First guest or group/, 'The Levi family (household)');
  await pick(page, /^Second guest or group/, 'Tamar Cohen (guest)');
  expect(await axe(page)).toEqual([]);
  await page.getByRole('dialog').getByRole('button', { name: 'Add rule' }).click();
  await expect(page.getByText(isolated('Keep The Levi family (household) and Tamar Cohen (guest) together'))).toBeVisible();
  const rule = bff.calls('POST', `${API}/rules`)[0]?.body as { kind: string; a: { type: string }; b: { type: string } };
  expect(rule).toMatchObject({ kind: 'TOGETHER', a: { type: 'HOUSEHOLD' }, b: { type: 'GUEST' } });
  expect(store.ai.rules.size).toBe(1);

  // Fill empty seats → RUNNING → READY over two polls.
  await expect(page.getByRole('radio', { name: 'Fill empty seats' })).toBeChecked();
  await page.getByRole('button', { name: 'Suggest seating' }).click();
  await expect(page.getByText('Planning your seating…')).toBeVisible();
  const draft = page.getByRole('region', { name: 'Draft: Fill empty seats' });
  await expect(draft).toBeVisible({ timeout: 10_000 });
  await expect(draft).toContainText('Families stay together');
  await expect(draft).toContainText(/Seats 5 guests \(5 new, 0 moved\)/);
  const one = draft.getByRole('region', { name: isolated('Table 1') });
  await expect(one).toContainText('+5 new');
  await expect(one.getByText(isolated('Avi Peretz'))).toBeVisible();
  expect(await axe(page)).toEqual([]);

  await draft.getByRole('button', { name: 'Apply' }).click();
  await expect(page.getByRole('main').getByText(isolated('5 guests seated.'))).toBeVisible();
  expect([...store.guests.values()].filter((guest) => guest.tableId !== null)).toHaveLength(6);
  await page.getByRole('link', { name: 'Open the seating plan' }).click();
  await expect(page.getByText(/6 of 6 attending guests seated/)).toBeVisible();
});

test('the entry stays visible but disabled when the server has no AI key', async ({ page, bff }) => {
  const store = seating(bff);
  hall(store);
  store.ai.available = false;
  await page.goto(SEATING);
  const button = page.getByRole('button', { name: /AI seating assistant/ });
  await expect(button).toHaveAttribute('aria-disabled', 'true');
  await expect(page.getByText('AI suggestions are off on this server.')).toBeVisible();
  // Only the entry: the unseated panel's own findings are outside this PR.
  expect(await axe(page, '[data-ai-entry]')).toEqual([]);
});

test('axe in Hebrew: the assistant, the rule dialog and a draft', async ({ page, bff }) => {
  const store = seating(bff);
  hall(store);
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
  await page.goto(`${SEATING}/suggest`);
  await expect(page.getByRole('heading', { level: 1, name: 'עוזר הושבה חכם' })).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.getByRole('button', { name: 'הוספת כלל' }).click();
  await expect(page.getByRole('dialog')).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.keyboard.press('Escape');
  await page.locator('label', { hasText: 'התחלה מחדש' }).click();
  await expect(page.getByRole('radio', { name: 'התחלה מחדש' })).toBeChecked();
  await page.getByRole('button', { name: 'הצעת הושבה' }).click();
  await expect(page.getByRole('region', { name: 'טיוטה: התחלה מחדש' })).toBeVisible({ timeout: 10_000 });
  expect(await axe(page)).toEqual([]);
});
