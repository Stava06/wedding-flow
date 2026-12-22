// Seating v2 against the built SPA (D-70; UX.md §6.10, §10.5; SEAT-11…17, D-95…D-99): venue setup
// with the suggestion and the inventory wizard, a table from a tag and from households, numbers as
// the map's main label and "Table N · name" elsewhere, the floor map's pointer drag and keyboard
// moves, venue items, renumbering, the printable map, rotation (D-108), and axe plus the unmirrored map in Hebrew.
import { readFile } from 'node:fs/promises';
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import type { FakeSeating } from './fakeSeating';
import { expect, isolated, test } from './fixtures';

const SEATING = `/weddings/${WEDDING_ID}/seating`;
const API = `/api/v1/weddings/${WEDDING_ID}/seating`;
const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];
const SCHOOL = { id: 'tag-school', name: 'School friends' };

function seating(bff: FakeBff, overrides: Parameters<FakeBff['addWedding']>[0] = {}): FakeSeating {
  bff.addWedding(overrides);
  return bff.seating.get(WEDDING_ID) as FakeSeating;
}

/** 12 attending school friends in four households of three, and the Cohens (2). */
function schoolFriends(store: FakeSeating) {
  for (const family of ['Levi', 'Mizrahi', 'Peretz', 'Biton']) {
    for (const first of ['Ruth', 'Noa', 'Dan']) store.addGuest(first, family, `The ${family} family`, { tags: [SCHOOL] });
  }
  store.addGuest('Avi', 'Cohen', 'The Cohens');
  store.addGuest('Tamar', 'Cohen', 'The Cohens');
}

async function axe(page: Page) {
  // React Aria's live announcer (third-party, outside the app's markup) keeps a `role="img"` node
  // that points at a closed dialog's title for up to 7 s after an announcement; it isn't ours.
  const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).exclude('[data-live-announcer]').analyze();
  return results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => `${n.target.join(' ')}: ${n.html} ${n.failureSummary ?? ''}`) }));
}

const mapNode = (page: Page, name: string) => page.getByRole('region', { name: 'Floor map' }).getByRole('button', { name: isolated(name) });

test('venue setup: the suggestion, the inventory wizard and removing empty tables (D-95)', async ({ page, bff }) => {
  const store = seating(bff);
  schoolFriends(store);
  store.awaiting = 10;
  await page.goto(SEATING);
  await page.getByRole('link', { name: "Set up your hall's tables" }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Venue setup' })).toBeVisible();
  await expect(page.getByText(isolated("You expect 24 guests (14 attending, 10 haven't answered). At 10 per table that's 3 tables."))).toBeVisible();
  await expect(page.getByText('24 seats short: add 3 tables of 10.').first()).toBeVisible();

  // The default size first: the suggestion follows it.
  await page.getByRole('spinbutton', { name: /^Seats per table/ }).fill('12');
  await page.getByRole('button', { name: 'Save size' }).click();
  await expect(page.getByText(isolated("At 12 per table that's 2 tables."))).toBeVisible();

  await page.getByRole('spinbutton', { name: /^Tables \(row 1\)/ }).fill('2');
  await page.getByRole('button', { name: '+ Add row' }).click();
  await page.getByRole('spinbutton', { name: /^Tables \(row 2\)/ }).fill('1');
  await page.getByRole('spinbutton', { name: /^Seats each \(row 2\)/ }).fill('24');
  await page.getByRole('combobox', { name: 'Shape (row 2)' }).selectOption('RECT');
  await expect(page.getByText(/^3 tables · 48 seats\./)).toContainText('With these, the hall seats everyone you expect (24).');
  await page.getByRole('button', { name: 'Create 3 tables' }).click();
  await expect(page.getByText('3 tables · 48 seats', { exact: true })).toBeVisible();
  await expect(page.getByText(/2 round tables of 12/)).toContainText('(2 empty)');
  expect(bff.calls('POST', `${API}/tables/bulk-create`)[0]?.body).toEqual({
    rows: [
      { count: 2, capacity: 12, shape: 'ROUND' },
      { count: 1, capacity: 24, shape: 'RECT' },
    ],
  });

  // Remove one empty round table: the highest number goes.
  await page.getByRole('button', { name: 'Remove empty tables of 12 (Round, 2 in all)…' }).click();
  const confirm = page.getByRole('alertdialog');
  await confirm.getByRole('spinbutton', { name: /^How many/ }).fill('1');
  await expect(confirm).toContainText('Removes: Table 2.');
  await confirm.getByRole('button', { name: 'Remove 1 table' }).click();
  await expect(page.getByText(/1 round table of 12/)).toBeVisible();
  expect([...store.tables.values()].map((table) => table.number).sort()).toEqual([1, 3]);

  await expect(page.getByRole('alertdialog')).toHaveCount(0);
  expect(await axe(page)).toEqual([]);

  // Back on the seating page the tables carry their numbers.
  await page.getByRole('link', { name: 'Back to seating' }).click();
  await expect(page.getByRole('region', { name: isolated('Table 1') })).toBeVisible();
  await expect(page.getByRole('region', { name: isolated('Table 3') })).toContainText('0 / 24');
});

test("the hall's table limit: set in the venue setup, never below the tables, and every add stops at it (D-118)", async ({ page, bff }) => {
  const store = seating(bff);
  schoolFriends(store);
  store.addTable(null, 12, 'ROUND');
  await page.goto(`${SEATING}/setup`);
  const limit = page.getByRole('spinbutton', { name: /^Max tables this hall fits/ });
  await expect(limit).toHaveValue('');

  await limit.fill('0');
  await page.getByRole('button', { name: 'Save limit' }).click();
  await expect(page.getByText('Enter a whole number from 1 to 150.')).toBeVisible();
  await limit.fill('2');
  await page.getByRole('button', { name: 'Save limit' }).click();
  await expect(page.getByText('1 of 2 tables used.').first()).toBeVisible();
  expect(store.maxTables).toBe(2);
  expect(bff.calls('PATCH', API).at(-1)?.body).toEqual({ maxTables: 2, version: 0 });

  // The wizard stops before asking for more than the hall holds.
  await page.getByRole('spinbutton', { name: /^Tables \(row 1\)/ }).fill('2');
  await page.getByRole('button', { name: 'Create 2 tables' }).click();
  await expect(page.getByRole('alert').filter({ hasText: 'hall holds' })).toContainText('The hall holds at most 2 tables.');
  expect(bff.calls('POST', `${API}/tables/bulk-create`)).toHaveLength(0);
  await page.getByRole('spinbutton', { name: /^Tables \(row 1\)/ }).fill('1');
  await page.getByRole('button', { name: 'Create 1 table' }).click();
  await expect(page.getByText('2 of 2 tables used.').first()).toBeVisible();

  // Lowering it below the 2 tables is refused.
  await limit.fill('1');
  await page.getByRole('button', { name: 'Save limit' }).click();
  await expect(page.getByText('The plan already has 2 tables. Remove empty tables first, or set at least 2.')).toBeVisible();
  expect(store.maxTables).toBe(2);

  // The hall is full: a group table and a single table are refused with the reason.
  await page.goto(SEATING);
  await page.getByRole('button', { name: isolated('Actions for The Cohens') }).click();
  await page.getByRole('menuitem', { name: 'New table…' }).click();
  const group = page.getByRole('dialog');
  await group.getByRole('button', { name: /^Create/ }).click();
  await expect(group.getByRole('alert')).toContainText('The hall holds at most 2 tables.');
  expect(store.tables.size).toBe(2);
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: 'Add table' }).click();
  const dialog = page.getByRole('dialog', { name: 'Add a table' });
  await dialog.getByRole('spinbutton', { name: /^Seats/ }).fill('8');
  await dialog.getByRole('button', { name: 'Add table' }).click();
  await expect(dialog.getByRole('alert')).toContainText('The hall holds at most 2 tables.');
  expect(store.tables.size).toBe(2);

  // Cleared, the plan cap applies again.
  await page.goto(`${SEATING}/setup`);
  await page.getByRole('spinbutton', { name: /^Max tables this hall fits/ }).fill('');
  await page.getByRole('button', { name: 'Save limit' }).click();
  await expect(page.getByText("The hall's table limit is removed.").first()).toBeVisible();
  expect(store.maxTables).toBeNull();
});

test('a table from a tag splits and numbers the group; from a household; names follow the guests (D-96, D-97)', async ({ page, bff }) => {
  const store = seating(bff);
  schoolFriends(store);
  store.addTable(null, 10);
  await page.goto(SEATING);
  await page.getByRole('combobox', { name: 'Tag' }).selectOption('tag-school');
  await page.getByRole('button', { name: isolated('New table(s) for School friends') }).click();
  const dialog = page.getByRole('dialog', { name: isolated('New table for School friends') });
  await expect(dialog).toContainText(isolated('Seats 12 attending guests of School friends at 2 new tables of 10. A household is never split.'));
  await dialog.getByRole('button', { name: 'Create 2 tables' }).click();
  await expect(page.getByRole('status').filter({ hasText: 'created' }).first()).toContainText(
    isolated('2 tables created (Table 2 · School friends 1 and Table 3 · School friends 2), 12 guests seated.'),
  );
  await expect(page.getByRole('region', { name: isolated('Table 2 · School friends 1') })).toContainText('9 / 10');
  await expect(page.getByRole('region', { name: isolated('Table 3 · School friends 2') })).toContainText('3 / 10');

  // The Cohens get a table named after them; moving a guest renames it automatically.
  await page.getByRole('combobox', { name: 'Tag' }).selectOption('');
  await page.getByRole('button', { name: isolated('Actions for The Cohens') }).click();
  await page.getByRole('menuitem', { name: 'New table…' }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Create table' }).click();
  const cohens = page.getByRole('region', { name: isolated('Table 4 · The Cohens') });
  await expect(cohens).toContainText('2 / 10');
  await cohens.getByRole('button', { name: isolated('Avi Cohen') }).click();
  // The menu moves the household (D-123): both Cohens.
  await page.getByRole('menuitem', { name: isolated('Table 1 · 10 of 10 free') }).click();
  await expect(page.getByRole('region', { name: isolated('Table 1 · The Cohens') })).toContainText('2 / 10');
});

test('the floor map: drag, arrow keys, venue items and renumbering (D-98, D-99)', async ({ page, bff }) => {
  const store = seating(bff);
  const first = store.addTable('Garden', 10);
  const second = store.addTable(null, 8, 'RECT', { posX: 200 });
  store.addVenueItem('DANCE_FLOOR', 0, 400);
  await page.goto(`${SEATING}?view=map`);
  const map = page.getByRole('region', { name: 'Floor map' });
  await expect(map).toHaveAttribute('dir', 'ltr');
  // The number is the large label (D-98).
  const number = map.locator('[data-table-number]').first();
  await expect(number).toHaveText('1');
  expect(Number.parseFloat(await number.evaluate((element) => getComputedStyle(element).fontSize))).toBeGreaterThanOrEqual(28);
  await expect(mapNode(page, 'Dance floor (venue item)')).toBeVisible();

  // The keyboard: arrows move one step (Shift: ten), each announced; Enter saves.
  const garden = mapNode(page, 'Table 1 · Garden, 0 of 10 seats taken');
  await garden.focus();
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('Shift+ArrowRight');
  await expect(page.getByRole('status').filter({ hasText: 'moved to' })).toHaveText(isolated('Table 1 · Garden moved to row 2, column 11.'));
  await page.keyboard.press('Enter');
  await expect.poll(() => store.tables.get(first)?.posX).toBe(200);
  expect(store.tables.get(first)?.posY).toBe(20);

  // The pointer: drag Table 2 down by 120 px = 200 units.
  const box = await mapNode(page, 'Table 2, 0 of 8 seats taken').boundingBox();
  if (box === null) throw new Error('no box');
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2 + 60, { steps: 4 });
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2 + 120, { steps: 4 });
  await page.mouse.up();
  await expect.poll(() => store.tables.get(second)?.posY).toBe(200);
  expect(store.tables.get(second)?.posX).toBe(200);

  // A venue item: add a bar, then relabel it from its panel.
  await page.getByRole('button', { name: 'Add venue item' }).click();
  await page.getByRole('menuitem', { name: 'Bar' }).click();
  await expect(mapNode(page, 'Bar (venue item)')).toBeVisible();
  await mapNode(page, 'Bar (venue item)').click();
  await page.getByRole('region', { name: 'Bar' }).getByRole('button', { name: 'Edit item…' }).click();
  const dialog = page.getByRole('dialog', { name: isolated('Edit Bar') });
  await dialog.getByRole('textbox', { name: /^Label/ }).fill('Cocktails');
  await dialog.getByRole('button', { name: 'Save item' }).click();
  await expect(mapNode(page, 'Cocktails (venue item)')).toBeVisible();

  await expect(page.getByRole('dialog')).toHaveCount(0);
  expect(await axe(page)).toEqual([]);

  // Renumber by position: Table 2 is now to the right of Table 1 and below it, so 1 stays first.
  await page.getByRole('button', { name: 'Renumber by position' }).click();
  await page.getByRole('alertdialog').getByRole('button', { name: 'Renumber' }).click();
  expect(bff.calls('POST', `${API}/tables/renumber`)[0]?.body).toEqual({ readingDirection: 'LTR' });
  await expect(mapNode(page, 'Table 1 · Garden, 0 of 10 seats taken')).toBeVisible();
});

test('the map is not mirrored in Hebrew and renumbers right to left', async ({ page, bff }) => {
  const store = seating(bff);
  const left = store.addTable(null, 10, 'ROUND', { posX: 0, number: 1 });
  const right = store.addTable(null, 10, 'ROUND', { posX: 400, number: 2 });
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
  await page.goto(`${SEATING}?view=map`);
  await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
  const map = page.getByRole('region', { name: 'מפת האולם' });
  await expect(map).toHaveAttribute('dir', 'ltr');
  const one = await map.getByRole('button', { name: isolated('שולחן 1,') }).boundingBox();
  const two = await map.getByRole('button', { name: isolated('שולחן 2,') }).boundingBox();
  expect(one !== null && two !== null && one.x < two.x).toBe(true);

  // ArrowLeft moves left on screen in Hebrew too.
  await map.getByRole('button', { name: isolated('שולחן 2,') }).focus();
  await page.keyboard.press('ArrowLeft');
  await page.keyboard.press('Enter');
  await expect.poll(() => store.tables.get(right)?.posX).toBe(380);

  await page.getByRole('button', { name: 'מספור מחדש לפי מיקום' }).click();
  await page.getByRole('alertdialog').getByRole('button', { name: 'מספור מחדש' }).click();
  await expect.poll(() => store.tables.get(right)?.number).toBe(1);
  expect(store.tables.get(left)?.number).toBe(2);
  expect(bff.calls('POST', `${API}/tables/renumber`)[0]?.body).toEqual({ readingDirection: 'RTL' });
  await expect(page.getByRole('alertdialog')).toHaveCount(0);
  expect(await axe(page)).toEqual([]);
});

test('the printable map shows every number and name, and the guests by table (SEAT-17)', async ({ page, bff }) => {
  const store = seating(bff, { myRole: 'VIEWER' });
  const table = store.addTable(null, 10, 'ROUND', { coupleTable: true });
  store.addTable('Garden', 8, 'RECT', { posX: 200 });
  store.addVenueItem('STAGE', 0, 300);
  store.seat(store.addGuest('Dana', 'Levi', 'The Levi family'), table);
  await page.goto(SEATING);
  await page.getByRole('link', { name: 'Print map' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Seating chart' })).toBeVisible();
  const map = page.getByRole('region', { name: 'Floor map' });
  await expect(map.locator('[data-table-number]')).toHaveText(['1', '2']);
  await expect(map).toContainText('Stage');
  await expect(map.getByRole('button')).toHaveCount(0);
  const list = page.getByRole('region', { name: 'Tables and guests' });
  await expect(list.getByRole('heading', { name: isolated("Table 1 · The Levi family · Couple's table") })).toBeVisible();
  await expect(list).toContainText(isolated('Dana Levi'));

  // In print the app's navigation and the print button are hidden; the map stays.
  await page.emulateMedia({ media: 'print' });
  await expect(page.getByRole('button', { name: 'Print' })).toBeHidden();
  await expect(page.getByRole('navigation').first()).toBeHidden();
  await expect(map).toBeVisible();
  await page.emulateMedia({ media: 'screen' });
  expect(await axe(page)).toEqual([]);
});

test('downloads the seating chart for the caterer as CSV with a BOM; a VIEWER has no such button (SEAT-10)', async ({ page, bff }) => {
  const store = seating(bff);
  const head = store.addTable('Head table', 10, 'ROUND');
  store.addTable('Garden', 8, 'RECT', { posX: 200 });
  store.seat(store.addGuest('Dana', 'Levi', 'The Levi family'), head);
  await page.goto(SEATING);
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download for caterer (CSV)' }).click();
  const file = await download;
  expect(file.suggestedFilename()).toMatch(/^seating-\d{4}-\d{2}-\d{2}\.csv$/);
  const bytes = await readFile(await file.path());
  expect([...bytes.subarray(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);
  const csv = bytes.subarray(3).toString('utf8');
  expect(csv).toContain('1,Head table,10,1,1,0,0,0,1\r\n2,Garden,8,0,0,0,0,0,0\r\n\r\n');
  expect(csv).toContain('1,Head table,Dana Levi,ADULT,true,,');
  await expect(page.getByText('The seating chart for the caterer was downloaded.')).toBeAttached();
  expect(bff.calls('GET', `/api/v1/weddings/${WEDDING_ID}/exports/seating.csv`)).toHaveLength(1);

  // A VIEWER: the file carries dietary notes (D-42, D-57), so no button; the print map stays.
  seating(bff, { myRole: 'VIEWER' }).addTable('Head table', 10, 'ROUND');
  await page.goto(SEATING);
  await expect(page.getByRole('link', { name: 'Print map' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Download for caterer (CSV)' })).toHaveCount(0);
});

test('axe: venue setup in Hebrew, and the group-table and table dialogs', async ({ page, bff }) => {
  const store = seating(bff);
  schoolFriends(store);
  store.addTable(null, 12, 'ROUND');
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
  await page.goto(`${SEATING}/setup`);
  await expect(page.getByRole('heading', { level: 1, name: 'הגדרת האולם' })).toBeVisible();
  await expect(page.getByRole('region', { name: 'כמה שולחנות צריך' })).toContainText('14');
  expect(await axe(page)).toEqual([]);

  await page.goto(SEATING);
  // The household card's "⋯" menu, then its "New table…".
  await page.getByRole('button', { name: isolated('פעולות עבור The Cohens') }).click();
  await expect(page.getByRole('menu')).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.getByRole('menuitem', { name: 'שולחן חדש…' }).click();
  await expect(page.getByRole('dialog')).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.keyboard.press('Escape');
  // The selection bar at the bottom of the unseated panel.
  await page.getByRole('checkbox', { name: isolated('בחירת The Cohens') }).check();
  await expect(page.getByRole('button', { name: 'שולחן חדש להזמנות שנבחרו (1)' })).toBeVisible();
  expect(await axe(page)).toEqual([]);
  await page.getByRole('button', { name: isolated('פעולות עבור שולחן 1') }).click();
  await page.getByRole('menuitem').first().click();
  await expect(page.getByRole('dialog')).toBeVisible();
  expect(await axe(page)).toEqual([]);
});

test('quick move-button presses all stick against the versioned fake (no stale-version)', async ({ page, bff }) => {
  const store = seating(bff);
  const id = store.addTable(null, 10);
  await page.goto(`${SEATING}?view=map`);
  await mapNode(page, 'Table 1, 0 of 10 seats taken').click();
  const right = page.getByRole('button', { name: isolated('Move Table 1 right') });
  await right.click();
  await right.click();
  await right.click();
  await expect.poll(() => store.tables.get(id)?.posX).toBe(60);
  expect(store.tables.get(id)?.version).toBe(3);
  await expect(page.getByText(/changed by someone else/)).toHaveCount(0);
  expect(bff.calls('PATCH', `${API}/tables/${id}`).map((call) => (call.body as { version: number }).version)).toEqual([0, 1, 2]);
});

test('rotation: a long table and a stage turn, stay turned after a reload, and print turned (D-108)', async ({ page, bff }) => {
  const store = seating(bff);
  const head = store.addTable('Head', 12, 'RECT', { posX: 0, posY: 0 });
  store.addTable(null, 10, 'ROUND', { posX: 400, posY: 0 });
  const stage = store.addVenueItem('STAGE', 0, 400);
  await page.goto(`${SEATING}?view=map`);
  const table = mapNode(page, 'Table 1 · Head, 0 of 12 seats taken');

  // The keyboard: ] turns 15° right, each turn saved and announced.
  await table.focus();
  for (let step = 0; step < 6; step++) await page.keyboard.press(']');
  await expect(page.getByRole('status').filter({ hasText: 'rotated to' })).toHaveText(isolated('Table 1 · Head rotated to 90°.'));
  await expect.poll(() => store.tables.get(head)?.rotation).toBe(90);
  await expect(table).toHaveAttribute('data-rotation', '90');
  // The shape turned (its box is now taller than wide), its name didn't (still wider than tall).
  const turned = await table.boundingBox();
  const name = await table.locator('bdi').first().boundingBox();
  expect(turned !== null && turned.height > turned.width).toBe(true);
  expect(name !== null && name.width > name.height).toBe(true);

  // A round table doesn't turn.
  await mapNode(page, 'Table 2, 0 of 10 seats taken').focus();
  await page.keyboard.press(']');
  await expect(page.getByRole('status')).toHaveText(isolated("Table 2 is round, so it doesn't rotate."));

  // The stage: an exact angle from its panel.
  await mapNode(page, 'Stage (venue item)').click();
  const panel = page.getByRole('region', { name: 'Stage' });
  await panel.getByRole('spinbutton', { name: 'Angle (°)' }).fill('90');
  await panel.getByRole('spinbutton', { name: 'Angle (°)' }).press('Enter');
  await expect.poll(() => store.venueItems.get(stage)?.rotation).toBe(90);
  await panel.getByRole('button', { name: isolated('Rotate Stage 15° left') }).click();
  await expect.poll(() => store.venueItems.get(stage)?.rotation).toBe(75);

  // A turned table is still dragged by its turned shape: 120 px down = 200 units.
  const box = await table.boundingBox();
  if (box === null) throw new Error('no box');
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2 + 60, { steps: 4 });
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2 + 120, { steps: 4 });
  await page.mouse.up();
  await expect.poll(() => store.tables.get(head)?.posY).toBe(200);
  expect(store.tables.get(head)?.rotation).toBe(90);

  await page.reload();
  await expect(mapNode(page, 'Table 1 · Head, 0 of 12 seats taken')).toHaveAttribute('data-rotation', '90');
  await expect(mapNode(page, 'Stage (venue item)')).toHaveAttribute('data-rotation', '75');
  expect(await axe(page)).toEqual([]);

  await page.goto(`${SEATING}/print`);
  const printed = page.getByRole('region', { name: 'Floor map' });
  await expect(printed.locator(`[data-map-node="table:${head}"]`)).toHaveAttribute('data-rotation', '90');
  await expect(printed.locator(`[data-map-node="item:${stage}"]`)).toHaveAttribute('data-rotation', '75');
  expect(await axe(page)).toEqual([]);
});
