// axe-core on the slice 7.2 screens (jsdom; colour contrast runs in Playwright, e2e/a11y.spec.ts).
import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, json, me, ME_PATH, problem, wedding, WEDDING_ID, WEDDING_PATH, weddingDetail } from './api';
import { renderApp } from './renderApp';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;

async function axeViolations(): Promise<string[]> {
  const results = await axe.run(document.documentElement, { rules: { 'color-contrast': { enabled: false } } });
  return results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`);
}

beforeEach(() => {
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
  api.routes.set(ME_PATH, () => {
    api.setCsrfCookie();
    return json(me({ weddings: [wedding(WEDDING_ID, 'Dana & Noa')] }));
  });
  api.routes.set(`GET ${BASE}/members`, () =>
    json([
      { userId: '0190a1b2-0000-7000-8000-0000000000aa', displayName: 'Dana Levi', email: 'dana@example.test', role: 'OWNER', joinedAt: '2026-12-01T10:00:00Z', version: 1 },
      { userId: '0190a1b2-0000-7000-8000-0000000000cc', displayName: 'Alex Cohen', email: 'alex@example.test', role: 'EDITOR', joinedAt: '2026-12-01T10:00:00Z', version: 1 },
    ]),
  );
  api.routes.set(`GET ${BASE}/member-invites`, () =>
    json([
      {
        id: '0190a1b2-0000-7000-8000-0000000000i1',
        email: 'jo@example.test',
        role: 'EDITOR',
        status: 'PENDING',
        expiresAt: '2026-12-23T10:00:00Z',
        createdAt: '2026-12-16T10:00:00Z',
        invitedByUserId: '0190a1b2-0000-7000-8000-0000000000aa',
      },
    ]),
  );
  api.routes.set(`GET ${BASE}/meal-options`, () =>
    json([{ id: '0190a1b2-0000-7000-8000-00000000m001', name: 'Fish', sortOrder: 10, retired: false, version: 1 }]),
  );
});

describe('slice 7.2 accessibility (axe-core)', () => {
  it.each([
    ['/weddings', 'Your weddings'],
    ['/weddings/new', 'Create a wedding'],
    [`/weddings/${WEDDING_ID}/settings`, 'Settings'],
    [`/weddings/${WEDDING_ID}/settings/members`, 'Members'],
    [`/weddings/${WEDDING_ID}/settings/danger`, 'Cancel or delete wedding'],
  ])('has no violations at %s', async (path, heading) => {
    renderApp(path);
    await screen.findByRole('heading', { level: 1, name: heading });
    await screen.findAllByText(/Dana/);
    expect(await axeViolations()).toEqual([]);
  });

  it('has no violations with the create form error summary', async () => {
    renderApp('/weddings/new');
    await userEvent.setup().click(await screen.findByRole('button', { name: 'Next' }));
    await screen.findByRole('heading', { name: /problems to fix/ });
    expect(await axeViolations()).toEqual([]);
  });

  it('has no violations on the meal options tab and with a confirmation open', async () => {
    const user = userEvent.setup();
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await user.click(await screen.findByRole('tab', { name: 'Meal options' }));
    await screen.findByText('Fish');
    expect(await axeViolations()).toEqual([]);
    await user.click(screen.getByRole('button', { name: /Retire/ }));
    await screen.findByRole('alertdialog');
    expect(await axeViolations()).toEqual([]);
  });

  it('has no violations on a read-only wedding (banner, text instead of inputs)', async () => {
    api.routes.set(WEDDING_PATH, () => json(weddingDetail({ status: 'ARCHIVED', archivedAt: '2027-07-21T00:00:00Z', myRole: 'VIEWER' })));
    renderApp(`/weddings/${WEDDING_ID}/settings`);
    await screen.findByText(/was archived on/);
    expect(await axeViolations()).toEqual([]);
  });

  it('has no violations with the role menu open', async () => {
    renderApp(`/weddings/${WEDDING_ID}/settings/members`);
    const row = (await screen.findByText('Alex Cohen')).closest('li');
    if (row === null) throw new Error('no row');
    await userEvent.setup().click(within(row).getByRole('button', { name: /Editor/ }));
    await screen.findByRole('listbox');
    expect(await axeViolations()).toEqual([]);
  });

  it.each([
    ['signed out', () => problem(401, 'UNAUTHENTICATED'), /with the email address the invite was sent to/],
    ['invalid', undefined, /can't be used with this account/],
  ])('has no violations on /invite, %s', async (_name, meResponse, text) => {
    if (meResponse !== undefined) api.routes.set(ME_PATH, meResponse);
    api.routes.set('POST /api/v1/member-invites/acceptance', () => problem(404, 'INVALID_INVITE'));
    window.history.replaceState(null, '', '/invite#AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_abcde');
    renderApp('/invite');
    await screen.findAllByText(text);
    window.history.replaceState(null, '', '/');
    expect(await axeViolations()).toEqual([]);
  });
});
