import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { renderApp } from './renderApp';

async function axeViolations(): Promise<string[]> {
  const results = await axe.run(document.documentElement, {
    // jsdom has no layout or computed colours: contrast is covered by the token table
    // (DESIGN_TOKENS §1.3), and checked in a real browser by the planned Playwright axe runs.
    rules: { 'color-contrast': { enabled: false } },
  });
  return results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`);
}

describe('app shell accessibility (axe-core)', () => {
  beforeEach(() => {
    // jsdom has no canvas; axe probes it for icon ligatures and logs "Not implemented" otherwise.
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
  });

  it.each(['/', '/weddings', '/weddings/0190a1b2-0000-7000-8000-000000000001/guests', '/no-such-page'])(
    'has no axe violations at %s',
    async (path) => {
      renderApp(path);
      await screen.findByRole('heading', { level: 1 });
      expect(await axeViolations()).toEqual([]);
    },
  );

  it('has no axe violations with the account menu open', async () => {
    renderApp('/weddings');
    await userEvent.setup().click(await screen.findByRole('button', { name: 'Account menu' }));
    await screen.findByRole('menu');
    expect(await axeViolations()).toEqual([]);
  });

  it('has landmarks, one h1, a skip link first and the wedding navigation', async () => {
    renderApp('/weddings/0190a1b2-0000-7000-8000-000000000001/guests');

    expect(await screen.findByRole('heading', { level: 1, name: 'Guests' })).toBeInTheDocument();
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByRole('main')).toBeInTheDocument();
    expect(screen.getByRole('banner')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Guests' })).toHaveAttribute('aria-current', 'page');

    await userEvent.setup().tab();
    expect(screen.getByRole('link', { name: 'Skip to main content' })).toHaveFocus();
    expect(document.title).toBe('Guests · WeddingFlow');
  });

  it('moves focus to the new h1 after a client-side navigation', async () => {
    renderApp('/weddings/0190a1b2-0000-7000-8000-000000000001');
    await screen.findByRole('heading', { level: 1, name: 'Dashboard' });

    await userEvent.setup().click(screen.getByRole('link', { name: 'Seating' }));

    expect(await screen.findByRole('heading', { level: 1, name: 'Seating' })).toHaveFocus();
  });
});
