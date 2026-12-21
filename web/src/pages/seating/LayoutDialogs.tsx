import { useState } from 'react';
import { deleteVenueItem, renumberTables, updateVenueItem } from '../../api/generated/endpoints/seating/seating';
import type { TableNumberList, VenueItem } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { fieldErrorMessage, mapFieldErrors } from '../../api/problemMessages';
import { VENUE_LABEL_MAX, VENUE_SIZE_MAX, VENUE_SIZE_MIN } from '../../api/seating';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { FormDialog } from '../../components/FormDialog';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';

type Field = 'label' | 'width' | 'height';

function withoutField(errors: Partial<Record<Field, string>>, field: Field): Partial<Record<Field, string>> {
  return Object.fromEntries(Object.entries(errors).filter(([key]) => key !== field));
}

function sizeError(value: string): string | undefined {
  const number = Number(value);
  if (value.trim() === '') return 'REQUIRED';
  if (!Number.isInteger(number) || number < VENUE_SIZE_MIN || number > VENUE_SIZE_MAX) return 'OUT_OF_RANGE';
  return undefined;
}

/**
 * Edit a venue item (UX.md §6.10, D-99, SEAT-16): its label (empty = the kind's name, `"label":
 * null`) and size in plan units. `stale-version` reloads the item's current values.
 */
export function VenueItemDialog({
  item,
  onClose,
  onSaved,
  refetch,
}: {
  item: VenueItem;
  onClose: () => void;
  onSaved: (item: VenueItem) => void;
  refetch: () => Promise<VenueItem[]>;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const [current, setCurrent] = useState(item);
  const [label, setLabel] = useState(item.label ?? '');
  const [width, setWidth] = useState(String(item.width));
  const [height, setHeight] = useState(String(item.height));
  const [errors, setErrors] = useState<Partial<Record<Field, string>>>({});
  const [formError, setFormError] = useState<string>();
  const [pending, setPending] = useState(false);
  const kindName = t(`seating.venue.kind.${current.kind}`);

  const fieldError = (field: Field) => {
    const code = errors[field];
    if (code === undefined) return undefined;
    const message = fieldErrorMessage(code, field === 'label' ? { maxLength: VENUE_LABEL_MAX } : { min: VENUE_SIZE_MIN, max: VENUE_SIZE_MAX });
    return t(message.key, message.values);
  };

  const submit = async () => {
    const found: Partial<Record<Field, string>> = {};
    if (label.trim().length > VENUE_LABEL_MAX) found.label = 'TOO_LONG';
    const widthError = sizeError(width);
    const heightError = sizeError(height);
    if (widthError !== undefined) found.width = widthError;
    if (heightError !== undefined) found.height = heightError;
    setErrors(found);
    setFormError(undefined);
    if (Object.keys(found).length > 0) return;
    const typed = label.trim() === '' ? null : label.trim();
    setPending(true);
    try {
      const saved = await updateVenueItem(wedding.id, current.id, {
        version: current.version,
        ...(typed === current.label ? {} : { label: typed }),
        ...(Number(width) === current.width ? {} : { width: Number(width) }),
        ...(Number(height) === current.height ? {} : { height: Number(height) }),
      });
      toast('success', t('seating.venue.saved', { item: typed ?? kindName }));
      onSaved(saved);
      onClose();
    } catch (error) {
      if (error instanceof ApiProblemError && error.code === 'STALE_VERSION') {
        const fresh = (await refetch()).find((candidate) => candidate.id === current.id);
        if (fresh === undefined) {
          onClose();
          return;
        }
        setCurrent(fresh);
        setLabel(fresh.label ?? '');
        setWidth(String(fresh.width));
        setHeight(String(fresh.height));
        setFormError(t('seating.venue.stale'));
      } else if (error instanceof ApiProblemError && error.status === 400) {
        const mapped = mapFieldErrors(error, ['label', 'width', 'height'] as const);
        if (mapped.bug || mapped.other.length > 0) onActionError(error);
        setErrors(mapped.fields);
      } else {
        onActionError(error);
        if (error instanceof ApiProblemError && error.code === 'NOT_FOUND') onClose();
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
      title={t('seating.venue.editTitle', { item: current.label ?? kindName })}
      submitLabel={t('seating.venue.save')}
      onSubmit={() => void submit()}
      pending={pending}
      error={formError}
    >
      <TextInput
        id="venue-label"
        label={t('seating.venue.label')}
        value={label}
        maxLength={VENUE_LABEL_MAX}
        onChange={(value) => {
          setLabel(value);
          setErrors((current) => withoutField(current, 'label'));
        }}
        error={fieldError('label')}
        help={t('seating.venue.labelHelp', { kind: kindName })}
      />
      <TextInput
        id="venue-width"
        label={t('seating.venue.width')}
        type="number"
        inputMode="numeric"
        dir="ltr"
        value={width}
        required
        onChange={(value) => {
          setWidth(value);
          setErrors((current) => withoutField(current, 'width'));
        }}
        error={fieldError('width')}
        help={t('seating.venue.sizeHelp', { min: VENUE_SIZE_MIN, max: VENUE_SIZE_MAX })}
      />
      <TextInput
        id="venue-height"
        label={t('seating.venue.height')}
        type="number"
        inputMode="numeric"
        dir="ltr"
        value={height}
        required
        onChange={(value) => {
          setHeight(value);
          setErrors((current) => withoutField(current, 'height'));
        }}
        error={fieldError('height')}
        help={t('seating.venue.sizeHelp', { min: VENUE_SIZE_MIN, max: VENUE_SIZE_MAX })}
      />
    </FormDialog>
  );
}

/** Remove a venue item from the map (SEAT-16). Already gone (404) is fine: the refetch shows it. */
export function DeleteVenueItemDialog({ item, onClose, onDeleted }: { item: VenueItem; onClose: () => void; onDeleted: () => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const [pending, setPending] = useState(false);
  const name = item.label ?? t(`seating.venue.kind.${item.kind}`);
  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('seating.venue.deleteTitle', { item: name })}
      confirmLabel={t('seating.venue.delete')}
      pending={pending}
      onConfirm={() => {
        setPending(true);
        deleteVenueItem(wedding.id, item.id)
          .then(() => {
            toast('success', t('seating.venue.deleted', { item: name }));
          })
          .catch((error: unknown) => {
            if (!(error instanceof ApiProblemError && error.code === 'NOT_FOUND')) onActionError(error);
          })
          .finally(() => {
            setPending(false);
            onDeleted();
            onClose();
          });
      }}
    >
      <p>{t('seating.venue.deleteBody')}</p>
    </ConfirmDialog>
  );
}

/**
 * "Renumber by position" (D-98, SEAT-14): numbers the tables 1…n from the top, then in the UI's
 * reading direction (`RTL` in Hebrew). The map itself is never mirrored; only the order follows
 * the language.
 */
export function RenumberDialog({ count, onClose, onDone }: { count: number; onClose: () => void; onDone: (result?: TableNumberList) => void }) {
  const { t, direction } = useI18n();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const [pending, setPending] = useState(false);
  return (
    <ConfirmDialog
      isOpen
      destructive={false}
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('seating.renumber.title')}
      confirmLabel={t('seating.renumber.confirm')}
      pending={pending}
      onConfirm={() => {
        setPending(true);
        let result: TableNumberList | undefined;
        renumberTables(wedding.id, { readingDirection: direction === 'rtl' ? 'RTL' : 'LTR' })
          .then((numbers) => {
            result = numbers;
            toast('success', t('seating.renumber.done', { count }));
          })
          .catch(onActionError)
          .finally(() => {
            setPending(false);
            onDone(result);
            onClose();
          });
      }}
    >
      <p>{direction === 'rtl' ? t('seating.renumber.bodyRtl', { count }) : t('seating.renumber.bodyLtr', { count })}</p>
    </ConfirmDialog>
  );
}
