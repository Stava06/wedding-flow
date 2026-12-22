import { useQuery, useQueryClient } from '@tanstack/react-query';
import { sectionCardClass } from '../../components/surfaces';
import { BackLink } from '../../components/BackLink';
import { useId, useState } from 'react';
import { Button, Form } from 'react-aria-components';
import {
  createTables,
  deleteEmptyTables,
  getGetSeatingPlanQueryKey,
  getGetTableSuggestionQueryKey,
  getSeatingPlan,
  getTableSuggestion,
  updateSeatingPlan,
} from '../../api/generated/endpoints/seating/seating';
import type { SeatingPlan, TableSuggestion } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { actionErrorMessage, fieldErrorMessage } from '../../api/problemMessages';
import {
  CAPACITY_MAX,
  CAPACITY_MIN,
  INVENTORY_COUNT_MAX,
  INVENTORY_ROWS_MAX,
  inventoryGroups,
  TABLE_SHAPES,
  TABLES_MAX,
  tableLimit,
  type InventoryGroup,
} from '../../api/seating';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { Page } from '../../shell/Page';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { useTableLabels } from './tableLabels';

/** Editing needs 768 px or more, as on the seating page (PRD §6). */
const EDIT_MIN_WIDTH = '(min-width: 48rem)';

type Shape = (typeof TABLE_SHAPES)[number];
interface Row {
  key: number;
  count: string;
  capacity: string;
  shape: Shape;
}

function rangeError(value: string, min: number, max: number): string | undefined {
  const number = Number(value);
  if (value.trim() === '') return 'REQUIRED';
  if (!Number.isInteger(number) || number < min || number > max) return 'OUT_OF_RANGE';
  return undefined;
}

const validNumber = (value: string, min: number, max: number) => (rangeError(value, min, max) === undefined ? Number(value) : 0);

function useWide(): boolean {
  return typeof window.matchMedia === 'function' ? window.matchMedia(EDIT_MIN_WIDTH).matches : true;
}

/**
 * Venue setup (`/weddings/:wid/seating/setup`, UX.md §6.10, D-95, SEAT-11): the default table size,
 * the hall's optional table limit (D-118, SEAT-33), the suggestion (expected guests ÷ the table size, next to the hall's seats), the current
 * inventory grouped by capacity and shape with "Remove empty tables", and the inventory wizard: rows
 * of count × capacity × shape, created at once (all or nothing), numbered and named automatically.
 * Not optimistic (UX.md §10.5): each action waits for the server, then refetches. VIEWERs see the
 * suggestion and the inventory only.
 */
export function SeatingSetupPage() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const wide = useWide();
  const canEdit = permissions.canEdit && wide;
  const planKey = getGetSeatingPlanQueryKey(wedding.id);
  const plan = useQuery({ queryKey: planKey, queryFn: ({ signal }) => getSeatingPlan(wedding.id, { signal }) });
  const size = plan.data?.defaultTableCapacity;
  const suggestion = useQuery({
    queryKey: getGetTableSuggestionQueryKey(wedding.id, { tableCapacity: String(size ?? 0) }),
    queryFn: ({ signal }) => getTableSuggestion(wedding.id, { tableCapacity: String(size ?? 0) }, { signal }),
    enabled: size !== undefined,
  });
  const refetch = () =>
    queryClient.invalidateQueries({
      predicate: (query) => {
        const first = query.queryKey[0];
        return typeof first === 'string' && first.startsWith(`/api/v1/weddings/${wedding.id}/seating`);
      },
    });

  if (plan.isError && plan.data === undefined) {
    return (
      <Page titleKey="seatingSetup.title" back={<BackLink to={`/weddings/${wedding.id}/seating`}>{t('seatingSetup.back')}</BackLink>}>
        <ErrorPanel error={plan.error} onRetry={() => void plan.refetch()} />
      </Page>
    );
  }
  if (plan.data === undefined) {
    return (
      <Page titleKey="seatingSetup.title" back={<BackLink to={`/weddings/${wedding.id}/seating`}>{t('seatingSetup.back')}</BackLink>}>
        <p aria-busy="true" className="text-fg-muted">
          {t('seating.loading')}
        </p>
      </Page>
    );
  }

  return (
    <Page titleKey="seatingSetup.title" back={<BackLink to={`/weddings/${wedding.id}/seating`}>{t('seatingSetup.back')}</BackLink>}>
      <div className="grid items-start gap-6 lg:grid-cols-2">
        {canEdit && <DefaultSizeSection key={`${String(plan.data.planVersion)}-${String(plan.data.defaultTableCapacity)}`} plan={plan.data} onSaved={refetch} />}
        <HallLimitSection key={`${String(plan.data.planVersion)}-${String(plan.data.maxTables)}`} plan={plan.data} canEdit={canEdit} onSaved={refetch} />
      </div>
      <SuggestionSection suggestion={suggestion.data} />
      <InventorySection plan={plan.data} canEdit={canEdit} onChanged={refetch} />
      {/* Keyed by the default size: a new default restarts the draft rows at that size. */}
      {canEdit && <WizardSection key={plan.data.defaultTableCapacity} plan={plan.data} suggestion={suggestion.data} onCreated={refetch} />}
    </Page>
  );
}

/** The plan's default table size (`updateSeatingPlan`, D-95): the wizard's, the suggestion's and group tables' size. */
function DefaultSizeSection({ plan, onSaved }: { plan: SeatingPlan; onSaved: () => Promise<unknown> }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const headingId = useId();
  const [value, setValue] = useState(String(plan.defaultTableCapacity));
  const [error, setError] = useState<string>();
  const [formError, setFormError] = useState<string>();
  const [pending, setPending] = useState(false);
  return (
    <section aria-labelledby={headingId} className={sectionCardClass}>
      <h2 id={headingId} className="text-lg font-semibold">
        {t('seatingSetup.size.heading')}
      </h2>
      <Form
        validationBehavior="aria"
        className="flex flex-col gap-3"
        onSubmit={(event) => {
          event.preventDefault();
          const code = rangeError(value, CAPACITY_MIN, CAPACITY_MAX);
          setFormError(undefined);
          if (code !== undefined) {
            const message = fieldErrorMessage(code, { min: CAPACITY_MIN, max: CAPACITY_MAX });
            setError(t(message.key, message.values));
            return;
          }
          setPending(true);
          updateSeatingPlan(wedding.id, { defaultTableCapacity: Number(value), version: plan.planVersion })
            .then(async (saved) => {
              toast('success', t('seatingSetup.size.saved', { capacity: saved.defaultTableCapacity }));
              await onSaved();
            })
            .catch(async (caught: unknown) => {
              if (caught instanceof ApiProblemError && caught.code === 'STALE_VERSION') {
                await onSaved();
                setFormError(t('seatingSetup.size.stale'));
              } else {
                onActionError(caught);
              }
            })
            .finally(() => {
              setPending(false);
            });
        }}
      >
        <TextInput
          id="setup-default-size"
          label={t('seatingSetup.size.label')}
          type="number"
          inputMode="numeric"
          dir="ltr"
          value={value}
          required
          onChange={(next) => {
            setValue(next);
            setError(undefined);
          }}
          error={error}
          help={t('seatingSetup.size.help', { min: CAPACITY_MIN, max: CAPACITY_MAX })}
        />
        {formError !== undefined && (
          <p role="alert" className="text-danger-fg">
            {formError}
          </p>
        )}
        <Button type="submit" isDisabled={pending} className={`${secondaryButton} self-start`}>
          {t('seatingSetup.size.save')}
        </Button>
      </Form>
    </section>
  );
}

/**
 * The hall's table limit (`updateSeatingPlan` `maxTables`, D-118): optional, 1–150 and not below the
 * tables the plan already has (the server refuses that too, `HALL_TABLE_LIMIT_BELOW_TABLES`). Empty
 * removes it. VIEWERs see the limit only.
 */
function HallLimitSection({ plan, canEdit, onSaved }: { plan: SeatingPlan; canEdit: boolean; onSaved: () => Promise<unknown> }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const headingId = useId();
  const [value, setValue] = useState(plan.maxTables === null ? '' : String(plan.maxTables));
  const [error, setError] = useState<string>();
  const [formError, setFormError] = useState<string>();
  const [pending, setPending] = useState(false);
  const tables = plan.tables.length;
  const used = plan.maxTables === null ? undefined : <p className="text-sm text-fg-muted">{t('seatingSetup.hall.used', { tables, max: plan.maxTables })}</p>;
  if (!canEdit) {
    return plan.maxTables === null ? null : (
      <section aria-labelledby={headingId} className={sectionCardClass}>
        <h2 id={headingId} className="text-lg font-semibold">
          {t('seatingSetup.hall.heading')}
        </h2>
        {used}
      </section>
    );
  }
  return (
    <section aria-labelledby={headingId} className={sectionCardClass}>
      <h2 id={headingId} className="text-lg font-semibold">
        {t('seatingSetup.hall.heading')}
      </h2>
      <Form
        validationBehavior="aria"
        className="flex flex-col gap-3"
        onSubmit={(event) => {
          event.preventDefault();
          setFormError(undefined);
          const limit = value.trim() === '' ? null : Number(value);
          if (limit !== null) {
            const code = rangeError(value, 1, TABLES_MAX);
            if (code !== undefined) {
              const message = fieldErrorMessage(code, { min: 1, max: TABLES_MAX });
              setError(t(message.key, message.values));
              return;
            }
            if (limit < tables) {
              setError(t('seatingSetup.hall.belowCount', { tables }));
              return;
            }
          }
          setPending(true);
          updateSeatingPlan(wedding.id, { maxTables: limit, version: plan.planVersion })
            .then(async (saved) => {
              toast('success', saved.maxTables === null ? t('seatingSetup.hall.cleared') : t('seatingSetup.hall.saved', { max: saved.maxTables }));
              await onSaved();
            })
            .catch(async (caught: unknown) => {
              if (caught instanceof ApiProblemError && caught.code === 'HALL_TABLE_LIMIT_BELOW_TABLES') {
                const count = caught.problem.extensions.tables;
                setError(t('seatingSetup.hall.belowCount', { tables: typeof count === 'number' ? count : tables }));
                await onSaved();
              } else if (caught instanceof ApiProblemError && caught.code === 'STALE_VERSION') {
                await onSaved();
                setFormError(t('seatingSetup.hall.stale'));
              } else {
                onActionError(caught);
              }
            })
            .finally(() => {
              setPending(false);
            });
        }}
      >
        <TextInput
          id="setup-max-tables"
          label={t('seatingSetup.hall.label')}
          type="number"
          inputMode="numeric"
          dir="ltr"
          value={value}
          onChange={(next) => {
            setValue(next);
            setError(undefined);
          }}
          error={error}
          help={t('seatingSetup.hall.help', { min: 1, max: TABLES_MAX })}
        />
        {used}
        {formError !== undefined && (
          <p role="alert" className="text-danger-fg">
            {formError}
          </p>
        )}
        <Button type="submit" isDisabled={pending} className={`${secondaryButton} self-start`}>
          {t('seatingSetup.hall.save')}
        </Button>
      </Form>
    </section>
  );
}

/** The "suggest tables" helper (D-95): seats available against attending and expected guests. */
function SuggestionSection({ suggestion }: { suggestion: TableSuggestion | undefined }) {
  const { t } = useI18n();
  const headingId = useId();
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2 rounded-lg bg-surface p-4 sm:p-6">
      <h2 id={headingId} className="text-lg font-semibold">
        {t('seatingSetup.suggestion.heading')}
      </h2>
      {suggestion === undefined ? (
        <p aria-busy="true" className="text-fg-muted">
          {t('seatingSetup.suggestion.loading')}
        </p>
      ) : (
        <>
          <p>
            {t('seatingSetup.suggestion.expected', {
              expected: suggestion.expectedGuests,
              attending: suggestion.attendingGuests,
              awaiting: suggestion.awaitingGuests,
            })}{' '}
            {t('seatingSetup.suggestion.tables', { capacity: suggestion.tableCapacity, tables: suggestion.suggestedTables })}
          </p>
          <p className="font-medium">
            {t('seatingSetup.suggestion.seats', { seats: suggestion.existingSeats, tables: suggestion.existingTables, attending: suggestion.attendingGuests })}
          </p>
          {suggestion.additionalTablesNeeded > 0 ? (
            <p className="rounded-md bg-warning-subtle p-2 text-warning-fg">
              <span aria-hidden="true">⚠ </span>
              {t('seatingSetup.suggestion.short', {
                short: suggestion.expectedGuests - suggestion.existingSeats,
                tables: suggestion.additionalTablesNeeded,
                capacity: suggestion.tableCapacity,
              })}
            </p>
          ) : (
            <p className="text-success-fg">
              <span aria-hidden="true">✓ </span>
              {t('seatingSetup.suggestion.enough')}
            </p>
          )}
        </>
      )}
    </section>
  );
}

/** The hall's tables grouped by capacity and shape, with "Remove empty tables" (D-95: never a table with guests). */
function InventorySection({ plan, canEdit, onChanged }: { plan: SeatingPlan; canEdit: boolean; onChanged: () => Promise<unknown> }) {
  const { t } = useI18n();
  const headingId = useId();
  const [removing, setRemoving] = useState<InventoryGroup>();
  const [result, setResult] = useState<string>();
  const groups = inventoryGroups(plan.tables);
  const seats = plan.tables.reduce((sum, table) => sum + table.capacity, 0);
  return (
    <section aria-labelledby={headingId} className={sectionCardClass}>
      <h2 id={headingId} className="text-lg font-semibold">
        {t('seatingSetup.inventory.heading')}
      </h2>
      {groups.length === 0 ? (
        <p className="text-fg-muted">{t('seatingSetup.inventory.none')}</p>
      ) : (
        <>
          <p>{t('seatingSetup.total', { tables: plan.tables.length, seats })}</p>
          <ul className="flex flex-col gap-2">
            {groups.map((group) => (
              <li key={`${String(group.capacity)}-${group.shape}`} className="flex flex-wrap items-center gap-2">
                <span className="min-w-0 flex-1">
                  {t(`seatingSetup.inventory.group${group.shape}`, { count: group.tables.length, capacity: group.capacity })}{' '}
                  <span className="text-fg-muted">{t('seatingSetup.inventory.empty', { count: group.empty.length })}</span>
                </span>
                {canEdit && group.empty.length > 0 && (
                  <Button
                    aria-label={t('seatingSetup.inventory.removeLabel', { count: group.tables.length, capacity: group.capacity, shape: t(`seating.shape.${group.shape}`) })}
                    onPress={() => {
                      setResult(undefined);
                      setRemoving(group);
                    }}
                    className={rowButton}
                  >
                    {t('seatingSetup.inventory.remove')}
                  </Button>
                )}
              </li>
            ))}
          </ul>
        </>
      )}
      {result !== undefined && (
        <p role="alert" className="rounded-md bg-danger-subtle p-2 text-danger-fg">
          {result}
        </p>
      )}
      {removing !== undefined && (
        <RemoveEmptyDialog
          group={removing}
          plan={plan}
          onClose={() => {
            setRemoving(undefined);
          }}
          onDone={(message) => {
            setResult(message);
            void onChanged();
          }}
        />
      )}
    </section>
  );
}

/** How many empty tables of one kind to remove, highest numbers first (`deleteEmptyTables`). */
function RemoveEmptyDialog({
  group,
  plan,
  onClose,
  onDone,
}: {
  group: InventoryGroup;
  plan: SeatingPlan;
  onClose: () => void;
  onDone: (error: string | undefined) => void;
}) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const [count, setCount] = useState(String(group.empty.length));
  const [error, setError] = useState<string>();
  const [pending, setPending] = useState(false);
  const picked = group.empty.slice(0, validNumber(count, 1, group.empty.length));
  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t(`seatingSetup.remove.title${group.shape}`, { capacity: group.capacity })}
      confirmLabel={t('seatingSetup.remove.confirm', { count: picked.length })}
      pending={pending}
      error={error}
      onConfirm={() => {
        if (picked.length === 0) {
          const message = fieldErrorMessage(rangeError(count, 1, group.empty.length) ?? 'REQUIRED', { min: 1, max: group.empty.length });
          setError(t(message.key, message.values));
          return;
        }
        setPending(true);
        deleteEmptyTables(wedding.id, { tableIds: picked.map((table) => table.id) })
          .then(() => {
            toast('success', t('seatingSetup.remove.done', { count: picked.length }));
            onDone(undefined);
          })
          .catch((caught: unknown) => {
            if (caught instanceof ApiProblemError && caught.code === 'TABLE_NOT_EMPTY') {
              const ids = caught.problem.extensions.tableIds;
              const filled = (Array.isArray(ids) ? ids : [])
                .map((id) => plan.tables.find((table) => table.id === id))
                .filter((table) => table !== undefined)
                .map((table) => labels.label(table));
              onDone(t('seatingSetup.remove.notEmpty', { tableList: filled.join(', '), count: filled.length }));
            } else {
              onActionError(caught);
              onDone(undefined);
            }
          })
          .finally(() => {
            setPending(false);
            onClose();
          });
      }}
    >
      <TextInput
        id="remove-count"
        label={t('seatingSetup.remove.count')}
        type="number"
        inputMode="numeric"
        dir="ltr"
        value={count}
        required
        onChange={(next) => {
          setCount(next);
          setError(undefined);
        }}
        help={t('seatingSetup.remove.help', { max: group.empty.length })}
      />
      {picked.length > 0 && <p>{t('seatingSetup.remove.which', { tableList: picked.map((table) => labels.number(table.number)).join(', ') })}</p>}
    </ConfirmDialog>
  );
}

/** The inventory wizard (D-95): rows of count × capacity × shape → `createTables`, with a live total. */
function WizardSection({ plan, suggestion, onCreated }: { plan: SeatingPlan; suggestion: TableSuggestion | undefined; onCreated: () => Promise<unknown> }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const headingId = useId();
  const [nextKey, setNextKey] = useState(1);
  const blank = (key: number, count = ''): Row => ({ key, count, capacity: String(plan.defaultTableCapacity), shape: 'ROUND' });
  const [rows, setRows] = useState<Row[]>(() => [blank(0)]);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState<string>();
  const [pending, setPending] = useState(false);

  const tables = rows.reduce((sum, row) => sum + validNumber(row.count, 1, INVENTORY_COUNT_MAX), 0);
  const seats = rows.reduce((sum, row) => sum + validNumber(row.count, 1, INVENTORY_COUNT_MAX) * validNumber(row.capacity, CAPACITY_MIN, CAPACITY_MAX), 0);
  const capacity = suggestion?.tableCapacity ?? plan.defaultTableCapacity;
  const short = suggestion === undefined ? 0 : suggestion.expectedGuests - suggestion.existingSeats - seats;
  const needed = short > 0 ? Math.ceil(short / capacity) : 0;

  const update = (key: number, patch: Partial<Row>) => {
    setRows((current) => current.map((row) => (row.key === key ? { ...row, ...patch } : row)));
  };
  const addRow = (row?: Partial<Row>) => {
    setRows((current) => [...current, { ...blank(nextKey), ...row }]);
    setNextKey((key) => key + 1);
  };
  const fieldError = (key: string, min: number, max: number) => {
    const code = errors[key];
    if (code === undefined) return undefined;
    const message = fieldErrorMessage(code, { min, max });
    return t(message.key, message.values);
  };

  const submit = () => {
    const found: Record<string, string> = {};
    for (const row of rows) {
      const countError = rangeError(row.count, 1, INVENTORY_COUNT_MAX);
      const capacityError = rangeError(row.capacity, CAPACITY_MIN, CAPACITY_MAX);
      if (countError !== undefined) found[`count-${String(row.key)}`] = countError;
      if (capacityError !== undefined) found[`capacity-${String(row.key)}`] = capacityError;
    }
    setErrors(found);
    setFormError(undefined);
    if (Object.keys(found).length > 0) return;
    if (plan.tables.length + tables > tableLimit(plan)) {
      setFormError(plan.maxTables === null ? t('seating.table.limit', { max: TABLES_MAX }) : t('error.hallFull', { max: plan.maxTables }));
      return;
    }
    setPending(true);
    createTables(wedding.id, { rows: rows.map((row) => ({ count: Number(row.count), capacity: Number(row.capacity), shape: row.shape })) })
      .then(async (created) => {
        toast('success', t('seatingSetup.wizard.created', { count: created.tables.length }));
        setRows([blank(nextKey)]);
        setNextKey((key) => key + 1);
        await onCreated();
      })
      .catch((caught: unknown) => {
        if (caught instanceof ApiProblemError && caught.problem.errors?.some((item) => item.code === 'LIMIT_REACHED') === true) {
          setFormError(t('seating.table.limit', { max: TABLES_MAX }));
        } else if (caught instanceof ApiProblemError && caught.code === 'HALL_TABLE_LIMIT_REACHED') {
          setFormError(t(actionErrorMessage(caught).key, actionErrorMessage(caught).values));
          void onCreated();
        } else {
          onActionError(caught);
        }
      })
      .finally(() => {
        setPending(false);
      });
  };

  return (
    <section aria-labelledby={headingId} className={sectionCardClass}>
      <h2 id={headingId} className="text-lg font-semibold">
        {plan.tables.length === 0 ? t('seatingSetup.wizard.headingFirst') : t('seatingSetup.wizard.headingMore')}
      </h2>
      <p className="text-sm text-fg-muted">{t('seatingSetup.wizard.help')}</p>
      <Form
        validationBehavior="aria"
        className="flex flex-col gap-3"
        onSubmit={(event) => {
          event.preventDefault();
          submit();
        }}
      >
        <ol className="flex flex-col gap-3">
          {rows.map((row, index) => {
            const number = index + 1;
            return (
              <li key={row.key} className="flex flex-wrap items-end gap-3 rounded-md border border-line-subtle p-3">
                <div className="w-32">
                  <TextInput
                    id={`row-${String(row.key)}-count`}
                    label={t('seatingSetup.wizard.count', { row: number })}
                    type="number"
                    inputMode="numeric"
                    dir="ltr"
                    value={row.count}
                    required
                    onChange={(value) => {
                      update(row.key, { count: value });
                    }}
                    error={fieldError(`count-${String(row.key)}`, 1, INVENTORY_COUNT_MAX)}
                  />
                </div>
                <div className="w-32">
                  <TextInput
                    id={`row-${String(row.key)}-capacity`}
                    label={t('seatingSetup.wizard.capacity', { row: number })}
                    type="number"
                    inputMode="numeric"
                    dir="ltr"
                    value={row.capacity}
                    required
                    onChange={(value) => {
                      update(row.key, { capacity: value });
                    }}
                    error={fieldError(`capacity-${String(row.key)}`, CAPACITY_MIN, CAPACITY_MAX)}
                  />
                </div>
                <label className="flex flex-col gap-1">
                  <span className="font-medium">{t('seatingSetup.wizard.shape', { row: number })}</span>
                  <select
                    className="min-h-control rounded-md border border-line-strong bg-canvas px-3 text-fg"
                    value={row.shape}
                    onChange={(event) => {
                      update(row.key, { shape: event.target.value === 'RECT' ? 'RECT' : 'ROUND' });
                    }}
                  >
                    {TABLE_SHAPES.map((shape) => (
                      <option key={shape} value={shape}>
                        {t(`seating.shape.${shape}`)}
                      </option>
                    ))}
                  </select>
                </label>
                {rows.length > 1 && (
                  <Button
                    aria-label={t('seatingSetup.wizard.removeRow', { row: number })}
                    onPress={() => {
                      setRows((current) => current.filter((candidate) => candidate.key !== row.key));
                    }}
                    className={rowButton}
                  >
                    {t('seatingSetup.wizard.removeRowShort')}
                  </Button>
                )}
              </li>
            );
          })}
        </ol>
        <div className="flex flex-wrap items-center gap-2">
          <Button
            isDisabled={rows.length >= INVENTORY_ROWS_MAX}
            onPress={() => {
              addRow();
            }}
            className={rowButton}
          >
            {t('seatingSetup.wizard.addRow')}
          </Button>
          {needed > 0 && (
            <Button
              isDisabled={rows.length >= INVENTORY_ROWS_MAX}
              onPress={() => {
                addRow({ count: String(needed), capacity: String(capacity) });
              }}
              className={rowButton}
            >
              {t('seatingSetup.wizard.addSuggested', { count: needed, capacity })}
            </Button>
          )}
        </div>
        <p aria-live="polite" className="font-medium">
          {t('seatingSetup.wizard.total', { tables, seats })}
          {suggestion !== undefined && (
            <>
              {' '}
              {short > 0
                ? t('seatingSetup.wizard.stillShort', { short, tables: needed, capacity })
                : t('seatingSetup.wizard.covers', { expected: suggestion.expectedGuests })}
            </>
          )}
        </p>
        {formError !== undefined && (
          <p role="alert" className="text-danger-fg">
            {formError}
          </p>
        )}
        <Button type="submit" isDisabled={pending} className={`${primaryButton} self-start`}>
          {t('seatingSetup.wizard.submit', { count: tables })}
        </Button>
      </Form>
    </section>
  );
}
