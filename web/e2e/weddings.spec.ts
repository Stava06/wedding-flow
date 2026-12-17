// The main slice 7.2 flows against the built SPA (D-70): create a wedding, edit with a 409 merge,
// invite a co-owner, accept an invite from /invite#<token>, and what each role sees.
import { expect, isolated, test } from './fixtures';
import { CSRF_TOKEN, INVITE_TOKEN, PARTNER_ID, WEDDING_ID } from './fakeBff';

test('creates the first wedding from the empty state and opens it', async ({ page, bff }) => {
  await page.goto('/weddings');
  await expect(page.getByText("You don't have a wedding yet")).toBeVisible();
  await page.getByRole('link', { name: 'Create wedding' }).click();

  await expect(page.getByRole('heading', { level: 1, name: 'Create a wedding' })).toBeVisible();
  await page.getByRole('button', { name: 'Next' }).click();
  await expect(page.getByRole('heading', { name: /problems? to fix/ })).toBeFocused();

  await page.getByRole('textbox', { name: /^Partner 1 name/ }).fill('Dana');
  await page.getByRole('textbox', { name: /^Partner 2 name/ }).fill('Noa');
  await expect(page.getByRole('textbox', { name: /^Wedding name/ })).toHaveValue('Dana & Noa');
  await page.getByLabel(/^Wedding date/).fill('2027-06-20');
  await page.getByRole('button', { name: 'Next' }).click();

  await expect(page.getByRole('heading', { level: 2, name: 'Details for guests' })).toBeVisible();
  await page.getByRole('textbox', { name: /^Venue name/ }).fill('Quinta do Mar');
  await page.getByRole('button', { name: 'Create wedding' }).click();

  await expect(page).toHaveURL(/\/weddings\/[0-9a-f-]{36}$/);
  await expect(page.getByText(isolated('Dana & Noa is ready.')).first()).toBeVisible();
  const [create] = bff.calls('POST', '/api/v1/weddings');
  expect(create?.csrf).toBe(CSRF_TOKEN);
  expect(create?.body).toMatchObject({
    partner1Name: 'Dana',
    partner2Name: 'Noa',
    displayName: 'Dana & Noa',
    eventDate: '2027-06-20',
    timeZone: 'Europe/Lisbon', // the browser's zone
    venueName: 'Quinta do Mar',
    currency: 'USD', // from the en-US region
    locale: 'en',
  });

  await page.goto('/weddings');
  await expect(page.getByRole('link', { name: /Dana & Noa/ })).toBeVisible();
});

test('edits the details, and on 409 merges with a co-owner’s change', async ({ page, bff }) => {
  bff.addWedding();
  await page.goto(`/weddings/${WEDDING_ID}/settings`);
  const venue = page.getByRole('textbox', { name: /^Venue name/ });
  await expect(venue).toHaveValue('Quinta do Mar');
  await venue.fill('Casa Azul');

  // Meanwhile the partner changes the venue and the start time.
  bff.editAsPartner(WEDDING_ID, { venueName: 'Quinta Velha', startTime: '17:00' });
  await page.getByRole('button', { name: 'Save changes' }).click();

  await expect(page.getByText(/Someone else changed this wedding while you were editing/)).toBeVisible();
  await expect(page.getByText(isolated('Their value: Quinta Velha'))).toBeVisible();
  await expect(venue).toHaveValue('Casa Azul');
  await expect(page.getByLabel(/^Start time/)).toHaveValue('17:00'); // only they changed it

  await page.getByRole('button', { name: 'Keep mine' }).click();
  await expect(page.getByText('We merged their changes with yours. Review and save.')).toBeVisible();
  await page.getByRole('button', { name: 'Save changes' }).click();
  await expect(page.getByText(/^Saved · /).first()).toBeVisible();

  const patches = bff.calls('PATCH', `/api/v1/weddings/${WEDDING_ID}`);
  expect(patches.map((p) => p.body)).toEqual([
    { version: 1, venueName: 'Casa Azul' },
    { version: 2, venueName: 'Casa Azul' },
  ]);
  expect(bff.weddings.get(WEDDING_ID)).toMatchObject({ venueName: 'Casa Azul', startTime: '17:00', version: 3 });
});

test('invites a co-owner and revokes the invite', async ({ page, bff }) => {
  bff.addWedding();
  await page.goto(`/weddings/${WEDDING_ID}/settings/members`);
  await expect(page.getByRole('heading', { level: 1, name: 'Members' })).toBeVisible();
  await expect(page.getByText('No pending invites.')).toBeVisible();

  await page.getByRole('textbox', { name: /^Email address/ }).fill('alex@example.test');
  await page.getByRole('button', { name: 'Send invite' }).click();
  await expect(page.getByText(isolated('alex@example.test is already a member.')).first()).toBeVisible();

  await page.getByRole('textbox', { name: /^Email address/ }).fill('sam@example.test');
  await page.getByRole('radio', { name: 'Owner' }).check();
  await page.getByRole('button', { name: 'Send invite' }).click();
  await expect(page.getByText(isolated('Invite sent to sam@example.test.')).first()).toBeVisible();
  expect(bff.calls('POST', `/api/v1/weddings/${WEDDING_ID}/member-invites`).at(-1)?.body).toEqual({
    email: 'sam@example.test',
    role: 'OWNER',
  });

  const revoke = page.getByRole('button', { name: isolated('Revoke the invite to sam@example.test') });
  await expect(revoke).toBeVisible();
  await revoke.click();
  await page.getByRole('alertdialog').getByRole('button', { name: 'Revoke' }).click();
  await expect(page.getByText('No pending invites.')).toBeVisible();
  expect(bff.invites.get(WEDDING_ID)).toEqual([]);
});

test('accepts an invite from /invite#token through sign-in, and removes the token from the URL', async ({ page, bff }) => {
  bff.addWedding({ myRole: 'VIEWER' }); // the wedding exists; the role becomes OWNER on accept
  bff.inviteTokens.set(INVITE_TOKEN, { weddingId: WEDDING_ID, role: 'OWNER' });
  bff.signedIn = false;

  await page.goto(`/invite#${INVITE_TOKEN}`);
  await expect(page.getByRole('heading', { level: 1, name: 'Co-owner invite' })).toBeVisible();
  expect(new URL(page.url()).hash).toBe('');
  expect(page.url()).not.toContain(INVITE_TOKEN);

  // Signed out: sign in, come back through /app to /invite, then the invite is accepted.
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(`/weddings/${WEDDING_ID}`);
  await expect(page.getByText(isolated("You've joined Dana & Noa as Owner.")).first()).toBeVisible();

  const accepts = bff.calls('POST', '/api/v1/member-invites/acceptance');
  expect(accepts.map((a) => a.body)).toEqual([{ token: INVITE_TOKEN }]);
  // The token went only into that body: no other request carried it.
  const elsewhere = bff.requests.filter((r) => r !== accepts[0] && JSON.stringify(r).includes(INVITE_TOKEN));
  expect(elsewhere).toEqual([]);
  expect(await page.evaluate(() => sessionStorage.getItem('wf.invite'))).toBeNull();
  expect(page.url()).not.toContain(INVITE_TOKEN);
});

test('shows the generic message for an invite that cannot be used (D-26)', async ({ page, bff }) => {
  await page.goto('/invite#AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA');
  await expect(page.getByText(/This invite can't be used with this account/)).toBeVisible();
  expect(page.url()).not.toContain('#');
  expect(bff.calls('POST', '/api/v1/member-invites/acceptance')).toHaveLength(1);
  expect(await page.evaluate(() => sessionStorage.getItem('wf.invite'))).toBeNull();
});

test.describe('role-based UI', () => {
  test('an OWNER sees every settings action', async ({ page, bff }) => {
    bff.addWedding();
    await page.goto(`/weddings/${WEDDING_ID}/settings/members`);
    await expect(page.getByRole('button', { name: 'Send invite' })).toBeVisible();
    await expect(page.getByRole('button', { name: isolated('Remove Alex Cohen…') })).toBeVisible();
    await page.getByRole('link', { name: 'Cancel or delete' }).click();
    await expect(page.getByRole('button', { name: 'Cancel wedding' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Delete wedding' })).toBeVisible();
  });

  test('an EDITOR edits details but sees no invites, role controls or danger zone', async ({ page, bff }) => {
    bff.addWedding({ myRole: 'EDITOR' });
    await page.goto(`/weddings/${WEDDING_ID}/settings`);
    await expect(page.getByRole('button', { name: 'Save changes' })).toBeVisible();
    await expect(page.getByRole('link', { name: 'Cancel or delete' })).toHaveCount(0);

    await page.goto(`/weddings/${WEDDING_ID}/settings/members`);
    await expect(page.getByRole('button', { name: 'Leave…' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Send invite' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: /^Remove/ })).toHaveCount(0);
    expect(bff.calls('GET', `/api/v1/weddings/${WEDDING_ID}/member-invites`)).toHaveLength(0);

    await page.goto(`/weddings/${WEDDING_ID}/settings/danger`);
    await expect(page.getByText("You don't have access to this page.")).toBeVisible();
    await expect(page.getByRole('button', { name: 'Cancel wedding' })).toHaveCount(0);
  });

  test('a VIEWER sees the details as text, without inputs', async ({ page, bff }) => {
    bff.addWedding({ myRole: 'VIEWER' });
    await page.goto(`/weddings/${WEDDING_ID}/settings`);
    await expect(page.getByText('You can view these settings. Owners and editors can change them.')).toBeVisible();
    await expect(page.getByText('Quinta do Mar')).toBeVisible();
    await expect(page.getByRole('textbox')).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Save changes' })).toHaveCount(0);
  });

  test('a cancelled wedding is read-only, but an OWNER can still change roles (D-47)', async ({ page, bff }) => {
    bff.addWedding({ status: 'CANCELLED', cancelledAt: '2026-12-10T10:00:00Z' });
    await page.goto(`/weddings/${WEDDING_ID}/settings`);
    await expect(page.getByText(/This wedding was cancelled on .* and is read-only\./).first()).toBeVisible();
    await expect(page.getByRole('textbox')).toHaveCount(0);

    await page.goto(`/weddings/${WEDDING_ID}/settings/members`);
    await expect(page.getByText('This wedding is read-only. You can still change roles or leave.')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Send invite' })).toHaveCount(0);
    await page.getByRole('button', { name: isolated('Role of Alex Cohen') }).click();
    await page.getByRole('option', { name: 'Owner' }).click();
    await expect(page.getByText(isolated('Alex Cohen is now Owner.')).first()).toBeVisible();
    expect(bff.calls('PATCH', `/api/v1/weddings/${WEDDING_ID}/members/${PARTNER_ID}`).map((c) => c.body)).toEqual([
      { role: 'OWNER', version: 1 },
    ]);
  });
});
