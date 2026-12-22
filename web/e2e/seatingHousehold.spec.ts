// D-123: dragging a guest moves their whole household, against the built SPA. A drag moves the
// family (one `seatHousehold` call, one undo step); Alt while dropping, or "Move only <name> to…",
// moves one guest; the keyboard menu moves the household by default; a table without room refuses
// the move at the table, with "Enlarge" and "Move only some…".
import type { Page } from '@playwright/test';
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import type { FakeSeating } from './fakeSeating';
import { expect, isolated, test } from './fixtures';

const SEATING = `/weddings/${WEDDING_ID}/seating`;
const API = `/api/v1/weddings/${WEDDING_ID}/seating`;

/** The Riveras (Maria and Tomas at Table 1, Lia unseated, Ana waiting), Noah alone at Table 2, and Table 3 (3 seats). */
function seed(bff: FakeBff) {
  bff.addWedding();
  const store = bff.seating.get(WEDDING_ID) as FakeSeating;
  const one = store.addTable('Garden', 10, 'ROUND', { number: 1 });
  const two = store.addTable('Terrace', 10, 'ROUND', { number: 2 });
  const three = store.addTable('Corner', 3, 'RECT', { number: 3 });
  const maria = store.addGuest('Maria', 'Rivera', 'The Riveras', { householdId: 'riveras' });
  const tomas = store.addGuest('Tomas', 'Rivera', 'The Riveras', { householdId: 'riveras' });
  const lia = store.addGuest('Lia', 'Rivera', 'The Riveras', { householdId: 'riveras', ageGroup: 'CHILD' });
  const ana = store.addGuest('Ana', 'Rivera', 'The Riveras', { householdId: 'riveras', rsvpStatus: 'NO_ANSWER' });
  const noah = store.addGuest('Noah', 'Okafor', 'Okafor');
  store.seat(maria, one);
  store.seat(tomas, one);
  store.seat(noah, two);
  return { store, one, two, three, maria, tomas, lia, ana, noah };
}

const table = (page: Page, name: string) => page.getByRole('region', { name: isolated(name) });
/** Drops land on the card's heading: its body grows when the refusal shows. */
const HEADER = { targetPosition: { x: 40, y: 30 } };
const unseated = (page: Page) => page.getByRole('region', { name: /^Unseated/ });

test('a drag moves the whole family to the table, and Back undoes it in one step', async ({ page, bff }) => {
  const { store, one, two, maria, tomas, lia, ana } = seed(bff);
  await page.goto(SEATING);

  // The drag image says who moves, and how to move only the guest.
  const chip = unseated(page).getByRole('button', { name: isolated('Lia Rivera') });
  await expect(page.locator('[data-drag-preview]').filter({ hasText: isolated('Hold Alt to move only Lia Rivera') })).toContainText(isolated('The Riveras (3)'));

  await chip.dragTo(table(page, 'Terrace'));
  await expect(table(page, 'Terrace')).toContainText('4 / 10');
  expect([maria, tomas, lia].map((id) => store.guests.get(id)?.tableId)).toEqual([two, two, two]);
  expect(store.guests.get(ana)?.tableId).toBeNull();
  expect(bff.calls('POST', `${API}/households/riveras/seat`)).toHaveLength(1);
  await expect(page.getByRole('status').filter({ hasText: 'moved to' })).toHaveText(isolated('The Riveras moved to Table 2 · Terrace (3 guests). 4 of 10 seats taken.'));

  const back = page.getByRole('button', { name: isolated('Back (undo: move The Riveras to Table 2 · Terrace)') });
  await back.click();
  await expect.poll(() => [maria, tomas, lia].map((id) => store.guests.get(id)?.tableId ?? null)).toEqual([one, one, null]);
  await expect(page.getByRole('button', { name: 'Back (nothing to undo)' })).toBeDisabled();
});

test('Alt while dropping, or "Move only…", moves one guest', async ({ page, bff }) => {
  const { store, one, two, maria, tomas } = seed(bff);
  await page.goto(SEATING);

  await page.keyboard.down('Alt');
  await table(page, 'Garden').getByRole('button', { name: isolated('Maria Rivera') }).dragTo(table(page, 'Terrace'));
  await page.keyboard.up('Alt');
  await expect.poll(() => store.guests.get(maria)?.tableId).toBe(two);
  expect(store.guests.get(tomas)?.tableId).toBe(one);
  expect(store.householdMoves).toHaveLength(0);

  // The guest's menu: "Move only Tomas Rivera to…" opens the tables for Tomas alone.
  await table(page, 'Garden').getByRole('button', { name: isolated('Tomas Rivera') }).click();
  await page.getByRole('menuitem', { name: isolated('Move only Tomas Rivera to…') }).click();
  await page.getByRole('menu', { name: isolated('Move only Tomas Rivera to…') }).getByRole('menuitem', { name: /Table 3/ }).click();
  await expect.poll(() => store.guests.get(tomas)?.tableId).not.toBe(one);
  expect(bff.calls('PUT', `${API}/assignments/${tomas}`)).toHaveLength(1);
  expect(store.householdMoves).toHaveLength(0);
});

test('the keyboard menu moves the household by default', async ({ page, bff }) => {
  const { store, two, maria, tomas, lia } = seed(bff);
  await page.goto(SEATING);

  await table(page, 'Garden').getByRole('button', { name: isolated('Maria Rivera') }).focus();
  await page.keyboard.press('Enter');
  const menu = page.getByRole('menu', { name: isolated('Move The Riveras (3 guests) to…') });
  await expect(menu.getByRole('menuitem', { name: isolated('Move only Maria Rivera to…') })).toBeVisible();
  await menu.getByRole('menuitem', { name: isolated('Table 2 · Terrace · 9 of 10 free') }).press('Enter');
  await expect.poll(() => [maria, tomas, lia].map((id) => store.guests.get(id)?.tableId)).toEqual([two, two, two]);
  expect(store.householdMoves[0]?.request).toEqual({ tableId: two });
});

test('a table without room refuses the move and offers to enlarge it or move only some', async ({ page, bff }) => {
  const { store, one, three, maria, tomas, lia, noah } = seed(bff);
  store.seat(noah, three);
  await page.goto(SEATING);
  // The drop target sits low on the canvas; bring it into view first so the drag doesn't depend on
  // the page header's height (taller since SEAT-10 added the caterer CSV button).
  await table(page, 'Corner').scrollIntoViewIfNeeded();

  await table(page, 'Garden').getByRole('button', { name: isolated('Maria Rivera') }).dragTo(table(page, 'Corner'), HEADER);
  const refusal = table(page, 'Corner').getByRole('alert');
  await expect(refusal).toContainText(isolated('Table 3 · Corner has 2 free seats; The Riveras are 3.'));
  expect(store.guests.get(maria)?.tableId).toBe(one);
  expect(store.guests.get(lia)?.tableId).toBeNull();

  // Move only some: Maria (checked) and Lia.
  await refusal.getByRole('button', { name: 'Move only some…' }).click();
  const dialog = page.getByRole('dialog', { name: isolated('Who from The Riveras moves to Table 3 · Corner?') });
  await expect(dialog.getByRole('checkbox', { name: isolated('Maria Rivera') })).toBeChecked();
  await dialog.getByRole('checkbox', { name: isolated('Lia Rivera') }).check();
  await dialog.getByRole('button', { name: 'Move 2 guests' }).click();
  await expect.poll(() => [maria, lia].map((id) => store.guests.get(id)?.tableId)).toEqual([three, three]);
  expect(store.guests.get(tomas)?.tableId).toBe(one);

  // Tomas to the full table: refused; "Enlarge Table 3 to 4" raises it and moves him.
  await table(page, 'Garden').getByRole('button', { name: isolated('Tomas Rivera') }).dragTo(table(page, 'Corner'), HEADER);
  await expect(table(page, 'Corner').getByRole('alert')).toContainText(isolated('has no free seats; The Riveras are 1.'));
  await table(page, 'Corner').getByRole('button', { name: isolated('Enlarge Table 3 · Corner to 4') }).click();
  await expect.poll(() => store.guests.get(tomas)?.tableId).toBe(three);
  expect(store.tables.get(three)?.capacity).toBe(4);
  await expect(table(page, 'Corner')).toContainText('4 / 4');
});
