import { defineConfig, devices } from '@playwright/test';

// Smoke test of the running full local stack (`docker compose --profile stack up`): the real Caddy,
// BFF, Keycloak, PostgreSQL and Mailpit, nothing faked. Run by hand (`pnpm test:stack`), never in
// CI: it needs the stack up and creates a new Keycloak user and wedding on every run (synthetic,
// on the reserved .test domain). Another copy of the stack: WF_STACK_PORT / WF_MAILPIT_UI_PORT.
export const STACK_URL = `http://localhost:${process.env.WF_STACK_PORT ?? '8088'}`;
export const MAILPIT_URL = `http://localhost:${process.env.WF_MAILPIT_UI_PORT ?? '8025'}`;

export default defineConfig({
  testDir: '.',
  outputDir: '../test-results/stack',
  retries: 0,
  workers: 1,
  reporter: 'list',
  timeout: 120_000,
  expect: { timeout: 15_000 },
  use: {
    baseURL: STACK_URL,
    locale: 'en-US',
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
});
