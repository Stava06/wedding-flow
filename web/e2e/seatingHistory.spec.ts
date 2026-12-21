// Undo, redo and resets on the seating page against the built SPA (D-110; UX.md §6.10): seat →
// undo → redo, reset by tag → undo, reset all with delete → undo, and axe with the toolbar, the
// Reset menu and a reset dialog open, in English and in Hebrew (right to left).
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import type { FakeSeating } from './fakeSeating';
import { expect, isolated, test } from './fixtures';

const SEATING = `/weddings/${WEDDING_ID}/seating?view=list`;
const API = `/api/v1/weddings/${WEDDING_ID}/seating`;
const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];
const WORK = { id: 'tag-work', name: 'Work' };

function seating(bff: FakeBff): FakeSeating {
  bff.addWedding();
  return bff.seating.get(WEDDING_ID) as FakeSeating;
}

/** Two tables; Ruth unseated; Dan and Noa (Work) seated at Table 1, Avi at Table 2. */
function seed(store: FakeSeating) {
  const one = store.addTable('Family', 8, 'ROUND', { posX: 0 });
  const two = store.addTable(null, 8, 'RECT', { posX: 400, coupleTable: true });
  const ruth = store.addGuest('Ruth', 'Levi', 'The Levis');
  const dan = store.addGuest('Dan', 'Cohen', 'The Cohens', { tags: [WORK] });
  const noa = store.addGuest('Noa', 'Cohen', 'The Cohens', { tags: [WORK] });
  const avi = store.addGuest('Avi', 'Peretz', 'The Peretz family');
  store.seat(dan, one);
  store.seat(noa, one);
  store.seat(avi, two);
  return { one, two, ruth, dan, noa, avi };
}

async function axe(page: Page) {
  // React Aria's live announcer keeps a `role="img"` node for up to 7 s after an announcement; it isn't ours.
  const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).exclude('[data-live-announcer]').analyze();
  return results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => `${n.target.join(' ')}: ${n.html} ${n.failureSummary ?? ''}`) }));
}

test('seat, undo and redo with the buttons and the keyboard', async ({ page, bff }) => {
  const store = seating(bff);
  const { one, ruth } = seed(store);
  await page.goto(SEATING);
  await expect(page.getByRole('button', { name: 'Back (nothing to undo)' })).toBeDisabled();

  await page.getByRole('button', { name: isolated('Ruth Levi') }).click();
  await page.getByRole('menu', { name: isolated('Seat Ruth Levi at…') }).getByRole('menuitem', { name: /Table 1/ }).click();
  await expect.poll(() => store.guests.get(ruth)?.tableId).toBe(one);
  const undo = page.getByRole('button', { name: isolated('Back (undo: seat Ruth Levi at Table 1 · Family)') });
  await expect(undo).toBeEnabled();

  await undo.click();
  await expect.poll(() => store.guests.get(ruth)?.tableId).toBeNull();
  expect(bff.calls('DELETE', `${API}/assignments/${ruth}`)).toHaveLength(1);
  await expect(page.getByRole('button', { name: isolated('Forward (redo: seat Ruth Levi at Table 1 · Family)') })).toBeEnabled();

  // Forward from the keyboard, then Back again with Ctrl+Z.
  await page.keyboard.press('Control+Shift+Z');
  await expect.poll(() => store.guests.get(ruth)?.tableId).toBe(one);
  await expect(undo).toBeEnabled();
  await page.keyboard.press('Control+Z');
  await expect.poll(() => store.guests.get(ruth)?.tableId).toBeNull();
});

test('reset by tag unseats only the tagged guests, and Back puts them back', async ({ page, bff }) => {
  const store = seating(bff);
  const { one, two, dan, noa, avi } = seed(store);
  await page.goto(SEATING);
  await page.getByRole('button', { name: 'Reset…' }).click();
  await page.getByRole('menuitem', { name: 'Reset by tag…' }).click();
  const dialog = page.getByRole('alertdialog', { name: 'Reset by tag' });
  await expect(dialog.getByRole('radio', { name: 'Work' })).toBeChecked();
  await expect(dialog).toContainText('2 seated guests have this tag and become unseated.');
  await dialog.getByRole('button', { name: 'Reset' }).click();
  await expect(dialog).toHaveCount(0);
  await expect.poll(() => store.guests.get(dan)?.tableId).toBeNull();
  expect(store.guests.get(noa)?.tableId).toBeNull();
  expect(store.guests.get(avi)?.tableId).toBe(two);
  expect(store.tables.size).toBe(2);
  await expect(page.getByRole('status').filter({ hasText: isolated('2 guests tagged Work unseated.') }).first()).toBeVisible();

  await page.getByRole('button', { name: isolated('Back (undo: unseat the guests tagged Work)') }).click();
  await expect.poll(() => store.guests.get(dan)?.tableId).toBe(one);
  expect(store.guests.get(noa)?.tableId).toBe(one);
  expect(bff.calls('POST', `${API}/restore`)[0]?.body).toEqual({
    tables: [],
    assignments: expect.arrayContaining([
      { guestId: dan, tableId: one },
      { guestId: noa, tableId: one },
    ]) as unknown,
  });
});

test('reset all with delete removes every table, and Back re-creates them with their guests', async ({ page, bff }) => {
  const store = seating(bff);
  const { dan, avi } = seed(store);
  store.addVenueItem('STAGE', 0, 600);
  await page.goto(SEATING);
  await page.getByRole('button', { name: 'Reset…' }).click();
  await page.getByRole('menuitem', { name: 'Reset all…' }).click();
  const dialog = page.getByRole('alertdialog', { name: 'Reset all seating' });
  await expect(dialog).toContainText('3 guests become unseated. Tables, names, numbers and map positions stay.');
  await dialog.getByText('Unseat everyone and delete all tables', { exact: true }).click();
  await expect(dialog.getByRole('radio', { name: 'Unseat everyone and delete all tables' })).toBeChecked();
  await expect(dialog).toContainText('3 guests become unseated and 2 tables are deleted.');
  await dialog.getByRole('button', { name: 'Reset' }).click();
  await expect.poll(() => store.tables.size).toBe(0);
  expect(store.venueItems.size).toBe(1);
  expect(bff.calls('POST', `${API}/reset`)[0]?.body).toEqual({ deleteTables: true });
  await expect(page.getByRole('status').filter({ hasText: '3 guests unseated, 2 tables deleted.' }).first()).toBeVisible();

  await page.getByRole('button', { name: 'Back (undo: unseat everyone and delete all tables)' }).click();
  await expect.poll(() => store.tables.size).toBe(2);
  const tables = [...store.tables.values()].sort((a, b) => a.number - b.number);
  expect(tables.map((table) => [table.number, table.customName, table.shape, table.posX, table.coupleTable])).toEqual([
    [1, 'Family', 'ROUND', 0, false],
    [2, null, 'RECT', 400, true],
  ]);
  expect(store.guests.get(dan)?.tableId).toBe(tables[0]?.id);
  expect(store.guests.get(avi)?.tableId).toBe(tables[1]?.id);
  await expect(page.getByRole('region', { name: isolated('Table 1 · Family') })).toBeVisible();
  // Forward resets again.
  await page.getByRole('button', { name: 'Forward (redo: unseat everyone and delete all tables)' }).click();
  await expect.poll(() => store.tables.size).toBe(0);
});

for (const locale of ['en', 'he'] as const) {
  test(`the history toolbar and the reset dialogs pass axe in ${locale === 'en' ? 'English' : 'Hebrew'}`, async ({ page, bff }) => {
    const store = seating(bff);
    seed(store);
    await page.addInitScript((value) => {
      localStorage.setItem('wf.locale', value);
    }, locale);
    await page.goto(SEATING);
    await expect(page.locator('html')).toHaveAttribute('dir', locale === 'he' ? 'rtl' : 'ltr');
    const toolbar = page.getByRole('toolbar', { name: locale === 'he' ? 'ביטול, חזרה ואיפוס' : 'Undo, redo and resets' });
    await expect(toolbar).toBeVisible();
    expect(await axe(page)).toEqual([]);

    // Back sits before Forward in the reading direction.
    const back = await toolbar.getByRole('button').nth(0).boundingBox();
    const forward = await toolbar.getByRole('button').nth(1).boundingBox();
    expect(back !== null && forward !== null && (locale === 'he' ? back.x > forward.x : back.x < forward.x)).toBe(true);

    await toolbar.getByRole('button', { name: locale === 'he' ? 'איפוס…' : 'Reset…' }).click();
    await expect(page.getByRole('menu')).toBeVisible();
    expect(await axe(page)).toEqual([]);
    await page.getByRole('menuitem', { name: locale === 'he' ? 'איפוס הכול…' : 'Reset all…' }).click();
    await expect(page.getByRole('alertdialog')).toBeVisible();
    expect(await axe(page)).toEqual([]);
  });
}
