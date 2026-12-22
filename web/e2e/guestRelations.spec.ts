// D-116 against the built SPA: a relation type of the couple's own, the side and relation of guests
// in bulk and on the guest panel, a link between two guests, and group tables that seat by them:
// the families of one side together, friends of the other side together, the linked guest with
// their partner instead of where first-fit would put them.
import type { FakeGuests } from './fakeGuests';
import type { FakeSeating } from './fakeSeating';
import { WEDDING_ID } from './fakeBff';
import { expect, isolated, test } from './fixtures';

const BASE = `/weddings/${WEDDING_ID}`;
const API = `/api/v1/weddings/${WEDDING_ID}`;
const PARTY = { id: 'tag-party', name: 'Party' };

test('relations and a link group the new tables: one side and relation together, the linked guest with their partner', async ({ page, bff }) => {
  bff.addWedding();
  const guests = bff.guests.get(WEDDING_ID) as FakeGuests;
  const seating = bff.seating.get(WEDDING_ID) as FakeSeating;
  // Synthetic guests; the seating fake gets the same ids, so its group tables read their relations.
  const ids: Record<string, string> = {};
  const households: Record<string, string> = {};
  for (const [last, firsts] of [
    ['Levi', ['Ruth', 'Dan']],
    ['Cohen', ['Avi', 'Tamar']],
    ['Peretz', ['Noa', 'Gil']],
    ['Mizrahi', ['Yael', 'Omer']],
    ['Biton', ['Lior']],
  ] as const) {
    const household = guests.addHousehold(`The ${last}s`, firsts.map((firstName) => ({ firstName, lastName: last })));
    households[last] = household;
    guests.memberIds(household).forEach((id, i) => {
      const first = firsts[i] ?? '';
      ids[first] = id;
      seating.addGuest(first, last, `The ${last}s`, { guestId: id, householdId: household, tags: [PARTY] });
    });
  }
  for (const name of ['Ruth', 'Dan', 'Noa', 'Gil']) guests.setRelation(ids[name] ?? '', { side: 'BRIDE', relation: 'FAMILY' });

  // A relation of the couple's own, counted as Friends.
  await page.goto(`${BASE}/settings`);
  await page.getByRole('tab', { name: 'Relations' }).click();
  await page.getByRole('textbox', { name: 'New relation' }).fill('Army');
  await page.getByRole('button', { name: /Counts as/ }).click();
  await page.getByRole('option', { name: 'Friends' }).click();
  await page.getByRole('button', { name: 'Add relation' }).click();
  await expect(page.getByRole('list', { name: 'Your relations' })).toContainText('Army');
  await expect(page.getByRole('list', { name: 'Your relations' })).toContainText('Friends · no guests');

  // The groom's friends, in bulk from the guest list.
  await page.goto(`${BASE}/guests`);
  for (const name of ['Cohen, Avi', 'Cohen, Tamar', 'Mizrahi, Yael', 'Mizrahi, Omer']) {
    await page.getByRole('checkbox', { name: isolated(`Select ${name}`) }).check();
  }
  await page.getByRole('button', { name: 'Set relation' }).click();
  const dialog = page.getByRole('dialog', { name: 'Set the relation of 4 guests' });
  await dialog.getByRole('radio', { name: "Groom's side" }).check({ force: true });
  await dialog.getByRole('button', { name: /Relation/ }).click();
  await page.getByRole('option', { name: 'Friends', exact: true }).click();
  await dialog.getByRole('button', { name: 'Set relation' }).click();
  await expect(dialog).toBeHidden();
  await expect(page.getByRole('row', { name: isolated('Cohen, Avi') })).toContainText("Groom's side · Friends");
  await expect(page.getByRole('row', { name: isolated('Levi, Ruth') })).toContainText("Bride's side · Family");
  expect(bff.calls('POST', `${API}/guests/bulk-relations`)[0]?.body).toEqual({
    guestIds: [ids.Avi, ids.Tamar, ids.Yael, ids.Omer],
    side: 'GROOM',
    relation: 'FRIENDS',
  });

  // Lior is the couple's army friend, and should sit near Ruth.
  await page.goto(`${BASE}/households/${households.Biton ?? ''}`);
  await page.getByRole('button', { name: isolated('Edit Lior Biton') }).click();
  const panel = page.getByRole('dialog', { name: isolated('Edit Lior Biton') });
  await panel.getByRole('radio', { name: 'Both sides' }).check({ force: true });
  await panel.getByRole('button', { name: /Relation/ }).click();
  await page.getByRole('option', { name: 'Army' }).click();
  await panel.getByRole('textbox', { name: 'Find a guest' }).fill('Ruth');
  await panel.getByRole('textbox', { name: 'Why (optional)' }).fill('Best friends');
  await panel.getByRole('button', { name: isolated('Seat near Ruth Levi') }).click();
  await expect(panel.getByRole('list', { name: isolated('Guests to seat near Lior Biton') })).toContainText('Ruth Levi · Best friends');
  await panel.getByRole('button', { name: 'Save changes' }).click();
  await expect(panel).toBeHidden();
  await expect(page.getByRole('row', { name: isolated('Lior Biton') })).toContainText('Both sides · Army');

  // Group tables for everyone at the party, six to a table.
  await page.goto(`${BASE}/seating`);
  await page.getByRole('combobox', { name: 'Tag' }).selectOption(PARTY.id);
  await page.getByRole('button', { name: isolated('New table(s) for Party') }).click();
  const group = page.getByRole('dialog', { name: isolated('New table for Party') });
  await group.getByRole('spinbutton', { name: /^Seats per table/ }).fill('6');
  await group.getByRole('button', { name: 'Create 2 tables' }).click();
  await expect(page.getByRole('status').filter({ hasText: 'created' }).first()).toContainText('9 guests seated');

  // The bride's family and Lior (linked to Ruth) at one table; the groom's friends at the other.
  const first = page.getByRole('region', { name: isolated('Table 1 · Party 1') });
  const second = page.getByRole('region', { name: isolated('Table 2 · Party 2') });
  for (const name of ['Ruth Levi', 'Dan Levi', 'Noa Peretz', 'Gil Peretz', 'Lior Biton']) await expect(first).toContainText(isolated(name));
  for (const name of ['Avi Cohen', 'Tamar Cohen', 'Yael Mizrahi', 'Omer Mizrahi']) await expect(second).toContainText(isolated(name));
});

// D-122 (b): the household page's Relation section sets every member at once; a mixed part asks first.
test('the household page sets the relation of every member at once', async ({ page, bff }) => {
  bff.addWedding();
  const guests = bff.guests.get(WEDDING_ID) as FakeGuests;
  const household = guests.addHousehold('The Levis', [
    { firstName: 'Ruth', lastName: 'Levi' },
    { firstName: 'Dan', lastName: 'Levi' },
  ]);
  const [ruth = '', dan = ''] = guests.memberIds(household);
  guests.setRelation(ruth, { side: 'BRIDE', relation: 'FAMILY' });
  guests.setRelation(dan, { side: 'GROOM', relation: 'FAMILY' });

  await page.goto(`${BASE}/households/${household}`);
  const section = page.getByRole('region', { name: 'Relation' });
  await expect(section.getByRole('radio', { name: 'Mixed' })).toBeChecked();
  await section.getByRole('radio', { name: 'Both sides' }).check({ force: true });
  await section.getByRole('button', { name: 'Save relation' }).click();
  const confirm = page.getByRole('alertdialog', { name: "Replace the members' relation?" });
  await expect(confirm).toContainText('This replaces the relation of 2 members.');
  await confirm.getByRole('button', { name: 'Save relation' }).click();
  await expect(page.getByRole('row', { name: isolated('Ruth Levi') })).toContainText('Both sides · Family');
  await expect(page.getByRole('row', { name: isolated('Dan Levi') })).toContainText('Both sides · Family');
  expect(bff.calls('POST', `${API}/guests/bulk-relations`)[0]?.body).toEqual({ guestIds: [ruth, dan], side: 'BOTH' });
  await expect(section.getByRole('radio', { name: 'Mixed' })).toHaveCount(0);
});
