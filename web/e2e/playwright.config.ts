import { defineConfig, devices } from '@playwright/test';

// End-to-end tests of the built SPA (D-70). `vite preview` serves dist/ with the production CSP
// (csp.ts), and every BFF path is answered by an in-memory fake through Playwright's route
// interception (e2e/fakeBff.ts), so no backend runs. Run `pnpm build` first.
//
// One exception: the RTL pseudo-locale `en-XB` exists only in development builds (i18n/locale.ts),
// so rtl.spec.ts runs against the Vite dev server until the Hebrew catalog ships (then it moves to
// the built app with `he`).
const PORT = 4173;
const DEV_PORT = 5174;

export default defineConfig({
  testDir: '.',
  outputDir: '../test-results',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: 0,
  // No HTML report: CI has no artifact upload step (no new third-party action); failures print here.
  reporter: process.env.CI ? [['list'], ['github']] : 'list',
  timeout: 30_000,
  use: {
    baseURL: `http://localhost:${String(PORT)}`,
    // Deterministic dates, currency default (en-US → USD) and wedding time zone.
    locale: 'en-US',
    timezoneId: 'Europe/Lisbon',
    trace: 'retain-on-failure',
  },
  // Chromium only: the docs require no WebKit run; iOS WebKit's CSP path is covered by check:csp:browser.
  projects: [
    { name: 'chromium', testIgnore: 'rtl.spec.ts', use: { ...devices['Desktop Chrome'] } },
    {
      name: 'chromium-rtl-dev',
      testMatch: 'rtl.spec.ts',
      use: { ...devices['Desktop Chrome'], baseURL: `http://localhost:${String(DEV_PORT)}` },
    },
  ],
  webServer: [
    {
      command: `pnpm exec vite preview --port ${String(PORT)} --strictPort`,
      cwd: '..',
      url: `http://localhost:${String(PORT)}/`,
      reuseExistingServer: !process.env.CI,
      timeout: 60_000,
    },
    {
      command: `pnpm exec vite --port ${String(DEV_PORT)} --strictPort`,
      cwd: '..',
      url: `http://localhost:${String(DEV_PORT)}/`,
      reuseExistingServer: !process.env.CI,
      timeout: 60_000,
    },
  ],
});
