// D-119 part c against the built SPA: "Add several guests", three school friends typed by hand
// (Enter and a pasted list), the relation type "Friends from school" created inline, one
// bulkCreateSoloGuests call, and three separate invitations in the list. Synthetic names only.
import AxeBuilder from '@axe-core/playwright';
import type { FakeGuests } from './fakeGuests';
import { CSRF_TOKEN, WEDDING_ID } from './fakeBff';
import { expect, isolated, test } from './fixtures';

const API = `/api/v1/weddings/${WEDDING_ID}`;

test('adds three school friends, each their own invitation, with the relation "Friends from school"', async ({ page, bff }) => {
  bff.addWedding();
  const guests = bff.guests.get(WEDDING_ID) as FakeGuests;

  await page.goto(`/weddings/${WEDDING_ID}/guests`);
  await page.getByRole('link', { name: 'Add several guests' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Add several guests' })).toBeVisible();
  const firstNames = page.getByRole('textbox', { name: /^First name/ });
  await expect(firstNames).toHaveCount(3);

  await firstNames.nth(0).fill('Avi');
  await firstNames.nth(0).press('Enter');
  await expect(firstNames.nth(1)).toBeFocused();
  // Two more pasted as a list into the second row.
  await page.evaluate(() => {
    const input = document.activeElement as HTMLInputElement;
    const data = new DataTransfer();
    data.setData('text/plain', 'Maya Ronen\nTal Shani');
    input.dispatchEvent(new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }));
  });
  await expect(firstNames.nth(2)).toHaveValue('Tal');
  await expect(page.getByText('3 people to add')).toBeVisible();

  const preset = page.getByRole('region', { name: 'Add them to…' });
  await preset.getByRole('button', { name: '+ New relation' }).click();
  await preset.getByRole('textbox', { name: /^New relation/ }).fill('Friends from school');
  await preset.getByRole('button', { name: 'Add relation' }).click();
  await expect(page.getByText(isolated('Adding to: Friends from school')).first()).toBeVisible();

  const axe = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
  expect(axe.violations).toEqual([]);

  await page.getByRole('button', { name: 'Add 3 guests' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Guests' })).toBeVisible();
  for (const name of ['Avi', 'Ronen, Maya', 'Shani, Tal']) {
    await expect(page.getByRole('row', { name: isolated(name) })).toContainText('Friends from school');
  }

  const [call] = bff.calls('POST', `${API}/guests/bulk-create`);
  expect(call?.csrf).toBe(CSRF_TOKEN);
  const school = [...guests.relationTypes.values()].find((type) => type.name === 'Friends from school');
  expect(call?.body).toEqual({
    guests: [
      { firstName: 'Avi', relationTypeId: school?.id },
      { firstName: 'Maya', lastName: 'Ronen', relationTypeId: school?.id },
      { firstName: 'Tal', lastName: 'Shani', relationTypeId: school?.id },
    ],
  });
  // Three invitations: each friend is a household of one.
  const added = [...guests.guests.values()].filter((guest) => guest.relationTypeId === school?.id);
  expect(added).toHaveLength(3);
  expect(new Set(added.map((guest) => guest.householdId)).size).toBe(3);
});
