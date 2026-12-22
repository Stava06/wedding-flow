import { useEffect, useRef, useState } from 'react';
import { Button, Header, Menu, MenuItem, MenuSection, Popover, SubmenuTrigger, useDrag } from 'react-aria-components';
import type { SeatingGuest, SeatingTable } from '../../api/generated/model';
import { familyAt, fits, freeSeats, householdMovers, infantsFollowing, movesAsHousehold } from '../../api/seating';
import { badgeClass } from '../../components/surfaces';
import { useI18n } from '../../i18n/I18nProvider';
import { AlertIcon, GripIcon } from '../../shell/icons';
import { GUEST_DRAG_TYPE, usePollingPause, useSeating } from './seatingContext';
import { GroupDot, useRelationColours } from './relationColours';
import type { RelationGroup } from './relationGroups';
import { useTableLabels } from './tableLabels';

export const menuItem =
  'flex min-h-target-min cursor-default items-center gap-2 rounded-sm px-3 py-2 text-sm outline-none data-disabled:text-fg-muted data-focused:bg-selected';
export const menuHeader = 'px-3 py-1 text-sm font-semibold text-fg-muted';
export const popover = 'z-(--wf-z-popover) max-h-[60vh] min-w-sidebar overflow-auto rounded-md border border-line-strong bg-canvas p-1 shadow-2';

/**
 * A guest is a list row, not a pill (the owner on the pill wall: "this is just not readable"): the
 * name first, then small badges, so people never look like the buttons around them. 32 px rows for
 * a mouse, 44 px for touch (mobile-native).
 */
const rowBase = 'flex min-h-target-row w-full min-w-0 items-center gap-2 rounded-sm text-start text-sm text-fg pointer-coarse:min-h-target';
const rowClass = `${rowBase} px-2`;
/**
 * The name truncates at its own end: `dir="auto"` puts the ellipsis after a Latin name in the
 * Hebrew UI too (not over its first letters); the alignment still follows the page.
 */
export const nameClass = 'min-w-0 flex-1 truncate text-left [[dir=rtl]_&]:text-right';
// An editor's row: the grip sits in a 24 px column, so the names line up with the household names
// next to the selection checkboxes in the unseated panel.
const editableRowClass = `${rowBase} cursor-grab px-1 data-hovered:bg-surface data-pressed:bg-sunken data-focus-visible:-outline-offset-2`;

/**
 * A table as a menu choice: "Table 4 · Cohen · 3 of 10 free", "full (unavailable)" (wireframe,
 * §2.7; D-98), or, for an infant whose family isn't there, "no one from The Cohens here
 * (unavailable)" (D-111; the server checks it too). The menus list the tables by number. `guests`
 * are everyone the placement seats: a household, or a guest with the infants who move along.
 */
export function useTableChoice() {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { plan } = useSeating();
  return (table: SeatingTable, guests: readonly SeatingGuest[]) => {
    const label = labels.label(table);
    const withFamily = (infant: SeatingGuest) =>
      guests.some((other) => other.householdId === infant.householdId && other.ageGroup !== 'INFANT') || familyAt(plan, infant, table.id);
    const lonely = guests.find((guest) => !withFamily(guest));
    if (lonely !== undefined) {
      return { available: false, label: t('seating.menu.tableNoFamily', { table: label, household: lonely.householdName }) };
    }
    const available = fits(table, guests);
    return {
      available,
      label: available
        ? t('seating.menu.tableFree', { table: label, free: freeSeats(table), capacity: table.capacity })
        : t('seating.menu.tableFull', { table: label }),
    };
  };
}

/** macOS calls Alt "Option" (D-123's drag hint). */
function isApple(): boolean {
  return typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.userAgent);
}

interface ChipDetail {
  text: string;
  /** `age` and `attention` show as badges; `note` (whose plus-one) as muted text. */
  kind: 'age' | 'attention' | 'note';
}

/**
 * The chip's details after the name: age group, "no seat" for infants without one (D-19), the
 * attention flag: "declined" (D-15) or "without family" (D-111), and the bringer (D-106).
 */
function useChipDetails() {
  const { t } = useI18n();
  return (guest: SeatingGuest, needsAttention: boolean, attentionReason: string | null): ChipDetail[] => {
    const details: ChipDetail[] = [];
    if (guest.ageGroup === 'CHILD') details.push({ text: t('seating.chip.child'), kind: 'age' });
    if (guest.ageGroup === 'INFANT') details.push({ text: guest.needsSeat ? t('seating.chip.infant') : t('seating.chip.infantNoSeat'), kind: 'age' });
    if (needsAttention) {
      details.push({ text: attentionReason === 'INFANT_WITHOUT_FAMILY' ? t('seating.chip.withoutFamily') : t('seating.chip.declined'), kind: 'attention' });
    }
    // D-106: whose plus-one this is ("Dana Levi +1").
    if (guest.broughtByName !== null) details.push({ text: t('guests.broughtBy', { name: guest.broughtByName }), kind: 'note' });
    return details;
  };
}

/** The row's content: the name (truncated, the full text is the title), then the badges. */
function RowContent({ name, details, grip, group }: { name: string; details: readonly ChipDetail[]; grip: boolean; group?: RelationGroup | undefined }) {
  const note = details.find((detail) => detail.kind === 'note');
  return (
    <>
      {grip && (
        <span className="flex w-6 shrink-0 justify-center text-fg-muted" aria-hidden="true">
          <GripIcon />
        </span>
      )}
      {group !== undefined && <GroupDot group={group} />}
      <span dir="auto" className={nameClass} data-guest-name>
        <bdi>{name}</bdi>
        {note !== undefined && <span className="text-fg-muted"> · {note.text}</span>}
      </span>
      {details
        .filter((detail) => detail.kind !== 'note')
        .map((detail) => (
          <span key={detail.text} className={`${detail.kind === 'attention' ? badgeClass.warning : badgeClass.neutral} shrink-0`}>
            {detail.kind === 'attention' && <AlertIcon />}
            {detail.text}
          </span>
        ))}
    </>
  );
}

/**
 * A guest (UX.md §6.10, ACCESSIBILITY_AND_I18N §2.7): for an editor a focusable button that opens
 * the "Seat at… / Move to… / Unseat" menu (Enter, Space, a click or a tap: the single-pointer
 * alternative to dragging, 2.5.7), and a drag source for pointer users (React Aria `useDrag`). For
 * a VIEWER plain text.
 */
export function GuestChip({
  guest,
  needsAttention = false,
  attentionReason = null,
  grip = true,
}: {
  guest: SeatingGuest;
  needsAttention?: boolean;
  attentionReason?: string | null;
  /** The drag handle's dots; off where the row's own layout already marks it (a solo guest's card). */
  grip?: boolean;
}) {
  const { t } = useI18n();
  const { plan, tables, canEdit, guestName, place, moveGuest, dragging, setDragging } = useSeating();
  const tableChoice = useTableChoice();
  const labels = useTableLabels();
  const tableLabel = (table: SeatingTable) => labels.label(table);
  const details = useChipDetails()(guest, needsAttention, attentionReason);
  const name = guestName(guest);
  // D-121: the relation group's dot, and its name in the accessible name and the tooltip (never colour alone).
  const colours = useRelationColours();
  const group = colours?.groupOf(guest);
  const described = [...details.map((detail) => detail.text), ...(group === undefined || colours === null ? [] : [colours.label(group)])];
  const text = described.length === 0 ? name : t('seating.chip.withDetails', { name, details: described.join(', ') });
  const relation = { 'data-group-colour': group?.colour, 'data-relation-state': colours?.guestState(guest) };
  // The menu is the keyboard path, so the drag needs no separate drag button: only the native
  // drag handlers are used (`hasDragButton` keeps React Aria's own Enter-to-drag off the chip).
  const trigger = useRef<HTMLButtonElement>(null);
  const preview = useRef<HTMLDivElement>(null);
  const [open, setOpen] = useState(false);
  // D-123: a drag moves the household; the members who'd move, if it went to a table where none sits.
  const asHousehold = canEdit && movesAsHousehold(plan, guest);
  const household = asHousehold ? householdMovers(plan, guest.guestId, '') : [];
  const { dragProps, isDragging } = useDrag({
    hasDragButton: true,
    isDisabled: !canEdit,
    getItems: () => [{ [GUEST_DRAG_TYPE]: guest.guestId, 'text/plain': name }],
    // Copy and link only carry the Alt (Option) modifier: "move only this guest" (useGuestDrop).
    getAllowedDropOperations: () => ['move', 'copy', 'link'],
  });
  // Released when the menu closes, the drag ends, editing turns off, or the chip unmounts (a guest
  // seated, moved or unseated meanwhile), so polling can't stay paused (UX.md §4).
  usePollingPause(canEdit && (open || isDragging));
  // D-123: while this guest's household is dragged, its members' rows are highlighted.
  useEffect(() => {
    if (!isDragging || !asHousehold) return undefined;
    setDragging({ householdId: guest.householdId, guestId: guest.guestId });
    return () => {
      setDragging(null);
    };
  }, [isDragging, asHousehold, guest.householdId, guest.guestId, setDragging]);
  const moving = dragging !== null && dragging.householdId === guest.householdId && guest.rsvpStatus === 'ATTENDING';

  if (!canEdit) {
    return (
      <span className={rowClass} title={text} {...relation}>
        <RowContent name={name} details={details} grip={false} group={group} />
        {group !== undefined && colours !== null && <span className="sr-only">, {colours.label(group)}</span>}
      </span>
    );
  }

  const others = tables.filter((table) => table.id !== guest.tableId);
  const seated = guest.tableId !== null;
  const onlyKey = t(isApple() ? 'seatingHousehold.keyOption' : 'seatingHousehold.keyAlt');
  const menuTitle = asHousehold
    ? t(seated ? 'seatingHousehold.menuMove' : 'seatingHousehold.menuSeat', { household: guest.householdName, count: household.length })
    : seated
      ? t('seating.menu.move', { name })
      : t('seating.menu.seat', { name });
  const onlyTitle = t(seated ? 'seatingHousehold.menuOnlyMove' : 'seatingHousehold.menuOnlySeat', { name });
  /** This guest alone (with the infants who follow, D-111): every other table, full ones unavailable. */
  const singleChoices = (prefix: string) =>
    others.map((table) => {
      const choice = tableChoice(table, [guest, ...infantsFollowing(plan, guest.guestId, guest.tableId)]);
      return (
        <MenuItem key={table.id} id={`${prefix}${table.id}`} isDisabled={!choice.available} textValue={choice.label} className={menuItem}>
          {choice.label}
        </MenuItem>
      );
    });
  const householdChoice = (table: SeatingTable, movers: readonly SeatingGuest[]) => {
    if (movers.length === 0) return { available: false, label: t('seatingHousehold.allThere', { table: tableLabel(table) }) };
    if (fits(table, movers)) return tableChoice(table, movers);
    return {
      available: true,
      label: t('seatingHousehold.tableTooSmall', { table: tableLabel(table), free: freeSeats(table), capacity: table.capacity, count: movers.filter((m) => m.ageGroup !== 'INFANT' || m.needsSeat).length }),
    };
  };
  return (
    <div
      draggable={dragProps.draggable === 'true'}
      onDragStart={(event) => {
        dragProps.onDragStart?.(event);
        // D-123: the drag image says who moves: "The Riveras (5)", and how to move only this guest.
        if (asHousehold && preview.current !== null) event.dataTransfer.setDragImage(preview.current, 16, 16);
      }}
      onDrag={dragProps.onDrag}
      onDragEnd={dragProps.onDragEnd}
      className={`w-full min-w-0 rounded-sm ${isDragging ? 'opacity-50' : ''} ${moving ? 'bg-selected outline-2 outline-accent' : ''}`}
      title={text}
      data-household-moving={moving ? '' : undefined}
      {...relation}
    >
      {asHousehold && (
        // Off-screen until the browser snapshots it as the drag image; hidden from assistive tech.
        <div ref={preview} aria-hidden="true" data-drag-preview className="pointer-events-none fixed start-0 -top-[1000px] flex flex-col rounded-md border border-line-strong bg-canvas px-3 py-2 text-sm shadow-2">
          <span className="font-semibold">{t('seatingHousehold.drag', { household: guest.householdName, count: household.length })}</span>
          <span className="text-fg-muted">{t('seatingHousehold.dragHint', { key: onlyKey, guest: name })}</span>
        </div>
      )}
      {/* Not a MenuTrigger: that opens on pointer down, which would turn every drag into a menu.
          The menu opens on press (pointer up, Enter or Space), so a drag never opens it. */}
      <Button
        ref={trigger}
        aria-label={text}
        aria-haspopup="menu"
        aria-expanded={open}
        onPress={() => {
          setOpen(true);
        }}
        className={editableRowClass}
      >
        <RowContent name={name} details={details} grip={grip} group={group} />
      </Button>
      <Popover triggerRef={trigger} isOpen={open} onOpenChange={setOpen} placement="bottom start" className={popover}>
          <Menu
            autoFocus="first"
            onClose={() => {
              setOpen(false);
            }}
            className="outline-none"
            aria-label={menuTitle}
            onAction={(key) => {
              const id = String(key);
              if (id === 'unseat') place(guest.guestId, null);
              else if (id.startsWith('table:')) moveGuest(guest.guestId, id.slice('table:'.length), false);
              else if (id.startsWith('only:')) moveGuest(guest.guestId, id.slice('only:'.length), true);
            }}
          >
            <MenuSection>
              <Header className={menuHeader}>{menuTitle}</Header>
              {asHousehold
                ? tables.map((table) => {
                    // D-123: the household's members who'd move there; a table too small stays
                    // available, and choosing it explains why nothing moved, with the shortcuts.
                    const movers = householdMovers(plan, guest.guestId, table.id);
                    const label = householdChoice(table, movers);
                    return (
                      <MenuItem key={table.id} id={`table:${table.id}`} isDisabled={!label.available} textValue={label.label} className={menuItem}>
                        {label.label}
                      </MenuItem>
                    );
                  })
                : singleChoices('table:')}
              {tables.length === 0 || (!asHousehold && others.length === 0) ? (
                <MenuItem id="none" isDisabled className={menuItem}>
                  {t('seating.menu.noTables')}
                </MenuItem>
              ) : null}
            </MenuSection>
            {asHousehold && others.length > 0 ? (
              <MenuSection>
                <SubmenuTrigger>
                  <MenuItem id="only" textValue={onlyTitle} className={menuItem}>
                    {onlyTitle}
                  </MenuItem>
                  <Popover className={popover}>
                    <Menu
                      aria-label={onlyTitle}
                      className="outline-none"
                      onAction={(key) => {
                        const id = String(key);
                        if (id.startsWith('only:')) moveGuest(guest.guestId, id.slice('only:'.length), true);
                        setOpen(false);
                      }}
                    >
                      {singleChoices('only:')}
                    </Menu>
                  </Popover>
                </SubmenuTrigger>
              </MenuSection>
            ) : null}
            {seated ? (
              <MenuSection>
                <MenuItem id="unseat" className={menuItem}>
                  {t('seating.menu.unseat')}
                </MenuItem>
              </MenuSection>
            ) : null}
          </Menu>
      </Popover>
    </div>
  );
}
