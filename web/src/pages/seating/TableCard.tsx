import { useState } from 'react';
import { Button, Menu, MenuItem, MenuTrigger, Popover } from 'react-aria-components';
import type { SeatingTable } from '../../api/generated/model';
import { badgeClass } from '../../components/surfaces';
import { MoreIcon } from '../../shell/icons';
import { useI18n } from '../../i18n/I18nProvider';
import { GuestChip, menuItem, popover } from './GuestChip';
import { HouseholdRefusalNotice } from './HouseholdMove';
import { useRelationColours } from './relationColours';
import { usePollingPause, useSeating } from './seatingContext';
import type { TableDialog } from './TableDialogs';
import { useTableLabels } from './tableLabels';
import { useGuestDrop } from './useGuestDrop';

/**
 * A table card (UX.md §6.10): the number as the large label (D-98), the name under it, "7 / 10" seats taken, the shape's outline, the guests as rows,
 * and "Full" with the warning border at capacity. A drop target for guest chips; the table's menu
 * (editors) edits or deletes it. In the list view (`list`) the rows flow into columns. Focus inside
 * the card (its menus included) makes it the table whose changes by others are announced.
 */
export function TableCard({ table, openDialog, list = false }: { table: SeatingTable; openDialog: (dialog: TableDialog) => void; list?: boolean }) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { plan, canEdit, moveGuest, refusal, trackFocus } = useSeating();
  const label = labels.label(table);
  const [menuOpen, setMenuOpen] = useState(false);
  usePollingPause(canEdit && menuOpen);
  // D-123: a drop moves the guest's household; Alt (Option) while dropping moves only the guest.
  const { ref, dropProps, isDropTarget } = useGuestDrop<HTMLElement>((guestId, only) => {
    moveGuest(guestId, table.id, only);
  }, !canEdit);
  const full = table.seatsTaken >= table.capacity;
  // D-121: a ring when highlighted groups sit here (with a count, not colour alone), dimmed otherwise.
  const highlight = useRelationColours()?.tableHighlight(table);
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
      // The label, not the heading: "Table 7 · Cohen & Levi" whatever the heading's layout (D-98).
      aria-label={label}
      data-shape={table.shape}
      // A drop target shows its own border, dimmed or not.
      data-relation-table={isDropTarget ? undefined : highlight?.state}
      data-group-colour={highlight?.state === 'hit' ? highlight.colour : undefined}
      className={`flex flex-col gap-3 border bg-canvas p-4 shadow-1 ${table.shape === 'ROUND' ? 'rounded-lg' : 'rounded-sm'} ${
        isDropTarget ? 'border-accent bg-selected' : full ? 'border-warning-fg' : 'border-line'
      }`}
    >
      <div className="flex items-start gap-2">
        <h3 className="flex min-w-0 flex-1 flex-col">
          <span className="font-display text-2xl leading-tight font-medium tracking-tight whitespace-nowrap" data-table-number>
            {labels.number(table.number)}
          </span>
          {table.nameSource !== 'NUMBER' && (
            <>
              <span className="sr-only"> · </span>
              <span className="text-sm font-medium break-words text-fg-muted">
                <bdi>{labels.name(table)}</bdi>
              </span>
            </>
          )}
        </h3>
        {canEdit && (
          <MenuTrigger isOpen={menuOpen} onOpenChange={setMenuOpen}>
            <Button aria-label={t('seating.table.actionsFor', { table: label })} className="wf-press -me-2 -mt-1 inline-flex size-target-row shrink-0 items-center justify-center rounded-md text-fg-muted data-hovered:bg-surface data-hovered:text-fg data-pressed:bg-sunken pointer-coarse:size-target">
              <MoreIcon />
            </Button>
            <Popover placement="bottom end" className={popover}>
              <Menu
                className="outline-none"
                aria-label={t('seating.table.actionsFor', { table: label })}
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
      {refusal?.tableId === table.id && <HouseholdRefusalNotice refusal={refusal} />}
      {/* Seats taken: the figure and a thin meter (static: a seat change by keyboard must not animate). */}
      <div aria-hidden="true" className="h-[4px] w-full overflow-hidden rounded-full bg-sunken">
        <div
          className={`h-full w-full ltr:origin-left rtl:origin-right ${full ? 'bg-warning-fg' : 'bg-accent'}`}
          style={{ transform: `scaleX(${String(Math.min(1, table.capacity === 0 ? 0 : table.seatsTaken / table.capacity))})` }}
        />
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <span className="text-sm font-medium" dir="ltr" data-numeric>
          <span className="sr-only">{t('seating.table.seatsLabel', { taken: table.seatsTaken, capacity: table.capacity })}</span>
          <span aria-hidden="true">
            {table.seatsTaken} / {table.capacity}
          </span>
        </span>
        {table.coupleTable && (
          <span className={badgeClass.accent}>
            <span aria-hidden="true">♥</span>
            {t('seating.table.coupleBadge')}
          </span>
        )}
        {highlight?.state === 'hit' && (
          <span className="inline-flex items-center gap-1 rounded-full border border-(--wf-group) px-2 text-sm font-medium" data-relation-count>
            <span aria-hidden="true" className="wf-group-dot" />
            {t('seatingRelations.tableHits', { count: highlight.count })}
          </span>
        )}
        {full && <span className={badgeClass.warning}>{t('seating.table.full')}</span>}
        <span className="ms-auto text-xs text-fg-muted">{t(`seating.shape.${table.shape === 'RECT' ? 'RECT' : 'ROUND'}`)}</span>
      </div>
      {guests.length === 0 ? (
        <p className="text-sm text-fg-muted">{canEdit ? t('seating.table.emptyEditable') : t('seating.table.empty')}</p>
      ) : (
        // One guest per row, as in the unseated panel; the wide list view flows the rows into columns.
        <ul
          aria-label={t('seating.table.guestsAt', { table: label })}
          className={`-mx-1 ${list ? 'grid grid-cols-[repeat(auto-fill,minmax(14rem,1fr))] gap-x-2' : 'flex flex-col'}`}
        >
          {guests.map(({ assignment, guest }) =>
            guest === undefined ? null : (
              <li key={guest.guestId} className="flex min-w-0">
                <GuestChip guest={guest} needsAttention={assignment.needsAttention} attentionReason={assignment.attentionReason} />
              </li>
            ),
          )}
        </ul>
      )}
    </section>
  );
}
