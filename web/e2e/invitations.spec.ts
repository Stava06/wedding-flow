// The slice 7.4 flows against the built SPA (D-70): send to a selection with its preflight and
// result, the delivery states, copy link (clipboard), revoke and regenerate, the household
// editor's invitation section, what a VIEWER sees, and a COMPLETED wedding (INV-7).
import type { FakeBff } from './fakeBff';
import { WEDDING_ID } from './fakeBff';
import { expect, isolated, test } from './fixtures';

const INVITATIONS = `/weddings/${WEDDING_ID}/invitations`;

/** Three households: two with a contact email, one without. Returns their ids. */
function seed(bff: FakeBff, overrides: Parameters<FakeBff['addWedding']>[0] = {}) {
  bff.addWedding(overrides);
  const store = bff.guests.get(WEDDING_ID);
  if (store === undefined) throw new Error('no guest store');
  const withEmail = (id: string, email: string) => {
    const household = store.households.get(id);
    if (household !== undefined) store.households.set(id, { ...household, contactEmail: email });
    return id;
  };
  const levi = withEmail(store.addHousehold('The Levi family', [{ firstName: 'Ruth', lastName: 'Levi' }, { firstName: 'Dan', lastName: 'Levi' }]), 'ruth@example.test');
  const cohens = withEmail(store.addHousehold('The Cohens', [{ firstName: 'Avi', lastName: 'Cohen' }]), 'avi@example.test');
  const smiths = store.addHousehold('The Smiths', [{ firstName: 'Jo', lastName: 'Smith' }]);
  return { levi, cohens, smiths };
}

test('sends to a selection once, shows the delivery states, copies, revokes and regenerates links', async ({ page, bff, context }) => {
  await context.grantPermissions(['clipboard-read', 'clipboard-write']);
  const { levi, cohens } = seed(bff);
  const invitations = bff.invitations.get(WEDDING_ID);
  await page.goto(INVITATIONS);
  await expect(page.getByRole('row', { name: isolated('The Levi family') })).toContainText('Not sent');
  await expect(page.getByRole('row', { name: isolated('The Smiths') })).toContainText('No email');

  await page.getByRole('checkbox', { name: 'Select all 3 on this page' }).check();
  await page.getByRole('button', { name: 'Send email…' }).click();
  const dialog = page.getByRole('dialog', { name: 'Send invitation emails' });
  await expect(dialog).toContainText('2 households will get the invitation email.');
  await expect(dialog).toContainText('1 has no email. Add an email or copy their link.');
  await dialog.getByRole('button', { name: 'Send 2 emails' }).click();
  const result = page.getByRole('dialog', { name: 'Invitations queued' });
  await expect(result).toContainText('2 emails queued.');
  await result.getByRole('button', { name: 'Close' }).click();
  await expect(page.getByRole('row', { name: isolated('The Levi family') })).toContainText('Sending');
  const sends = bff.calls('POST', `/api/v1/weddings/${WEDDING_ID}/invitations/send`);
  expect(sends).toHaveLength(1);
  expect((sends[0]?.body as { invitationIds: string[] }).invitationIds).toHaveLength(2);
  expect(invitations?.sendKeys.size).toBe(1);

  // The delivery outcomes arrive; the next refetch shows them.
  invitations?.deliver(levi, 'SENT');
  invitations?.deliver(cohens, { failure: 'INVALID_RECIPIENT' });
  await page.reload();
  await expect(page.getByRole('row', { name: isolated('The Levi family') })).toContainText('Sent');
  const failed = page.getByRole('row', { name: isolated('The Cohens') });
  await expect(failed).toContainText('Failed');
  await expect(failed).toContainText("The address doesn't exist or can't receive mail.");

  // Copy link: the clipboard gets the URL; it is announced and shown for manual copying.
  await page.getByRole('button', { name: isolated('Actions for The Levi family') }).click();
  await page.getByRole('menuitem', { name: 'Copy link' }).click();
  const copy = page.getByRole('dialog', { name: isolated('Link for The Levi family') });
  await expect(copy.getByRole('textbox', { name: 'Invitation link' })).toHaveValue(/\/rsvp#E2eRsvpToken1/);
  await expect(copy).toContainText('Link copied to the clipboard.');
  expect(await page.evaluate(() => navigator.clipboard.readText())).toMatch(/\/rsvp#E2eRsvpToken1/);
  await copy.getByRole('button', { name: 'Close' }).click();
  await expect(page.getByText(/E2eRsvpToken/)).toHaveCount(0);

  // Revoke, then regenerate the revoked link and copy the new one.
  await page.getByRole('button', { name: isolated('Actions for The Cohens') }).click();
  await page.getByRole('menuitem', { name: 'Revoke link…' }).click();
  await page.getByRole('alertdialog', { name: isolated('Revoke the link for The Cohens?') }).getByRole('button', { name: 'Revoke link' }).click();
  await expect(failed).toContainText('Revoked');
  await page.getByRole('button', { name: isolated('Actions for The Cohens') }).click();
  await page.getByRole('menuitem', { name: 'Regenerate link…' }).click();
  await page.getByRole('alertdialog', { name: isolated('Regenerate the link for The Cohens?') }).getByRole('button', { name: 'Regenerate link' }).click();
  await page.getByRole('dialog', { name: isolated('New link for The Cohens') }).getByRole('button', { name: 'Copy new link' }).click();
  await expect(page.getByRole('dialog', { name: isolated('Link for The Cohens') }).getByRole('textbox', { name: 'Invitation link' })).toHaveValue(/\/rsvp#E2eRsvpToken2/);
  expect(invitations?.reveals).toEqual(['1', '2']);
});

test('the household editor shows the invitation and its actions', async ({ page, bff }) => {
  const { levi } = seed(bff);
  await page.goto(`/weddings/${WEDDING_ID}/households/${levi}`);
  const section = page.getByRole('region', { name: 'Invitation' });
  await expect(section).toContainText('Not sent');
  await section.getByRole('button', { name: 'Send email…' }).click();
  const dialog = page.getByRole('dialog', { name: 'Send invitation emails' });
  await dialog.getByRole('button', { name: 'Send 1 email' }).click();
  await page.getByRole('dialog', { name: 'Invitations queued' }).getByRole('button', { name: 'Close' }).click();
  await expect(section).toContainText('Sending');
  await expect(section).toContainText('Dec 17, 2026');
});

test('a VIEWER reads the invitations but gets no selection or actions', async ({ page, bff }) => {
  seed(bff, { myRole: 'VIEWER' });
  await page.goto(INVITATIONS);
  await expect(page.getByRole('row', { name: isolated('The Levi family') })).toContainText('Not sent');
  await expect(page.getByRole('checkbox', { name: /^Select/ })).toHaveCount(0);
  await expect(page.getByRole('button', { name: /^Actions for/ })).toHaveCount(0);
});

test('a COMPLETED wedding says links no longer work and keeps only revoke', async ({ page, bff }) => {
  seed(bff, { status: 'COMPLETED', completedAt: '2026-12-16T00:00:00Z' });
  await page.goto(INVITATIONS);
  await expect(page.getByText('The wedding has taken place. Invitation links no longer work.')).toBeVisible();
  await expect(page.getByRole('checkbox', { name: /^Select/ })).toHaveCount(0);
  await page.getByRole('button', { name: isolated('Actions for The Levi family') }).click();
  await expect(page.getByRole('menuitem', { name: 'Revoke link…' })).toBeVisible();
  await expect(page.getByRole('menuitem', { name: 'Copy link' })).toHaveCount(0);
});
