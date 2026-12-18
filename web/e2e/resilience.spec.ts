// What happens while code or data is slow or missing: the invite token leaves the address bar
// before anything else, and a lazy route whose chunk can't load shows a friendly page (UX.md §4).
import AxeBuilder from '@axe-core/playwright';
import { expect, test } from './fixtures';
import { INVITE_TOKEN, WEDDING_ID } from './fakeBff';

test('removes the invite token from the URL before any request and without waiting for a chunk', async ({ page, bff }) => {
  bff.addWedding({ myRole: 'VIEWER' });
  bff.inviteTokens.set(INVITE_TOKEN, { weddingId: WEDDING_ID, role: 'OWNER' });

  // The entry's own scripts are the ones index.html names; every other chunk is lazy.
  const html = await (await page.request.get('/')).text();
  const entry = new Set(html.match(/\/assets\/[^"]+\.js/g) ?? []);
  expect(entry.size).toBeGreaterThan(0);
  const isLazyChunk = (path: string) => path.startsWith('/assets/') && path.endsWith('.js') && !entry.has(path);

  // Hold back getMe and every lazy chunk until the URL is checked (registered after the fake, so
  // they run first). If stripping the token needed either, the check below would time out.
  const scripts: string[] = [];
  page.on('request', (request) => {
    if (request.resourceType() === 'script') scripts.push(new URL(request.url()).pathname);
  });
  let releaseMe: () => void = () => undefined;
  const meHeld = new Promise<void>((resolve) => (releaseMe = resolve));
  let meAnswered = false;
  let releaseChunks: () => void = () => undefined;
  const chunksHeld = new Promise<void>((resolve) => (releaseChunks = resolve));
  await page.route(
    (url) => url.pathname === '/api/v1/users/me',
    async (route) => {
      await meHeld;
      meAnswered = true;
      await route.fallback();
    },
  );
  await page.route(
    (url) => isLazyChunk(url.pathname),
    async (route) => {
      await chunksHeld;
      await route.fallback();
    },
  );

  await page.goto(`/invite#${INVITE_TOKEN}`, { waitUntil: 'commit' });
  await page.waitForFunction(() => window.location.hash === '' && sessionStorage.getItem('wf.invite') !== null, undefined, {
    timeout: 2_000,
  });
  expect(meAnswered).toBe(false); // the fragment was gone before the first API answer
  expect(page.url()).not.toContain(INVITE_TOKEN);
  await expect(page.getByRole('heading', { level: 1, name: 'Co-owner invite' })).toBeVisible();
  // /invite is in the main chunk: no lazy chunk was needed to render it.
  expect(scripts.filter(isLazyChunk)).toEqual([]);

  releaseChunks();
  releaseMe();
  await expect(page).toHaveURL(`/weddings/${WEDDING_ID}`);
  expect(bff.calls('POST', '/api/v1/member-invites/acceptance').map((c) => c.body)).toEqual([{ token: INVITE_TOKEN }]);
});

for (const theme of ['light', 'dark'] as const) {
  test(`a lazy route whose chunk fails to load shows "This page couldn't load" with Reload (${theme})`, async ({ page, bff }) => {
    bff.addWedding();
    await page.addInitScript((value) => {
      localStorage.setItem('wf.theme', value);
    }, theme);
    const isSettingsChunk = (url: URL) => /\/assets\/SettingsPage-[^/]+\.js$/.test(url.pathname);
    await page.route(isSettingsChunk, (route) => route.abort('failed'));

    await page.goto(`/weddings/${WEDDING_ID}/settings`);
    await expect(page.getByRole('heading', { level: 1, name: "This page couldn't load" })).toBeVisible();
    await expect(page.getByText('A newer version of WeddingFlow may be available. Reload the page to get it.')).toBeVisible();
    await expect(page.getByText(/Unexpected Application Error|dynamically imported module/)).toHaveCount(0);
    // Rendered in place of the page, so the wedding shell and its navigation stay usable.
    await expect(page.getByRole('navigation', { name: 'Wedding', exact: true })).toBeVisible();

    const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
    expect(results.violations.map((v) => v.id)).toEqual([]);

    // The chunk is back (the new deploy is reachable): Reload shows the page.
    await page.unroute(isSettingsChunk);
    await page.getByRole('button', { name: 'Reload' }).click();
    await expect(page.getByRole('heading', { level: 1, name: 'Settings' })).toBeVisible();
  });
}
