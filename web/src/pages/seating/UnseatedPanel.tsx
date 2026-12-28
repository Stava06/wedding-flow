import { useId, useMemo, useState } from 'react';
import { Button, Header, Input, Label, Menu, MenuItem, MenuSection, MenuTrigger, Popover, Separator, TextField } from 'react-aria-components';
import type { SeatingGuest } from '../../api/generated/model';
import { soloName } from '../../api/guests';
import { normalizeSearch } from '../../api/seating';
import { rowButton } from '../../components/buttons';
import { inputClass } from '../../components/fields';
import { badgeClass } from '../../components/surfaces';
import { useI18n } from '../../i18n/I18nProvider';
import { ClockIcon, MoreIcon } from '../../shell/icons';
import { GuestChip, menuHeader, menuItem, nameClass, popover, useTableChoice } from './GuestChip';
import { GroupDot, useRelationColours } from './relationColours';
import { usePollingPause, useSeating } from './seatingContext';
import { useTableLabels } from './tableLabels';
import { useGuestDrop } from './useGuestDrop';

const SEARCH_MAX = 100;

/** A household card's guests: attending and unseated (`members`), and still without an answer (`waiting`, D-100). */
interface HouseholdEntry {
  name: string;
  members: SeatingGuest[];
  waiting: SeatingGuest[];
}

/** A compact square menu button for a household card's header (the table cards use the same "⋯"). */
const moreButton =
  'wf-press inline-flex size-target-row shrink-0 items-center justify-center rounded-sm text-fg-muted data-hovered:bg-surface data-hovered:text-fg data-pressed:bg-sunken pointer-coarse:size-target';

/** The selection bar's buttons: row height (44 px for touch), the primary action filled. */
const barButton =
  'wf-press inline-flex min-h-target-row select-none items-center justify-center rounded-md px-3 text-sm font-medium data-disabled:opacity-55 pointer-coarse:min-h-target';
const barPrimary = `${barButton} bg-accent text-on-accent shadow-1 data-hovered:bg-accent-hover data-pressed:bg-accent-hover`;
const barQuiet = `${barButton} text-fg data-hovered:bg-surface data-pressed:bg-sunken`;

/**
 * A household's actions behind one "⋯" button, so actions no longer look like the guests next to
 * them: "New table…" (D-96) and, for a household with more than one listed member, "Seat … at…"
 * with every table (UX.md §6.10): it seats all the household's unseated attending members. Members
 * still waiting for an answer aren't seated (SEAT-7); the section header says how many there are
 * (D-100).
 */
function HouseholdActions({
  householdId,
  householdName,
  members,
  waiting,
  seatTogether,
}: {
  householdId: string;
  householdName: string;
  members: SeatingGuest[];
  waiting: number;
  seatTogether: boolean;
}) {
  const { t } = useI18n();
  const { tables, placeAll, openGroup } = useSeating();
  const tableChoice = useTableChoice();
  // Its own pause token (not a key shared by name: two households can have the same name),
  // released on unmount too, for example when another user seats the household meanwhile.
  const [open, setOpen] = useState(false);
  usePollingPause(open);
  const label = t('seating.unseated.actionsFor', { household: householdName });
  return (
    <MenuTrigger isOpen={open} onOpenChange={setOpen}>
      <Button aria-label={label} className={moreButton}>
        <MoreIcon />
      </Button>
      <Popover placement="bottom end" className={popover}>
        <Menu
          className="outline-none"
          aria-label={label}
          onAction={(key) => {
            const id = String(key);
            if (id === 'new-table') {
              openGroup({ kind: 'households', households: [{ id: householdId, name: householdName }] });
            } else if (id.startsWith('table:')) {
              placeAll(
                members.map((member) => member.guestId),
                id.slice('table:'.length),
              );
            }
          }}
        >
          <MenuSection>
            <MenuItem id="new-table" className={menuItem}>
              {t('seating.unseated.newTable')}
            </MenuItem>
          </MenuSection>
          {seatTogether ? (
            <>
              <Separator className="mx-2 my-1 border-t border-line-subtle" />
              <MenuSection>
                <Header className={menuHeader}>
                  {waiting > 0
                    ? t('seating.household.seatAtWaiting', { household: householdName, count: members.length, waiting })
                    : t('seating.household.seatAt', { household: householdName, count: members.length })}
                </Header>
                {tables.map((table) => {
                  const choice = tableChoice(table, members);
                  return (
                    <MenuItem key={table.id} id={`table:${table.id}`} isDisabled={!choice.available} textValue={choice.label} className={menuItem}>
                      {choice.label}
                    </MenuItem>
                  );
                })}
                {tables.length === 0 ? (
                  <MenuItem id="none" isDisabled className={menuItem}>
                    {t('seating.menu.noTables')}
                  </MenuItem>
                ) : null}
              </MenuSection>
            </>
          ) : null}
        </Menu>
      </Popover>
    </MenuTrigger>
  );
}

/**
 * A household member who hasn't answered yet (D-100): a muted row with a "Waiting for RSVP" badge,
 * so the household is seen whole, but neither draggable nor seatable (SEAT-7).
 */
function WaitingGuest({ guest, solo = false }: { guest: SeatingGuest; solo?: boolean }) {
  const { t } = useI18n();
  const { canEdit, guestName } = useSeating();
  const name = guestName(guest);
  const colours = useRelationColours();
  const group = colours?.groupOf(guest);
  // The clock takes the grip's column, so the name lines up with the draggable rows above it.
  const iconColumn = canEdit && !solo;
  return (
    <span
      className={`flex min-h-target-row w-full min-w-0 items-center gap-2 text-sm text-fg-muted pointer-coarse:min-h-target ${iconColumn ? 'px-1' : 'px-2'}`}
      data-group-colour={group?.colour}
      data-relation-state={colours?.guestState(guest)}
    >
      {iconColumn && (
        <span className="flex w-6 shrink-0 justify-center">
          <ClockIcon />
        </span>
      )}
      {group !== undefined && <GroupDot group={group} />}
      <span dir="auto" className={nameClass} data-guest-name>
        <bdi>{name}</bdi>
      </span>
      {group !== undefined && colours !== null && <span className="sr-only">, {colours.label(group)}</span>}
      <span className="sr-only"> · </span>
      <span className={`${badgeClass.neutral} shrink-0`}>{t('seating.chip.waiting')}</span>
    </span>
  );
}

/** A household's selection checkbox, in a row-height hit area. */
function SelectBox({ name, checked, onChange }: { name: string; checked: boolean; onChange: (checked: boolean) => void }) {
  const { t } = useI18n();
  return (
    <label className="inline-flex size-target-row shrink-0 cursor-pointer items-center justify-center pointer-coarse:size-target">
      <input
        type="checkbox"
        className="size-4 accent-accent"
        aria-label={t('seating.group.select', { household: name })}
        checked={checked}
        onChange={(event) => {
          onChange(event.target.checked);
        }}
      />
    </label>
  );
}

/**
 * The unseated attending guests (UX.md §6.10): search (case- and accent-insensitive, in memory)
 * and a tag filter side by side, then one card per household: a header (select, name, count, the
 * "⋯" actions) over its members as rows. A household's members who haven't answered yet are listed
 * muted with it (D-100). A solo guest is one row (D-112). Selected households get a bar at the
 * bottom with "New table" and "Clear". Dropping a seated guest's chip here unseats them.
 */
export function UnseatedPanel() {
  const { t, locale } = useI18n();
  const { plan, tables, canEdit, guestName, place, openGroup } = useSeating();
  const labels = useTableLabels();
  const headingId = useId();
  const lateId = useId();
  const [query, setQuery] = useState('');
  const [tagId, setTagId] = useState('');
  const [picked, setPicked] = useState<ReadonlySet<string>>(new Set());
  const { ref, dropProps, isDropTarget } = useGuestDrop<HTMLElement>((guestId) => {
    if (plan.guests.find((guest) => guest.guestId === guestId)?.tableId != null) place(guestId, null);
  }, !canEdit);

  // Only attending guests: right after "Unseat" in needs attention, the optimistic plan still holds
  // the declined guest (without a table) until the refetch drops them.
  const unseated = plan.guests.filter((guest) => guest.tableId === null && guest.rsvpStatus === 'ATTENDING');
  // D-100: the plan also holds the members without an answer of a household with an attending guest.
  const listed = plan.guests.filter((guest) => guest.tableId === null && (guest.rsvpStatus === 'ATTENDING' || guest.rsvpStatus === 'NO_ANSWER'));
  const tags = useMemo(() => {
    const byId = new Map<string, string>();
    for (const guest of plan.guests) for (const tag of guest.tags) byId.set(tag.id, tag.name);
    const collator = new Intl.Collator(locale, { sensitivity: 'base', numeric: true });
    return [...byId].sort((a, b) => collator.compare(a[1], b[1]));
  }, [plan.guests, locale]);

  const needle = normalizeSearch(query, locale);
  const shown = listed.filter(
    (guest) =>
      (tagId === '' || guest.tags.some((tag) => tag.id === tagId)) &&
      (needle === '' || normalizeSearch(`${guestName(guest)} ${guest.householdName}`, locale).includes(needle)),
  );
  const households = new Map<string, HouseholdEntry>();
  for (const guest of shown) {
    const entry = households.get(guest.householdId) ?? { name: guest.householdName, members: [], waiting: [] };
    (guest.rsvpStatus === 'ATTENDING' ? entry.members : entry.waiting).push(guest);
    households.set(guest.householdId, entry);
  }
  const collator = new Intl.Collator(locale, { sensitivity: 'base', numeric: true });
  const groups = [...households].sort((a, b) => collator.compare(a[1].name, b[1].name));
  const filtered = needle !== '' || tagId !== '';
  // D-124: a household whose family is seated (a non-infant member has a seat) and that still has
  // attending guests without one: mostly guests who said yes after the family was seated, when the
  // family's table was full (the server seats them when it has room). Listed first, under "Waiting
  // for a seat", with the table their family is at (most members, then the lower number), as the
  // server's LateSeating picks it.
  const familyTable = new Map<string, string>();
  const familyCounts = new Map<string, Map<string, number>>();
  for (const guest of plan.guests) {
    if (guest.tableId == null || guest.ageGroup === 'INFANT') continue;
    const byTable = familyCounts.get(guest.householdId) ?? new Map<string, number>();
    byTable.set(guest.tableId, (byTable.get(guest.tableId) ?? 0) + 1);
    familyCounts.set(guest.householdId, byTable);
  }
  const numberOf = new Map(tables.map((table) => [table.id, table.number]));
  for (const [householdId, byTable] of familyCounts) {
    const [best] = [...byTable].sort((a, b) => b[1] - a[1] || (numberOf.get(a[0]) ?? Infinity) - (numberOf.get(b[0]) ?? Infinity));
    if (best !== undefined) familyTable.set(householdId, best[0]);
  }
  const isLate = (householdId: string, members: SeatingGuest[]) => members.length > 0 && familyTable.has(householdId);
  const lateCount = unseated.filter((guest) => familyTable.has(guest.householdId)).length;
  const lateGroups = groups.filter(([householdId, { members }]) => isLate(householdId, members));
  const otherGroups = groups.filter(([householdId, { members }]) => !isLate(householdId, members));
  const familyTableLabel = (householdId: string) => {
    const table = tables.find((candidate) => candidate.id === familyTable.get(householdId));
    return table === undefined ? undefined : labels.label(table);
  };
  // Selected households that still have unseated guests (others were seated meanwhile).
  const unseatedHouseholds = new Map(unseated.map((guest) => [guest.householdId, guest.householdName]));
  const selected = [...picked].filter((id) => unseatedHouseholds.has(id)).map((id) => ({ id, name: unseatedHouseholds.get(id) ?? '' }));
  const tagName = tags.find(([id]) => id === tagId)?.[1];

  const renderCard = ([householdId, { name, members, waiting }]: [string, HouseholdEntry]) => {
    // D-112: a solo guest (their group is named after them) shows as just the person: one
    // row, no group heading repeating the name, and no "Seat together".
    const only = members.length + waiting.length === 1 ? (members[0] ?? waiting[0]) : undefined;
    const solo = only !== undefined && soloName(only) === name;
    const actionable = canEdit && members.length > 0;
    const checked = picked.has(householdId);
    const familyAt = isLate(householdId, members) ? familyTableLabel(householdId) : undefined;
    const card = `rounded-md border bg-canvas shadow-1 ${checked ? 'border-accent' : 'border-line-subtle'}`;
    if (solo) {
      return (
        <li key={householdId} className={`flex items-center p-1 ${card}`}>
          {actionable && (
            <SelectBox
              name={name}
              checked={checked}
              onChange={(next) => {
                toggle(householdId, next);
              }}
            />
          )}
          <div className="min-w-0 flex-1">{members.length > 0 ? <GuestChip guest={only} grip={false} /> : <WaitingGuest guest={only} solo />}</div>
          {actionable && <HouseholdActions householdId={householdId} householdName={name} members={members} waiting={0} seatTogether={false} />}
        </li>
      );
    }
    return (
      <li key={householdId} className={`flex flex-col ${card}`}>
        <div className="flex items-center gap-1 p-1">
          {actionable && (
            <SelectBox
              name={name}
              checked={checked}
              onChange={(next) => {
                toggle(householdId, next);
              }}
            />
          )}
          {/* The name gets the width; the count sits under it, muted. */}
          <div className={`flex min-w-0 flex-1 flex-col py-1 ${actionable ? '' : 'ps-2'}`}>
            <h3 className="text-sm font-semibold break-words">
              <bdi>{name}</bdi>
            </h3>
            <span className="text-xs text-fg-muted">
              {waiting.length > 0
                ? t('seating.unseated.memberCountWaiting', { count: members.length, waiting: waiting.length })
                : t('seating.unseated.memberCount', { count: members.length })}
            </span>
            {familyAt !== undefined && (
              <span className="text-xs text-fg-muted" data-family-table>
                {t('seating.unseated.familyAt', { table: familyAt })}
              </span>
            )}
          </div>
          {actionable && (
            <HouseholdActions
              householdId={householdId}
              householdName={name}
              members={members}
              waiting={waiting.length}
              seatTogether={members.length + waiting.length > 1}
            />
          )}
        </div>
        <ul className="flex flex-col border-t border-line-subtle p-1" aria-label={t('seating.unseated.householdLabel', { household: name })}>
          {members.map((guest) => (
            <li key={guest.guestId} className="flex min-w-0">
              <GuestChip guest={guest} />
            </li>
          ))}
          {waiting.map((guest) => (
            <li key={guest.guestId} className="flex min-w-0">
              <WaitingGuest guest={guest} />
            </li>
          ))}
        </ul>
      </li>
    );
  };

  const toggle = (householdId: string, checked: boolean) => {
    setPicked((current) => {
      const next = new Set(current);
      if (checked) next.add(householdId);
      else next.delete(householdId);
      return next;
    });
  };

  return (
    <section
      ref={ref}
      {...dropProps}
      aria-labelledby={headingId}
      className={`flex flex-col gap-3 rounded-lg border p-3 ${isDropTarget ? 'border-accent bg-selected' : 'border-line-subtle bg-surface'}`}
    >
      <h2 id={headingId} className="text-lg font-semibold">
        {t('seating.unseated.heading', { count: unseated.length })}
      </h2>
      {/* Search and tag side by side when there is room; the labels are for screen readers, the
          placeholder and "Any tag" say the same on screen. */}
      <div className="flex flex-wrap gap-2">
        <TextField id="seating-search" value={query} onChange={setQuery} autoComplete="off" className="min-w-0 grow-[2] basis-[10rem]">
          <Label className="sr-only">{t('seating.unseated.search')}</Label>
          <Input dir="auto" maxLength={SEARCH_MAX} placeholder={t('seating.unseated.search')} className={inputClass} />
        </TextField>
        {tags.length > 0 && (
          <label className="flex min-w-0 grow basis-[7rem]">
            <span className="sr-only">{t('seating.unseated.tag')}</span>
            <select
              className="min-h-control w-full rounded-md border border-line-strong bg-canvas px-3 text-fg shadow-1"
              value={tagId}
              onChange={(event) => {
                setTagId(event.target.value);
              }}
            >
              <option value="">{t('seating.unseated.anyTag')}</option>
              {tags.map(([id, name]) => (
                <option key={id} value={id}>
                  {name}
                </option>
              ))}
            </select>
          </label>
        )}
      </div>
      {((canEdit && tagName !== undefined) || filtered) && (
        <div className="flex flex-wrap items-center gap-2">
          {filtered && (
            <p className="min-w-0 grow text-sm text-fg-muted" aria-live="polite">
              {/* Counts the guests to seat, like the heading; greyed members waiting for an RSVP aren't counted (PR #79 review). */}
              {t('seating.unseated.shown', { count: shown.filter((guest) => guest.rsvpStatus === 'ATTENDING').length })}
            </p>
          )}
          {canEdit && tagName !== undefined && (
            <Button
              onPress={() => {
                openGroup({ kind: 'tag', tag: { id: tagId, name: tagName } });
              }}
              className={rowButton}
            >
              {t('seating.group.forTag', { tag: tagName })}
            </Button>
          )}
        </div>
      )}
      {unseated.length === 0 && !filtered && <p className="text-fg-muted">{t('seating.unseated.none')}</p>}
      {lateGroups.length > 0 && (
        <section aria-labelledby={lateId} className="flex flex-col gap-2 rounded-md border border-line-subtle bg-sunken p-2" data-late-attendees>
          <div className="flex flex-col gap-1 px-1">
            <h3 id={lateId} className="flex items-center gap-2 text-sm font-semibold">
              <ClockIcon />
              {t('seating.unseated.lateHeading', { count: lateCount })}
            </h3>
            <p className="text-xs text-fg-muted">{t('seating.unseated.lateHint')}</p>
          </div>
          <ul className="flex flex-col gap-2" aria-labelledby={lateId}>
            {lateGroups.map(renderCard)}
          </ul>
        </section>
      )}
      {groups.length === 0
        ? filtered && <p className="text-fg-muted">{t('seating.unseated.noMatch')}</p>
        : otherGroups.length > 0 && (
            <ul className="flex flex-col gap-2" aria-label={t('seating.unseated.listLabel')}>
              {otherGroups.map(renderCard)}
            </ul>
          )}
      <p className="text-sm text-fg-muted">{t('seating.unseated.footer')}</p>
      {/* The selection's actions stick to the bottom of the view while the list scrolls, and only
          exist while something is selected. */}
      {canEdit && selected.length > 0 && (
        <div className="wf-rise-in sticky bottom-3 z-(--wf-z-sticky) flex flex-wrap items-center gap-2 rounded-md border border-line-subtle bg-canvas p-2 shadow-2">
          <p className="min-w-0 grow ps-1 text-sm font-medium" data-numeric>
            {t('seating.unseated.selectedCount', { count: selected.length })}
          </p>
          <Button
            aria-label={t('seating.group.forSelected', { count: selected.length })}
            onPress={() => {
              openGroup({ kind: 'households', households: selected });
            }}
            className={barPrimary}
          >
            {t('seating.unseated.newTableShort')}
          </Button>
          <Button
            aria-label={t('seating.group.clearSelection')}
            onPress={() => {
              setPicked(new Set());
            }}
            className={barQuiet}
          >
            {t('seating.unseated.clear')}
          </Button>
        </div>
      )}
    </section>
  );
}
