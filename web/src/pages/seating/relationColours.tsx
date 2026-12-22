import { createContext, useCallback, useContext, useId, useMemo } from 'react';
import { Button, ToggleButton, ToggleButtonGroup } from 'react-aria-components';
import { useSearchParams } from 'react-router';
import type { SeatingGuest, SeatingPlan, SeatingTable } from '../../api/generated/model';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { formatHighlight, groupKey, hasRelations, NOT_SET_KEY, parseHighlight, relationGroups, type RelationGroup } from './relationGroups';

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
  /** The plan's groups in the canonical (colour) order. */
  groups: readonly RelationGroup[];
  /** The highlighted group keys (only groups of the plan). */
  active: ReadonlySet<string>;
  groupOf: (guest: GroupedGuest) => RelationGroup | undefined;
  /** "Bride · Friends", "Groom · Army friends", "Friends", "Not set". */
  label: (group: RelationGroup) => string;
  /** `hit` for a guest of a highlighted group, `dim` for the others, `undefined` with nothing highlighted. */
  guestState: (guest: GroupedGuest) => 'hit' | 'dim' | undefined;
  /** Undefined with nothing highlighted. */
  tableHighlight: (table: SeatingTable) => TableHighlight | undefined;
  /** The distinct groups seated at a table, in the canonical order (named by the floor map's title and caption). */
  tableGroups: (table: SeatingTable) => RelationGroup[];
  toggle: (keys: ReadonlySet<string>) => void;
  clear: () => void;
}

const RelationColoursContext = createContext<RelationColours | null>(null);
export const RelationColoursProvider = RelationColoursContext.Provider;

/** The seating page's relation colours, or null where there are none (no provider, or no guest has a relation). */
export function useRelationColours(): RelationColours | null {
  return useContext(RelationColoursContext);
}

/**
 * Builds the relation colours for the plan (D-121): the groups, the highlight kept in the
 * `highlight` search parameter, and polite announcements when it changes. Null when no guest has a
 * side or a relation: then the page shows neither the legend nor the dots.
 */
export function useRelationColoursValue(plan: SeatingPlan | undefined): RelationColours | null {
  const { t } = useI18n();
  const announce = useAnnounce();
  const [search, setSearch] = useSearchParams();
  const guests = plan?.guests;
  const enabled = guests !== undefined && hasRelations(guests);
  const groups = useMemo(() => (guests === undefined ? [] : relationGroups(guests)), [guests]);
  const byKey = useMemo(() => new Map(groups.map((group) => [group.key, group])), [groups]);
  const requested = search.get(HIGHLIGHT_PARAM);
  const active = useMemo(() => new Set([...parseHighlight(requested)].filter((key) => byKey.has(key))), [requested, byKey]);
  const byGuest = useMemo(() => new Map((guests ?? []).map((guest) => [guest.guestId, byKey.get(groupKey(guest))])), [guests, byKey]);

  const label = useCallback(
    (group: RelationGroup) => {
      if (group.key === NOT_SET_KEY) return t('seatingRelations.notSet');
      const relation = group.relationType?.name ?? (group.relation === null ? undefined : t(`relation.${group.relation}`));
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

  const toggle = useCallback(
    (keys: ReadonlySet<string>) => {
      const added = [...keys].filter((key) => !active.has(key)).map((key) => byKey.get(key));
      const removed = [...active].filter((key) => !keys.has(key)).map((key) => byKey.get(key));
      write(keys);
      const parts = [
        ...added.map((group) =>
          group === undefined
            ? ''
            : t('seatingRelations.on', {
                group: label(group),
                count: group.count,
              }),
        ),
        ...removed.map((group) => (group === undefined ? '' : t('seatingRelations.off', { group: label(group) }))),
      ].filter((part) => part !== '');
      if (parts.length > 0) announce(parts.join(' '));
    },
    [active, byKey, write, t, label, announce],
  );

  const clear = useCallback(() => {
    write(new Set());
    announce(t('seatingRelations.cleared'));
  }, [write, announce, t]);

  return useMemo<RelationColours | null>(() => {
    if (!enabled) return null;
    const groupOf = (guest: GroupedGuest) => byKey.get(groupKey(guest));
    const seatedGroups = (table: SeatingTable) =>
      table.assignments.map((assignment) => byGuest.get(assignment.guestId)).filter((group): group is RelationGroup => group !== undefined);
    return {
      groups,
      active,
      groupOf,
      label,
      guestState: (guest) => {
        if (active.size === 0) return undefined;
        return active.has(groupKey(guest)) ? 'hit' : 'dim';
      },
      tableHighlight: (table) => {
        if (active.size === 0) return undefined;
        const hits = new Map<RelationGroup, number>();
        for (const group of seatedGroups(table)) if (active.has(group.key)) hits.set(group, (hits.get(group) ?? 0) + 1);
        if (hits.size === 0) return { state: 'dim', colour: 0, count: 0 };
        // The ring takes the hue of the group with the most guests there; a tie goes to the canonical order.
        const [main] = [...hits].sort((a, b) => b[1] - a[1] || groups.indexOf(a[0]) - groups.indexOf(b[0]));
        const count = [...hits.values()].reduce((sum, n) => sum + n, 0);
        return { state: 'hit', colour: main?.[0].colour ?? 0, count };
      },
      tableGroups: (table) => {
        const present = new Set(seatedGroups(table));
        return groups.filter((group) => present.has(group));
      },
      toggle,
      clear,
    };
  }, [enabled, groups, active, byKey, byGuest, label, toggle, clear]);
}

/** A group's dot: decorative (the legend and the guest's accessible name carry the group in text). */
export function GroupDot({ group }: { group: RelationGroup }) {
  return <span aria-hidden="true" className="wf-group-dot" data-group-colour={group.colour} />;
}

const chipClass =
  'wf-press relative inline-flex min-h-target-row shrink-0 select-none items-center gap-2 rounded-full border border-line bg-canvas px-3 text-sm whitespace-nowrap text-fg data-hovered:border-line-strong data-hovered:bg-surface data-selected:border-(--wf-group) data-selected:bg-[color-mix(in_srgb,var(--wf-group)_14%,var(--wf-color-bg-canvas))] data-selected:shadow-[inset_0_0_0_1px_var(--wf-group)] pointer-coarse:min-h-target';
const clearClass =
  'wf-press inline-flex min-h-target-row shrink-0 select-none items-center rounded-md px-3 text-sm font-medium text-fg-accent underline decoration-fg-accent/40 underline-offset-[0.2em] data-hovered:decoration-fg-accent pointer-coarse:min-h-target';

/**
 * The legend (D-121, UX.md §6.10): one toggle chip per group with its dot, name and guest count, in
 * the canonical order. Pressing a chip highlights that group's guests and the tables they sit at;
 * several can be on, and "Clear" turns them all off. The chips are one toggle group (Tab reaches
 * it, the arrow keys move between chips). On a phone the row scrolls sideways instead of wrapping.
 */
export function RelationLegend() {
  const { t } = useI18n();
  const colours = useRelationColours();
  const labelId = useId();
  if (colours === null) return null;
  const { groups, active, label, toggle, clear } = colours;
  return (
    <div className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 md:flex-nowrap" data-relation-legend>
      <span id={labelId} className="shrink-0 text-sm font-medium text-fg-muted">
        {t('seatingRelations.legend')}
      </span>
      <ToggleButtonGroup
        aria-labelledby={labelId}
        selectionMode="multiple"
        selectedKeys={active}
        onSelectionChange={(keys) => {
          toggle(new Set([...keys].map(String)));
        }}
        // A phone gives the chips a full-width row of their own that scrolls sideways (label and "Clear"
        // above it); from 768 px they follow the label and wrap. The padding keeps the focus ring visible.
        className="order-last -my-1 flex w-full min-w-0 flex-nowrap gap-2 overflow-x-auto px-1 py-1 md:order-none md:w-auto md:flex-initial md:flex-wrap md:overflow-visible"
      >
        {groups.map((group) => {
          const name = label(group);
          return (
            // The name comes from the content ("Bride · Friends 2 guests"), so it holds the visible text (2.5.3).
            <ToggleButton key={group.key} id={group.key} data-group-colour={group.colour} className={chipClass}>
              <GroupDot group={group} />
              <bdi>{name}</bdi>
              <span className="text-fg-muted" data-numeric>
                {group.count}
              </span>
              <span className="sr-only"> {t('seatingRelations.chipGuests', { count: group.count })}</span>
            </ToggleButton>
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
