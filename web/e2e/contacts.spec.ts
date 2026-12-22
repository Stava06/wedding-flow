// D-119 against the built SPA: "Add from contacts" with a .vcf file (the iPhone and desktop path;
// Playwright's Chromium has no Contact Picker), the duplicate flagged, the "Add them to…" preset,
// one bulkCreateSoloGuests call, and the new solo guests in the list. Synthetic contacts only.
import AxeBuilder from '@axe-core/playwright';
import type { FakeGuests } from './fakeGuests';
import { CSRF_TOKEN, WEDDING_ID } from './fakeBff';
import { expect, isolated, test } from './fixtures';

const API = `/api/v1/weddings/${WEDDING_ID}`;

const VCF = [
  'BEGIN:VCARD',
  'VERSION:3.0',
  'N:Cohen;Ruth;;;',
  'FN:Ruth Cohen',
  'EMAIL:ruth@example.test',
  'END:VCARD',
  'BEGIN:VCARD',
  'VERSION:3.0',
  'N:Levi;Dana;;;',
  'FN:Dana Levi',
  'TEL;TYPE=CELL:+1 555 0101',
  'EMAIL:dana@example.test',
  'END:VCARD',
  'BEGIN:VCARD',
  'VERSION:2.1',
  'N;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=D7=9B=D7=94=D7=9F;=D7=A0=D7=95=D7=A2=D7=94;;;',
  'TEL;CELL:+1 555 0102',
  'END:VCARD',
  '',
].join('\r\n');

test('adds contacts from a .vcf file as solo guests with the preset, skipping the one already invited', async ({ page, bff }) => {
  bff.addWedding();
  const guests = bff.guests.get(WEDDING_ID) as FakeGuests;
  const brideFriends = guests.addTag('Bride friends');
  const ruthHousehold = guests.addHousehold('Ruth Cohen', [{ firstName: 'Ruth', lastName: 'Cohen' }]);
  const ruth = guests.guests.get(guests.memberIds(ruthHousehold)[0] ?? '');
  if (ruth === undefined) throw new Error('fixture');
  ruth.email = 'ruth@example.test';

  await page.goto(`/weddings/${WEDDING_ID}/invitations`);
  await page.getByRole('link', { name: 'Add from contacts' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Add from contacts' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Choose from your contacts' })).toHaveCount(0);

  await page.getByLabel('Choose a contacts file (.vcf)').setInputFiles({ name: 'contacts.vcf', mimeType: 'text/vcard', buffer: Buffer.from(VCF, 'utf-8') });
  await expect(page.getByRole('heading', { name: 'Review 3 contacts' })).toBeVisible();
  await expect(page.getByText('2 of 3 selected')).toBeVisible();
  await expect(page.getByRole('checkbox', { name: 'Ruth Cohen' })).not.toBeChecked();
  await expect(page.getByText(isolated('Already on your list: Ruth Cohen'))).toBeVisible();
  await expect(page.getByRole('checkbox', { name: 'נועה כהן' })).toBeChecked();

  await page.getByRole('radio', { name: "Bride's side" }).check({ force: true });
  await page.getByRole('checkbox', { name: 'Bride friends' }).check();
  await expect(page.getByText(isolated("Adding to: Bride's side · Bride friends")).first()).toBeVisible();

  const axe = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
  expect(axe.violations).toEqual([]);

  await page.getByRole('button', { name: 'Add 2 guests' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Guests' })).toBeVisible();
  await expect(page.getByRole('row', { name: isolated('Levi, Dana') })).toBeVisible();
  await expect(page.getByRole('row', { name: isolated('כהן, נועה') })).toBeVisible();
  await expect(page.getByRole('row', { name: isolated('Levi, Dana') })).toContainText('Bride friends');

  const [call] = bff.calls('POST', `${API}/guests/bulk-create`);
  expect(call?.csrf).toBe(CSRF_TOKEN);
  expect(call?.body).toEqual({
    guests: [
      { firstName: 'Dana', lastName: 'Levi', email: 'dana@example.test', phone: '+15550101', side: 'BRIDE', tagIds: [brideFriends] },
      { firstName: 'נועה', lastName: 'כהן', phone: '+15550102', side: 'BRIDE', tagIds: [brideFriends] },
    ],
  });
  expect(bff.calls('POST', `${API}/guests/bulk-create`)).toHaveLength(1);
});
