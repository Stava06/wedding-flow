import { describe, expect, it } from 'vitest';
import type { SeatingGuest } from '../../api/generated/model';
import tokens from '../../styles/tokens.css?raw';
import { formatHighlight, GROUP_PALETTE_SIZE, groupKey, hasRelations, NOT_SET_KEY, parseHighlight, relationGroups } from './relationGroups';

type Grouped = Pick<SeatingGuest, 'side' | 'relation' | 'relationType'>;
const ARMY = { id: '0190a1b2-0000-7000-8000-0000000000f1', name: 'Army friends' };
const BOOK = { id: '0190a1b2-0000-7000-8000-0000000000f2', name: 'Book club' };

const g = (side: Grouped['side'], relation: Grouped['relation'], relationType: Grouped['relationType'] = null): Grouped => ({ side, relation, relationType });

describe('groupKey (D-121)', () => {
  it('is the side with the relation type when set, else with the relation; "_" for a missing part', () => {
    expect(groupKey(g('BRIDE', 'FRIENDS'))).toBe('BRIDE.FRIENDS');
    // The type wins over its category, which the API sends as the relation.
    expect(groupKey(g('BRIDE', 'FRIENDS', ARMY))).toBe(`BRIDE.${ARMY.id}`);
    expect(groupKey(g(null, 'FAMILY'))).toBe('_.FAMILY');
    expect(groupKey(g('GROOM', null))).toBe('GROOM._');
    expect(groupKey(g(null, null))).toBe(NOT_SET_KEY);
  });

  it('keys a relation type by id, so a rename keeps the group', () => {
    expect(groupKey(g('BOTH', 'OTHER', { ...BOOK, name: 'Readers' }))).toBe(groupKey(g('BOTH', 'OTHER', BOOK)));
  });

  it('needs at least one guest with a side or relation for the legend', () => {
    expect(hasRelations([g(null, null), g(null, null)])).toBe(false);
    expect(hasRelations([g(null, null), g(null, 'WORK')])).toBe(true);
    expect(hasRelations([])).toBe(false);
  });
});

describe('relationGroups (D-121)', () => {
  it('counts guests per group in the canonical order: side, built-in relations, own types by id, no relation', () => {
    const groups = relationGroups([
      g(null, null),
      g('GROOM', 'FAMILY'),
      g('BRIDE', 'FRIENDS', BOOK),
      g('BRIDE', 'FRIENDS'),
      g('BRIDE', 'FRIENDS'),
      g('BRIDE', 'FRIENDS', ARMY),
      g('BRIDE', 'FAMILY'),
      g('BRIDE', null),
      g(null, 'WORK'),
    ]);
    expect(groups.map((group) => [group.key, group.count])).toEqual([
      ['BRIDE.FAMILY', 1],
      ['BRIDE.FRIENDS', 2],
      [`BRIDE.${ARMY.id}`, 1],
      [`BRIDE.${BOOK.id}`, 1],
      ['BRIDE._', 1],
      ['GROOM.FAMILY', 1],
      ['_.WORK', 1],
      [NOT_SET_KEY, 1],
    ]);
    expect(groups.find((group) => group.key === `BRIDE.${ARMY.id}`)).toMatchObject({ side: 'BRIDE', relation: null, relationType: ARMY });
  });

  it('gives colours 1…10 in that order, repeats past ten, and the neutral 0 to "Not set"', () => {
    const many = Array.from({ length: 12 }, (_, index) => g('BRIDE', 'OTHER', { id: `type-${String(index).padStart(2, '0')}`, name: `Type ${String(index)}` }));
    const groups = relationGroups([g(null, null), ...many]);
    expect(groups.map((group) => group.colour)).toEqual([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 1, 2, 0]);
  });

  it('is stable: the same guests in any order give the same colours (every reload and device)', () => {
    const guests = [g('BRIDE', 'FRIENDS'), g('GROOM', 'FAMILY'), g('BOTH', 'WORK', ARMY), g(null, 'OTHER'), g('BRIDE', 'FRIENDS')];
    const colours = (list: Grouped[]) => Object.fromEntries(relationGroups(list).map((group) => [group.key, group.colour]));
    const expected = colours(guests);
    expect(colours([...guests].reverse())).toEqual(expected);
    expect(colours([guests[3], guests[0], guests[4], guests[2], guests[1]].filter((guest) => guest !== undefined))).toEqual(expected);
    // A renamed type keeps its colour.
    expect(colours(guests.map((guest) => (guest.relationType === null ? guest : { ...guest, relationType: { ...ARMY, name: 'Navy' } })))).toEqual(expected);
  });

  it('has a design token for every palette colour, light and dark', () => {
    for (let index = 1; index <= GROUP_PALETTE_SIZE; index += 1) {
      expect(tokens.match(new RegExp(`--wf-color-group-${String(index)}:`, 'g'))).toHaveLength(3);
    }
    expect(tokens).not.toContain(`--wf-color-group-${String(GROUP_PALETTE_SIZE + 1)}:`);
  });
});

describe('the highlight parameter', () => {
  it('round-trips keys, sorted, and drops malformed ones', () => {
    const keys = new Set(['GROOM.FAMILY', `BRIDE.${ARMY.id}`, NOT_SET_KEY]);
    const text = formatHighlight(keys);
    expect(text).toBe(`BRIDE.${ARMY.id},GROOM.FAMILY,${NOT_SET_KEY}`);
    expect(parseHighlight(text)).toEqual(keys);
    expect(parseHighlight('BRIDE.FRIENDS,<script>,a.b.c,')).toEqual(new Set(['BRIDE.FRIENDS']));
    expect(parseHighlight(null)).toEqual(new Set());
  });
});
