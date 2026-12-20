import { useState } from 'react';
import { createTable, deleteTable, updateTable } from '../../api/generated/endpoints/seating/seating';
import type { SeatingTable } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { fieldErrorMessage, mapFieldErrors } from '../../api/problemMessages';
import { CAPACITY_MAX, CAPACITY_MIN, nextGridSpot, TABLE_NAME_MAX, TABLE_SHAPES } from '../../api/seating';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { FormDialog } from '../../components/FormDialog';
import { RadioChoice, TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';

export type TableDialog = { kind: 'create' } | { kind: 'edit'; table: SeatingTable } | { kind: 'delete'; table: SeatingTable };

type Field = 'name' | 'capacity' | 'shape';
type Shape = (typeof TABLE_SHAPES)[number];

function without(errors: Partial<Record<Field, string>>, field: Field): Partial<Record<Field, string>> {
  return Object.fromEntries(Object.entries(errors).filter(([key]) => key !== field));
}

/** The client-side checks of API.md §B9 (name 1–50, capacity 1–30); the server's are the same. */
function validate(name: string, capacity: string): Partial<Record<Field, string>> {
  const errors: Partial<Record<Field, string>> = {};
  if (name.trim() === '') errors.name = 'REQUIRED';
  else if (name.trim().length > TABLE_NAME_MAX) errors.name = 'TOO_LONG';
  const number = Number(capacity);
  if (capacity.trim() === '') errors.capacity = 'REQUIRED';
  else if (!Number.isInteger(number) || number < CAPACITY_MIN || number > CAPACITY_MAX) errors.capacity = 'OUT_OF_RANGE';
  return errors;
}

/**
 * Add or edit a table (UX.md §6.10, SEAT-2): name (unique per plan ignoring case, D-46), capacity
 * and shape. A new table goes to the next free grid spot. Lowering the capacity below the seated
 * guests is the server's 409 `capacity-below-assigned` (SEAT-8), shown on the field; a partner's
 * edit meanwhile (409 `stale-version`) reloads the table's current values.
 */
export function TableFormDialog({
  dialog,
  tables,
  onClose,
  onSaved,
  refetch,
}: {
  dialog: { kind: 'create' } | { kind: 'edit'; table: SeatingTable };
  tables: SeatingTable[];
  onClose: () => void;
  onSaved: () => void;
  refetch: () => Promise<SeatingTable[]>;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const initial = dialog.kind === 'edit' ? dialog.table : undefined;
  const [table, setTable] = useState(initial);
  const [name, setName] = useState(initial?.name ?? '');
  const [capacity, setCapacity] = useState(initial === undefined ? '10' : String(initial.capacity));
  const [shape, setShape] = useState<Shape>(initial?.shape ?? 'ROUND');
  const [errors, setErrors] = useState<Partial<Record<Field, string>>>({});
  const [seated, setSeated] = useState<number>();
  const [formError, setFormError] = useState<string>();
  const [pending, setPending] = useState(false);

  const fieldError = (field: Field): string | undefined => {
    const code = errors[field];
    if (code === undefined) return undefined;
    if (code === 'NAME_TAKEN') return t('seating.table.nameTaken', { name: name.trim() });
    if (code === 'CAPACITY_BELOW_ASSIGNED') return t('seating.table.capacityBelow', { count: seated ?? 0 });
    const message = fieldErrorMessage(code, field === 'name' ? { maxLength: TABLE_NAME_MAX } : { min: CAPACITY_MIN, max: CAPACITY_MAX });
    return t(message.key, message.values);
  };

  const submit = async () => {
    const found = validate(name, capacity);
    setErrors(found);
    setFormError(undefined);
    if (Object.keys(found).length > 0) return;
    setPending(true);
    try {
      if (table === undefined) {
        const created = await createTable(wedding.id, { name: name.trim(), capacity: Number(capacity), shape, ...nextGridSpot(tables) });
        toast('success', t('seating.table.added', { table: created.name }));
      } else {
        const updated = await updateTable(wedding.id, table.id, {
          version: table.version,
          ...(name.trim() === table.name ? {} : { name: name.trim() }),
          ...(Number(capacity) === table.capacity ? {} : { capacity: Number(capacity) }),
          ...(shape === table.shape ? {} : { shape }),
        });
        toast('success', t('seating.table.saved', { table: updated.name }));
      }
      onSaved();
      onClose();
    } catch (error) {
      if (!(error instanceof ApiProblemError)) {
        onActionError(error);
        return;
      }
      if (error.code === 'NAME_TAKEN') {
        setErrors({ name: 'NAME_TAKEN' });
      } else if (error.code === 'CAPACITY_BELOW_ASSIGNED') {
        const taken = error.problem.extensions.seatsTaken;
        setSeated(typeof taken === 'number' ? taken : undefined);
        setErrors({ capacity: 'CAPACITY_BELOW_ASSIGNED' });
      } else if (error.code === 'STALE_VERSION' && table !== undefined) {
        // A partner changed the table meanwhile: show its current values, the user saves again.
        const fresh = (await refetch()).find((candidate) => candidate.id === table.id);
        if (fresh === undefined) {
          toast('error', t('seating.table.gone', { table: table.name }));
          onClose();
          return;
        }
        setTable(fresh);
        setName(fresh.name);
        setCapacity(String(fresh.capacity));
        setShape(fresh.shape);
        setFormError(t('seating.table.stale', { table: fresh.name }));
      } else if (error.status === 400) {
        const mapped = mapFieldErrors(error, ['name', 'capacity', 'shape'] as const);
        if (mapped.bug || mapped.other.length > 0) onActionError(error);
        setErrors(mapped.fields);
      } else {
        onActionError(error);
        if (error.code === 'NOT_FOUND') onClose();
      }
    } finally {
      setPending(false);
    }
  };

  return (
    <FormDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={table === undefined ? t('seating.table.addTitle') : t('seating.table.editTitle', { table: table.name })}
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
        required
        onChange={(value) => {
          setName(value);
          setErrors((current) => without(current, 'name'));
        }}
        error={fieldError('name')}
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
    </FormDialog>
  );
}

/** Delete a table (SEAT-2): its guests become unseated (DBD §4.5). */
export function DeleteTableDialog({ table, onClose, onDeleted }: { table: SeatingTable; onClose: () => void; onDeleted: () => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const [pending, setPending] = useState(false);
  const guests = table.assignments.length;
  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('seating.table.deleteTitle', { table: table.name })}
      confirmLabel={t('seating.table.delete')}
      pending={pending}
      onConfirm={() => {
        setPending(true);
        deleteTable(wedding.id, table.id)
          .then(() => {
            toast('success', t('seating.table.deleted', { table: table.name }));
          })
          .catch((error: unknown) => {
            // Deleted meanwhile (404): the plan refetch shows it gone.
            if (!(error instanceof ApiProblemError && error.code === 'NOT_FOUND')) onActionError(error);
          })
          .finally(() => {
            setPending(false);
            onDeleted();
            onClose();
          });
      }}
    >
      <p>{t('seating.table.deleteBody', { count: guests })}</p>
    </ConfirmDialog>
  );
}
