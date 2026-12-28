// The slice 7.8 seating flows against the built SPA (D-70; UX.md §6.10, §10.5): drag and drop, the
// keyboard menu (SEAT-3, 2.5.7), moves and unseats, the 409s shown inline with a refetch, table
// create, edit and delete (SEAT-2, SEAT-8, D-46), needs attention (D-15), VIEWER read-only, and
// axe plus the RTL layout in English and Hebrew.
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import type { FakeSeating } from './fakeSeating';
import { expect, isolated, test } from './fixtures';

const SEATING = `/weddings/${WEDDING_ID}/seating`;
const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];

/** Two tables and four attending guests (Ruth, Noa and Dan Levi; Avi Cohen seated at Table 2). */
function seed(bff: FakeBff, overrides: Parameters<FakeBff['addWedding']>[0] = {}) {
  bff.addWedding(overrides);
  const seating = bff.seating.get(WEDDING_ID) as FakeSeating;
  const table2 = seating.addTable('Garden', 10, 'ROUND', { number: 2 });
  const table4 = seating.addTable('Terrace', 2, 'RECT', { number: 4 });
  const ruth = seating.addGuest('Ruth', 'Levi', 'The Levi family', { tags: [{ id: 'tag-family', name: 'Family' }] });
  const noa = seating.addGuest('Noa', 'Levi', 'The Levi family', { ageGroup: 'CHILD' });
  const dan = seating.addGuest('Dan', 'Levi', 'The Levi family');
  const avi = seating.addGuest('Avi', 'Cohen', 'The Cohens');
  seating.seat(avi, table2);
  return { seating, table2, table4, ruth, noa, dan, avi };
}

const chip = (page: Page, name: string) => page.getByRole('button', { name: isolated(name), exact: false });
const table = (page: Page, name: string) => page.getByRole('region', { name: isolated(name) });

test('seats by drag and drop and by the keyboard menu, moves and unseats', async ({ page, bff }) => {
  const { seating, ruth, noa, table2, table4 } = seed(bff);
  await page.goto(SEATING);
  await expect(page.getByText('1 of 4 attending guests seated · 1 / 12 seats')).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Unseated (3)' })).toBeVisible();

  // Drag and drop (pointer). A drag moves the whole household (D-123); Alt moves only the guest.
  await page.keyboard.down('Alt');
  await chip(page, 'Ruth Levi').dragTo(table(page, 'Garden'));
  await page.keyboard.up('Alt');
  await expect(table(page, 'Garden').getByRole('button', { name: isolated('Ruth Levi') })).toBeVisible();
  await expect(page.getByRole('status').filter({ hasText: 'seated at' })).toHaveText(isolated('Ruth Levi seated at Table 2 · Garden. 2 of 10 seats taken.'));
  expect(seating.guests.get(ruth)?.tableId).toBe(table2);

  // The keyboard: Enter on a guest opens "Seat at…" for the household; "Seat only Noa Levi at…" has the
  // tables for Noa alone, full ones unavailable.
  await chip(page, 'Noa Levi').focus();
  await page.keyboard.press('Enter');
  await page.getByRole('menuitem', { name: isolated('Seat only Noa Levi at…') }).press('Enter');
  const menu = page.getByRole('menu', { name: isolated('Seat only Noa Levi at…') });
  await expect(menu.getByRole('menuitem', { name: isolated('Table 4 · Terrace · 2 of 2 free') })).toBeVisible();
  await menu.getByRole('menuitem', { name: isolated('Table 4 · Terrace · 2 of 2 free') }).press('Enter');
  await expect(table(page, 'Terrace')).toContainText('1 / 2');
  expect(seating.guests.get(noa)?.tableId).toBe(table4);

  // Move (menu) sends the precondition; unseat by dropping on the unseated panel.
  await table(page, 'Terrace').getByRole('button', { name: isolated('Noa Levi') }).click();
  await page.getByRole('menuitem', { name: isolated('Move only Noa Levi to…') }).click();
  await page.getByRole('menu', { name: isolated('Move only Noa Levi to…') }).getByRole('menuitem', { name: isolated('Table 2 · Garden · 8 of 10 free') }).click();
  await expect(table(page, 'Garden')).toContainText('3 / 10');
  const moves = bff.calls('PUT', `/api/v1/weddings/${WEDDING_ID}/seating/assignments/${noa}`);
  expect(moves[0]?.body).toEqual({ tableId: table2, fromTableId: table4 });

  // Dropped on the panel's top: Dan waits in "Waiting for a seat" (D-124), which makes the panel taller.
  await table(page, 'Garden').getByRole('button', { name: isolated('Ruth Levi') }).dragTo(page.getByRole('region', { name: /^Unseated/ }), { targetPosition: { x: 24, y: 12 } });
  await expect(page.getByRole('heading', { name: 'Unseated (2)' })).toBeVisible();
  expect(seating.guests.get(ruth)?.tableId).toBeNull();

  // Unseat from the menu.
  await table(page, 'Garden').getByRole('button', { name: isolated('Noa Levi') }).click();
  await page.getByRole('menuitem', { name: 'Unseat' }).click();
  await expect(page.getByRole('heading', { name: 'Unseated (3)' })).toBeVisible();

  // Seat household together.
  await page.getByRole('button', { name: isolated('Actions for The Levi family') }).click();
  await page.getByRole('menuitem', { name: isolated('Table 2 · Garden · 9 of 10 free') }).click();
  await expect(table(page, 'Garden')).toContainText('4 / 10');
  await expect(page.getByText('Everyone who said yes has a seat.')).toBeVisible();
});

test('keeps an infant with their family: the split is refused, and the infant moves along (D-111)', async ({ page, bff }) => {
  const { seating, avi, table2, table4 } = seed(bff);
  const baby = seating.addGuest('Baby', 'Cohen', 'The Cohens', { ageGroup: 'INFANT', needsSeat: false });
  seating.seat(baby, table2);
  await page.goto(SEATING);
  await expect(table(page, 'Garden')).toContainText('1 / 10');

  // Dragging the infant alone (Alt; a plain drag moves the household, D-123) away from the family:
  // the server's reason, in words.
  await page.keyboard.down('Alt');
  await table(page, 'Garden').getByRole('button', { name: isolated('Baby Cohen') }).dragTo(table(page, 'Terrace'));
  await page.keyboard.up('Alt');
  await expect(page.getByRole('alert').filter({ hasText: 'family' })).toContainText(
    isolated('Seat Baby Cohen with their family: no one from The Cohens is at Table 4 · Terrace.'),
  );
  await expect(table(page, 'Garden').getByRole('button', { name: isolated('Baby Cohen') })).toBeVisible();
  expect(seating.guests.get(baby)?.tableId).toBe(table2);

  // The menu doesn't offer it.
  await table(page, 'Garden').getByRole('button', { name: isolated('Baby Cohen') }).click();
  await page.getByRole('menuitem', { name: isolated('Move only Baby Cohen to…') }).click();
  await expect(page.getByRole('menuitem', { name: isolated('Table 4 · Terrace · no one from The Cohens here (unavailable)') })).toBeDisabled();
  await page.keyboard.press('Escape');
  await page.keyboard.press('Escape');

  // The last parent moves alone: the infant goes along, announced, and takes no seat.
  await table(page, 'Garden').getByRole('button', { name: isolated('Avi Cohen') }).click();
  await page.getByRole('menuitem', { name: isolated('Move only Avi Cohen to…') }).click();
  await page.getByRole('menu', { name: isolated('Move only Avi Cohen to…') }).getByRole('menuitem', { name: isolated('Table 4 · Terrace · 2 of 2 free') }).click();
  await expect(page.getByRole('status').filter({ hasText: 'moved along' })).toHaveText(
    isolated('Avi Cohen seated at Table 4 · Terrace. 1 of 2 seats taken. Baby Cohen moved along with them.'),
  );
  await expect(table(page, 'Terrace').getByRole('button', { name: isolated('Baby Cohen') })).toBeVisible();
  await expect(table(page, 'Terrace')).toContainText('1 / 2');
  expect(seating.guests.get(avi)?.tableId).toBe(table4);
  expect(seating.guests.get(baby)?.tableId).toBe(table4);
});

test('shows a rejected placement inline, snaps back and refetches the plan', async ({ page, bff }) => {
  const { seating, ruth, dan, table4 } = seed(bff);
  await page.goto(SEATING);
  await expect(table(page, 'Terrace')).toContainText('0 / 2');
  // Another user fills Table 4 meanwhile; this page hasn't polled yet.
  const other1 = seating.addGuest('Tamar', 'Cohen', 'The Cohens');
  const other2 = seating.addGuest('Moshe', 'Cohen', 'The Cohens');
  seating.seat(other1, table4);
  seating.seat(other2, table4);

  await page.keyboard.down('Alt');
  await chip(page, 'Ruth Levi').dragTo(table(page, 'Terrace'));
  await page.keyboard.up('Alt');
  await expect(page.getByRole('alert').filter({ hasText: 'is full' })).toContainText(isolated('Table 4 · Terrace is full (2 of 2). Ruth Levi was not seated.'));
  await expect(table(page, 'Terrace')).toContainText('2 / 2');
  await expect(table(page, 'Terrace')).toContainText('Full');
  await expect(page.getByRole('region', { name: /^Unseated/ }).getByRole('button', { name: isolated('Ruth Levi') })).toBeVisible();
  expect(seating.guests.get(ruth)?.tableId).toBeNull();

  // guest-not-attending: the guest declined meanwhile.
  const stored = seating.guests.get(dan);
  if (stored !== undefined) seating.guests.set(dan, { ...stored, rsvpStatus: 'DECLINED' });
  await chip(page, 'Dan Levi').click();
  await page.getByRole('menuitem', { name: isolated('Seat only Dan Levi at…') }).click();
  await page.getByRole('menu', { name: isolated('Seat only Dan Levi at…') }).getByRole('menuitem', { name: isolated('Table 2 · Garden · 9 of 10 free') }).click();
  await expect(page.getByRole('alert').filter({ hasText: 'attending' })).toContainText(isolated("Only guests who RSVP'd attending can be seated. Dan Levi hasn't said yes."));
  await expect(page.getByRole('region', { name: /^Unseated/ }).getByRole('button', { name: isolated('Dan Levi') })).toHaveCount(0);
});

test('creates, edits and deletes tables with their conflicts', async ({ page, bff }) => {
  const { seating, table2 } = seed(bff);
  await page.goto(SEATING);

  await page.getByRole('button', { name: 'Add table' }).click();
  let dialog = page.getByRole('dialog', { name: 'Add a table' });
  await dialog.getByRole('textbox', { name: /^Table name/ }).fill('University');
  await dialog.getByRole('spinbutton', { name: /^Seats/ }).fill('8');
  await dialog.getByRole('radio', { name: 'Rectangle' }).check({ force: true });
  await dialog.getByRole('button', { name: 'Add table' }).click();
  await expect(table(page, 'University')).toContainText('0 / 8');
  const created = bff.calls('POST', `/api/v1/weddings/${WEDDING_ID}/seating/tables`).at(-1)?.body as Record<string, unknown>;
  expect(created).toMatchObject({ name: 'University', capacity: 8, shape: 'RECT' });

  // SEAT-8: capacity below the seated guests is a field error.
  seating.seat(seating.addGuest('Esther', 'Levi', 'The Levi family'), table2);
  await page.getByRole('button', { name: isolated('Actions for Table 2') }).click();
  await page.getByRole('menuitem', { name: 'Edit table…' }).click();
  dialog = page.getByRole('dialog', { name: isolated('Edit Table 2') });
  await dialog.getByRole('spinbutton', { name: /^Seats/ }).fill('1');
  await dialog.getByRole('button', { name: 'Save table' }).click();
  await expect(dialog.getByText(/2 guests are seated here\. Move some first or keep the seats at 2 or more\./)).toBeVisible();
  await dialog.getByRole('spinbutton', { name: /^Seats/ }).fill('6');
  await dialog.getByRole('button', { name: 'Save table' }).click();
  await expect(table(page, 'Garden')).toContainText('2 / 6');

  await page.getByRole('button', { name: isolated('Actions for Table 2') }).click();
  await page.getByRole('menuitem', { name: 'Delete table…' }).click();
  const confirm = page.getByRole('alertdialog', { name: isolated('Delete Table 2 · Garden?') });
  await expect(confirm).toContainText('Its 2 guests will become unseated.');
  await confirm.getByRole('button', { name: 'Delete table' }).click();
  await expect(table(page, 'Garden')).toHaveCount(0);
  await expect(page.getByRole('heading', { name: 'Unseated (5)' })).toBeVisible();
});

test('needs attention: a seated guest who declined can be unseated', async ({ page, bff }) => {
  const { seating, avi } = seed(bff);
  const stored = seating.guests.get(avi);
  if (stored !== undefined) seating.guests.set(avi, { ...stored, rsvpStatus: 'DECLINED' });
  seating.flagged.set(avi, '2027-06-05T09:00:00Z');
  await page.goto(SEATING);
  const section = page.getByRole('region', { name: /Needs attention/ });
  await expect(section).toContainText(isolated('Avi Cohen declined on Jun 5, 2027 but is still seated at Table 2 · Garden.'));
  await expect(table(page, 'Garden').getByRole('button', { name: /Avi.*Cohen.*declined/ })).toBeVisible();
  await section.getByRole('button', { name: isolated('Unseat Avi Cohen') }).click();
  await expect(section).toHaveCount(0);
  await expect(table(page, 'Garden')).toContainText('0 / 10');
});

test('needs attention: an infant seated without family moves to its family\'s table (D-111)', async ({ page, bff }) => {
  const { seating, ruth, table2, table4 } = seed(bff);
  seating.seat(ruth, table2);
  const tal = seating.addGuest('Tal', 'Levi', 'The Levi family', { ageGroup: 'INFANT', needsSeat: false });
  seating.seat(tal, table4);
  seating.flagged.set(tal, '2027-06-05T09:00:00Z');
  seating.flagReason.set(tal, 'INFANT_WITHOUT_FAMILY');
  await page.goto(SEATING);
  const section = page.getByRole('region', { name: /Needs attention/ });
  await expect(section).toContainText(isolated('Infant seated without family: Tal Levi is at Table 4 · Terrace, but no one from The Levi family who is coming sits there.'));
  await expect(table(page, 'Terrace').getByRole('button', { name: /Tal.*Levi.*without family/ })).toBeVisible();
  await section.getByRole('button', { name: isolated('Move Tal Levi to Table 2 · Garden, where their family sits') }).click();
  await expect(section).toHaveCount(0);
  await expect(table(page, 'Garden').getByRole('button', { name: isolated('Tal Levi') })).toBeVisible();
  expect(seating.guests.get(tal)?.tableId).toBe(table2);
});

test('a VIEWER sees the plan without edit controls', async ({ page, bff }) => {
  seed(bff, { myRole: 'VIEWER' });
  await page.goto(SEATING);
  await expect(table(page, 'Garden')).toContainText(isolated('Avi Cohen'));
  await expect(page.getByRole('button', { name: 'Add table' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: /Actions for/ })).toHaveCount(0);
  await expect(page.getByRole('button', { name: isolated('Ruth Levi') })).toHaveCount(0);
  await expect(page.getByText('Tables are listed by number.', { exact: true })).toBeVisible();
});

/** Puts the table in the canvas's second grid column (the seed leaves every table at 0, 0). */
function placeSecond(seating: FakeSeating, tableId: string) {
  const stored = seating.tables.get(tableId);
  if (stored !== undefined) seating.tables.set(tableId, { ...stored, posX: 200 });
}

test('canvas and list views; a change by someone else to the focused table is announced', async ({ page, bff }) => {
  const { seating, ruth, table2, table4 } = seed(bff);
  placeSecond(seating, table4);
  await page.clock.install();
  await page.goto(SEATING);

  // The canvas places tables by position: Table 2 (first grid spot) left of Table 4.
  const canvas = page.getByRole('region', { name: 'Seating canvas' });
  await expect(canvas).toBeVisible();
  const [left, right] = [await table(page, 'Garden').boundingBox(), await table(page, 'Terrace').boundingBox()];
  expect(left !== null && right !== null && left.x < right.x).toBe(true);

  // Another user seats Ruth at Table 2 while it has focus; the next poll announces it.
  await page.getByRole('button', { name: isolated('Actions for Table 2') }).focus();
  seating.seat(ruth, table2);
  await page.clock.fastForward(10_000);
  await expect(table(page, 'Garden')).toContainText('2 / 10');
  await expect(page.getByRole('status').filter({ hasText: 'someone else' })).toHaveText(isolated('Table 2 · Garden was updated by someone else.'));

  // The list view, by the switch and in the URL.
  await page.getByRole('radio', { name: 'List' }).click();
  await expect(page).toHaveURL(/\?view=list$/);
  await expect(canvas).toHaveCount(0);
  await expect(table(page, 'Terrace')).toBeVisible();

  // Below 1024 px the list is the only view.
  await page.setViewportSize({ width: 900, height: 800 });
  await page.goto(`${SEATING}?view=canvas`);
  await expect(table(page, 'Terrace')).toBeVisible();
  await expect(page.getByRole('radiogroup', { name: 'View' })).toHaveCount(0);
  await expect(canvas).toHaveCount(0);
});

test('household members waiting for an RSVP are listed greyed and not seated with the household (D-100)', async ({ page, bff }) => {
  const { seating, table2, ruth, noa, dan } = seed(bff);
  const maya = seating.addGuest('Maya', 'Levi', 'The Levi family', { rsvpStatus: 'NO_ANSWER' });
  seating.addGuest('Yael', 'Levi', 'The Levi family', { rsvpStatus: 'DECLINED' });
  await page.goto(SEATING);
  const panel = page.getByRole('region', { name: /^Unseated/ });
  await expect(panel.getByRole('heading', { name: 'Unseated (3)' })).toBeVisible();
  const levis = panel.getByRole('list', { name: isolated('Unseated in The Levi family') });
  await expect(levis).toContainText(isolated('Maya Levi · Waiting for RSVP'));
  await expect(levis.getByRole('button', { name: isolated('Maya Levi'), exact: false })).toHaveCount(0);
  await expect(levis).not.toContainText('Yael');

  await panel.getByRole('button', { name: isolated('Actions for The Levi family') }).click();
  await expect(page.getByText(isolated('Seat The Levi family (3 guests; 1 waiting for RSVP) at…'))).toBeVisible();
  await page.getByRole('menuitem', { name: /Garden/ }).click();
  await expect(panel.getByRole('heading', { name: 'Unseated (0)' })).toBeVisible();
  expect([ruth, noa, dan].map((id) => seating.guests.get(id)?.tableId)).toEqual([table2, table2, table2]);
  expect(seating.guests.get(maya)?.tableId).toBeNull();
  // Still listed while waiting, with no seat actions.
  await expect(levis).toContainText(isolated('Maya Levi · Waiting for RSVP'));
  await expect(panel.getByRole('button', { name: isolated('Actions for The Levi family') })).toHaveCount(0);
});

test('a guest who said yes after their family was seated waits for a seat, and leaves the list once seated (D-124)', async ({ page, bff }) => {
  const { seating, table2 } = seed(bff);
  const dana = seating.addGuest('Dana', 'Cohen', 'The Cohens');
  const omer = seating.addGuest('Omer', 'Cohen', 'The Cohens');
  await page.clock.install();
  await page.goto(SEATING);
  const panel = page.getByRole('region', { name: /^Unseated/ });
  const late = panel.getByRole('region', { name: 'Waiting for a seat (2)' });
  await expect(late).toContainText(isolated('Family at Table 2 · Garden'));
  await expect(late.getByRole('list', { name: isolated('Unseated in The Cohens') })).toBeVisible();
  await expect(panel.getByRole('list', { name: 'Unseated guests by invitation' })).toContainText(isolated('Ruth Levi'));

  // The server seats Omer with his family (a free seat opened); the next poll shows it.
  seating.seat(omer, table2);
  await page.clock.fastForward(10_000);
  await expect(panel.getByRole('region', { name: 'Waiting for a seat (1)' })).toBeVisible();
  await expect(table(page, 'Garden')).toContainText('2 / 10');

  // The couple seats Dana from the waiting group's keyboard menu.
  await chip(page, 'Dana Cohen').click();
  await page.getByRole('menuitem', { name: /Garden/ }).first().click();
  await expect(panel.getByRole('region', { name: /Waiting for a seat/ })).toHaveCount(0);
  expect(seating.guests.get(dana)?.tableId).toBe(table2);
});

test('the canvas lists tables by number in the reading direction, in Hebrew too (D-109)', async ({ page, bff }) => {
  const { seating, table4 } = seed(bff);
  placeSecond(seating, table4);
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
  await page.goto(SEATING);
  await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
  await expect(page.getByRole('radio', { name: 'מפה' })).toBeChecked();
  // Table 2 comes first, so in Hebrew it is on the right of table 4; nothing scrolls sideways.
  const [first, second] = [await table(page, 'Garden').boundingBox(), await table(page, 'Terrace').boundingBox()];
  expect(first !== null && second !== null && first.x > second.x).toBe(true);
  const canvas = page.locator('[data-view="canvas"]');
  expect(await canvas.evaluate((node) => node.scrollWidth <= node.clientWidth)).toBe(true);
});

for (const locale of ['en', 'he'] as const) {
  for (const theme of locale === 'en' ? (['light', 'dark'] as const) : (['light'] as const)) {
    test(`axe and layout, ${locale}, ${theme} theme, with an open guest menu`, async ({ page, bff }) => {
      const { seating, avi } = seed(bff);
      seating.flagged.set(avi, '2027-06-05T09:00:00Z');
      seating.addGuest('Maya', 'Levi', 'The Levi family', { rsvpStatus: 'NO_ANSWER' });
      await page.addInitScript(
        ([lang, value]) => {
          localStorage.setItem('wf.locale', lang);
          localStorage.setItem('wf.theme', value);
        },
        [locale, theme] as const,
      );
      await page.goto(SEATING);
      await expect(page.locator('html')).toHaveAttribute('dir', locale === 'he' ? 'rtl' : 'ltr');
      await expect(table(page, 'Terrace')).toBeVisible();

      // The unseated panel sits on the inline-start side: left in English, right in Hebrew.
      const panel = await page.getByRole('region', { name: locale === 'he' ? /^ללא מקום/ : /^Unseated/ }).boundingBox();
      const tables = await page.getByRole('group', { name: locale === 'he' ? /^שולחנות/ : /^Tables/ }).boundingBox();
      expect(panel !== null && tables !== null).toBe(true);
      if (panel !== null && tables !== null) {
        if (locale === 'he') expect(panel.x).toBeGreaterThan(tables.x);
        else expect(panel.x).toBeLessThan(tables.x);
      }
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
      expect(overflow).toBeLessThanOrEqual(0);

      await chip(page, 'Ruth Levi').click();
      await expect(page.getByRole('menu')).toBeVisible();
      const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).analyze();
      const violations = results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => `${n.target.join(' ')}: ${n.failureSummary ?? ''}`) }));
      expect(violations).toEqual([]);
    });
  }
}
