// Motion on (D-117, PR #107 review): every other spec runs with `data-motion="off"`, so this one
// checks, with the real transitions, that overlays animate and still finish closing. A regression
// where React Aria waits forever on an exit transition (or an element is never removed) fails here.
import type { Locator, Page } from '@playwright/test';
import { WEDDING_ID } from './fakeBff';
import { expect, test } from './fixtures';

test.use({ motion: 'on', reducedMotion: 'no-preference' });

/**
 * The properties the element transitions with a non-zero duration (computed style, so the check
 * doesn't race the transition itself).
 */
async function transitioned(locator: Locator): Promise<string[]> {
  return locator.evaluate((element) => {
    const style = getComputedStyle(element);
    const durations = style.transitionDuration.split(',').map((value) => Number.parseFloat(value));
    return style.transitionProperty
      .split(',')
      .map((property) => property.trim())
      .filter((_, index) => (durations[index % durations.length] ?? 0) > 0);
  });
}

async function expectMotionOn(page: Page) {
  await expect(page.locator('html')).not.toHaveAttribute('data-motion', 'off');
}

test('the account menu grows in, and is removed after its exit', async ({ page, bff }) => {
  bff.addWedding();
  await page.goto(`/weddings/${WEDDING_ID}`);
  await expectMotionOn(page);
  await page.getByRole('button', { name: 'Account menu' }).click();
  const menu = page.getByRole('menu', { name: 'Account menu' });
  await expect(menu).toBeVisible();
  // The popover (the menu's parent) fades and scales from its trigger.
  const popover = menu.locator('xpath=..');
  expect(await transitioned(popover)).toEqual(expect.arrayContaining(['opacity', 'transform']));

  await page.keyboard.press('Escape');
  await expect(menu).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Account menu' })).toBeFocused();
});

test('a confirmation dialog rises in, and Cancel removes it after its exit', async ({ page, bff }) => {
  bff.addWedding();
  await page.goto(`/weddings/${WEDDING_ID}/settings/members`);
  await page.getByRole('button', { name: /^Remove/ }).click();
  const dialog = page.getByRole('alertdialog');
  await expect(dialog).toBeVisible();
  const overlay = page.locator('.wf-overlay');
  expect(await transitioned(overlay)).toContain('opacity');
  expect(await transitioned(dialog.locator('xpath=..'))).toEqual(expect.arrayContaining(['opacity', 'transform']));

  await dialog.getByRole('button', { name: 'Cancel' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(overlay).toHaveCount(0);
});

test.describe('on a phone', () => {
  test.use({ viewport: { width: 390, height: 844 }, hasTouch: true });

  test('the navigation drawer slides in, and closing removes it', async ({ page, bff }) => {
    bff.addWedding();
    await page.goto(`/weddings/${WEDDING_ID}`);
    await page.getByRole('button', { name: 'Open navigation' }).click();
    const drawer = page.getByRole('dialog', { name: 'Wedding' });
    await expect(drawer).toBeVisible();
    expect(await transitioned(page.locator('.wf-drawer'))).toContain('transform');

    await drawer.getByRole('button', { name: 'Close navigation' }).click();
    await expect(drawer).toHaveCount(0);
    await expect(page.locator('.wf-overlay')).toHaveCount(0);
  });
});

test('a dismissed toast fades out, then leaves the DOM', async ({ page, bff }) => {
  bff.addWedding();
  await page.goto(`/weddings/${WEDDING_ID}/settings/members`);
  await page.getByRole('textbox', { name: /Email address/ }).fill('sam@example.test');
  await page.getByRole('button', { name: 'Send invite' }).click();
  const notifications = page.getByRole('region', { name: 'Notifications' });
  const toast = notifications.getByRole('listitem').filter({ hasText: 'Invite sent' });
  await expect(toast).toBeVisible();

  await toast.getByRole('button', { name: 'Dismiss notification' }).click();
  await expect(toast).toHaveAttribute('data-leaving', 'true');
  await expect(toast).toHaveCount(0);
});
