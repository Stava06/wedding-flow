import { useId, useMemo, useState } from 'react';
import { Button, Header, Menu, MenuItem, MenuSection, MenuTrigger, Popover } from 'react-aria-components';
import type { SeatingGuest } from '../../api/generated/model';
import { soloName } from '../../api/guests';
import { normalizeSearch } from '../../api/seating';
import { rowButton, secondaryButton } from '../../components/buttons';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { GuestChip, menuHeader, menuItem, popover, useTableChoice } from './GuestChip';
import { usePollingPause, useSeating } from './seatingContext';
import { useGuestDrop } from './useGuestDrop';

const SEARCH_MAX = 100;

/**
 * "Seat household together…" (UX.md §6.10): the same table menu, for all the household's unseated
 * attending members. Members still waiting for an answer aren't seated (SEAT-7); the menu says how
 * many there are (D-100).
 */
function SeatTogether({ householdName, members, waiting }: { householdName: string; members: SeatingGuest[]; waiting: number }) {
  const { t } = useI18n();
  const { tables, placeAll } = useSeating();
  const tableChoice = useTableChoice();
  // Its own pause token (not a key shared by name: two households can have the same name),
  // released on unmount too, for example when another user seats the household meanwhile.
  const [open, setOpen] = useState(false);
  usePollingPause(open);
  const label = t('seating.household.seatTogetherFor', { household: householdName });
  return (
    <MenuTrigger isOpen={open} onOpenChange={setOpen}>
      {/* The name starts with the visible text (2.5.3 Label in Name): "Seat together… Cohen family". */}
      <Button aria-label={t('seating.household.seatTogetherLabel', { household: householdName })} className={rowButton}>
        {t('seating.household.seatTogether')}
      </Button>
      <Popover placement="bottom end" className={popover}>
        <Menu
          className="outline-none"
          aria-label={label}
          onAction={(key) => {
            const id = String(key);
            if (id.startsWith('table:')) {
              placeAll(
                members.map((member) => member.guestId),
                id.slice('table:'.length),
              );
            }
          }}
        >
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
        </Menu>
      </Popover>
    </MenuTrigger>
  );
}

/**
 * A household member who hasn't answered yet (D-100): shown greyed with "Waiting for RSVP", so the
 * household is seen whole, but neither draggable nor seatable (SEAT-7).
 */
function WaitingGuest({ guest }: { guest: SeatingGuest }) {
  const { t } = useI18n();
  const { guestName } = useSeating();
  const name = guestName(guest);
  return (
    <span className="inline-flex min-h-target-min max-w-full items-center gap-1 rounded-full border border-dashed border-line-strong px-3 text-sm text-fg-muted">
      <span className="truncate">
        <bdi>{name}</bdi> · {t('seating.chip.waiting')}
      </span>
    </span>
  );
}

/**
 * The unseated attending guests (UX.md §6.10): search (case- and accent-insensitive, in memory),
 * a tag filter, grouped by household with "Seat household together…". A household's members who
 * haven't answered yet are listed greyed with it (D-100). A solo guest is listed as just the person
 * (D-112). Dropping a seated guest's chip here unseats them.
 */
export function UnseatedPanel() {
  const { t, locale } = useI18n();
  const { plan, canEdit, guestName, place, openGroup } = useSeating();
  const headingId = useId();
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
  const households = new Map<string, { name: string; members: SeatingGuest[]; waiting: SeatingGuest[] }>();
  for (const guest of shown) {
    const entry = households.get(guest.householdId) ?? { name: guest.householdName, members: [], waiting: [] };
    (guest.rsvpStatus === 'ATTENDING' ? entry.members : entry.waiting).push(guest);
    households.set(guest.householdId, entry);
  }
  const collator = new Intl.Collator(locale, { sensitivity: 'base', numeric: true });
  const groups = [...households].sort((a, b) => collator.compare(a[1].name, b[1].name));
  const filtered = needle !== '' || tagId !== '';
  // Selected households that still have unseated guests (others were seated meanwhile).
  const unseatedHouseholds = new Map(unseated.map((guest) => [guest.householdId, guest.householdName]));
  const selected = [...picked].filter((id) => unseatedHouseholds.has(id)).map((id) => ({ id, name: unseatedHouseholds.get(id) ?? '' }));
  const tagName = tags.find(([id]) => id === tagId)?.[1];

  return (
    <section
      ref={ref}
      {...dropProps}
      aria-labelledby={headingId}
      className={`flex flex-col gap-3 rounded-md border p-3 ${isDropTarget ? 'border-accent bg-selected' : 'border-line-subtle bg-surface'}`}
    >
      <h2 id={headingId} className="text-lg font-semibold">
        {t('seating.unseated.heading', { count: unseated.length })}
      </h2>
      <TextInput id="seating-search" label={t('seating.unseated.search')} value={query} maxLength={SEARCH_MAX} onChange={setQuery} />
      {tags.length > 0 && (
        <label className="flex flex-col gap-1">
          <span className="font-medium">{t('seating.unseated.tag')}</span>
          <select
            className="min-h-control rounded-md border border-line-strong bg-canvas px-3 text-fg"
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
      {canEdit && tagName !== undefined && (
        <Button
          onPress={() => {
            openGroup({ kind: 'tag', tag: { id: tagId, name: tagName } });
          }}
          className={`${secondaryButton} self-start`}
        >
          {t('seating.group.forTag', { tag: tagName })}
        </Button>
      )}
      {canEdit && selected.length > 0 && (
        <div className="flex flex-wrap items-center gap-2 rounded-md bg-selected p-2">
          <Button
            onPress={() => {
              openGroup({ kind: 'households', households: selected });
            }}
            className={secondaryButton}
          >
            {t('seating.group.forSelected', { count: selected.length })}
          </Button>
          <Button
            onPress={() => {
              setPicked(new Set());
            }}
            className={rowButton}
          >
            {t('seating.group.clearSelection')}
          </Button>
        </div>
      )}
      {filtered && (
        <p className="text-sm text-fg-muted" aria-live="polite">
          {/* Counts the guests to seat, like the heading; greyed members waiting for an RSVP aren't counted (PR #79 review). */}
          {t('seating.unseated.shown', { count: shown.filter((guest) => guest.rsvpStatus === 'ATTENDING').length })}
        </p>
      )}
      {unseated.length === 0 && !filtered && <p className="text-fg-muted">{t('seating.unseated.none')}</p>}
      {groups.length === 0 ? (
        filtered && <p className="text-fg-muted">{t('seating.unseated.noMatch')}</p>
      ) : (
        <ul className="flex flex-col gap-3" aria-label={t('seating.unseated.listLabel')}>
          {groups.map(([householdId, { name, members, waiting }]) => {
            // D-112: a solo guest (their group is named after them) shows as just the person: no
            // group heading repeating the name, and no "Seat together".
            const only = members.length + waiting.length === 1 ? (members[0] ?? waiting[0]) : undefined;
            const solo = only !== undefined && soloName(only) === name;
            return (
              <li key={householdId} className="flex flex-col gap-1">
                <div className="flex flex-wrap items-center gap-2">
                  {canEdit && members.length > 0 && (
                    <input
                      type="checkbox"
                      className="size-4 accent-accent"
                      aria-label={t('seating.group.select', { household: name })}
                      checked={picked.has(householdId)}
                      onChange={(event) => {
                        const checked = event.target.checked;
                        setPicked((current) => {
                          const next = new Set(current);
                          if (checked) next.add(householdId);
                          else next.delete(householdId);
                          return next;
                        });
                      }}
                    />
                  )}
                  {solo ? (
                    <div className="min-w-0 grow basis-label-min">{members.length > 0 ? <GuestChip guest={only} /> : <WaitingGuest guest={only} />}</div>
                  ) : (
                    <h3 className="min-w-0 grow basis-label-min text-sm font-semibold break-words">
                      <bdi>{name}</bdi>
                    </h3>
                  )}
                  {canEdit && members.length > 0 && members.length + waiting.length > 1 && (
                    <SeatTogether householdName={name} members={members} waiting={waiting.length} />
                  )}
                  {canEdit && members.length > 0 && (
                    <Button
                      aria-label={t('seating.group.forHouseholdLabel', { household: name })}
                      onPress={() => {
                        openGroup({ kind: 'households', households: [{ id: householdId, name }] });
                      }}
                      className={rowButton}
                    >
                      {t('seating.group.forHousehold')}
                    </Button>
                  )}
                </div>
                {!solo && (
                  <ul className="flex flex-wrap gap-1" aria-label={t('seating.unseated.householdLabel', { household: name })}>
                    {members.map((guest) => (
                      <li key={guest.guestId} className="max-w-full">
                        <GuestChip guest={guest} />
                      </li>
                    ))}
                    {waiting.map((guest) => (
                      <li key={guest.guestId} className="max-w-full">
                        <WaitingGuest guest={guest} />
                      </li>
                    ))}
                  </ul>
                )}
              </li>
            );
          })}
        </ul>
      )}
      <p className="text-sm text-fg-muted">{t('seating.unseated.footer')}</p>
    </section>
  );
}
