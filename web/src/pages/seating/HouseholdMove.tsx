// D-123: a household moves as one. The refusal shown at the table when it doesn't fit ("Table 2 has
// 3 free seats; the Riveras are 5.") with its two shortcuts, and the "Move only some…" picker.
import { useState } from 'react';
import { Button } from 'react-aria-components';
import { CAPACITY_MAX, householdMovers, takesSeat, type HouseholdRefusal } from '../../api/seating';
import { rowButton } from '../../components/buttons';
import { CheckboxField, FormDialog } from '../../components/FormDialog';
import { useI18n } from '../../i18n/I18nProvider';
import { useSeating } from './seatingContext';
import { useTableLabels } from './tableLabels';

/**
 * The refused household move, inline (the rejected-placement pattern: `role="alert"`, so it is
 * announced): the reason, "Enlarge Table 2 to 5" (only up to the 30-seat maximum) and "Move only
 * some…".
 */
export function HouseholdRefusalNotice({ refusal }: { refusal: HouseholdRefusal }) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { tables, refusalActions } = useSeating();
  const table = tables.find((candidate) => candidate.id === refusal.tableId);
  if (table === undefined) return null;
  const label = labels.label(table);
  return (
    <div role="alert" data-household-refusal className="flex flex-col gap-2 rounded-md border border-danger-fg bg-danger-subtle p-3 text-sm text-danger-fg">
      <p>{t('seatingHousehold.refusal', { table: label, free: refusal.freeSeats, household: refusal.household, needed: refusal.needed })}</p>
      <div className="flex flex-wrap gap-2">
        {refusal.enlargeTo <= CAPACITY_MAX && (
          <Button onPress={refusalActions.enlarge} className={rowButton}>
            {t('seatingHousehold.enlarge', { table: label, capacity: refusal.enlargeTo })}
          </Button>
        )}
        <Button onPress={refusalActions.moveSome} className={rowButton}>
          {t('seatingHousehold.moveSome')}
        </Button>
        <Button onPress={refusalActions.dismiss} className={rowButton}>
          {t('dialog.close')}
        </Button>
      </div>
    </div>
  );
}

/**
 * "Move only some…": the household's members who would move, with checkboxes (the dragged guest
 * checked); at most the table's free seats of seat-taking guests. Moves the chosen ones with one
 * `seatHousehold` call; the others stay where they are.
 */
export function MoveSomeDialog({ refusal, onClose, onMove }: { refusal: HouseholdRefusal; onClose: () => void; onMove: (guestIds: string[]) => void }) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { plan, tables, guestName } = useSeating();
  const table = tables.find((candidate) => candidate.id === refusal.tableId);
  const members = householdMovers(plan, refusal.guestId, refusal.tableId);
  const [chosen, setChosen] = useState<ReadonlySet<string>>(() => new Set([refusal.guestId]));
  const [error, setError] = useState<string>();
  if (table === undefined) return null;
  const label = labels.label(table);
  const free = Math.max(0, table.capacity - table.seatsTaken);
  const picked = members.filter((member) => chosen.has(member.guestId));
  return (
    <FormDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('seatingHousehold.moveSomeTitle', { household: refusal.household, table: label })}
      submitLabel={t('seatingHousehold.moveSomeSubmit', { count: picked.length })}
      error={error}
      onSubmit={() => {
        if (picked.length === 0) setError(t('seatingHousehold.moveSomeNone'));
        else if (picked.filter(takesSeat).length > free) setError(t('seatingHousehold.moveSomeTooMany', { free }));
        else {
          onMove(picked.map((member) => member.guestId));
          onClose();
        }
      }}
    >
      <p className="text-sm text-fg-muted">{t('seatingHousehold.moveSomeHint', { table: label, free })}</p>
      <fieldset className="flex flex-col">
        <legend className="sr-only">{t('seatingHousehold.moveSomeTitle', { household: refusal.household, table: label })}</legend>
        {members.map((member) => (
          <CheckboxField
            key={member.guestId}
            label={<bdi>{guestName(member)}</bdi>}
            checked={chosen.has(member.guestId)}
            onChange={(checked) => {
              setError(undefined);
              setChosen((previous) => {
                const next = new Set(previous);
                if (checked) next.add(member.guestId);
                else next.delete(member.guestId);
                return next;
              });
            }}
          />
        ))}
      </fieldset>
    </FormDialog>
  );
}
