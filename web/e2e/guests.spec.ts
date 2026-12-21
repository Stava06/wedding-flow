// The main slice 7.3 flows against the built SPA (D-70): households and guests, bulk tag and move,
// the CSV export download, the import wizard, and what a VIEWER sees.
import { readFile } from 'node:fs/promises';
import { expect, isolated, test } from './fixtures';
import { CSRF_TOKEN, WEDDING_ID } from './fakeBff';

const GUESTS = `/weddings/${WEDDING_ID}/guests`;

test('adds a household with members, tags guests in bulk and moves one', async ({ page, bff }) => {
  bff.addWedding();
  const store = bff.guests.get(WEDDING_ID);
  const cohens = store?.addHousehold('The Cohens', [{ firstName: 'Avi', lastName: 'Cohen' }]);
  await page.goto(GUESTS);
  await expect(page.getByRole('row', { name: isolated('Cohen, Avi') })).toBeVisible();

  await page.getByRole('link', { name: 'Add family / group' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Add family / group' })).toBeVisible();
  await page.getByRole('textbox', { name: /^Display name/ }).fill('The Levi family');
  const first = page.getByRole('group', { name: 'Member 1' });
  await first.getByRole('textbox', { name: /^First name/ }).fill('Ruth');
  await first.getByRole('textbox', { name: /^Last name/ }).fill('Levi');
  await page.getByRole('button', { name: 'Add another member' }).click();
  const second = page.getByRole('group', { name: 'Member 2' });
  await expect(second.getByRole('textbox', { name: /^Last name/ })).toHaveValue('Levi'); // pre-filled (3.3.7)
  await second.getByRole('textbox', { name: /^First name/ }).fill('Noa');
  await second.getByRole('radio', { name: 'Infant' }).check({ force: true });
  await page.getByRole('button', { name: 'Create household' }).click();

  await expect(page.getByRole('heading', { level: 1, name: 'The Levi family' })).toBeVisible();
  await expect(page.getByRole('row', { name: isolated('Noa Levi') })).toContainText('Infant');
  const [create] = bff.calls('POST', `/api/v1/weddings/${WEDDING_ID}/households`);
  expect(create?.csrf).toBe(CSRF_TOKEN);
  expect(create?.body).toMatchObject({ displayName: 'The Levi family', guests: [{ firstName: 'Ruth' }, { firstName: 'Noa', ageGroup: 'INFANT', needsSeat: false }] });

  await page.getByRole('link', { name: 'Guests' }).first().click();
  await page.getByRole('checkbox', { name: 'Select all 3 on this page' }).check();
  await page.getByRole('button', { name: 'Add tag' }).click();
  const dialog = page.getByRole('dialog', { name: 'Add a tag to 3 guests' });
  await dialog.getByRole('textbox', { name: /^Or create a new tag/ }).fill('University');
  await dialog.getByRole('button', { name: 'Add tag' }).click();
  await expect(dialog).toBeHidden();
  await expect(page.getByRole('row', { name: isolated('Levi, Ruth') }).getByText('University')).toBeVisible();

  await page.getByRole('checkbox', { name: isolated('Select Cohen, Avi') }).check();
  await page.getByRole('button', { name: 'Move to household…' }).click();
  const move = page.getByRole('dialog', { name: 'Move 1 guest to another household' });
  await move.getByRole('radio', { name: 'The Levi family' }).check({ force: true });
  await move.getByRole('button', { name: 'Move 1 guest' }).click();
  await expect(move).toBeHidden();
  await expect(page.getByRole('row', { name: isolated('Cohen, Avi') }).getByRole('link', { name: 'The Levi family' })).toBeVisible();
  expect(bff.calls('POST', `/api/v1/weddings/${WEDDING_ID}/guests/move`)[0]?.body).toMatchObject({
    guests: [{ fromHouseholdId: cohens, version: 1 }],
  });
});

test('exports the guest list as a CSV download with a BOM, also on an archived wedding', async ({ page, bff }) => {
  bff.addWedding({ status: 'ARCHIVED', archivedAt: '2027-07-21T00:00:00Z', myRole: 'EDITOR' });
  bff.guests.get(WEDDING_ID)?.addHousehold('The Levi family', [{ firstName: 'Ruth', lastName: 'Levi' }]);
  await page.goto(GUESTS);
  await expect(page.getByRole('row', { name: isolated('Levi, Ruth') })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Add family / group' })).toHaveCount(0);

  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Export CSV' }).click();
  const file = await download;
  expect(file.suggestedFilename()).toMatch(/^guests-\d{4}-\d{2}-\d{2}\.csv$/);
  const path = await file.path();
  const bytes = await readFile(path);
  expect([...bytes.subarray(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);
  expect(bytes.subarray(3).toString('utf8')).toContain('The Levi family,Ruth,Levi');
});

test('imports a CSV: preview with an error and a duplicate, exclude, commit once', async ({ page, bff }) => {
  bff.addWedding();
  bff.guests.get(WEDDING_ID)?.addHousehold('The Levi family', [{ firstName: 'Ruth', lastName: 'Levi' }]);
  await page.goto(GUESTS);
  await page.getByRole('link', { name: 'Import CSV' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Import guests' })).toBeVisible();

  const csv = 'household,first_name,last_name,phone,tags\nThe Cohens,Avi,Cohen,+972501234567,Family;Work\nThe Cohens,Dana,Cohen,0501234567,\nThe Levis,Ruth,Levi,,\n';
  await page.getByLabel('CSV file').setInputFiles({ name: 'guests.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) });
  await page.getByRole('button', { name: 'Upload and check' }).click();

  await expect(page.getByText(isolated('3 rows · 2 ready · 1 with errors · 1 possible duplicate'))).toBeVisible();
  await expect(page.getByText(/^phone: Enter a phone number in international format/)).toBeVisible();
  await expect(page.getByText(isolated('Looks like Ruth Levi (already in your list)'))).toBeVisible();
  await expect(page.getByRole('checkbox', { name: 'Row 2 excluded' })).toBeDisabled();
  await page.getByRole('checkbox', { name: 'Exclude row 3' }).check();
  await page.getByRole('tab', { name: 'Errors (1)' }).click();
  await expect(page.getByRole('row')).toHaveCount(2);

  await page.reload(); // the excluded rows survive a reload (sessionStorage, numbers only)
  await expect(page.getByRole('checkbox', { name: 'Exclude row 3' })).toBeChecked();
  await page.getByRole('button', { name: 'Import 1 row' }).click();
  await expect(page.getByText(/Imported 1 guest in 1 invitation\. 2 rows were skipped\. 2 new tags were created\./)).toBeVisible();

  const store = bff.guests.get(WEDDING_ID);
  expect(store?.commitKeys.size).toBe(1);
  const [commit] = bff.calls('POST', `/api/v1/weddings/${WEDDING_ID}/imports/${[...(store?.imports.keys() ?? [])][0] ?? ''}/commit`);
  expect(commit?.body).toEqual({ version: 1, excludedRows: [3] });

  await page.getByRole('link', { name: 'Go to guest list' }).click();
  await expect(page.getByRole('row', { name: isolated('Cohen, Avi') })).toContainText('Family');
});

test('a VIEWER reads the list and the household but gets no actions', async ({ page, bff }) => {
  bff.addWedding({ myRole: 'VIEWER' });
  bff.guests.get(WEDDING_ID)?.addHousehold('The Levi family', [
    { firstName: 'Ruth', lastName: 'Levi' },
    { firstName: 'Dan', lastName: 'Levi' },
  ]);
  await page.goto(GUESTS);
  await expect(page.getByRole('row', { name: isolated('Levi, Ruth') })).toBeVisible();
  for (const name of ['Add guest', 'Add family / group', 'Import CSV']) await expect(page.getByRole('link', { name })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Export CSV' })).toHaveCount(0);
  await expect(page.getByRole('checkbox')).toHaveCount(0);

  await page.getByRole('link', { name: 'The Levi family' }).first().click();
  await expect(page.getByRole('heading', { level: 1, name: 'The Levi family' })).toBeVisible();
  await expect(page.getByRole('textbox')).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Delete household…' })).toHaveCount(0);
  await page.getByRole('button', { name: isolated('View Ruth Levi') }).click();
  await expect(page.getByRole('dialog')).toContainText('Ruth');

  await page.goto(`/weddings/${WEDDING_ID}/import`);
  await expect(page.getByText("You don't have permission to import guests.")).toBeVisible();
});

test('adds a solo guest with no household wording, then a family member makes it a family (D-112)', async ({ page, bff }) => {
  bff.addWedding();
  await page.goto(GUESTS);
  await page.getByRole('link', { name: 'Add guest' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Add guest' })).toBeVisible();
  await expect(page.getByRole('main')).not.toContainText(/household/i);
  await page.getByRole('textbox', { name: /^First name/ }).fill('Dana');
  await page.getByRole('textbox', { name: /^Last name/ }).fill('Levi');
  await page.getByRole('textbox', { name: /^Email/ }).fill('dana@example.test');
  await page.getByRole('button', { name: 'Add guest' }).click();

  await expect(page.getByRole('heading', { level: 1, name: 'Dana Levi' })).toBeVisible();
  const [create] = bff.calls('POST', `/api/v1/weddings/${WEDDING_ID}/households`);
  expect(create?.body).toMatchObject({ contactEmail: 'dana@example.test', guests: [{ firstName: 'Dana', lastName: 'Levi', email: 'dana@example.test' }] });
  expect((create?.body as Record<string, unknown>).displayName ?? '').toBe('');
  await expect(page.getByRole('heading', { level: 2, name: 'Invitation details' })).toBeVisible();
  await expect(page.getByRole('main')).not.toContainText(/household/i);

  await page.getByRole('link', { name: 'Guests' }).first().click();
  await expect(page.getByRole('row', { name: isolated('Levi, Dana') }).getByRole('link', { name: isolated('On their own: open Levi, Dana') })).toBeVisible();
  await expect(page.getByRole('main')).not.toContainText(/household/i);
  await page.getByRole('link', { name: isolated('On their own: open Levi, Dana') }).click();

  await page.getByRole('button', { name: 'Add a family member' }).click();
  const dialog = page.getByRole('dialog', { name: 'Add a family member' });
  await dialog.getByRole('textbox', { name: /^First name/ }).fill('Omer');
  await dialog.getByRole('button', { name: 'Add member' }).click();
  await expect(dialog).toBeHidden();
  await expect(page.getByRole('heading', { level: 2, name: 'Members (2)' })).toBeVisible();
  await expect(page.getByRole('heading', { level: 2, name: 'Household details' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Delete household…' })).toBeVisible();
});
