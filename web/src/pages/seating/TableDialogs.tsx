import { useId, useState } from 'react';
import { Button } from 'react-aria-components';
import { createTable, deleteTable, updateTable } from '../../api/generated/endpoints/seating/seating';
import type { SeatingTable } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { actionErrorMessage, fieldErrorMessage, mapFieldErrors } from '../../api/problemMessages';
import { CAPACITY_MAX, CAPACITY_MIN, nextGridSpot, NUMBER_MAX, NUMBER_MIN, TABLE_NAME_MAX, TABLE_SHAPES, TABLES_MAX } from '../../api/seating';
import { rowButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { FormDialog } from '../../components/FormDialog';
import { RadioChoice, TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { useTableLabels } from './tableLabels';

export type TableDialog = { kind: 'create' } | { kind: 'edit'; table: SeatingTable } | { kind: 'delete'; table: SeatingTable };

type Field = 'name' | 'number' | 'capacity' | 'shape';
type Shape = (typeof TABLE_SHAPES)[number];

function without(errors: Partial<Record<Field, string>>, field: Field): Partial<Record<Field, string>> {
  return Object.fromEntries(Object.entries(errors).filter(([key]) => key !== field));
}

/**
 * The client-side checks of API.md §B9: name optional, at most 50 (D-97); number 1–9,999, optional
 * for a new table (D-98); capacity 1–30. The server's are the same.
 */
function validate(name: string, number: string, numberRequired: boolean, capacity: string): Partial<Record<Field, string>> {
  const errors: Partial<Record<Field, string>> = {};
  if (name.trim().length > TABLE_NAME_MAX) errors.name = 'TOO_LONG';
  const parsedNumber = Number(number);
  if (number.trim() === '') {
    if (numberRequired) errors.number = 'REQUIRED';
  } else if (!Number.isInteger(parsedNumber) || parsedNumber < NUMBER_MIN || parsedNumber > NUMBER_MAX) errors.number = 'OUT_OF_RANGE';
  const parsedCapacity = Number(capacity);
  if (capacity.trim() === '') errors.capacity = 'REQUIRED';
  else if (!Number.isInteger(parsedCapacity) || parsedCapacity < CAPACITY_MIN || parsedCapacity > CAPACITY_MAX) errors.capacity = 'OUT_OF_RANGE';
  return errors;
}

/** The name field's start value: only a custom name is editable text; an automatic one is empty (D-97). */
const customName = (table: SeatingTable | undefined) => (table?.nameSource === 'CUSTOM' ? table.name : '');

/**
 * Add or edit a table (UX.md §6.10, SEAT-2, SEAT-13, SEAT-14, SEAT-16): an optional name (empty =
 * named automatically after who sits there, D-97; "Use automatic name" resets a typed one), the
 * number (the next free one when empty, D-98), capacity (the plan's default table size for a new
 * table, D-95), shape and "This is the couple's table" (D-99). A new table goes to the next free
 * grid spot. The server's 409s land on their fields: `table-number-taken`, `couple-table-exists`,
 * `capacity-below-assigned` (SEAT-8); a partner's edit meanwhile (`stale-version`) reloads the
 * table's current values.
 */
/** What the table dialog saved. */
export type TableChange = { kind: 'created'; table: SeatingTable } | { kind: 'edited'; before: SeatingTable; after: SeatingTable };

export function TableFormDialog({
  dialog,
  tables,
  defaultCapacity,
  onClose,
  onSaved,
  refetch,
}: {
  dialog: { kind: 'create' } | { kind: 'edit'; table: SeatingTable };
  tables: SeatingTable[];
  defaultCapacity: number;
  onClose: () => void;
  /** The saved table: a new one, or the table before and after the edit (the page's undo history, D-110). */
  onSaved: (change: TableChange) => void;
  refetch: () => Promise<SeatingTable[]>;
}) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const initial = dialog.kind === 'edit' ? dialog.table : undefined;
  const [table, setTable] = useState(initial);
  const [name, setName] = useState(customName(initial));
  const [number, setNumber] = useState(initial === undefined ? '' : String(initial.number));
  const [capacity, setCapacity] = useState(String(initial?.capacity ?? defaultCapacity));
  const [shape, setShape] = useState<Shape>(initial?.shape ?? 'ROUND');
  const [couple, setCouple] = useState(initial?.coupleTable ?? false);
  const [errors, setErrors] = useState<Partial<Record<Field, string>>>({});
  const [seated, setSeated] = useState<number>();
  const [formError, setFormError] = useState<string>();
  const [pending, setPending] = useState(false);
  const coupleId = useId();

  const fieldError = (field: Field): string | undefined => {
    const code = errors[field];
    if (code === undefined) return undefined;
    if (code === 'TABLE_NUMBER_TAKEN') return t('seating.table.numberTaken', { number: number.trim() });
    if (code === 'CAPACITY_BELOW_ASSIGNED') return t('seating.table.capacityBelow', { count: seated ?? 0 });
    const limits = field === 'name' ? { maxLength: TABLE_NAME_MAX } : field === 'number' ? { min: NUMBER_MIN, max: NUMBER_MAX } : { min: CAPACITY_MIN, max: CAPACITY_MAX };
    const message = fieldErrorMessage(code, limits);
    return t(message.key, message.values);
  };

  /** The name to send: absent when unchanged, `null` to reset a custom name to automatic (D-97). */
  const namePatch = (): { name?: string | null } => {
    const typed = name.trim();
    if (table === undefined) return typed === '' ? {} : { name: typed };
    if (typed === '') return table.nameSource === 'CUSTOM' ? { name: null } : {};
    return table.nameSource === 'CUSTOM' && typed === table.name ? {} : { name: typed };
  };

  const resetFrom = (fresh: SeatingTable) => {
    setTable(fresh);
    setName(customName(fresh));
    setNumber(String(fresh.number));
    setCapacity(String(fresh.capacity));
    setShape(fresh.shape);
    setCouple(fresh.coupleTable);
  };

  const submit = async () => {
    const found = validate(name, number, table !== undefined, capacity);
    setErrors(found);
    setFormError(undefined);
    if (Object.keys(found).length > 0) return;
    setPending(true);
    try {
      if (table === undefined) {
        const created = await createTable(wedding.id, {
          ...namePatch(),
          ...(number.trim() === '' ? {} : { number: Number(number) }),
          capacity: Number(capacity),
          shape,
          ...(couple ? { coupleTable: true } : {}),
          ...nextGridSpot(tables),
        });
        toast('success', t('seating.table.added', { table: labels.label(created) }));
        onSaved({ kind: 'created', table: created });
      } else {
        const updated = await updateTable(wedding.id, table.id, {
          version: table.version,
          ...namePatch(),
          ...(Number(number) === table.number ? {} : { number: Number(number) }),
          ...(Number(capacity) === table.capacity ? {} : { capacity: Number(capacity) }),
          ...(shape === table.shape ? {} : { shape }),
          ...(couple === table.coupleTable ? {} : { coupleTable: couple }),
        });
        toast('success', t('seating.table.saved', { table: labels.label(updated) }));
        onSaved({ kind: 'edited', before: table, after: updated });
      }
      onClose();
    } catch (error) {
      if (!(error instanceof ApiProblemError)) {
        onActionError(error);
        return;
      }
      if (error.code === 'TABLE_NUMBER_TAKEN') {
        setErrors({ number: 'TABLE_NUMBER_TAKEN' });
      } else if (error.code === 'COUPLE_TABLE_EXISTS') {
        const holder = (await refetch()).find((candidate) => candidate.coupleTable && candidate.id !== table?.id);
        setFormError(holder === undefined ? t('seating.table.coupleExistsUnknown') : t('seating.table.coupleExists', { table: labels.label(holder) }));
      } else if (error.code === 'CAPACITY_BELOW_ASSIGNED') {
        const taken = error.problem.extensions.seatsTaken;
        setSeated(typeof taken === 'number' ? taken : undefined);
        setErrors({ capacity: 'CAPACITY_BELOW_ASSIGNED' });
      } else if (error.code === 'STALE_VERSION' && table !== undefined) {
        // A partner changed the table meanwhile: show its current values, the user saves again.
        const fresh = (await refetch()).find((candidate) => candidate.id === table.id);
        if (fresh === undefined) {
          toast('error', t('seating.table.gone', { table: labels.label(table) }));
          onClose();
          return;
        }
        resetFrom(fresh);
        setFormError(t('seating.table.stale', { table: labels.label(fresh) }));
      } else if (error.code === 'HALL_TABLE_LIMIT_REACHED') {
        const message = actionErrorMessage(error);       // D-118: the hall holds no more tables
        setFormError(t(message.key, message.values));
      } else if (error.status === 400) {
        const mapped = mapFieldErrors(error, ['name', 'number', 'capacity', 'shape'] as const);
        if (mapped.other.some((item) => item.code === 'LIMIT_REACHED')) setFormError(t('seating.table.limit', { max: TABLES_MAX }));
        else if (mapped.bug || mapped.other.length > 0) onActionError(error);
        setErrors(mapped.fields);
      } else {
        onActionError(error);
        if (error.code === 'NOT_FOUND') onClose();
      }
    } finally {
      setPending(false);
    }
  };

  const automatic = table !== undefined && table.nameSource !== 'CUSTOM' ? labels.name(table) : undefined;
  return (
    <FormDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={table === undefined ? t('seating.table.addTitle') : t('seating.table.editTitle', { table: labels.label(table) })}
      submitLabel={table === undefined ? t('seating.table.add') : t('seating.table.save')}
      onSubmit={() => void submit()}
      pending={pending}
      error={formError}
    >
      <TextInput
        id="table-name"
        label={t('seating.table.name')}
        value={name}
        maxLength={TABLE_NAME_MAX}
        onChange={(value) => {
          setName(value);
          setErrors((current) => without(current, 'name'));
        }}
        error={fieldError('name')}
        help={automatic !== undefined && name.trim() === '' ? t('seating.table.nameAutomaticNow', { name: automatic }) : t('seating.table.nameHelp')}
      />
      {table?.nameSource === 'CUSTOM' && name.trim() !== '' && (
        <Button
          onPress={() => {
            setName('');
          }}
          className={`${rowButton} self-start`}
        >
          {t('seating.table.useAutomatic')}
        </Button>
      )}
      <TextInput
        id="table-number"
        label={t('seating.table.number')}
        type="number"
        inputMode="numeric"
        dir="ltr"
        value={number}
        required={table !== undefined}
        onChange={(value) => {
          setNumber(value);
          setErrors((current) => without(current, 'number'));
        }}
        error={fieldError('number')}
        help={table === undefined ? t('seating.table.numberHelpNew') : t('seating.table.numberHelp', { min: NUMBER_MIN, max: NUMBER_MAX })}
      />
      <TextInput
        id="table-capacity"
        label={t('seating.table.capacity')}
        type="number"
        inputMode="numeric"
        dir="ltr"
        value={capacity}
        required
        onChange={(value) => {
          setCapacity(value);
          setErrors((current) => without(current, 'capacity'));
        }}
        error={fieldError('capacity')}
        help={t('seating.table.capacityHelp', { min: CAPACITY_MIN, max: CAPACITY_MAX })}
      />
      <RadioChoice
        id="table-shape"
        label={t('seating.table.shape')}
        value={shape}
        onChange={(value) => {
          setShape(value === 'RECT' ? 'RECT' : 'ROUND');
        }}
        choices={TABLE_SHAPES.map((value) => ({ id: value, label: t(`seating.shape.${value}`) }))}
        error={fieldError('shape')}
      />
      <div className="flex items-center gap-2">
        <input
          id={coupleId}
          type="checkbox"
          className="size-4 accent-accent"
          checked={couple}
          onChange={(event) => {
            setCouple(event.target.checked);
          }}
        />
        <label htmlFor={coupleId}>{t('seating.table.coupleCheckbox')}</label>
      </div>
    </FormDialog>
  );
}

/** Delete a table (SEAT-2): its guests become unseated (DBD §4.5). */
export function DeleteTableDialog({ table, onClose, onDeleted }: { table: SeatingTable; onClose: () => void; onDeleted: (deleted: boolean) => void }) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const [pending, setPending] = useState(false);
  const guests = table.assignments.length;
  const label = labels.label(table);
  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('seating.table.deleteTitle', { table: label })}
      confirmLabel={t('seating.table.delete')}
      pending={pending}
      onConfirm={() => {
        setPending(true);
        let deleted = false;
        deleteTable(wedding.id, table.id)
          .then(() => {
            deleted = true;
            toast('success', t('seating.table.deleted', { table: label }));
          })
          .catch((error: unknown) => {
            // Deleted meanwhile (404): the plan refetch shows it gone.
            if (!(error instanceof ApiProblemError && error.code === 'NOT_FOUND')) onActionError(error);
          })
          .finally(() => {
            setPending(false);
            onDeleted(deleted);
            onClose();
          });
      }}
    >
      <p>{t('seating.table.deleteBody', { count: guests })}</p>
    </ConfirmDialog>
  );
}
