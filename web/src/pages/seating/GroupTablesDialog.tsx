import { useState } from 'react';
import { createTablesFromHouseholds, createTablesFromTag } from '../../api/generated/endpoints/seating/seating';
import type { GroupTablesResult, SeatingPlan } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { actionErrorMessage, fieldErrorMessage } from '../../api/problemMessages';
import { CAPACITY_MAX, CAPACITY_MIN, packedTableCount, TABLE_SHAPES, TABLES_MAX, takesSeat } from '../../api/seating';
import { FormDialog } from '../../components/FormDialog';
import { RadioChoice, TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';

/** What a new table is for (D-96): one or more households, or every guest with a tag. */
export type GroupRequest = { kind: 'households'; households: { id: string; name: string }[] } | { kind: 'tag'; tag: { id: string; name: string } };

type Shape = (typeof TABLE_SHAPES)[number];

/** The group's attending, unseated guests in the loaded plan, as the server will seat them (D-96). */
function groupGuests(plan: SeatingPlan, request: GroupRequest) {
  const households = new Set(request.kind === 'households' ? request.households.map((household) => household.id) : []);
  return plan.guests.filter(
    (guest) =>
      guest.rsvpStatus === 'ATTENDING' &&
      guest.tableId === null &&
      (request.kind === 'households' ? households.has(guest.householdId) : guest.tags.some((tag) => tag.id === request.tag.id)),
  );
}

/**
 * "New table for this household / for the selected households / for <tag>" (UX.md §6.10, D-96,
 * SEAT-12): a confirm that previews what happens (the attending, unseated guests at new tables of
 * the default size, split without splitting a household), with the size and shape editable. Not
 * optimistic: it waits for the server, then reports the tables created, the guests seated and the
 * guests skipped. When a guest of the group was seated by someone else meanwhile (409
 * `guest-already-seated`) it refetches and retries once: the retry leaves that guest out.
 */
export function GroupTablesDialog({
  request,
  plan,
  onClose,
  onDone,
  refetch,
}: {
  request: GroupRequest;
  plan: SeatingPlan;
  onClose: () => void;
  onDone: (result: GroupTablesResult) => void;
  refetch: () => Promise<void>;
}) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const onActionError = useActionError(wedding.id);
  const [capacity, setCapacity] = useState(String(plan.defaultTableCapacity));
  const [shape, setShape] = useState<Shape>('ROUND');
  const [capacityError, setCapacityError] = useState<string>();
  const [formError, setFormError] = useState<string>();
  const [pending, setPending] = useState(false);

  const group =
    request.kind === 'tag'
      ? request.tag.name
      : new Intl.ListFormat(locale, { type: 'conjunction' }).format(request.households.map((household) => household.name));
  const guests = groupGuests(plan, request);
  const seatsByHousehold = new Map<string, number>();
  for (const guest of guests) if (takesSeat(guest)) seatsByHousehold.set(guest.householdId, (seatsByHousehold.get(guest.householdId) ?? 0) + 1);
  const size = Number(capacity);
  const validSize = Number.isInteger(size) && size >= CAPACITY_MIN && size <= CAPACITY_MAX;
  const tableCount = validSize ? packedTableCount([...seatsByHousehold.values()], size) : 0;

  const call = () =>
    request.kind === 'tag'
      ? createTablesFromTag(wedding.id, { tagId: request.tag.id, capacity: size, shape })
      : createTablesFromHouseholds(wedding.id, { householdIds: request.households.map((household) => household.id), capacity: size, shape });

  const explain = (error: ApiProblemError): string | undefined => {
    const extension = (name: string) => error.problem.extensions[name];
    switch (error.code) {
      case 'NO_GUESTS_TO_SEAT':
        return t('seating.group.noGuests', { group });
      case 'HOUSEHOLD_TOO_LARGE': {
        const householdId = extension('householdId');
        const household =
          (request.kind === 'households' ? request.households.find((candidate) => candidate.id === householdId)?.name : undefined) ??
          plan.guests.find((guest) => guest.householdId === householdId)?.householdName ??
          group;
        const seats = extension('seatsNeeded');
        const max = extension('maxCapacity');
        return t('seating.group.householdTooLarge', { household, seats: typeof seats === 'number' ? seats : 0, max: typeof max === 'number' ? max : CAPACITY_MAX });
      }
      case 'GUEST_ALREADY_SEATED':
        return t('seating.group.raced', { group });
      case 'HALL_TABLE_LIMIT_REACHED': {
        const message = actionErrorMessage(error);       // D-118: nothing was created
        return t(message.key, message.values);
      }
      case 'VALIDATION_FAILED':
        return error.problem.errors?.some((item) => item.code === 'LIMIT_REACHED') === true ? t('seating.table.limit', { max: TABLES_MAX }) : undefined;
      default:
        return undefined;
    }
  };

  const submit = async () => {
    setFormError(undefined);
    if (!validSize) {
      const message = fieldErrorMessage(capacity.trim() === '' ? 'REQUIRED' : 'OUT_OF_RANGE', { min: CAPACITY_MIN, max: CAPACITY_MAX });
      setCapacityError(t(message.key, message.values));
      return;
    }
    setPending(true);
    // Whether the plan was refetched since the last request, so a failed retry doesn't fetch it twice.
    const plan = { fresh: false };
    try {
      let result: GroupTablesResult;
      try {
        result = await call();
      } catch (error) {
        // One retry when someone seated a guest of the group meanwhile (the #77 review note): the
        // server seats only unseated guests, so the retry leaves that guest out.
        if (!(error instanceof ApiProblemError && error.code === 'GUEST_ALREADY_SEATED')) throw error;
        await refetch();
        plan.fresh = true;
        result = await call();
      }
      await refetch();
      onDone(result);
      onClose();
    } catch (error) {
      // A retry rejected again as GUEST_ALREADY_SEATED changes nothing since the refetch before it.
      if (!(plan.fresh && error instanceof ApiProblemError && error.code === 'GUEST_ALREADY_SEATED')) await refetch();
      const message = error instanceof ApiProblemError ? explain(error) : undefined;
      if (message !== undefined) setFormError(message);
      else onActionError(error);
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
      title={t('seating.group.title', { group })}
      submitLabel={t('seating.group.submit', { count: Math.max(1, tableCount) })}
      onSubmit={() => void submit()}
      pending={pending}
      error={formError}
    >
      <p>
        {guests.length === 0
          ? t('seating.group.previewNone', { group })
          : t('seating.group.preview', { count: guests.length, group, tables: tableCount, capacity: validSize ? size : 0 })}
      </p>
      <p className="text-sm text-fg-muted">{t('seating.group.previewHelp')}</p>
      <TextInput
        id="group-capacity"
        label={t('seating.group.capacity')}
        type="number"
        inputMode="numeric"
        dir="ltr"
        value={capacity}
        required
        onChange={(value) => {
          setCapacity(value);
          setCapacityError(undefined);
        }}
        error={capacityError}
        help={t('seating.group.capacityHelp', { capacity: plan.defaultTableCapacity })}
      />
      <RadioChoice
        id="group-shape"
        label={t('seating.table.shape')}
        value={shape}
        onChange={(value) => {
          setShape(value === 'RECT' ? 'RECT' : 'ROUND');
        }}
        choices={TABLE_SHAPES.map((value) => ({ id: value, label: t(`seating.shape.${value}`) }))}
      />
    </FormDialog>
  );
}
