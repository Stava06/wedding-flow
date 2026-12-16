import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderApp } from './renderApp';

// Own file: axe-core (shell.a11y.test.tsx) adds a <style> of its own to the document.
// React Aria skips its pressable <style> under NODE_ENV=test, so that one is caught only by
// `pnpm check:csp:browser` (src/styles/reactAriaCsp.ts).
describe('CSP style-src self', () => {
  it('injects no <style> elements at runtime (CSP style-src self)', async () => {
    const injected: string[] = [];
    const observer = new MutationObserver((mutations) => {
      for (const mutation of mutations) {
        mutation.addedNodes.forEach((node) => {
          if (node instanceof HTMLStyleElement) injected.push(node.outerHTML);
        });
      }
    });
    observer.observe(document, { childList: true, subtree: true });

    renderApp('/weddings/0190a1b2-0000-7000-8000-000000000001');
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Account menu' }));
    await screen.findByRole('menu');
    await user.keyboard('{Escape}');
    await user.click(screen.getByRole('button', { name: 'Open navigation' }));
    await screen.findByRole('dialog');
    await new Promise((resolve) => setTimeout(resolve, 0));
    observer.disconnect();

    expect(injected).toEqual([]);
    expect(document.querySelectorAll('style')).toHaveLength(0);
  });
});
