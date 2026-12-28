import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { act, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiFetch } from '../api/http/fetcher';
import { api, ME_PATH, problem } from './api';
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

  it('has no axe violations on the landing page, signed out', async () => {
    api.routes.set(ME_PATH, () => problem(401, 'UNAUTHENTICATED'));
    renderApp('/');
    await screen.findByRole('heading', { level: 1 });
    expect(await axeViolations()).toEqual([]);
  });

  it('has no axe violations in the signed-in shell (name in the top bar)', async () => {
    renderApp('/weddings');
    await within(await screen.findByRole('banner')).findByText('Dana Levi');
    expect(await axeViolations()).toEqual([]);
  });

  it('has no axe violations on /app while loading and with the error panel', async () => {
    let fail: (response: Response) => void = () => undefined;
    api.routes.set(ME_PATH, () => new Promise<Response>((resolve) => (fail = resolve)));
    renderApp('/app');
    await screen.findByText('Getting your account ready…');
    expect(await axeViolations()).toEqual([]);

    api.routes.set(ME_PATH, () => problem(500, 'INTERNAL_ERROR', { traceId: '4bf92f3577b34da6' }));
    fail(problem(500, 'INTERNAL_ERROR', { traceId: '4bf92f3577b34da6' }));
    await screen.findByRole('button', { name: 'Try again' });
    expect(await axeViolations()).toEqual([]);
  });

  it('has no axe violations with the session-expired dialog open', async () => {
    api.routes.set('POST /api/v1/weddings', () => problem(401, 'UNAUTHENTICATED'));
    renderApp('/weddings/new');
    await within(await screen.findByRole('banner')).findByText('Dana Levi');
    await act(() => apiFetch('/api/v1/weddings', { method: 'POST' }).catch(() => undefined));
    await screen.findByRole('alertdialog');
    expect(await axeViolations()).toEqual([]);
  });

  it.each(['/weddings', '/signed-out', '/weddings/0190a1b2-0000-7000-8000-000000000001/guests', '/no-such-page'])(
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
