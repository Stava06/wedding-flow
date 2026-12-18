// "Register users" end to end on the full local stack: a new user registers through Keycloak's own
// form, verifies the email from Mailpit, sets a password, lands in the app through the BFF, creates
// a wedding, and signs out to /signed-out (D-68). Also fails on any CSP violation or uncaught error on our origin,
// so Caddy's production headers are exercised by a real browser.
import { expect, test, type Page } from '@playwright/test';
import { MAILPIT_URL, STACK_URL } from './playwright.config';

/** The first link in the newest Mailpit message to `to` that matches `pattern`, waiting for it. */
async function linkFromMail(page: Page, to: string, pattern: RegExp): Promise<string> {
  let link: string | undefined;
  await expect
    .poll(
      async () => {
        const search = await page.request.get(`${MAILPIT_URL}/api/v1/search`, { params: { query: `to:"${to}"` } });
        const { messages } = (await search.json()) as { messages: { ID: string }[] };
        const id = messages[0]?.ID;
        if (id === undefined) return false;
        const message = (await (await page.request.get(`${MAILPIT_URL}/api/v1/message/${id}`)).json()) as { Text: string };
        link = pattern.exec(message.Text)?.[0];
        return link !== undefined;
      },
      { message: `an email to ${to} in Mailpit`, timeout: 30_000 },
    )
    .toBe(true);
  return link ?? '';
}

test('a new user registers, verifies the email, creates a wedding and signs out', async ({ page }) => {
  // Only our origin counts: Keycloak's own pages are not ours to fix (26.8's register page throws
  // because its password-policy script looks for the password field it no longer renders).
  const problems: string[] = [];
  const ours = () => page.url().startsWith(STACK_URL);
  page.on('pageerror', (error) => {
    if (ours()) problems.push(`uncaught on ${page.url()}: ${error.message}`);
  });
  page.on('console', (message) => {
    if (ours() && /Content Security Policy|Refused to/i.test(message.text())) {
      problems.push(`csp on ${page.url()}: ${message.text()}`);
    }
  });

  const runId = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 6)}`;
  const email = `smoke.${runId}@example.test`;
  const password = `smoke-${runId}-local-stack`; // ≥ 15 characters (D-43), throwaway

  // The landing page, served by Caddy with the production headers.
  const landing = await page.goto('/');
  expect(landing?.headers()['content-security-policy']).toContain("script-src 'self'");
  expect(landing?.headers()['referrer-policy']).toBe('no-referrer');
  await expect(page.getByRole('heading', { level: 1, name: 'Plan your wedding together' })).toBeVisible();

  // "Create account" starts the BFF login; Keycloak's login page links to its registration form.
  await page.getByRole('link', { name: 'Create account' }).click();
  await page.getByRole('link', { name: 'Register' }).click();
  await page.locator('#email').fill(email);
  await page.locator('#firstName').fill('Smoke');
  await page.locator('#lastName').fill('Tester');
  // No password field here: with verifyEmail on, Keycloak 26.8 asks for the password only after
  // the address is verified, so nobody can pre-register someone else's address with a password.
  await expect(page.locator('#password')).toHaveCount(0);
  await page.getByRole('button', { name: 'Register' }).click();

  // Keycloak holds the login until the link in the email is followed.
  await expect(page.getByText(/verify your email/i).first()).toBeVisible();
  const verify = await linkFromMail(page, email, /https?:\/\/\S+\/login-actions\/action-token\?\S+/);
  await page.goto(verify);

  // Then it asks for the password (D-43: at least 15 characters).
  await page.locator('#password-new').fill(password);
  await page.locator('#password-confirm').fill(password);
  await page.getByRole('button', { name: 'Submit' }).click();

  // Back through the BFF callback to /app, which sends a user without weddings to /weddings/new.
  await expect(page).toHaveURL(`${STACK_URL}/weddings/new`, { timeout: 30_000 });
  await expect(page.getByRole('heading', { level: 1, name: 'Create a wedding' })).toBeVisible();

  const me = await page.request.get('/api/v1/users/me');
  expect(me.status()).toBe(200);
  expect(await me.json()).toMatchObject({ user: { email, emailVerified: true }, weddings: [] });

  // Create a wedding through the real UI and API (CSRF double submit, Caddy → BFF → PostgreSQL).
  const date = new Date(Date.now() + 300 * 24 * 3600 * 1000).toISOString().slice(0, 10);
  await page.getByRole('textbox', { name: /^Partner 1 name/ }).fill('Smoke');
  await page.getByRole('textbox', { name: /^Partner 2 name/ }).fill('Test');
  await page.getByLabel(/^Wedding date/).fill(date);
  await page.getByRole('button', { name: 'Next' }).click();
  await expect(page.getByRole('heading', { level: 2, name: 'Details for guests' })).toBeVisible();
  await page.getByRole('button', { name: 'Create wedding' }).click();
  await expect(page).toHaveURL(/\/weddings\/[0-9a-f-]{36}$/);
  await expect(page.getByText(/Smoke & Test.{0,2} is ready\./).first()).toBeVisible();

  const after = (await (await page.request.get('/api/v1/users/me')).json()) as { weddings: { displayName: string; role: string }[] };
  expect(after.weddings).toEqual([expect.objectContaining({ displayName: 'Smoke & Test', role: 'OWNER' })]);

  // Sign out: the BFF ends the session, Keycloak's end-session endpoint returns to /signed-out.
  await page.getByRole('button', { name: 'Account menu' }).click();
  await page.getByRole('menuitem', { name: 'Sign out' }).click();
  await expect(page).toHaveURL(`${STACK_URL}/signed-out`, { timeout: 30_000 });
  await expect(page.getByRole('heading', { level: 1, name: "You're signed out" })).toBeVisible();
  expect((await page.request.get('/api/v1/users/me')).status()).toBe(401);

  expect(problems).toEqual([]);
});
