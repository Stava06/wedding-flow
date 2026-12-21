// axe-core on the slice 7.3 screens (jsdom; colour contrast runs in Playwright, e2e/a11y.spec.ts).
import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, json, WEDDING_ID } from './api';
import { renderApp } from './renderApp';
import { isolated, plain } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const H1 = '0190a1b2-0000-7000-8000-0000000000h1';
const G1 = '0190a1b2-0000-7000-8000-0000000000g1';
const IMPORT_ID = '0190a1b2-0000-7000-8000-0000000000f1';

async function axeViolations(): Promise<string[]> {
  const results = await axe.run(document.documentElement, { rules: { 'color-contrast': { enabled: false } } });
  return results.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(' ')).join(', ')}`);
}

const member = {
  id: G1,
  householdId: H1,
  firstName: 'Ruth',
  lastName: 'Levi',
  ageGroup: 'ADULT',
  needsSeat: true,
  email: null,
  phone: null,
  notes: null,
  origin: 'MANUAL',
  tags: [{ id: '0190a1b2-0000-7000-8000-0000000000t1', name: 'Family' }],
  anonymized: false,
  version: 1,
  createdAt: '2026-12-01T10:00:00Z',
  updatedAt: '2026-12-01T10:00:00Z',
};

beforeEach(() => {
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
  api.routes.set(`GET ${BASE}/tags`, () => json([{ id: '0190a1b2-0000-7000-8000-0000000000t1', name: 'Family', guestCount: 1, version: 1 }]));
  api.routes.set(`GET ${BASE}/guests`, () =>
    json({
      items: [{ ...member, householdName: 'The Levi family', householdMemberCount: 2, rsvpStatus: 'ATTENDING', seating: 'SEATED', mealOptionId: null, tableId: null, tableName: 'Table 4' }],
      page: 0,
      size: 50,
      totalItems: 1,
    }),
  );
  api.routes.set(`GET ${BASE}/households/${H1}`, () =>
    json({
      id: H1,
      displayName: 'The Levi family',
      contactEmail: null,
      contactPhone: null,
      plusOneAllowance: 0,
      notes: null,
      memberCount: 1,
      anonymized: false,
      version: 1,
      createdAt: '2026-12-01T10:00:00Z',
      updatedAt: '2026-12-01T10:00:00Z',
      members: [{ ...member, rsvp: null }],
    }),
  );
  api.routes.set(`GET ${BASE}/imports/${IMPORT_ID}`, () =>
    json({ id: IMPORT_ID, status: 'PREVIEWED', version: 1, rowCount: 1, validCount: 0, errorCount: 1, duplicateCount: 0, expiresAt: '2026-12-21T14:05:00Z', createdAt: '2026-12-20T14:05:00Z', result: null }),
  );
  api.routes.set(`GET ${BASE}/imports/${IMPORT_ID}/rows`, () =>
    json({
      items: [{ rowNo: 1, status: 'ERROR', values: { household: 'X', first_name: '' }, errors: [{ column: 'first_name', code: 'REQUIRED' }], duplicates: [], warnings: [] }],
      page: 0,
      size: 100,
      totalItems: 1,
    }),
  );
});

describe('slice 7.3 accessibility (axe-core)', () => {
  it.each([
    [`/weddings/${WEDDING_ID}/guests`, 'Guests', 'Ruth'],
    [`/weddings/${WEDDING_ID}/households/new`, 'Add family / group', 'Member 1'],
    [`/weddings/${WEDDING_ID}/households/${H1}`, 'The Levi family', 'Ruth'],
    [`/weddings/${WEDDING_ID}/import`, 'Import guests', 'Columns'],
    [`/weddings/${WEDDING_ID}/import/${IMPORT_ID}`, 'Import preview', 'Row 1 excluded'],
  ])('has no violations at %s', async (path, heading, content) => {
    renderApp(path);
    await screen.findByRole('heading', { level: 1, name: heading });
    await screen.findAllByText(isolated(content));
    expect(await axeViolations()).toEqual([]);
  });

  it('has no violations with the guest panel and a bulk dialog open', async () => {
    const user = userEvent.setup();
    const first = renderApp(`/weddings/${WEDDING_ID}/households/${H1}`);
    await user.click(await screen.findByRole('button', { name: plain('Edit Ruth Levi') }));
    await screen.findByRole('dialog');
    expect(await axeViolations()).toEqual([]);
    first.unmount();

    renderApp(`/weddings/${WEDDING_ID}/guests`);
    await user.click(await screen.findByRole('checkbox', { name: plain('Select Levi, Ruth') }));
    await user.click(screen.getByRole('button', { name: 'Add tag' }));
    await screen.findByRole('dialog');
    expect(await axeViolations()).toEqual([]);
  });
});
