// The AI seating assistant against the built SPA (UX.md §6.10a; API.md §B9a; SEAT-18…22,
// D-101…D-104, D-114): from the seating toolbar, through the three steps (add a rule, create a
// draft, review and apply it, the result); the same at 390 px; the disabled entry and the AI-off
// page; a draft that adds, removes and enlarges tables (D-115), applied and undone; a "Fix warnings"
// draft (SEAT-23) for a table over capacity and a declined guest, applied and undone; axe on every
// state, the rule dialog included, in English and Hebrew. The fake's "AI" is deterministic (e2e/fakeSeatingAi.ts).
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

/** Picks an option in one blank of the rule or table-choice dialog: search, then the option. */
async function pick(page: Page, label: string, option: string) {
  const blank = page.getByRole('dialog').getByRole('group', { name: label, exact: true });
  await blank.getByRole('searchbox').fill(option.slice(0, 4));
  await blank.getByRole('option', { name: isolated(option) }).click();
  await expect(page.getByRole('dialog').getByRole('button', { name: isolated(`Change ${option}`) })).toBeFocused();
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
  await expect(page.getByRole('dialog').getByRole('radio', { name: 'Keep together' })).toBeChecked();
  await pick(page, 'Who', 'The Levi family');
  await pick(page, 'With whom', 'Tamar Cohen');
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

/**
 * A hall the fake's START_OVER draft changes (D-115): the Golds (4) fill Table 1, the Silvers (5)
 * Table 2 (6 seats), the Browns (3) need 2 more seats there (6 → 8), the Whites (4) get a new
 * Table 4, and Table 3 (1 seat) is left empty, so it is removed.
 */
function changingHall(store: FakeSeating) {
  store.addTable(null, 4, 'ROUND', { posX: 0 });
  store.addTable(null, 6, 'ROUND', { posX: 200 });
  store.addTable(null, 1, 'ROUND', { posX: 400 });
  const family = (last: string, count: number) => {
    for (let index = 0; index < count; index += 1) store.addGuest(`${last[0] ?? 'X'}${String(index + 1)}`, last, `The ${last}s`);
  };
  family('Gold', 4);
  family('Silver', 5);
  family('Brown', 3);
  family('White', 4);
  store.ai.tableChanges = true;
}

test('a draft that adds, removes and enlarges tables: review, confirm, apply, then undo the apply', async ({ page, bff }) => {
  const store = seating(bff);
  changingHall(store);
  const tablesNow = () => [...store.tables.values()].map((table) => ({ number: table.number, capacity: table.capacity })).sort((a, b) => a.number - b.number);
  const before = tablesNow();
  await page.goto(`${SEATING}/suggest`);
  await expect(page.getByRole('radio', { name: 'Start over' })).toBeChecked();
  await page.getByRole('button', { name: 'Create a seating draft' }).click();
  const review = page.getByRole('region', { name: /Review and apply/ });
  await expect(review.getByText('Seats 16 of 16 guests')).toBeVisible({ timeout: 10_000 });
  await expect(review).toContainText(isolated('“Start over” · 16 newly seated · 0 moves · adds 1 table · removes 1 table · enlarges 1 table'));
  await expect(review.getByRole('region', { name: isolated('Table 4 · The Whites, new table') })).toContainText(isolated('W1 White'));
  const two = review.getByRole('region', { name: isolated('Table 2') });
  await expect(two).toContainText(isolated('6 → 8 seats'));
  await expect(two).toContainText('More seats so a family can sit together');
  await expect(review.getByLabel(isolated('Table 3, will be removed'))).toContainText('Will be removed');
  await review.getByRole('button', { name: 'Show on the floor map' }).click();
  const map = review.getByRole('region', { name: 'Floor map of the draft' });
  await expect(map.locator('[data-mark="new"]')).toHaveCount(1);
  await expect(map.locator('[data-mark="removed"]')).toHaveCount(1);
  await expect(map.locator('[data-mark="enlarged"]')).toHaveCount(1);
  expect(await axe(page)).toEqual([]);

  await review.getByRole('button', { name: 'Apply draft' }).click();
  const confirm = page.getByRole('alertdialog');
  await expect(confirm).toContainText(isolated('Adds 1 table: Table 4.'));
  await expect(confirm).toContainText(isolated('Removes 1 empty table: Table 3.'));
  await expect(confirm).toContainText(isolated('Gives more seats to Table 2 (6 → 8).'));
  expect(await axe(page)).toEqual([]);
  await confirm.getByRole('button', { name: 'Apply draft' }).click();
  await expect(page.getByRole('main').getByText(isolated('16 guests seated. 1 table added. 1 table removed. 1 table enlarged.'))).toBeVisible();
  expect(tablesNow()).toEqual([{ number: 1, capacity: 4 }, { number: 2, capacity: 8 }, { number: 4, capacity: 10 }]);
  expect(await axe(page)).toEqual([]);

  await page.getByRole('button', { name: 'Undo this apply' }).click();
  await expect(page.getByRole('main').getByText('The apply was undone. The seating and the tables are back as they were.', { exact: true })).toBeVisible();
  expect(tablesNow()).toEqual(before);
  expect([...store.guests.values()].filter((guest) => guest.tableId !== null)).toHaveLength(0);
  expect(await axe(page)).toEqual([]);
  await page.getByRole('link', { name: 'Go to the seating plan' }).click();
  await expect(page.getByText(/0 of 16 attending guests seated/)).toBeVisible();
  // The apply and its undo are steps of the seating page's history: Forward redoes it.
  await expect(page.getByRole('button', { name: 'Forward (redo: apply the AI draft)' })).toBeEnabled();
});

test('fix warnings: a table over capacity and a declined guest, reviewed, applied and undone (SEAT-23)', async ({ page, bff }) => {
  const store = seating(bff);
  // Table 1 (4 seats) holds the Levis (3) and the Cohens (2) after late replies; Eli Mor declined but sits at Table 2.
  const one = store.addTable(null, 4);
  const two = store.addTable(null, 6);
  for (const first of ['Ruth', 'Noa', 'Dan']) store.seat(store.addGuest(first, 'Levi', 'The Levi family'), one);
  for (const first of ['Tamar', 'Yossi']) store.seat(store.addGuest(first, 'Cohen', 'The Cohens'), one);
  const eli = store.addGuest('Eli', 'Mor', 'The Mors', { rsvpStatus: 'DECLINED' });
  store.seat(eli, two);
  store.flagged.set(eli, '2026-12-20T10:00:00Z');
  const where = () => Object.fromEntries([...store.guests.values()].map((guest) => [guest.firstName, guest.tableId === null ? null : (store.tables.get(guest.tableId)?.number ?? null)]));
  const before = where();

  await page.goto(`${SEATING}/suggest`);
  await page.locator('label', { hasText: 'Fix warnings' }).click();
  await expect(page.getByRole('radio', { name: 'Fix warnings' })).toBeChecked();
  await page.getByRole('button', { name: 'Create a seating draft' }).click();
  const review = page.getByRole('region', { name: /Review and apply/ });
  await expect(review.getByText('Fixes 2 of 2 warnings')).toBeVisible({ timeout: 10_000 });
  const warnings = review.getByRole('region', { name: 'Warnings on the plan (2)' });
  await expect(warnings).toContainText(isolated('Fixed: Table 1 has 5 guests for 4 seats'));
  await expect(warnings).toContainText(isolated("Fixed: Eli Mor isn't coming but still has a seat at Table 2"));
  const changes = review.getByRole('region', { name: 'The changes (3)' });
  await expect(changes).toContainText(isolated('Tamar Cohen: Table 1 → Table 2'));
  await expect(changes).toContainText(isolated('Eli Mor: No seat (was at Table 2)'));
  await expect(review.getByRole('region', { name: isolated('Table 2') }).getByText(isolated('from Table 1')).first()).toBeVisible();
  expect(await axe(page)).toEqual([]);

  await review.getByRole('button', { name: 'Apply draft' }).click();
  const confirm = page.getByRole('alertdialog', { name: 'Apply these fixes?' });
  await expect(confirm).toContainText('Moves 2 guests to other tables.');
  await expect(confirm).toContainText("Frees the seat of 1 guest who isn't coming.");
  expect(await axe(page)).toEqual([]);
  await confirm.getByRole('button', { name: 'Apply draft' }).click();
  await expect(page.getByRole('main').getByText(isolated('2 guests moved. 1 seat freed.'))).toBeVisible();
  expect(where()).toEqual({ ...before, Tamar: 2, Yossi: 2, Eli: null });
  expect(await axe(page)).toEqual([]);

  // Undo moves the guests back where there's room, but never re-creates a warning (restoreSeating's
  // TABLE_FULL and NOT_ATTENDING): Table 1 fills up to its 4 seats and Eli stays without a seat.
  await expect(page.getByText("Moves the guests back where there's room.", { exact: false })).toBeVisible();
  await page.getByRole('button', { name: 'Undo this apply' }).click();
  await expect(page.getByRole('main').getByText(/The apply was undone\..*weren't put back: the table would be over capacity again, or the guest isn't coming\./)).toBeVisible();
  const taken = (number: number) => Object.values(where()).filter((table) => table === number).length;
  expect(taken(1)).toBe(4);
  expect(where().Eli).toBeNull();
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

test('the rule dialog at 390 px: its list scrolls inside the dialog, and a rule is added from it', async ({ page, bff }) => {
  const store = seating(bff);
  hall(store);
  for (let index = 0; index < 30; index += 1) store.addGuest(`Guest${String(index)}`, 'Many', `House ${String(index)}`);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(`${SEATING}/suggest`);
  await page.getByRole('button', { name: 'Add or edit' }).click();
  await page.getByRole('button', { name: 'Add rule' }).click();
  const dialog = page.getByRole('dialog');
  const list = dialog.getByRole('group', { name: 'Who', exact: true }).getByRole('listbox');
  await expect(list).toBeVisible();
  const [box, frame] = await Promise.all([list.boundingBox(), dialog.boundingBox()]);
  expect(box !== null && frame !== null).toBe(true);
  if (box !== null && frame !== null) {
    expect(box.x).toBeGreaterThanOrEqual(frame.x);
    expect(box.x + box.width).toBeLessThanOrEqual(frame.x + frame.width + 0.5);
    expect(box.height).toBeLessThanOrEqual(240);
  }
  // It scrolls by itself: more options than fit.
  expect(await list.evaluate((node) => node.scrollHeight > node.clientHeight)).toBe(true);
  await expect(list.getByText(/^Guests \(36\)$/)).toBeVisible();
  expect(await axe(page)).toEqual([]);
  // The keyboard: type, Tab into the list, the arrow keys, Enter.
  const search = dialog.getByRole('group', { name: 'Who', exact: true }).getByRole('searchbox');
  await search.fill('Guest7');
  await page.keyboard.press('Tab');
  await expect(list.getByRole('option', { name: isolated('Guest7 Many') })).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(dialog.getByRole('button', { name: isolated('Change Guest7 Many') })).toBeFocused();
  await dialog.getByText('Keep apart', { exact: true }).click();
  await expect(dialog.getByRole('radio', { name: 'Keep apart' })).toBeChecked();
  await pick(page, 'Away from whom', 'Ruth Levi');
  await expect(dialog.getByText(isolated('Keep Guest7 Many and Ruth Levi apart'))).toBeVisible();
  await dialog.getByRole('button', { name: 'Add rule' }).click();
  await expect(page.getByText(isolated('Keep Guest7 Many and Ruth Levi apart'))).toBeVisible();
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
  // Start over leaves Table 2 empty, so the draft removes it (D-115): its section and mark are checked too.
  store.ai.tableChanges = true;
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
  const who = page.getByRole('dialog').getByRole('group', { name: 'מי', exact: true });
  await who.getByRole('searchbox').fill('Ruth');
  await who.getByRole('option', { name: isolated('Ruth Levi') }).click();
  await expect(page.getByRole('dialog').getByRole('button', { name: isolated('שינוי Ruth Levi') })).toBeFocused();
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
