// Shared E2E fixtures: a fresh FakeBff per test, a fixed clock, and guards that fail the test on an
// uncaught exception, a CSP violation, or a request the fake doesn't model.
import { test as base, expect } from '@playwright/test';
import { FakeBff } from './fakeBff';

/** "Today" for every test, so date validation (no past dates) doesn't age. */
export const NOW = new Date('2026-12-17T10:00:00Z');

export const test = base.extend<{ bff: FakeBff; motion: 'off' | 'on'; motionOff: undefined }>({
  /** `test.use({ motion: 'on' })` keeps the transitions (motion.spec.ts checks that overlays still close). */
  motion: ['off', { option: true }],
  // Transitions off (tokens.css `data-motion="off"`): assertions and axe never meet a half-faded
  // dialog or a toast still leaving. The motion itself is reviewed by hand (D-117) and by motion.spec.ts.
  motionOff: [
    async ({ page, motion }, provide) => {
      if (motion === 'on') {
        await provide(undefined);
        return;
      }
      await page.addInitScript(() => {
        // The script can run before <html> exists; mark it as soon as the parser creates it.
        // (`documentElement` is typed non-null, but it is null until then.)
        const root = (): HTMLElement | null => document.documentElement;
        const mark = (): boolean => {
          root()?.setAttribute('data-motion', 'off');
          return root() !== null;
        };
        if (mark()) return;
        new MutationObserver((_, observer) => {
          if (mark()) observer.disconnect();
        }).observe(document, { childList: true });
      });
      await provide(undefined);
    },
    { auto: true },
  ],
  bff: async ({ page }, provide) => {
    const bff = new FakeBff();
    const problems: string[] = [];
    page.on('pageerror', (error) => problems.push(`uncaught: ${error.message}`));
    page.on('console', (message) => {
      if (/Content Security Policy/i.test(message.text())) problems.push(`csp: ${message.text()}`);
    });
    await page.clock.setFixedTime(NOW);
    await bff.install(page);
    await provide(bff);
    expect(bff.unexpected, 'requests the fake BFF does not model').toEqual([]);
    expect(bff.contractViolations, 'request bodies the backend would reject (contract shape)').toEqual([]);
    expect(problems, 'page errors').toEqual([]);
  },
});

export { expect };

/**
 * Accessible names and text built by `t()` wrap user values in Unicode isolates (U+2068 … U+2069).
 * Builds a regex that matches `text` with or without them (nested too) around any part.
 */
export function isolated(text: string): RegExp {
  // Any number of isolates: a value inside a value (a name in a label) nests them.
  const escaped = Array.from(text).map((c) => c.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('[\\u2068\\u2069]*');
  return new RegExp(`[\\u2068\\u2069]*${escaped}[\\u2068\\u2069]*`);
}
