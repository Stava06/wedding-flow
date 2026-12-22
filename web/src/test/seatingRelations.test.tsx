// D-121: relation colours on the seating page, against the mocked BFF (src/test/api.ts): the legend's
// two levels (relations, then a highlighted relation's sides) and counts, the dots and their side
// marker, highlighting a relation and narrowing it to a side (pointer and keyboard), the dimmed rest,
// the tables with highlighted guests (cards and floor map), "Clear", the URL parameter (old D-121
// links included), and the polite announcements.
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
    guest('g6', 'Ori', { side: 'BOTH', relation: 'FRIENDS', tableId: T2, tableNumber: 2 }),
  ];
  return { planId: 'p', defaultTableCapacity: 10, maxTables: null, planVersion: 1, tables: [table(T1, 1, ['g1']), table(T2, 2, ['g3', 'g6'])], guests, venueItems: [] };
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

const sides = (relation: string) => within(legend()).queryByRole('group', { name: `${relation} by side` });
const dot = (name: string) => row(name)?.querySelector('.wf-group-dot');

describe('relation colours (D-121)', () => {
  it('lists the relations with their counts (built-ins, own types, "Not set"), and no sides until one is on', async () => {
    renderApp(PAGE);
    await screen.findByText('Relations');
    const names = within(legend())
      .getAllByRole('button')
      .map((button) => squash(button.textContent));
    expect(names).toEqual(['Family 1 guest', 'Friends 3 guests', 'Army friends 1 guest', 'Not set 1 guest'].map(squash));
    expect(sides('Friends')).toBeNull();
    // Every guest row has its group's dot (a plain dot, no side marker yet) and its side and relation in its accessible name.
    expect(screen.getByRole('button', { name: isolated('Eli Levi (Bride · Army friends)') })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: isolated('Dana Levi (Bride · Friends)') }).querySelector('.wf-group-dot')).not.toBeNull();
    expect(dot('Dana Levi')).not.toHaveAttribute('data-group-side');
    // The sides of a relation share its colour.
    expect(dot('Dana Levi')?.getAttribute('data-group-colour')).toBe(dot('Ori Levi')?.getAttribute('data-group-colour'));
    // Nothing is highlighted or dimmed yet.
    expect(document.querySelector('[data-relation-state]')).toBeNull();
    expect(document.querySelector('[data-relation-table]')).toBeNull();
  });

  it('a relation chip highlights its guests on every side, rings their tables and shows its sides', async () => {
    const user = userEvent.setup();
    const { router } = renderApp(PAGE);
    await screen.findByText('Relations');

    await user.click(chip('Friends 3 guests'));
    expect(chip('Friends 3 guests')).toHaveAttribute('aria-pressed', 'true');
    expect(router.state.location.search).toBe('?highlight=FRIENDS');
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent('Highlighting Friends: 3 guests. Its sides follow it in the legend.');
    });
    for (const name of ['Dana Levi', 'Noa Levi', 'Ori Levi']) expect(row(name)).toHaveAttribute('data-relation-state', 'hit');
    // Own types are relations of their own.
    expect(row('Eli Levi')).toHaveAttribute('data-relation-state', 'dim');
    expect(row('Avi Levi')).toHaveAttribute('data-relation-state', 'dim');
    const one = screen.getByRole('region', { name: isolated('Table 1') });
    expect(one).toHaveAttribute('data-relation-table', 'hit');
    expect(within(one).getByText('1 highlighted')).toBeInTheDocument();
    expect(within(screen.getByRole('region', { name: isolated('Table 2') })).getByText('1 highlighted')).toBeInTheDocument();

    // Its side chips follow it, and its guests' dots now mark the side by shape.
    const group = sides('Friends');
    expect(group).not.toBeNull();
    expect(within(group as HTMLElement).getAllByRole('button').map((button) => squash(button.textContent))).toEqual(
      ['Bride 2 guests, Friends', 'Both sides 1 guest, Friends'].map(squash),
    );
    expect(chip('Bride 2 guests, Friends')).toHaveAttribute('aria-pressed', 'false');
    expect(dot('Dana Levi')).toHaveAttribute('data-group-side', 'BRIDE');
    expect(dot('Ori Levi')).toHaveAttribute('data-group-side', 'BOTH');
    expect(dot('Avi Levi')).not.toHaveAttribute('data-group-side');
  });

  it('a side chip narrows the relation to that side; pressing it again widens back; the relation chip turns it off', async () => {
    const user = userEvent.setup();
    const { router } = renderApp(`${PAGE}?highlight=FRIENDS`);
    await screen.findByText('Relations');

    await user.click(chip('Bride 2 guests, Friends'));
    expect(router.state.location.search).toBe('?highlight=BRIDE.FRIENDS');
    expect(chip('Bride 2 guests, Friends')).toHaveAttribute('aria-pressed', 'true');
    expect(chip('Friends 3 guests')).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent(isolated('Highlighting Bride · Friends: 2 guests.'));
    });
    expect(row('Dana Levi')).toHaveAttribute('data-relation-state', 'hit');
    expect(row('Ori Levi')).toHaveAttribute('data-relation-state', 'dim');
    // The badge and ring follow the narrower highlight.
    expect(screen.getByRole('region', { name: isolated('Table 2') })).toHaveAttribute('data-relation-table', 'dim');
    expect(screen.getByRole('region', { name: isolated('Table 1') })).toHaveAttribute('data-relation-table', 'hit');

    await user.click(chip('Bride 2 guests, Friends'));
    expect(router.state.location.search).toBe('?highlight=FRIENDS');
    expect(row('Ori Levi')).toHaveAttribute('data-relation-state', 'hit');

    await user.click(chip('Both sides 1 guest, Friends'));
    await user.click(chip('Friends 3 guests'));
    expect(router.state.location.search).toBe('');
    expect(sides('Friends')).toBeNull();
    expect(document.querySelector('[data-relation-state]')).toBeNull();
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent('Friends no longer highlighted.');
    });
  });

  it('keeps several relations on, and "Clear" turns them all off', async () => {
    const user = userEvent.setup();
    const { router } = renderApp(PAGE);
    await screen.findByText('Relations');
    await user.click(chip('Friends 3 guests'));
    await user.click(chip('Both sides 1 guest, Friends'));
    await user.click(chip('Family 1 guest'));
    expect(router.state.location.search).toBe(`?highlight=${encodeURIComponent('BOTH.FRIENDS,FAMILY')}`);
    expect(row('Avi Levi')).toHaveAttribute('data-relation-state', 'hit');
    expect(within(screen.getByRole('region', { name: isolated('Table 2') })).getByText('2 highlighted')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Clear the highlight' }));
    expect(router.state.location.search).toBe('');
    expect(document.querySelector('[data-relation-state]')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Clear the highlight' })).toBeNull();
    await waitFor(() => {
      expect(statusRegion()).toHaveTextContent('Highlight cleared.');
    });
  });

  it('works by keyboard at both levels: arrows between chips and into the sides, Space or Enter to press', async () => {
    const user = userEvent.setup();
    const { router } = renderApp(PAGE);
    await screen.findByText('Relations');
    chip('Family 1 guest').focus();
    await user.keyboard('{ArrowRight}');
    expect(chip('Friends 3 guests')).toHaveFocus();
    await user.keyboard(' ');
    expect(chip('Friends 3 guests')).toHaveAttribute('aria-pressed', 'true');
    await user.keyboard('{ArrowRight}');
    expect(chip('Bride 2 guests, Friends')).toHaveFocus();
    await user.keyboard('{Enter}');
    expect(router.state.location.search).toBe('?highlight=BRIDE.FRIENDS');
    await user.keyboard('{ArrowRight}{ArrowRight}');
    expect(chip('Army friends 1 guest')).toHaveFocus();
    chip('Friends 3 guests').focus();
    await user.keyboard('{Enter}');
    expect(router.state.location.search).toBe('');
    expect(chip('Friends 3 guests')).toHaveAttribute('aria-pressed', 'false');
  });

  it('restores an old D-121 link (a side key) as a narrowed highlight and rings the floor map tables', async () => {
    renderApp(`${PAGE}?view=map&highlight=GROOM.FAMILY`);
    const map = await screen.findByRole('region', { name: 'Floor map' });
    expect(chip('Family 1 guest')).toHaveAttribute('aria-pressed', 'true');
    expect(chip('Groom 1 guest, Family')).toHaveAttribute('aria-pressed', 'true');
    const two = within(map).getByRole('button', { name: /Table 2.*1 highlighted guest/ });
    expect(two).toHaveAttribute('data-relation-table', 'hit');
    // The seated groups are named on hover, with their sides.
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
