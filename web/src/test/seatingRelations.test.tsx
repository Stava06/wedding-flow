// D-121: relation colours on the seating page, against the mocked BFF (src/test/api.ts): the legend's
// groups and counts, the dots, toggling a highlight (pointer and keyboard), the dimmed rest, the
// tables with highlighted guests (cards and floor map), "Clear", the URL parameter, and the polite
// announcements.
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';
import type { SeatingGuest, SeatingPlan, SeatingTable } from '../api/generated/model';
import { api, json, WEDDING_ID } from './api';
import { renderApp } from './renderApp';
import { isolated } from './text';

const BASE = `/api/v1/weddings/${WEDDING_ID}`;
const PAGE = `/weddings/${WEDDING_ID}/seating`;
const T1 = '0190a1b2-0000-7000-8000-0000000000a1';
const T2 = '0190a1b2-0000-7000-8000-0000000000a2';
const ARMY = { id: '0190a1b2-0000-7000-8000-0000000000f1', name: 'Army friends' };

function table(id: string, number: number, guestIds: string[]): SeatingTable {
  return {
    id,
    number,
    name: `Table ${String(number)}`,
    nameSource: 'NUMBER',
    nameGroups: [],
    coupleTable: false,
    capacity: 10,
    shape: 'ROUND',
    posX: (number - 1) * 200,
    posY: 0,
    rotation: 0,
    seatsTaken: guestIds.length,
    version: 1,
    assignments: guestIds.map((guestId) => ({ guestId, tableId: id, tableNumber: number, takesSeat: true, needsAttention: false, attentionReason: null, attentionSince: null })),
  };
}

function guest(guestId: string, firstName: string, extra: Partial<SeatingGuest> = {}): SeatingGuest {
  return {
    guestId,
    firstName,
    lastName: 'Levi',
    householdId: `h-${guestId}`,
    householdName: `${firstName} Levi`,
    ageGroup: 'ADULT',
    needsSeat: true,
    rsvpStatus: 'ATTENDING',
    tableId: null,
    tableNumber: null,
    tags: [],
    broughtByGuestId: null,
    broughtByName: null,
    side: null,
    relation: null,
    relationType: null,
    ...extra,
  };
}

let current: SeatingPlan;
const statusRegion = () => document.querySelector('[role="status"][aria-live="polite"]');

function samplePlan(): SeatingPlan {
  const guests = [
    guest('g1', 'Dana', { side: 'BRIDE', relation: 'FRIENDS', tableId: T1, tableNumber: 1 }),
    guest('g2', 'Noa', { side: 'BRIDE', relation: 'FRIENDS' }),
    guest('g3', 'Avi', { side: 'GROOM', relation: 'FAMILY', tableId: T2, tableNumber: 2 }),
    guest('g4', 'Eli', { side: 'BRIDE', relation: 'FRIENDS', relationType: ARMY }),
    guest('g5', 'Tom'),
  ];
  return { planId: 'p', defaultTableCapacity: 10, maxTables: null, planVersion: 1, tables: [table(T1, 1, ['g1']), table(T2, 2, ['g3'])], guests, venueItems: [] };
}

beforeEach(() => {
  api.setCsrfCookie();
  current = samplePlan();
  api.routes.set(`GET ${BASE}/seating`, () => json(current));
  api.routes.set(`GET ${BASE}/seating/attention`, () => json([]));
});

// A React Aria toggle group in multiple mode is a toolbar (arrow keys between its buttons).
const legend = () => screen.getByRole('toolbar', { name: 'Relations' });
/** jsdom's accessible name drops the spaces between the chip's inline parts (a browser keeps them), so compare without spaces. */
const squash = (text: string) => text.replace(/[\s\u2068\u2069]/g, '');
const chip = (name: string) => within(legend()).getByRole('button', { name: (accessible) => squash(accessible) === squash(name) });
/** A guest's row (the chip's wrapper holds the relation state): its button's name starts with the guest's name. */
const row = (name: string) => screen.getByRole('button', { name: new RegExp(`^${isolated(name).source} \\(`) }).closest('[data-group-colour]');

describe('relation colours (D-121)', () => {
  it('lists the groups with their counts, in side then relation order, with "Not set" last', async () => {
    renderApp(PAGE);
    await screen.findByText('Relations');
    const names = within(legend())
      .getAllByRole('button')
      .map((button) => squash(button.textContent));
    expect(names).toEqual(['Bride · Friends 2 guests', 'Bride · Army friends 1 guest', 'Groom · Family 1 guest', 'Not set 1 guest'].map(squash));
    // Every guest row has its group's dot and the group in its accessible name.
    expect(screen.getByRole('button', { name: isolated('Eli Levi (Bride · Army friends)') })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: isolated('Dana Levi (Bride · Friends)') }).querySelector('.wf-group-dot')).not.toBeNull();
    // Nothing is highlighted or dimmed yet.
    expect(document.querySelector('[data-relation-state]')).toBeNull();
    expect(document.querySelector('[data-relation-table]')).toBeNull();
  });

  it('highlights a group on press, dims the rest, rings its tables and announces it; "Clear" turns it off', async () => {
    const user = userEvent.setup();
    const { router } = renderApp(PAGE);
    await screen.findByText('Relations');

    await user.click(chip('Bride · Friends 2 guests'));
    expect(chip('Bride · Friends 2 guests')).toHaveAttribute('aria-pressed', 'true');
    expect(router.state.location.search).toBe('?highlight=BRIDE.FRIENDS');
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Highlighting Bride · Friends: 2 guests.'));
    });
    expect(row('Noa Levi')).toHaveAttribute('data-relation-state', 'hit');
    expect(row('Dana Levi')).toHaveAttribute('data-relation-state', 'hit');
    expect(row('Avi Levi')).toHaveAttribute('data-relation-state', 'dim');
    expect(row('Eli Levi')).toHaveAttribute('data-relation-state', 'dim');
    const one = screen.getByRole('region', { name: isolated('Table 1') });
    expect(one).toHaveAttribute('data-relation-table', 'hit');
    expect(within(one).getByText('1 highlighted')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: isolated('Table 2') })).toHaveAttribute('data-relation-table', 'dim');

    // Several groups at once.
    await user.click(chip('Groom · Family 1 guest'));
    expect(screen.getByRole('region', { name: isolated('Table 2') })).toHaveAttribute('data-relation-table', 'hit');
    expect(row('Avi Levi')).toHaveAttribute('data-relation-state', 'hit');

    await user.click(screen.getByRole('button', { name: 'Clear the highlight' }));
    expect(router.state.location.search).toBe('');
    expect(document.querySelector('[data-relation-state]')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Clear the highlight' })).toBeNull();
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent('Highlight cleared.');
    });
  });

  it('toggles with the keyboard: Tab to the legend, arrows between chips, Space or Enter to press', async () => {
    const user = userEvent.setup();
    renderApp(PAGE);
    await screen.findByText('Relations');
    chip('Bride · Friends 2 guests').focus();
    await user.keyboard('{ArrowRight}');
    expect(chip('Bride · Army friends 1 guest')).toHaveFocus();
    await user.keyboard(' ');
    expect(chip('Bride · Army friends 1 guest')).toHaveAttribute('aria-pressed', 'true');
    expect(row('Eli Levi')).toHaveAttribute('data-relation-state', 'hit');
    await user.keyboard('{Enter}');
    expect(chip('Bride · Army friends 1 guest')).toHaveAttribute('aria-pressed', 'false');
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Bride · Army friends no longer highlighted.'));
    });
  });

  it('restores the highlight from the URL and rings the floor map tables, with the count in their names', async () => {
    renderApp(`${PAGE}?view=map&highlight=GROOM.FAMILY`);
    const map = await screen.findByRole('region', { name: 'Floor map' });
    expect(chip('Groom · Family 1 guest')).toHaveAttribute('aria-pressed', 'true');
    const two = within(map).getByRole('button', { name: /Table 2.*1 highlighted guest/ });
    expect(two).toHaveAttribute('data-relation-table', 'hit');
    // The seated groups are named on hover.
    expect(two.getAttribute('title')).toMatch(isolated('Groom · Family'));
    expect(within(map).getByRole('button', { name: /Table 1/ })).toHaveAttribute('data-relation-table', 'dim');
  });

  it('shows no legend and no dots when no guest has a side or relation', async () => {
    current = { ...current, guests: current.guests.map((g) => ({ ...g, side: null, relation: null, relationType: null })) };
    renderApp(PAGE);
    await screen.findAllByText(isolated('Noa Levi'));
    expect(screen.queryByText('Relations')).toBeNull();
    expect(document.querySelector('.wf-group-dot')).toBeNull();
  });
});
