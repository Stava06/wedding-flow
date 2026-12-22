import { createContext, Fragment, useCallback, useContext, useId, useMemo } from 'react';
import { Button, ToggleButton, ToggleButtonGroup } from 'react-aria-components';
import { useSearchParams } from 'react-router';
import type { SeatingGuest, SeatingPlan, SeatingTable } from '../../api/generated/model';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import {
  formatHighlight,
  groupKey,
  hasRelations,
  NOT_SET_KEY,
  normaliseHighlight,
  parentKeyOf,
  parseHighlight,
  pressHighlight,
  relationKey,
  relationTree,
  type RelationGroup,
  type RelationParent,
} from './relationGroups';

/** The search parameter that keeps the highlighted groups, so a reload or a shared link keeps them. */
export const HIGHLIGHT_PARAM = 'highlight';

type GroupedGuest = Pick<SeatingGuest, 'side' | 'relation' | 'relationType'>;

/** How a table looks while groups are highlighted: a ring in `colour` with `count` guests, or dimmed. */
export interface TableHighlight {
  state: 'hit' | 'dim';
  colour: number;
  count: number;
}

export interface RelationColours {
  /** The plan's relation-level groups (the legend's chips), each with its side sub-groups, in the canonical order. */
  relations: readonly RelationParent[];
  /** Every side-level group in the canonical order (by relation, then side). */
  groups: readonly RelationGroup[];
  /** The highlighted keys, relation-level (`FRIENDS`) or side-level (`BRIDE.FRIENDS`); only groups of the plan. */
  active: ReadonlySet<string>;
  /** The relations highlighted at either level: their chips are pressed and show their side sub-chips. */
  expanded: ReadonlySet<string>;
  /** The guest's side-level group (its colour is the relation's). */
  groupOf: (guest: GroupedGuest) => RelationGroup | undefined;
  /** "Bride · Friends", "Groom · Army friends", "Friends", "Not set" for a side-level group; "Friends" for a relation. */
  label: (group: RelationGroup | RelationParent) => string;
  /** `hit` for a guest of a highlighted group, `dim` for the others, `undefined` with nothing highlighted. */
  guestState: (guest: GroupedGuest) => 'hit' | 'dim' | undefined;
  /** Undefined with nothing highlighted. */
  tableHighlight: (table: SeatingTable) => TableHighlight | undefined;
  /** The distinct side-level groups seated at a table, in the canonical order (named by the floor map's title and caption). */
  tableGroups: (table: SeatingTable) => RelationGroup[];
  /** Presses a chip at either level (see `pressHighlight`). */
  press: (key: string) => void;
  clear: () => void;
}

const RelationColoursContext = createContext<RelationColours | null>(null);
export const RelationColoursProvider = RelationColoursContext.Provider;

/** The seating page's relation colours, or null where there are none (no provider, or no guest has a relation). */
export function useRelationColours(): RelationColours | null {
  return useContext(RelationColoursContext);
}

/**
 * Builds the relation colours for the plan (D-121): the groups at both levels, the highlight kept
 * in the `highlight` search parameter, and polite announcements when it changes. Null when no guest
 * has a side or a relation: then the page shows neither the legend nor the dots.
 */
export function useRelationColoursValue(plan: SeatingPlan | undefined): RelationColours | null {
  const { t } = useI18n();
  const announce = useAnnounce();
  const [search, setSearch] = useSearchParams();
  const guests = plan?.guests;
  const enabled = guests !== undefined && hasRelations(guests);
  const relations = useMemo(() => (guests === undefined ? [] : relationTree(guests)), [guests]);
  const groups = useMemo(() => relations.flatMap((parent) => parent.sides), [relations]);
  const parentByKey = useMemo(() => new Map(relations.map((parent) => [parent.key, parent])), [relations]);
  const byKey = useMemo(() => new Map(groups.map((group) => [group.key, group])), [groups]);
  const requested = search.get(HIGHLIGHT_PARAM);
  const active = useMemo(
    () => normaliseHighlight(new Set([...parseHighlight(requested)].filter((key) => byKey.has(key) || parentByKey.has(key)))),
    [requested, byKey, parentByKey],
  );
  const expanded = useMemo(() => new Set([...active].map((key) => (key.includes('.') ? parentKeyOf(key) : key))), [active]);
  const byGuest = useMemo(() => new Map((guests ?? []).map((guest) => [guest.guestId, byKey.get(groupKey(guest))])), [guests, byKey]);

  const label = useCallback(
    (group: RelationGroup | RelationParent) => {
      const relation = group.relationType?.name ?? (group.relation === null ? undefined : t(`relation.${group.relation}`));
      if (group.level === 'relation') return relation ?? t('seatingRelations.notSet');
      if (group.key === NOT_SET_KEY) return t('seatingRelations.notSet');
      const side = group.side === null ? undefined : t(`seatingRelations.side.${group.side}`);
      if (side !== undefined && relation !== undefined) return t('seatingRelations.group', { side, relation });
      return side ?? relation ?? t('seatingRelations.notSet');
    },
    [t],
  );

  const write = useCallback(
    (keys: ReadonlySet<string>) => {
      setSearch(
        (current) => {
          const params = new URLSearchParams(current);
          if (keys.size === 0) params.delete(HIGHLIGHT_PARAM);
          else params.set(HIGHLIGHT_PARAM, formatHighlight(keys));
          return params;
        },
        { replace: true },
      );
    },
    [setSearch],
  );

  const press = useCallback(
    (key: string) => {
      const next = pressHighlight(active, key);
      write(next);
      const on = (group: RelationGroup | RelationParent) =>
        t(group.level === 'relation' && group.sides.length > 1 ? 'seatingRelations.onRelation' : 'seatingRelations.on', { group: label(group), count: group.count });
      const off = (group: RelationGroup | RelationParent) => t('seatingRelations.off', { group: label(group) });
      const parent = parentByKey.get(key.includes('.') ? parentKeyOf(key) : key);
      const side = byKey.get(key);
      if (parent === undefined) return;
      if (side === undefined) {
        // A relation chip: on at every side, or off.
        announce(next.has(key) ? on(parent) : off(parent));
      } else if (next.has(key)) {
        // A side chip narrowed the relation to it, or added a side.
        announce(on(side));
      } else {
        // A side chip removed its side: widened back to every side, or one side less.
        announce(next.has(parent.key) ? on(parent) : off(side));
      }
    },
    [active, byKey, parentByKey, write, t, label, announce],
  );

  const clear = useCallback(() => {
    write(new Set());
    announce(t('seatingRelations.cleared'));
  }, [write, announce, t]);

  return useMemo<RelationColours | null>(() => {
    if (!enabled) return null;
    const groupOf = (guest: GroupedGuest) => byKey.get(groupKey(guest));
    const isHit = (guest: GroupedGuest) => active.has(groupKey(guest)) || active.has(relationKey(guest));
    const seatedGroups = (table: SeatingTable) =>
      table.assignments.map((assignment) => byGuest.get(assignment.guestId)).filter((group): group is RelationGroup => group !== undefined);
    const groupHit = (group: RelationGroup) => active.has(group.key) || active.has(group.parent);
    return {
      relations,
      groups,
      active,
      expanded,
      groupOf,
      label,
      guestState: (guest) => {
        if (active.size === 0) return undefined;
        return isHit(guest) ? 'hit' : 'dim';
      },
      tableHighlight: (table) => {
        if (active.size === 0) return undefined;
        // Counted by relation: the sides of a relation share its hue.
        const hits = new Map<string, number>();
        for (const group of seatedGroups(table)) if (groupHit(group)) hits.set(group.parent, (hits.get(group.parent) ?? 0) + 1);
        if (hits.size === 0) return { state: 'dim', colour: 0, count: 0 };
        // The ring takes the hue of the relation with the most guests there; a tie goes to the canonical order.
        const order = (key: string) => relations.findIndex((parent) => parent.key === key);
        const [main] = [...hits].sort((a, b) => b[1] - a[1] || order(a[0]) - order(b[0]));
        const count = [...hits.values()].reduce((sum, n) => sum + n, 0);
        return { state: 'hit', colour: main === undefined ? 0 : (parentByKey.get(main[0])?.colour ?? 0), count };
      },
      tableGroups: (table) => {
        const present = new Set(seatedGroups(table));
        return groups.filter((group) => present.has(group));
      },
      press,
      clear,
    };
  }, [enabled, relations, groups, active, expanded, byKey, parentByKey, byGuest, label, press, clear]);
}

/**
 * A group's dot: decorative (the legend and the guest's accessible name carry the group in text). Its
 * colour is the relation's. Once a guest's relation is expanded in the legend (highlighted at either
 * level), its shape marks the side as well: a circle for the bride, a square for the groom, a diamond
 * for both sides, a ring for no side, the same shapes as the legend's side chips.
 */
export function GroupDot({ group, showSide }: { group: RelationGroup | RelationParent; showSide?: boolean }) {
  const expanded = useRelationColours()?.expanded;
  const side = group.level === 'side' && (showSide ?? expanded?.has(group.parent) === true) ? (group.side ?? 'NONE') : undefined;
  return <span aria-hidden="true" className="wf-group-dot" data-group-colour={group.colour} data-group-side={side} />;
}

const chipClass =
  'wf-press relative inline-flex min-h-target-row shrink-0 select-none items-center gap-2 rounded-full border border-line bg-canvas px-3 text-sm whitespace-nowrap text-fg data-hovered:border-line-strong data-hovered:bg-surface data-selected:border-(--wf-group) data-selected:bg-[color-mix(in_srgb,var(--wf-group)_14%,var(--wf-color-bg-canvas))] data-selected:shadow-[inset_0_0_0_1px_var(--wf-group)] pointer-coarse:min-h-target';
const clearClass =
  'wf-press inline-flex min-h-target-row shrink-0 select-none items-center rounded-md px-3 text-sm font-medium text-fg-accent underline decoration-fg-accent/40 underline-offset-[0.2em] data-hovered:decoration-fg-accent pointer-coarse:min-h-target';

/**
 * The legend (D-121, UX.md §6.10), at two levels. One toggle chip per relation (dot, name, guest
 * count) in the canonical order; pressing one highlights that relation's guests on every side and
 * the tables they sit at, and shows its side chips right after it ("Bride 3", "Both sides 3").
 * Pressing a side chip narrows the highlight to that side (several sides can be picked; unpicking
 * the last widens back to every side); pressing the relation again turns it off. Several relations
 * can be on, and "Clear" turns them all off. All chips are one toggle group (Tab reaches it, the
 * arrow keys move between chips at both levels). On a phone the row scrolls sideways instead of
 * wrapping.
 */
export function RelationLegend() {
  const { t } = useI18n();
  const colours = useRelationColours();
  const labelId = useId();
  if (colours === null) return null;
  const { relations, active, expanded, label, press, clear } = colours;
  // The group's own selection: the expanded relations' chips and the picked side chips.
  const pressed = new Set([...expanded, ...[...active].filter((key) => key.includes('.'))]);
  return (
    <div className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 md:flex-nowrap" data-relation-legend>
      <span id={labelId} className="shrink-0 text-sm font-medium text-fg-muted">
        {t('seatingRelations.legend')}
      </span>
      <ToggleButtonGroup
        aria-labelledby={labelId}
        selectionMode="multiple"
        selectedKeys={pressed}
        onSelectionChange={(keys) => {
          const next = new Set([...keys].map(String));
          const changed = [...next].find((key) => !pressed.has(key)) ?? [...pressed].find((key) => !next.has(key));
          if (changed !== undefined) press(changed);
        }}
        // A phone gives the chips a full-width row of their own that scrolls sideways (label and "Clear"
        // above it); from 768 px they follow the label and wrap. The padding keeps the focus ring visible.
        className="order-last -my-1 flex w-full min-w-0 flex-nowrap gap-2 overflow-x-auto px-1 py-1 md:order-none md:w-auto md:flex-initial md:flex-wrap md:overflow-visible"
      >
        {relations.map((relation) => {
          const name = label(relation);
          return (
            <Fragment key={relation.key}>
              {/* The name comes from the content ("Friends 6 guests"), so it holds the visible text (2.5.3). */}
              <ToggleButton id={relation.key} data-group-colour={relation.colour} className={chipClass}>
                <GroupDot group={relation} />
                <bdi>{name}</bdi>
                <span className="text-fg-muted" data-numeric>
                  {relation.count}
                </span>
                <span className="sr-only"> {t('seatingRelations.chipGuests', { count: relation.count })}</span>
              </ToggleButton>
              {expanded.has(relation.key) && (
                <span
                  role="group"
                  aria-label={t('seatingRelations.sides', { relation: name })}
                  data-group-colour={relation.colour}
                  data-relation-sides
                  className="inline-flex shrink-0 items-center gap-1 border-s-2 border-(--wf-group) ps-1"
                >
                  {relation.sides.map((side) => (
                    <ToggleButton key={side.key} id={side.key} data-group-colour={side.colour} className={`${chipClass} gap-1 px-2`}>
                      <GroupDot group={side} showSide />
                      <span>{side.side === null ? t('seatingRelations.noSide') : t(`seatingRelations.side.${side.side}`)}</span>
                      <span className="text-fg-muted" data-numeric>
                        {side.count}
                      </span>
                      <span className="sr-only"> {t('seatingRelations.sideChipGuests', { count: side.count, relation: name })}</span>
                    </ToggleButton>
                  ))}
                </span>
              )}
            </Fragment>
          );
        })}
      </ToggleButtonGroup>
      {active.size > 0 && (
        <Button aria-label={t('seatingRelations.clearLabel')} onPress={clear} className={`${clearClass} ms-auto md:ms-0`}>
          {t('seatingRelations.clear')}
        </Button>
      )}
    </div>
  );
}
