// The guest list's bulk actions (UX.md §6.5, GST-8): tag, relations (D-116), move to another household, delete.
import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import {
  bulkDeleteGuests,
  bulkSetGuestRelations,
  bulkTagGuests,
  createTag,
  getListHouseholdsQueryKey,
  getListTagsQueryKey,
  listHouseholds,
  moveGuests,
  searchHouseholds,
} from '../../api/generated/endpoints/guest/guest';
import type { BulkSetRelationsRequest, GuestListItem, RelationType, Tag } from '../../api/generated/model';
import { MOVE_MAX, usePersonName } from '../../api/guests';
import { ApiProblemError } from '../../api/http/problem';
import { actionErrorMessage, fieldErrorMessage, mapFieldErrors } from '../../api/problemMessages';
import { useRefresh } from '../../api/weddings';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { CheckboxField, FormDialog } from '../../components/FormDialog';
import { RadioChoice, SelectField, TextInput } from '../../components/fields';
import { useEnumLabel } from '../../components/badges';
import { useRelationOptions } from './GuestFields';
import { useI18n } from '../../i18n/I18nProvider';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { CLOSENESS, type Closeness, relationFields, SIDES, type Side, TAG_NAME_MAX, tagNameCode } from './guestForms';

const NAMES_SHOWN = 5;

/** The list mounts a dialog only while it's open, so each opening starts with fresh state. */
interface BulkProps {
  isOpen: boolean;
  guests: readonly GuestListItem[];
  onClose: () => void;
  /** Success: the message to announce; the list clears its selection. */
  onDone: (message: string) => void;
}

/** "Ruth Levi, Dan Levi … and 12 more" for confirmations. */
function useNameList() {
  const { t } = useI18n();
  const personName = usePersonName();
  return (guests: readonly GuestListItem[]) => {
    const names = guests.slice(0, NAMES_SHOWN).map((guest) => personName(guest));
    const rest = guests.length - names.length;
    return rest > 0 ? t('guests.namesAndMore', { names: names.join(', '), count: rest }) : names.join(', ');
  };
}

/**
 * Add or remove tags on the selected guests (`bulkTagGuests`). Adding can create a tag inline
 * (`createTag` first, UX.md §6.5).
 */
export function BulkTagDialog({ mode, tags, ...props }: BulkProps & { mode: 'add' | 'remove'; tags: readonly Tag[] }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const onActionError = useActionError(wedding.id);
  const queryClient = useQueryClient();
  const [chosen, setChosen] = useState<string[]>([]);
  const [newName, setNewName] = useState('');
  // A tag this dialog created inline: a retry after a failed bulkTagGuests reuses it instead of
  // creating it again (which would answer NAME_TAKEN while the `tags` prop is still stale).
  const [created, setCreated] = useState<Tag>();
  const [nameError, setNameError] = useState<string>();
  const [error, setError] = useState<string>();
  const [pending, setPending] = useState(false);


  // Tags on the selection, for "Remove": only those make sense.
  const offered = mode === 'remove' ? tags.filter((tag) => props.guests.some((guest) => guest.tags.some((ref) => ref.id === tag.id))) : tags;

  const submit = async () => {
    const creating = mode === 'add' && newName.trim() !== '';
    if (creating) {
      const code = tagNameCode(newName);
      if (code !== undefined) {
        setNameError(code === 'INVALID_CHARACTERS' ? t('tags.invalidCharacters') : t(fieldErrorMessage(code, { maxLength: TAG_NAME_MAX }).key, { max: TAG_NAME_MAX }));
        return;
      }
    }
    if (chosen.length === 0 && !creating) {
      setError(t('guests.tag.chooseOne'));
      return;
    }
    setPending(true);
    try {
      const ids = new Set(chosen);
      if (creating) {
        const name = newName.trim().toLowerCase();
        const existing = [...(created === undefined ? [] : [created]), ...tags].find((tag) => tag.name.toLowerCase() === name);
        if (existing === undefined) {
          const tag = await createTag(wedding.id, { name: newName.trim() });
          setCreated(tag);
          // The tag exists now even if tagging fails below: refetch the list, so a reopened dialog offers it.
          void queryClient.invalidateQueries({ queryKey: getListTagsQueryKey(wedding.id) });
          ids.add(tag.id);
        } else ids.add(existing.id);
      }
      const guestIds = props.guests.map((guest) => guest.id);
      await bulkTagGuests(wedding.id, mode === 'add' ? { guestIds, addTagIds: [...ids] } : { guestIds, removeTagIds: [...ids] });
      void refresh.wedding(wedding.id);
      props.onDone(t(mode === 'add' ? 'guests.tag.added' : 'guests.tag.removed', { count: guestIds.length }));
    } catch (failure) {
      if (failure instanceof ApiProblemError && failure.code === 'NAME_TAKEN') {
        setNameError(t('tags.nameTaken', { name: newName.trim() }));
      } else if (failure instanceof ApiProblemError && failure.status === 400) {
        const mapped = mapFieldErrors(failure, ['name'] as const);
        const code = mapped.fields.name ?? mapped.other[0]?.code;
        setError(code === undefined ? t('error.invalid') : t(fieldErrorMessage(code).key));
      } else {
        onActionError(failure);
        props.onClose();
      }
    } finally {
      setPending(false);
    }
  };

  return (
    <FormDialog
      isOpen={props.isOpen}
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={t(mode === 'add' ? 'guests.tag.addTitle' : 'guests.tag.removeTitle', { count: props.guests.length })}
      submitLabel={t(mode === 'add' ? 'guests.bulk.addTag' : 'guests.bulk.removeTag')}
      onSubmit={() => void submit()}
      pending={pending}
      error={error}
    >
      {offered.length > 0 ? (
        <fieldset className="flex max-h-64 flex-col overflow-auto">
          <legend className="font-medium">{t('guests.tag.choose')}</legend>
          {offered.map((tag) => (
            <CheckboxField
              key={tag.id}
              label={<span dir="auto">{tag.name}</span>}
              checked={chosen.includes(tag.id)}
              onChange={(on) => {
                setError(undefined);
                setChosen((current) => (on ? [...current, tag.id] : current.filter((id) => id !== tag.id)));
              }}
            />
          ))}
        </fieldset>
      ) : (
        <p className="text-fg-muted">{t(mode === 'add' ? 'guests.tag.none' : 'guests.tag.noneOnSelection')}</p>
      )}
      {mode === 'add' && (
        <TextInput
          id="bulk-tag-new"
          label={t('guests.tag.create')}
          value={newName}
          maxLength={TAG_NAME_MAX}
          onChange={(value) => {
            setNewName(value);
            setNameError(undefined);
            setError(undefined);
          }}
          error={nameError}
          help={t('guests.tag.createHelp')}
        />
      )}
    </FormDialog>
  );
}

/**
 * Move the selected guests to another household (GST-8, D-27, D-38): searchable target list, the
 * consequences spelled out, each guest's `version` and `fromHouseholdId`. 409 `stale-version`
 * returns `staleIds`: those rows are highlighted and leave the selection (`onStale`).
 */
export function BulkMoveDialog({ onStale, ...props }: BulkProps & { onStale: (ids: string[]) => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const onActionError = useActionError(wedding.id);
  const [query, setQuery] = useState('');
  const [target, setTarget] = useState('');
  const [error, setError] = useState<string>();
  const [pending, setPending] = useState(false);


  const q = query.trim();
  const params = { size: 50 };
  const households = useQuery({
    queryKey: q.length >= 2 ? [...getListHouseholdsQueryKey(wedding.id, params), { q }] : getListHouseholdsQueryKey(wedding.id, params),
    queryFn: ({ signal }) => (q.length >= 2 ? searchHouseholds(wedding.id, { q }, params, { signal }) : listHouseholds(wedding.id, params, { signal })),
    enabled: props.isOpen,
    placeholderData: keepPreviousData,
  });
  const sources = new Set(props.guests.map((guest) => guest.householdId));
  const choices = (households.data?.items ?? [])
    .filter((household) => !sources.has(household.id) && !household.anonymized)
    .map((household) => ({ id: household.id, label: household.displayName }));

  const submit = async () => {
    if (props.guests.length > MOVE_MAX) {
      setError(t('guests.move.tooMany', { max: MOVE_MAX }));
      return;
    }
    if (target === '') {
      setError(t('guests.move.chooseTarget'));
      return;
    }
    setPending(true);
    try {
      await moveGuests(wedding.id, {
        targetHouseholdId: target,
        guests: props.guests.map((guest) => ({ id: guest.id, version: guest.version, fromHouseholdId: guest.householdId })),
      });
      void refresh.wedding(wedding.id);
      props.onDone(t('guests.move.done', { count: props.guests.length }));
    } catch (failure) {
      if (failure instanceof ApiProblemError && failure.code === 'STALE_VERSION') {
        const ids = failure.problem.extensions.staleIds;
        onStale(Array.isArray(ids) ? ids.filter((id): id is string => typeof id === 'string') : props.guests.map((guest) => guest.id));
        void refresh.wedding(wedding.id);
      } else if (failure instanceof ApiProblemError && failure.code === 'ANONYMIZED') {
        setError(t('guests.move.anonymized'));
      } else if (failure instanceof ApiProblemError && failure.status === 400) {
        const code = mapFieldErrors(failure, ['targetHouseholdId'] as const).fields.targetHouseholdId;
        setError(code === 'MOVE_TARGET_IS_SOURCE' ? t('guests.move.targetIsSource') : t(actionErrorMessage(failure).key));
      } else {
        onActionError(failure);
        props.onClose();
      }
    } finally {
      setPending(false);
    }
  };

  return (
    <FormDialog
      isOpen={props.isOpen}
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={t('guests.move.title', { count: props.guests.length })}
      submitLabel={t('guests.move.submit', { count: props.guests.length })}
      onSubmit={() => void submit()}
      pending={pending}
      error={error}
    >
      <p>{t('guests.move.consequences')}</p>
      <TextInput id="move-search" label={t('guests.move.search')} value={query} maxLength={100} onChange={setQuery} />
      {households.data === undefined ? (
        <p aria-busy="true" className="text-fg-muted">
          {t('guests.move.loading')}
        </p>
      ) : choices.length === 0 ? (
        <p className="text-fg-muted">{t('guests.move.noTargets')}</p>
      ) : (
        <RadioChoice
          id="move-target"
          label={t('guests.move.target')}
          value={target}
          onChange={(value) => {
            setTarget(value);
            setError(undefined);
          }}
          choices={choices}
        />
      )}
    </FormDialog>
  );
}

/** Delete the selected guests (GST-9): an `alertdialog` naming them; seats are removed too. */
export function BulkDeleteDialog(props: BulkProps) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const onActionError = useActionError(wedding.id);
  const nameList = useNameList();
  const [pending, setPending] = useState(false);

  const confirm = async () => {
    setPending(true);
    try {
      const result = await bulkDeleteGuests(wedding.id, { guestIds: props.guests.map((guest) => guest.id) });
      void refresh.wedding(wedding.id);
      props.onDone(t('guests.delete.done', { count: result.deleted }));
    } catch (failure) {
      onActionError(failure);
      props.onClose();
    } finally {
      setPending(false);
    }
  };

  return (
    <ConfirmDialog
      isOpen={props.isOpen}
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={t('guests.delete.title', { count: props.guests.length })}
      confirmLabel={t('guests.delete.submit', { count: props.guests.length })}
      onConfirm={() => void confirm()}
      pending={pending}
    >
      <p dir="auto">{nameList(props.guests)}</p>
      <p>{t('guests.delete.body')}</p>
    </ConfirmDialog>
  );
}

/** "Leave as is": the bulk set leaves out a part the couple doesn't choose. */
const KEEP = 'KEEP';

/**
 * Set the side, relation and closeness of the selected guests at once (`bulkSetGuestRelations`,
 * D-116). Each part is "Leave as is" until chosen; "Not set" clears it.
 */
export function BulkRelationsDialog({ relationTypes, ...props }: BulkProps & { relationTypes: readonly RelationType[] }) {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const onActionError = useActionError(wedding.id);
  const relationOptions = useRelationOptions(relationTypes);
  const [side, setSide] = useState(KEEP);
  const [relation, setRelation] = useState(KEEP);
  const [closeness, setCloseness] = useState(KEEP);
  const [error, setError] = useState<string>();
  const [pending, setPending] = useState(false);
  const keep = { id: KEEP, label: t('relations.keep') };
  const notSet = { id: '', label: t('form.notSet') };

  const submit = async () => {
    if (side === KEEP && relation === KEEP && closeness === KEEP) {
      setError(t('relations.chooseOne'));
      return;
    }
    const data: BulkSetRelationsRequest = { guestIds: props.guests.map((guest) => guest.id) };
    if (side !== KEEP) data.side = side === '' ? null : (side as Side);
    if (closeness !== KEEP) data.closeness = closeness === '' ? null : (closeness as Closeness);
    if (relation !== KEEP) {
      const fields = relationFields(relation);
      if (fields.relationTypeId !== null) data.relationTypeId = fields.relationTypeId;
      else data.relation = fields.relation;
    }
    setPending(true);
    try {
      await bulkSetGuestRelations(wedding.id, data);
      void refresh.wedding(wedding.id);
      props.onDone(t('relations.bulkDone', { count: data.guestIds.length }));
    } catch (failure) {
      if (failure instanceof ApiProblemError && failure.code === 'ANONYMIZED') setError(t('relations.anonymized'));
      else {
        onActionError(failure);
        props.onClose();
      }
    } finally {
      setPending(false);
    }
  };

  return (
    <FormDialog
      isOpen={props.isOpen}
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={t('relations.bulkTitle', { count: props.guests.length })}
      submitLabel={t('relations.bulkSubmit')}
      onSubmit={() => void submit()}
      pending={pending}
      error={error}
    >
      <RadioChoice
        id="bulk-side"
        label={t('guest.side')}
        value={side}
        onChange={(value) => {
          setSide(value);
          setError(undefined);
        }}
        choices={[keep, notSet, ...SIDES.map((value) => ({ id: value, label: enumLabel('side', value) }))]}
      />
      <SelectField
        id="bulk-relation"
        label={t('guest.relation')}
        value={relation}
        onChange={(value) => {
          setRelation(value);
          setError(undefined);
        }}
        options={[keep, ...relationOptions]}
      />
      <RadioChoice
        id="bulk-closeness"
        label={t('guest.closeness')}
        value={closeness}
        onChange={(value) => {
          setCloseness(value);
          setError(undefined);
        }}
        choices={[keep, notSet, ...CLOSENESS.map((value) => ({ id: value, label: enumLabel('closeness', value) }))]}
      />
    </FormDialog>
  );
}
