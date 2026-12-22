import type { SeatingGuest } from '../../api/generated/model';

/**
 * Relation groups for the seating page's colours (D-121). A guest's group is their side with their
 * own relation type when set, else with their relation; a guest with only one of the two is in a
 * group of that part alone ("Friends", "Bride"), and one with neither is "Not set".
 *
 * Pure functions: the page derives the groups from the plan, the components only read them.
 */

/** The number of hues in the group palette (`--wf-color-group-1` … `-10`, DESIGN_TOKENS §1.6). */
export const GROUP_PALETTE_SIZE = 10;

/** The key of the "Not set" group. */
export const NOT_SET_KEY = '_._';

const SIDES = ['BRIDE', 'GROOM', 'BOTH'] as const;
const RELATIONS = ['FAMILY', 'FRIENDS', 'WORK', 'OTHER'] as const;

type Side = (typeof SIDES)[number];
type Relation = (typeof RELATIONS)[number];

export interface RelationGroup {
  /**
   * Stable and URL-safe: `<side>.<relation>` with `_` for "not set" and the relation type's id in
   * place of the relation (`BRIDE.FRIENDS`, `_.FAMILY`, `GROOM.<uuid>`, `_._`). The id, not the
   * name, so a renamed type keeps its colour.
   */
  key: string;
  side: Side | null;
  relation: Relation | null;
  relationType: { id: string; name: string } | null;
  /** Guests of the plan in this group. */
  count: number;
  /** 1…{@link GROUP_PALETTE_SIZE}, or 0 for "Not set" (the neutral token). */
  colour: number;
}

type GroupedGuest = Pick<SeatingGuest, 'side' | 'relation' | 'relationType'>;

const sideOf = (guest: GroupedGuest): Side | null => SIDES.find((side) => side === guest.side) ?? null;
const relationOf = (guest: GroupedGuest): Relation | null => RELATIONS.find((relation) => relation === guest.relation) ?? null;

/** The guest's group key (see {@link RelationGroup.key}). */
export function groupKey(guest: GroupedGuest): string {
  const relation = guest.relationType?.id ?? relationOf(guest) ?? '_';
  return `${sideOf(guest) ?? '_'}.${relation}`;
}

/** Whether any guest has a side or a relation: without one, the page shows no legend and no dots. */
export function hasRelations(guests: readonly GroupedGuest[]): boolean {
  return guests.some((guest) => groupKey(guest) !== NOT_SET_KEY);
}

const rank = (list: readonly string[], value: string | null) => (value === null ? list.length : list.indexOf(value));

/**
 * The canonical order, which is also the colour order: by side (bride, groom, both, none), then the
 * built-in relations in their fixed order, then the couple's own types by id, then "no relation".
 * Ids, not names, so a rename doesn't move a colour; the same data gives the same colours on every
 * device and reload.
 */
function compareKeys(a: RelationGroup, b: RelationGroup): number {
  const side = rank(SIDES, a.side) - rank(SIDES, b.side);
  if (side !== 0) return side;
  const tier = (group: RelationGroup) => (group.relationType !== null ? 1 : group.relation !== null ? 0 : 2);
  const tiers = tier(a) - tier(b);
  if (tiers !== 0) return tiers;
  if (a.relationType !== null && b.relationType !== null) return a.relationType.id < b.relationType.id ? -1 : a.relationType.id > b.relationType.id ? 1 : 0;
  return rank(RELATIONS, a.relation) - rank(RELATIONS, b.relation);
}

/**
 * The plan's groups with their counts and colours, in the canonical order. Colours go round the
 * palette in that order (the palette's own order alternates warm and cool hues, so neighbours
 * differ); past ten groups they repeat, and the legend's text tells them apart. "Not set" always
 * takes the neutral colour.
 */
export function relationGroups(guests: readonly GroupedGuest[]): RelationGroup[] {
  const byKey = new Map<string, RelationGroup>();
  for (const guest of guests) {
    const key = groupKey(guest);
    const group = byKey.get(key);
    if (group !== undefined) {
      group.count += 1;
      continue;
    }
    const relationType = guest.relationType === null ? null : { id: guest.relationType.id, name: guest.relationType.name };
    byKey.set(key, {
      key,
      side: sideOf(guest),
      relation: relationType === null ? relationOf(guest) : null,
      relationType,
      count: 1,
      colour: 0,
    });
  }
  const groups = [...byKey.values()].sort(compareKeys);
  let next = 0;
  for (const group of groups) {
    if (group.key === NOT_SET_KEY) continue;
    group.colour = (next % GROUP_PALETTE_SIZE) + 1;
    next += 1;
  }
  return groups;
}

/** The `highlight` search parameter: group keys joined by commas. Unknown keys are kept (a group may come back). */
export function parseHighlight(value: string | null): ReadonlySet<string> {
  if (value === null || value === '') return new Set();
  return new Set(value.split(',').filter((key) => /^[A-Za-z_]+\.[A-Za-z0-9_-]+$/.test(key)));
}

export function formatHighlight(keys: ReadonlySet<string>): string {
  return [...keys].sort().join(',');
}
