import { useId, useState } from 'react';
import { Button, Menu, MenuItem, MenuTrigger, Popover } from 'react-aria-components';
import type { SeatingTable } from '../../api/generated/model';
import { rowButton } from '../../components/buttons';
import { useI18n } from '../../i18n/I18nProvider';
import { GuestChip, menuItem, popover } from './GuestChip';
import { usePollingPause, useSeating } from './seatingContext';
import type { TableDialog } from './TableDialogs';
import { useGuestDrop } from './useGuestDrop';

/**
 * A table card (UX.md §6.10): name, "7 / 10" seats taken, the shape's outline, the guests as chips,
 * and "Full" with the warning border at capacity. A drop target for guest chips; the table's menu
 * (editors) edits or deletes it. In the list view (`list`) the guests are one per line. Focus inside
 * the card (its menus included) makes it the table whose changes by others are announced.
 */
export function TableCard({ table, openDialog, list = false }: { table: SeatingTable; openDialog: (dialog: TableDialog) => void; list?: boolean }) {
  const { t } = useI18n();
  const { plan, canEdit, place, trackFocus } = useSeating();
  const headingId = useId();
  const [menuOpen, setMenuOpen] = useState(false);
  usePollingPause(canEdit && menuOpen);
  const { ref, dropProps, isDropTarget } = useGuestDrop<HTMLElement>((guestId) => {
    place(guestId, table.id);
  }, !canEdit);
  const full = table.seatsTaken >= table.capacity;
  const guests = table.assignments
    .map((assignment) => ({ assignment, guest: plan.guests.find((guest) => guest.guestId === assignment.guestId) }))
    .filter((entry) => entry.guest !== undefined);

  return (
    <section
      ref={ref}
      {...dropProps}
      onFocus={(event) => {
        dropProps.onFocus?.(event);
        trackFocus(table.id, true);
      }}
      onBlur={(event) => {
        dropProps.onBlur?.(event);
        trackFocus(table.id, false);
      }}
      aria-labelledby={headingId}
      data-shape={table.shape}
      className={`flex flex-col gap-2 border-2 bg-canvas p-3 ${table.shape === 'ROUND' ? 'rounded-lg' : 'rounded-sm'} ${
        isDropTarget ? 'border-accent bg-selected' : full ? 'border-warning-fg' : 'border-line-strong'
      }`}
    >
      <div className="flex flex-wrap items-center gap-2">
        <h3 id={headingId} className="min-w-0 flex-1 truncate font-semibold">
          <bdi>{table.name}</bdi>
        </h3>
        <span className="text-sm" dir="ltr">
          <span className="sr-only">{t('seating.table.seatsLabel', { taken: table.seatsTaken, capacity: table.capacity })}</span>
          <span aria-hidden="true">
            {table.seatsTaken} / {table.capacity}
          </span>
        </span>
        {full && <span className="rounded-full bg-warning-subtle px-2 text-sm font-medium text-warning-fg">{t('seating.table.full')}</span>}
        {canEdit && (
          <MenuTrigger isOpen={menuOpen} onOpenChange={setMenuOpen}>
            <Button aria-label={t('seating.table.actionsFor', { table: table.name })} className={rowButton}>
              <span aria-hidden="true">⋯</span>
            </Button>
            <Popover placement="bottom end" className={popover}>
              <Menu
                className="outline-none"
                aria-label={t('seating.table.actionsFor', { table: table.name })}
                onAction={(key) => {
                  if (key === 'edit') openDialog({ kind: 'edit', table });
                  else if (key === 'delete') openDialog({ kind: 'delete', table });
                }}
              >
                <MenuItem id="edit" className={menuItem}>
                  {t('seating.table.editEllipsis')}
                </MenuItem>
                <MenuItem id="delete" className={menuItem}>
                  {t('seating.table.deleteEllipsis')}
                </MenuItem>
              </Menu>
            </Popover>
          </MenuTrigger>
        )}
      </div>
      <p className="text-sm text-fg-muted">{t(`seating.shape.${table.shape === 'RECT' ? 'RECT' : 'ROUND'}`)}</p>
      {guests.length === 0 ? (
        <p className="text-sm text-fg-muted">{canEdit ? t('seating.table.emptyEditable') : t('seating.table.empty')}</p>
      ) : (
        <ul aria-label={t('seating.table.guestsAt', { table: table.name })} className={list ? 'flex flex-col items-start gap-1' : 'flex flex-wrap gap-1'}>
          {guests.map(({ assignment, guest }) =>
            guest === undefined ? null : (
              <li key={guest.guestId} className="max-w-full">
                <GuestChip guest={guest} needsAttention={assignment.needsAttention} />
              </li>
            ),
          )}
        </ul>
      )}
    </section>
  );
}
