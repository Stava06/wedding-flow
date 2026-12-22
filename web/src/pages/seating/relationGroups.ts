import type { SeatingGuest } from '../../api/generated/model';

/**
 * Relation groups for the seating page's colours (D-121), at two levels:
 *
 * - **Relation** (the legend's chips): a guest's own relation type when set, else their relation
 *   ("Friends", "Army friends"), else "Not set". Each of the couple's own types is a group of its own.
 * - **Side** (a relation's sub-chips, shown once the relation is highlighted): the relation split by
 *   side ("Bride · Friends", "Both sides · Friends"); a guest without a side is in "No side".
 *
 * A relation's colour is fixed; its sides share it and differ by a marker (the dot's shape), so
 * colour is never the only cue. Pure functions: the page derives the groups from the plan, the
 * components only read them.
 */

/** The number of hues in the group palette (`--wf-color-group-1` … `-10`, DESIGN_TOKENS §1.6). */
export const GROUP_PALETTE_SIZE = 10;

/** The key of the "Not set" relation, and of its "no side" sub-group (`_._`). */
export const NOT_SET_RELATION = '_';
export const NOT_SET_KEY = '_._';

const SIDES = ['BRIDE', 'GROOM', 'BOTH'] as const;
const RELATIONS = ['FAMILY', 'FRIENDS', 'WORK', 'OTHER'] as const;

export type Side = (typeof SIDES)[number];
type Relation = (typeof RELATIONS)[number];

/** The built-in relations keep the first hues whether or not the plan has them, so "Friends" is always the same colour. */
const FIXED_COLOUR: Record<Relation, number> = { FAMILY: 1, FRIENDS: 2, WORK: 3, OTHER: 4 };
/** The couple's own types go round the remaining hues (5…10) by id, so they never take a built-in relation's hue. */
const FIRST_TYPE_COLOUR = 5;

interface GroupBase {
  relation: Relation | null;
  relationType: { id: string; name: string } | null;
  /** Guests of the plan in this group. */
  count: number;
  /** 1…{@link GROUP_PALETTE_SIZE}, or 0 for "Not set" (the neutral token). */
  colour: number;
}

/** A relation-level group: a legend chip. */
export interface RelationParent extends GroupBase {
  level: 'relation';
  /**
   * Stable and URL-safe, without a dot: the built-in relation (`FRIENDS`), the relation type's id
   * (the id, not the name, so a renamed type keeps its colour), or `_` for "Not set".
   */
  key: string;
  /** Its side sub-groups in side order (bride, groom, both, no side). */
  sides: RelationGroup[];
}

/** A side-level group: one side of a relation, a sub-chip; also the group a guest's dot and name show. */
export interface RelationGroup extends GroupBase {
  level: 'side';
  /** `<side>.<relation key>` with `_` for "not set": `BRIDE.FRIENDS`, `_.FAMILY`, `GROOM.<uuid>`, `_._` (the D-121 keys). */
  key: string;
  side: Side | null;
  /** The key of its {@link RelationParent}. */
  parent: string;
}

type GroupedGuest = Pick<SeatingGuest, 'side' | 'relation' | 'relationType'>;

const sideOf = (guest: GroupedGuest): Side | null => SIDES.find((side) => side === guest.side) ?? null;
const relationOf = (guest: GroupedGuest): Relation | null => RELATIONS.find((relation) => relation === guest.relation) ?? null;

/** The guest's relation-level key (see {@link RelationParent.key}). */
export function relationKey(guest: GroupedGuest): string {
  return guest.relationType?.id ?? relationOf(guest) ?? NOT_SET_RELATION;
}

/** The guest's side-level key (see {@link RelationGroup.key}). */
export function groupKey(guest: GroupedGuest): string {
  return `${sideOf(guest) ?? '_'}.${relationKey(guest)}`;
}

/** The relation-level key a side-level key belongs to. */
export function parentKeyOf(key: string): string {
  return key.slice(key.indexOf('.') + 1);
}

/** Whether any guest has a side or a relation: without one, the page shows no legend and no dots. */
export function hasRelations(guests: readonly GroupedGuest[]): boolean {
  return guests.some((guest) => groupKey(guest) !== NOT_SET_KEY);
}

const rank = (list: readonly string[], value: string | null) => (value === null ? list.length : list.indexOf(value));
const byId = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);

/** Built-in relations in their fixed order, then the couple's own types by id, then "Not set". */
function compareParents(a: RelationParent, b: RelationParent): number {
  const tier = (group: RelationParent) => (group.relation !== null ? 0 : group.relationType !== null ? 1 : 2);
  const tiers = tier(a) - tier(b);
  if (tiers !== 0) return tiers;
  if (a.relationType !== null && b.relationType !== null) return byId(a.relationType.id, b.relationType.id);
  return rank(RELATIONS, a.relation) - rank(RELATIONS, b.relation);
}

/**
 * The plan's relation groups with their side sub-groups, counts and colours, in the canonical
 * order. Colours never depend on the order the guests come in: the built-in relations have fixed
 * hues (Family 1, Friends 2, Work 3, Other 4), the couple's own types take 5…10 in id order and
 * repeat past six (the legend's text tells them apart), and "Not set" takes the neutral colour.
 * Every side sub-group has its relation's colour.
 */
export function relationTree(guests: readonly GroupedGuest[]): RelationParent[] {
  const parents = new Map<string, RelationParent>();
  const leaves = new Map<string, RelationGroup>();
  for (const guest of guests) {
    const parentKey = relationKey(guest);
    let parent = parents.get(parentKey);
    if (parent === undefined) {
      const relationType = guest.relationType === null ? null : { id: guest.relationType.id, name: guest.relationType.name };
      parent = { level: 'relation', key: parentKey, relation: relationType === null ? relationOf(guest) : null, relationType, count: 0, colour: 0, sides: [] };
      parents.set(parentKey, parent);
    }
    parent.count += 1;
    const key = groupKey(guest);
    const leaf = leaves.get(key);
    if (leaf !== undefined) {
      leaf.count += 1;
      continue;
    }
    const created: RelationGroup = { level: 'side', key, side: sideOf(guest), parent: parentKey, relation: parent.relation, relationType: parent.relationType, count: 1, colour: 0 };
    leaves.set(key, created);
    parent.sides.push(created);
  }
  const ordered = [...parents.values()].sort(compareParents);
  let nextType = 0;
  for (const parent of ordered) {
    if (parent.relation !== null) parent.colour = FIXED_COLOUR[parent.relation];
    else if (parent.relationType !== null) {
      parent.colour = FIRST_TYPE_COLOUR + (nextType % (GROUP_PALETTE_SIZE - FIRST_TYPE_COLOUR + 1));
      nextType += 1;
    }
    parent.sides.sort((a, b) => rank(SIDES, a.side) - rank(SIDES, b.side));
    for (const side of parent.sides) side.colour = parent.colour;
  }
  return ordered;
}

/** Every side-level group of the plan, in the canonical order (by relation, then side). */
export function relationGroups(guests: readonly GroupedGuest[]): RelationGroup[] {
  return relationTree(guests).flatMap((parent) => parent.sides);
}

const SIDE_KEY = /^[A-Za-z_]+\.[A-Za-z0-9_-]+$/;
const RELATION_KEY = /^[A-Za-z0-9_-]+$/;

/**
 * The `highlight` search parameter: relation keys (`FRIENDS`, every side) and side keys
 * (`BRIDE.FRIENDS`, one side) joined by commas. The D-121 links held side keys only, so they keep
 * working as a narrowed highlight. Unknown keys are kept (a group may come back); malformed ones are dropped.
 */
export function parseHighlight(value: string | null): ReadonlySet<string> {
  if (value === null || value === '') return new Set();
  return new Set(value.split(',').filter((key) => SIDE_KEY.test(key) || RELATION_KEY.test(key)));
}

export function formatHighlight(keys: ReadonlySet<string>): string {
  return [...keys].sort().join(',');
}

/**
 * The highlight after pressing a chip, at either level:
 *
 * - A relation chip turns its relation on (every side) or, when its relation is on at any level, off.
 * - A side chip narrows its relation to that side; with sides already picked it adds or removes one,
 *   and removing the last one widens back to every side.
 *
 * `active` holds relation keys and side keys; a relation is never on at both levels at once.
 */
export function pressHighlight(active: ReadonlySet<string>, key: string): Set<string> {
  const next = new Set(active);
  if (!key.includes('.')) {
    const on = next.has(key) || [...next].some((other) => other.includes('.') && parentKeyOf(other) === key);
    for (const other of active) if (other === key || (other.includes('.') && parentKeyOf(other) === key)) next.delete(other);
    if (!on) next.add(key);
    return next;
  }
  const parent = parentKeyOf(key);
  if (next.has(key)) {
    next.delete(key);
    if (![...next].some((other) => other.includes('.') && parentKeyOf(other) === parent)) next.add(parent);
  } else {
    next.delete(parent);
    next.add(key);
  }
  return next;
}

/** Drops side keys whose relation is on at the relation level (every side already counts). */
export function normaliseHighlight(keys: ReadonlySet<string>): Set<string> {
  return new Set([...keys].filter((key) => !key.includes('.') || !keys.has(parentKeyOf(key))));
}
