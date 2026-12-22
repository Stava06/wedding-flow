import { useQueryClient } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { Button, Form } from 'react-aria-components';
import {
  getListMealOptionsQueryKey,
  updateMealOption,
  useCreateMealOption,
  useListMealOptions,
  useRetireMealOption,
  useUpdateMealOption,
} from '../../api/generated/endpoints/wedding/wedding';
import type { MealOption } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { fieldErrorMessage, mapFieldErrors } from '../../api/problemMessages';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { ArrowDownIcon, ArrowUpIcon } from '../../shell/icons';
import { useAnnounce } from '../../shell/LiveRegions';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';

/** API.md §B3: name 1–100, ≤ 20 active options, `sortOrder` 0–1,000. */
const NAME_MAX = 100;
const MAX_ACTIVE = 20;
const SORT_STEP = 10;
const SORT_MAX = 1000;
const PARAMS = { includeRetired: true } as const;

function useNameError() {
  const { t } = useI18n();
  return (code: string | undefined, name: string): string | undefined => {
    if (code === undefined) return undefined;
    if (code === 'NAME_TAKEN') return t('meals.nameTaken', { name: name.trim() });
    if (code === 'LIMIT_REACHED') return t('meals.limit', { max: MAX_ACTIVE });
    const message = fieldErrorMessage(code, { maxLength: NAME_MAX });
    return t(message.key, message.values);
  };
}

function nameCode(name: string): string | undefined {
  const trimmed = name.trim();
  if (trimmed === '') return 'REQUIRED';
  if (trimmed.length > NAME_MAX) return 'TOO_LONG';
  return undefined;
}

/** The server's code for a failed name write: field codes, `name-taken`, or the cap (pointer ""). */
function nameErrorFrom(error: unknown): string | undefined {
  if (!(error instanceof ApiProblemError)) return undefined;
  if (error.code === 'NAME_TAKEN') return 'NAME_TAKEN';
  const mapped = mapFieldErrors(error, ['name'] as const);
  return mapped.fields.name ?? mapped.other.find((item) => item.code === 'LIMIT_REACHED')?.code;
}

function MealRow({
  option,
  index,
  count,
  canEdit,
  busy,
  onMove,
  onRetire,
}: {
  option: MealOption;
  index: number;
  count: number;
  canEdit: boolean;
  busy: boolean;
  onMove: (option: MealOption, direction: -1 | 1) => void;
  onRetire: (option: MealOption) => void;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const queryClient = useQueryClient();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const nameError = useNameError();
  const update = useUpdateMealOption();
  const [editing, setEditing] = useState<string>();
  const [error, setError] = useState<string>();

  const save = () => {
    if (editing === undefined) return;
    const code = nameCode(editing);
    if (code !== undefined) {
      setError(code);
      return;
    }
    update.mutate(
      { weddingId: wedding.id, mealOptionId: option.id, data: { name: editing.trim(), version: option.version } },
      {
        onSuccess: () => {
          setEditing(undefined);
          setError(undefined);
          toast('success', t('meals.renamed', { name: editing.trim() }));
          void queryClient.invalidateQueries({ queryKey: getListMealOptionsQueryKey(wedding.id) });
        },
        onError: (failure) => {
          if (failure instanceof ApiProblemError && failure.code === 'STALE_VERSION') {
            // A list doesn't merge: refetch and let the user redo (UX.md §8.1).
            setError('STALE');
            void queryClient.invalidateQueries({ queryKey: getListMealOptionsQueryKey(wedding.id) });
            return;
          }
          const code = nameErrorFrom(failure);
          if (code !== undefined) setError(code);
          else onActionError(failure);
        },
      },
    );
  };

  if (editing !== undefined) {
    return (
      <li className="flex flex-col gap-2 rounded-md border border-accent bg-canvas px-4 py-3 shadow-2">
        <Form
          validationBehavior="aria"
          className="flex flex-col gap-2"
          onSubmit={(event) => {
            event.preventDefault();
            save();
          }}
        >
          <TextInput
            id={`meal-${option.id}`}
            label={t('meals.renameLabel', { name: option.name })}
            value={editing}
            maxLength={NAME_MAX}
            onChange={(value) => {
              setEditing(value);
              setError(undefined);
            }}
            error={error === 'STALE' ? t('meals.stale') : nameError(error, editing)}
            required
          />
          <div className="flex flex-wrap gap-2">
            <Button type="submit" isPending={update.isPending} className={primaryButton}>
              {update.isPending ? t('form.saving') : t('meals.save')}
            </Button>
            <Button
              className={secondaryButton}
              onPress={() => {
                setEditing(undefined);
                setError(undefined);
              }}
            >
              {t('dialog.cancel')}
            </Button>
          </div>
        </Form>
      </li>
    );
  }

  return (
    <li className="flex flex-wrap items-center gap-2 rounded-md border border-line-subtle bg-canvas px-4 py-3 shadow-1">
      <span dir="auto" className="min-w-0 flex-1">
        {option.name}
      </span>
      {canEdit && (
        <div className="flex flex-wrap gap-2">
          <Button
            aria-label={t('meals.moveUp', { name: option.name })}
            isDisabled={index === 0 || busy}
            onPress={() => {
              onMove(option, -1);
            }}
            className={rowButton}
          >
            <ArrowUpIcon />
          </Button>
          <Button
            aria-label={t('meals.moveDown', { name: option.name })}
            isDisabled={index === count - 1 || busy}
            onPress={() => {
              onMove(option, 1);
            }}
            className={rowButton}
          >
            <ArrowDownIcon />
          </Button>
          <Button
            aria-label={t('meals.renameLabel', { name: option.name })}
            onPress={() => {
              setEditing(option.name);
            }}
            className={rowButton}
          >
            {t('meals.rename')}
          </Button>
          <Button
            aria-label={t('meals.retireLabel', { name: option.name })}
            onPress={() => {
              onRetire(option);
            }}
            className={rowButton}
          >
            {t('meals.retire')}
          </Button>
        </div>
      )}
    </li>
  );
}

/**
 * Meal options (UX.md §6.11, WED-5): ordered by `sortOrder` (then name), add (≤ 20 active),
 * rename, reorder with up/down buttons, retire (not delete). Retired ones are listed separately.
 * VIEWERs and read-only weddings see the list only.
 */
export function MealOptionsSection() {
  const { t, locale } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const toast = useToast();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const nameError = useNameError();
  const list = useListMealOptions(wedding.id, PARAMS);
  const create = useCreateMealOption();
  const retire = useRetireMealOption();
  const [name, setName] = useState('');
  const [addError, setAddError] = useState<string>();
  const [moving, setMoving] = useState(false);
  const [retiring, setRetiring] = useState<MealOption>();

  const collator = useMemo(() => new Intl.Collator(locale, { sensitivity: 'base', numeric: true }), [locale]);
  const sorted = useMemo(
    () => [...(list.data ?? [])].sort((a, b) => a.sortOrder - b.sortOrder || collator.compare(a.name, b.name)),
    [list.data, collator],
  );
  const active = sorted.filter((option) => !option.retired);
  const retired = sorted.filter((option) => option.retired);
  const invalidate = () => queryClient.invalidateQueries({ queryKey: getListMealOptionsQueryKey(wedding.id) });

  const add = () => {
    const code = nameCode(name) ?? (active.length >= MAX_ACTIVE ? 'LIMIT_REACHED' : undefined);
    if (code !== undefined) {
      setAddError(code);
      return;
    }
    const last = active.at(-1)?.sortOrder ?? 0;
    create.mutate(
      { weddingId: wedding.id, data: { name: name.trim(), sortOrder: Math.min(SORT_MAX, last + SORT_STEP) } },
      {
        onSuccess: (created) => {
          toast('success', t('meals.added', { name: created.name }));
          setName('');
          setAddError(undefined);
          void invalidate();
        },
        onError: (error) => {
          const failure = nameErrorFrom(error);
          if (failure !== undefined) setAddError(failure);
          else onActionError(error);
        },
      },
    );
  };

  /**
   * Up/down: swap the `sortOrder`s of the option and its neighbour, two PATCHes. If both have the
   * same value (the API allows ties), only the moved option is nudged past its neighbour, one PATCH.
   * A failure in between refetches the list, so the screen shows what the server has.
   */
  const move = async (option: MealOption, direction: -1 | 1) => {
    const from = active.findIndex((candidate) => candidate.id === option.id);
    const neighbour = active[from + direction];
    if (from < 0 || neighbour === undefined) return;
    const changes: { item: MealOption; sortOrder: number }[] =
      option.sortOrder !== neighbour.sortOrder
        ? [
            { item: option, sortOrder: neighbour.sortOrder },
            { item: neighbour, sortOrder: option.sortOrder },
          ]
        : direction < 0 && neighbour.sortOrder > 0
          ? [{ item: option, sortOrder: neighbour.sortOrder - 1 }]
          : direction > 0 && neighbour.sortOrder < SORT_MAX
            ? [{ item: option, sortOrder: neighbour.sortOrder + 1 }]
            : [{ item: neighbour, sortOrder: neighbour.sortOrder - direction }];
    setMoving(true);
    try {
      for (const { item, sortOrder } of changes) {
        await updateMealOption(wedding.id, item.id, { sortOrder, version: item.version });
      }
      announce(t(direction < 0 ? 'meals.movedUp' : 'meals.movedDown', { name: option.name }));
    } catch (error) {
      onActionError(error);
    } finally {
      setMoving(false);
      await invalidate();
    }
  };

  const confirmRetire = () => {
    if (retiring === undefined) return;
    const option = retiring;
    retire.mutate(
      { weddingId: wedding.id, mealOptionId: option.id },
      {
        onSuccess: () => {
          setRetiring(undefined);
          toast('success', t('meals.retired', { name: option.name }));
          void invalidate();
        },
        onError: (error) => {
          setRetiring(undefined);
          onActionError(error);
        },
      },
    );
  };

  if (list.isError) return <ErrorPanel error={list.error} onRetry={() => void list.refetch()} />;
  if (list.data === undefined) {
    return (
      <p aria-busy="true" className="text-fg-muted">
        {t('meals.loading')}
      </p>
    );
  }

  return (
    <div className="flex max-w-narrow flex-col gap-4">
      {active.length === 0 ? (
        <p>{permissions.canEdit ? t('meals.empty') : t('meals.emptyReadOnly')}</p>
      ) : (
        <ul aria-label={t('meals.activeLabel')} className="flex flex-col gap-2">
          {active.map((option, index) => (
            <MealRow
              key={option.id}
              option={option}
              index={index}
              count={active.length}
              canEdit={permissions.canEdit}
              busy={moving}
              onMove={(item, direction) => void move(item, direction)}
              onRetire={setRetiring}
            />
          ))}
        </ul>
      )}

      {permissions.canEdit && (
        <Form
          validationBehavior="aria"
          className="flex flex-col gap-2"
          onSubmit={(event) => {
            event.preventDefault();
            add();
          }}
        >
          <TextInput
            id="meal-new"
            label={t('meals.addLabel')}
            value={name}
            maxLength={NAME_MAX}
            onChange={(value) => {
              setName(value);
              setAddError(undefined);
            }}
            error={nameError(addError, name)}
            help={t('meals.addHelp', { max: MAX_ACTIVE })}
          />
          <div>
            <Button type="submit" isPending={create.isPending} className={primaryButton}>
              {create.isPending ? t('form.saving') : t('meals.add')}
            </Button>
          </div>
        </Form>
      )}

      {retired.length > 0 && (
        <section aria-labelledby="meals-retired" className="flex flex-col gap-2">
          <h3 id="meals-retired" className="font-medium text-fg-muted">
            {t('meals.retiredHeading')}
          </h3>
          <ul className="flex flex-col gap-1 text-fg-muted">
            {retired.map((option) => (
              <li key={option.id} dir="auto">
                {option.name}
              </li>
            ))}
          </ul>
        </section>
      )}

      <ConfirmDialog
        isOpen={retiring !== undefined}
        onOpenChange={(open) => {
          if (!open) setRetiring(undefined);
        }}
        title={t('meals.retireTitle', { name: retiring?.name ?? '' })}
        confirmLabel={t('meals.retire')}
        onConfirm={confirmRetire}
        pending={retire.isPending}
      >
        <p>{t('meals.retireBody')}</p>
      </ConfirmDialog>
    </div>
  );
}
