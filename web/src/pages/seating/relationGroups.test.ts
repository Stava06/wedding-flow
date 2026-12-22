import { describe, expect, it } from 'vitest';
import type { SeatingGuest } from '../../api/generated/model';
import tokens from '../../styles/tokens.css?raw';
import {
  formatHighlight,
  GROUP_PALETTE_SIZE,
  groupKey,
  hasRelations,
  normaliseHighlight,
  NOT_SET_KEY,
  parentKeyOf,
  parseHighlight,
  pressHighlight,
  relationGroups,
  relationKey,
  relationTree,
} from './relationGroups';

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

describe('relationTree: the relation level (D-121)', () => {
  it('groups by relation only, each own type under its own name, in the order built-ins, own types by id, "Not set"', () => {
    const tree = relationTree([
      g(null, null),
      g('GROOM', 'FAMILY'),
      g('BRIDE', 'FRIENDS', BOOK),
      g('BRIDE', 'FRIENDS'),
      g('BOTH', 'FRIENDS'),
      g('BRIDE', 'FRIENDS', ARMY),
      g('BRIDE', 'FAMILY'),
      g('BRIDE', null),
      g(null, 'WORK'),
      g('BOTH', 'FRIENDS'),
    ]);
    expect(tree.map((parent) => [parent.key, parent.count])).toEqual([
      ['FAMILY', 2],
      ['FRIENDS', 3],
      ['WORK', 1],
      [ARMY.id, 1],
      [BOOK.id, 1],
      ['_', 2],
    ]);
    expect(tree.find((parent) => parent.key === ARMY.id)).toMatchObject({ level: 'relation', relation: null, relationType: ARMY });
    expect(relationKey(g('GROOM', 'FRIENDS', ARMY))).toBe(ARMY.id);
  });

  it('splits each relation by side: bride, groom, both, no side; the sides add up to the relation', () => {
    const tree = relationTree([g('BOTH', 'FRIENDS'), g(null, 'FRIENDS'), g('BRIDE', 'FRIENDS'), g('BOTH', 'FRIENDS'), g('GROOM', 'FRIENDS'), g('BRIDE', null), g(null, null)]);
    const friends = tree.find((parent) => parent.key === 'FRIENDS');
    expect(friends?.sides.map((side) => [side.key, side.side, side.count])).toEqual([
      ['BRIDE.FRIENDS', 'BRIDE', 1],
      ['GROOM.FRIENDS', 'GROOM', 1],
      ['BOTH.FRIENDS', 'BOTH', 2],
      ['_.FRIENDS', null, 1],
    ]);
    expect(friends?.sides.reduce((sum, side) => sum + side.count, 0)).toBe(friends?.count);
    expect(friends?.sides.every((side) => side.parent === 'FRIENDS' && side.relation === 'FRIENDS')).toBe(true);
    // A side without a relation sits under "Not set", next to "no side and no relation".
    expect(tree.find((parent) => parent.key === '_')?.sides.map((side) => side.key)).toEqual(['BRIDE._', NOT_SET_KEY]);
    expect(parentKeyOf('BRIDE.FRIENDS')).toBe('FRIENDS');
    expect(parentKeyOf(`GROOM.${ARMY.id}`)).toBe(ARMY.id);
  });

  it('lists the side level flat, by relation then side', () => {
    expect(relationGroups([g('GROOM', 'FAMILY'), g('BRIDE', 'FRIENDS'), g('BRIDE', 'FAMILY'), g(null, null)]).map((group) => group.key)).toEqual([
      'BRIDE.FAMILY',
      'GROOM.FAMILY',
      'BRIDE.FRIENDS',
      NOT_SET_KEY,
    ]);
  });
});

describe('colours (D-121)', () => {
  it('fixes the built-in relations to hues 1…4 whatever else the plan has, and "Not set" to the neutral 0', () => {
    const colours = (list: Grouped[]) => Object.fromEntries(relationTree(list).map((parent) => [parent.key, parent.colour]));
    expect(colours([g('BRIDE', 'FAMILY'), g('BRIDE', 'FRIENDS'), g(null, 'WORK'), g(null, 'OTHER'), g(null, null)])).toEqual({ FAMILY: 1, FRIENDS: 2, WORK: 3, OTHER: 4, _: 0 });
    // Without Family, Friends keeps its hue.
    expect(colours([g('BRIDE', 'FRIENDS')])).toEqual({ FRIENDS: 2 });
  });

  it('gives own types hues 5…10 by id and repeats past six, never a built-in hue', () => {
    const many = Array.from({ length: 8 }, (_, index) => g('BRIDE', 'OTHER', { id: `type-${String(index)}`, name: `Type ${String(index)}` }));
    expect(relationTree([g(null, 'FAMILY'), ...many]).map((parent) => parent.colour)).toEqual([1, 5, 6, 7, 8, 9, 10, 5, 6]);
    expect(GROUP_PALETTE_SIZE).toBe(10);
  });

  it('gives every side its relation\'s colour', () => {
    for (const parent of relationTree([g('BRIDE', 'FRIENDS'), g('GROOM', 'FRIENDS'), g('BOTH', 'WORK', ARMY), g('BRIDE', null), g(null, null)])) {
      for (const side of parent.sides) expect(side.colour).toBe(parent.colour);
    }
  });

  it('is stable: the same guests in any order give the same colours at both levels (every reload and device)', () => {
    const guests = [g('BRIDE', 'FRIENDS'), g('GROOM', 'FAMILY'), g('BOTH', 'WORK', ARMY), g(null, 'OTHER'), g('BRIDE', 'FRIENDS'), g('GROOM', 'OTHER', BOOK)];
    const colours = (list: Grouped[]) =>
      Object.fromEntries(relationTree(list).flatMap((parent): [string, number][] => [[parent.key, parent.colour], ...parent.sides.map((side): [string, number] => [side.key, side.colour])]));
    const expected = colours(guests);
    expect(colours([...guests].reverse())).toEqual(expected);
    expect(colours([guests[3], guests[0], guests[5], guests[4], guests[2], guests[1]].filter((guest) => guest !== undefined))).toEqual(expected);
    // A renamed type keeps its colour.
    expect(colours(guests.map((guest) => (guest.relationType?.id !== ARMY.id ? guest : { ...guest, relationType: { ...ARMY, name: 'Navy' } })))).toEqual(expected);
  });

  it('has a design token for every palette colour, light and dark', () => {
    for (let index = 1; index <= GROUP_PALETTE_SIZE; index += 1) {
      expect(tokens.match(new RegExp(`--wf-color-group-${String(index)}:`, 'g'))).toHaveLength(3);
    }
    expect(tokens).not.toContain(`--wf-color-group-${String(GROUP_PALETTE_SIZE + 1)}:`);
  });
});

describe('the highlight parameter', () => {
  it('round-trips relation and side keys, sorted, and drops malformed ones', () => {
    const keys = new Set(['GROOM.FAMILY', `BRIDE.${ARMY.id}`, NOT_SET_KEY, 'FRIENDS', '_']);
    const text = formatHighlight(keys);
    expect(text).toBe(`BRIDE.${ARMY.id},FRIENDS,GROOM.FAMILY,_,${NOT_SET_KEY}`);
    expect(parseHighlight(text)).toEqual(keys);
    expect(parseHighlight('BRIDE.FRIENDS,<script>,a.b.c,')).toEqual(new Set(['BRIDE.FRIENDS']));
    expect(parseHighlight(null)).toEqual(new Set());
  });

  it('keeps a D-121 link (side keys) as a narrowed highlight', () => {
    expect(parseHighlight('BRIDE.FAMILY,GROOM.FAMILY')).toEqual(new Set(['BRIDE.FAMILY', 'GROOM.FAMILY']));
  });

  it('drops side keys whose relation is on at every side', () => {
    expect(normaliseHighlight(new Set(['FRIENDS', 'BRIDE.FRIENDS', 'GROOM.FAMILY']))).toEqual(new Set(['FRIENDS', 'GROOM.FAMILY']));
  });
});

describe('pressHighlight (both levels)', () => {
  const press = (active: string[], key: string) => [...pressHighlight(new Set(active), key)].sort();

  it('turns a relation on at every side, and off from either level', () => {
    expect(press([], 'FRIENDS')).toEqual(['FRIENDS']);
    expect(press(['FRIENDS'], 'FRIENDS')).toEqual([]);
    expect(press(['BRIDE.FRIENDS', 'BOTH.FRIENDS', 'GROOM.FAMILY'], 'FRIENDS')).toEqual(['GROOM.FAMILY']);
    // Several relations at once.
    expect(press(['FAMILY'], 'FRIENDS')).toEqual(['FAMILY', 'FRIENDS']);
  });

  it('narrows to a side, adds and removes sides, and widens back when the last side goes', () => {
    expect(press(['FRIENDS'], 'BRIDE.FRIENDS')).toEqual(['BRIDE.FRIENDS']);
    expect(press(['BRIDE.FRIENDS'], 'BOTH.FRIENDS')).toEqual(['BOTH.FRIENDS', 'BRIDE.FRIENDS']);
    expect(press(['BOTH.FRIENDS', 'BRIDE.FRIENDS'], 'BOTH.FRIENDS')).toEqual(['BRIDE.FRIENDS']);
    expect(press(['BRIDE.FRIENDS', 'FAMILY'], 'BRIDE.FRIENDS')).toEqual(['FAMILY', 'FRIENDS']);
    expect(press(['FAMILY'], 'GROOM.FRIENDS')).toEqual(['FAMILY', 'GROOM.FRIENDS']);
  });
});
