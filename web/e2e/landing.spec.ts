// The public product site at `/` (LandingPage.tsx) in a real browser on the production CSP: axe in
// English and Hebrew, light and dark; nothing past the screen edge; the phone menu; the collage's
// pause button; reduced motion; and the session probe (a signed-in visitor goes to the app).
import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';
import { expect, test } from './fixtures';

const WCAG_TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'];
const LOGIN_PATH = '/oauth2/authorization/keycloak';

async function useHebrew(page: Page) {
  await page.addInitScript(() => {
    localStorage.setItem('wf.locale', 'he');
  });
}

async function expectNoHorizontalOverflow(page: Page) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(0);
}

const CASES = [
  { locale: 'en', scheme: 'light', title: 'Wedding planning app for couples' },
  { locale: 'en', scheme: 'dark', title: 'Wedding planning app for couples' },
  { locale: 'he', scheme: 'light', title: 'אפליקציה לתכנון חתונה לזוגות' },
  { locale: 'he', scheme: 'dark', title: 'אפליקציה לתכנון חתונה לזוגות' },
] as const;

for (const { locale, scheme, title } of CASES) {
  test(`the landing page passes axe (${locale}, ${scheme})`, async ({ page, bff }) => {
    bff.signedIn = false;
    if (locale === 'he') await useHebrew(page);
    await page.emulateMedia({ colorScheme: scheme });
    await page.goto('/');
    await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible();
    await expect(page.locator('html')).toHaveAttribute('dir', locale === 'he' ? 'rtl' : 'ltr');
    // Every lazy screenshot in, so axe checks the whole page.
    await page.evaluate(async () => {
      for (let y = 0; y < document.documentElement.scrollHeight; y += 600) {
        window.scrollTo(0, y);
        await new Promise((resolve) => setTimeout(resolve, 20));
      }
    });
    const results = await new AxeBuilder({ page }).withTags(WCAG_TAGS).analyze();
    expect(results.violations).toEqual([]);
  });
}

test('the landing page says what it is and links both actions to sign-in', async ({ page, bff }) => {
  bff.signedIn = false;
  await page.goto('/');
  await expect(page).toHaveTitle(/WeddingFlow/);
  await expect(page.locator('meta[name="description"]')).toHaveAttribute('content', /.+/);
  const hero = page.locator('section.hero');
  await expect(hero.getByText(/1,000 guests and 100 tables/)).toBeVisible();
  await expect(hero.getByRole('link', { name: 'Create your wedding' })).toHaveAttribute('href', LOGIN_PATH);
  await expect(hero.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', LOGIN_PATH);
  for (const id of ['guests', 'invitations', 'seating', 'questions']) {
    await expect(page.locator(`section#${id} h2`)).toBeVisible();
  }
  await expectNoHorizontalOverflow(page);
});

test('the landing page fits a phone in both languages', async ({ page, bff }) => {
  bff.signedIn = false;
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/');
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
  await expectNoHorizontalOverflow(page);
  await useHebrew(page);
  await page.reload();
  await expect(page.getByRole('heading', { level: 1, name: 'אפליקציה לתכנון חתונה לזוגות' })).toBeVisible();
  await expectNoHorizontalOverflow(page);
});

test('the phone menu opens, says its state, keeps Tab out of the page behind it, and closes on Escape and on a row', async ({ page, bff }) => {
  bff.signedIn = false;
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/');
  const toggle = page.getByRole('button', { name: 'Menu' });
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await toggle.click();
  await expect(toggle).toHaveAttribute('aria-expanded', 'true');
  const sheet = page.locator('#landing-menu');
  await expect(sheet.getByRole('link', { name: 'Create your wedding' })).toBeVisible();
  // The page behind the full-screen sheet is inert: Tab only ever lands in the header or the sheet.
  for (let i = 0; i < 12; i++) {
    await page.keyboard.press('Tab');
    expect(await page.evaluate(() => document.activeElement?.closest('header') !== null || document.activeElement === document.body)).toBe(true);
  }
  await page.keyboard.press('Escape');
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await expect(sheet).toBeHidden();
  await expect(toggle).toBeFocused();
  await expect(page.locator('main')).toHaveJSProperty('inert', false);

  // Widening the window past the phone layout closes an open menu, so nothing stays inert.
  await toggle.click();
  await expect(page.locator('main')).toHaveJSProperty('inert', true);
  await page.setViewportSize({ width: 1280, height: 844 });
  await expect(page.locator('main')).toHaveJSProperty('inert', false);
  await expect(page.locator('footer')).toHaveJSProperty('inert', false);
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');

  await toggle.click();
  await sheet.getByRole('link', { name: 'Seating' }).click();
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await expect(page).toHaveURL(/#seating$/);
});

test('a signed-in visitor goes from the landing page to the app', async ({ page, bff }) => {
  bff.addWedding();
  await page.goto('/');
  await expect(page).not.toHaveURL(/\/$/);
  await expect(page.getByRole('heading', { level: 1, name: 'Wedding planning app for couples' })).toHaveCount(0);
});

test.describe('with motion on', () => {
  test.use({ motion: 'on' });

  test('the collage cycles behind a pause button that says what it does', async ({ page, bff }) => {
    bff.signedIn = false;
    await page.emulateMedia({ reducedMotion: 'no-preference' });
    await page.goto('/');
    const pause = page.getByRole('button', { name: 'Pause the screens' });
    await expect(pause).toBeVisible();
    await pause.click();
    await expect(page.getByRole('button', { name: 'Play the screens' })).toBeVisible();
    await page.getByRole('button', { name: 'Play the screens' }).click();
    await expect(page.getByRole('button', { name: 'Pause the screens' })).toBeVisible();
  });

  test('reduced motion keeps the collage and the list still, and hides nothing', async ({ page, bff }) => {
    bff.signedIn = false;
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await page.goto('/');
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Pause the screens' })).toBeHidden();
    await expect(page.locator('.collage__set.is-on')).toHaveCount(1);
    const opacity = await page.locator('.hero__text').evaluate((el) => getComputedStyle(el.firstElementChild ?? el).opacity);
    expect(opacity).toBe('1');
    await page.locator('#guests').scrollIntoViewIfNeeded();
    await expect(page.locator('#guests .marquee li').first()).toBeVisible();
  });
});
