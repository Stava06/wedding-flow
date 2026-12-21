import { useRef, useState } from 'react';
import { Button, Header, Menu, MenuItem, MenuSection, Popover, useDrag } from 'react-aria-components';
import type { SeatingGuest, SeatingTable } from '../../api/generated/model';
import { familyAt, fits, freeSeats, infantsFollowing } from '../../api/seating';
import { useI18n } from '../../i18n/I18nProvider';
import { GUEST_DRAG_TYPE, usePollingPause, useSeating } from './seatingContext';
import { useTableLabels } from './tableLabels';

export const menuItem =
  'flex min-h-target-min cursor-default items-center gap-2 rounded-sm px-3 py-2 text-sm outline-none data-disabled:text-fg-muted data-focused:bg-selected';
export const menuHeader = 'px-3 py-1 text-sm font-semibold text-fg-muted';
export const popover = 'z-(--wf-z-popover) max-h-[60vh] min-w-sidebar overflow-auto rounded-md border border-line-strong bg-canvas p-1 shadow-2';
const chipClass =
  'inline-flex min-h-target-min max-w-full items-center gap-1 rounded-full border border-line-strong bg-canvas px-3 text-sm text-fg data-hovered:bg-surface data-pressed:bg-sunken';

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

/**
 * The chip's details after the name: age group, "no seat" for infants without one (D-19), the
 * attention flag: "declined" (D-15) or "without family" (D-111), and the bringer (D-106).
 */
function useChipDetails() {
  const { t } = useI18n();
  return (guest: SeatingGuest, needsAttention: boolean, attentionReason: string | null): string[] => {
    const details: string[] = [];
    if (guest.ageGroup === 'CHILD') details.push(t('seating.chip.child'));
    if (guest.ageGroup === 'INFANT') details.push(guest.needsSeat ? t('seating.chip.infant') : t('seating.chip.infantNoSeat'));
    if (needsAttention) details.push(attentionReason === 'INFANT_WITHOUT_FAMILY' ? t('seating.chip.withoutFamily') : t('seating.chip.declined'));
    // D-106: whose plus-one this is ("Dana Levi +1").
    if (guest.broughtByName !== null) details.push(t('guests.broughtBy', { name: guest.broughtByName }));
    return details;
  };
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
}: {
  guest: SeatingGuest;
  needsAttention?: boolean;
  attentionReason?: string | null;
}) {
  const { t } = useI18n();
  const { plan, tables, canEdit, guestName, place } = useSeating();
  const tableChoice = useTableChoice();
  const details = useChipDetails()(guest, needsAttention, attentionReason);
  const name = guestName(guest);
  const text = details.length === 0 ? name : t('seating.chip.withDetails', { name, details: details.join(', ') });
  // The menu is the keyboard path, so the drag needs no separate drag button: only the native
  // drag handlers are used (`hasDragButton` keeps React Aria's own Enter-to-drag off the chip).
  const trigger = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const { dragProps, isDragging } = useDrag({
    hasDragButton: true,
    isDisabled: !canEdit,
    getItems: () => [{ [GUEST_DRAG_TYPE]: guest.guestId, 'text/plain': name }],
    getAllowedDropOperations: () => ['move'],
  });
  // Released when the menu closes, the drag ends, editing turns off, or the chip unmounts (a guest
  // seated, moved or unseated meanwhile), so polling can't stay paused (UX.md §4).
  usePollingPause(canEdit && (open || isDragging));

  const content = (
    <>
      {needsAttention && <span aria-hidden="true">⚠</span>}
      <span className="truncate">
        <bdi>{name}</bdi>
        {details.length > 0 && <span className="text-fg-muted"> · {details.join(', ')}</span>}
      </span>
    </>
  );

  if (!canEdit) {
    return (
      <span className={`${chipClass} ${needsAttention ? 'border-warning-fg' : ''}`} title={text}>
        {content}
      </span>
    );
  }

  const others = tables.filter((table) => table.id !== guest.tableId);
  const seated = guest.tableId !== null;
  return (
    <div
      draggable={dragProps.draggable === 'true'}
      onDragStart={dragProps.onDragStart}
      onDrag={dragProps.onDrag}
      onDragEnd={dragProps.onDragEnd}
      className={`max-w-full ${isDragging ? 'opacity-50' : ''}`}
      title={text}
    >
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
        className={`${chipClass} ${needsAttention ? 'border-warning-fg' : ''}`}
      >
        {content}
      </Button>
      <Popover triggerRef={trigger} isOpen={open} onOpenChange={setOpen} placement="bottom start" className={popover}>
          <Menu
            autoFocus="first"
            onClose={() => {
              setOpen(false);
            }}
            className="outline-none"
            aria-label={seated ? t('seating.menu.move', { name }) : t('seating.menu.seat', { name })}
            onAction={(key) => {
              const id = String(key);
              if (id === 'unseat') place(guest.guestId, null);
              else if (id.startsWith('table:')) place(guest.guestId, id.slice('table:'.length));
            }}
          >
            <MenuSection>
              <Header className={menuHeader}>{seated ? t('seating.menu.move', { name }) : t('seating.menu.seat', { name })}</Header>
              {others.map((table) => {
                const choice = tableChoice(table, [guest, ...infantsFollowing(plan, guest.guestId, guest.tableId)]);
                return (
                  <MenuItem key={table.id} id={`table:${table.id}`} isDisabled={!choice.available} textValue={choice.label} className={menuItem}>
                    {choice.label}
                  </MenuItem>
                );
              })}
              {others.length === 0 ? (
                <MenuItem id="none" isDisabled className={menuItem}>
                  {t('seating.menu.noTables')}
                </MenuItem>
              ) : null}
            </MenuSection>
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
