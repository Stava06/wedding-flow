// The Hebrew catalog renders (no react-intl errors, which fail every test: src/test/setup.ts), in
// RTL, with no axe violations (jsdom; colour contrast and layout run in Playwright, e2e/rtl.spec.ts).
import { screen, waitFor } from '@testing-library/react';
import axe from 'axe-core';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { LOCALE_STORAGE_KEY } from '../i18n/locale';
import { json, me, ME_PATH, api, wedding, WEDDING_ID } from './api';
import { renderApp } from './renderApp';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;

beforeEach(() => {
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
  localStorage.setItem(LOCALE_STORAGE_KEY, 'he');
  api.routes.set(ME_PATH, () => {
    api.setCsrfCookie();
    return json(me({ weddings: [wedding(WEDDING_ID, 'דנה ונועה')] }));
  });
  api.routes.set(`GET ${BASE}/members`, () =>
    json([
      { userId: '0190a1b2-0000-7000-8000-0000000000aa', displayName: 'Dana Levi', email: 'dana@example.test', role: 'OWNER', joinedAt: '2026-12-01T10:00:00Z', version: 1 },
    ]),
  );
  api.routes.set(`GET ${BASE}/member-invites`, () => json([]));
});

describe('Hebrew (he) smoke render', () => {
  it.each([
    ['/weddings', 'החתונות שלכם'],
    ['/weddings/new', 'יצירת חתונה'],
    [`/weddings/${WEDDING_ID}/settings/members`, 'חברי צוות'],
  ])('renders %s in Hebrew, right to left, with no axe violations', async (path, heading) => {
    renderApp(path);
    await screen.findByRole('heading', { level: 1, name: heading });
    expect(document.documentElement).toHaveAttribute('lang', 'he');
    expect(document.documentElement).toHaveAttribute('dir', 'rtl');
    // The page title is set by the lazily loaded route's effect, after the heading can appear.
    await waitFor(() => {
      expect(document.title).not.toBe('');
    });
    const results = await axe.run(document.documentElement, { rules: { 'color-contrast': { enabled: false } } });
    expect(results.violations.map((v) => v.id)).toEqual([]);
  });
});
