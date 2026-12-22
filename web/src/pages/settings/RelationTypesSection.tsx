import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Button, Form } from 'react-aria-components';
import {
  getListRelationTypesQueryKey,
  useCreateRelationType,
  useDeleteRelationType,
  useListRelationTypes,
  useUpdateRelationType,
} from '../../api/generated/endpoints/guest/guest';
import type { RelationType } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { fieldErrorMessage, mapFieldErrors } from '../../api/problemMessages';
import { useRefresh } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { SelectField, TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { type Relation, RELATION_TYPES_MAX, RELATIONS, TAG_NAME_MAX, tagNameCode } from '../guests/guestForms';

export function useNameError() {
  const { t } = useI18n();
  return (code: string | undefined, name: string): string | undefined => {
    if (code === undefined) return undefined;
    if (code === 'NAME_TAKEN') return t('relationTypes.nameTaken', { name: name.trim() });
    if (code === 'LIMIT_REACHED') return t('relationTypes.limit', { max: RELATION_TYPES_MAX });
    if (code === 'INVALID_CHARACTERS') return t('tags.invalidCharacters');
    if (code === 'STALE') return t('relationTypes.stale');
    const message = fieldErrorMessage(code, { maxLength: TAG_NAME_MAX });
    return t(message.key, message.values);
  };
}

/** The server's code for a failed name write: field codes, `name-taken`, or the cap (pointer ""). */
export function nameErrorFrom(error: unknown): string | undefined {
  if (!(error instanceof ApiProblemError)) return undefined;
  if (error.code === 'NAME_TAKEN') return 'NAME_TAKEN';
  const mapped = mapFieldErrors(error, ['name'] as const);
  return mapped.fields.name ?? mapped.other.find((item) => item.code === 'LIMIT_REACHED')?.code;
}

export function CategorySelect({ id, value, onChange }: { id: string; value: Relation; onChange: (value: Relation) => void }) {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  return (
    <SelectField
      id={id}
      label={t('relationTypes.category')}
      value={value}
      onChange={(next) => {
        onChange(next as Relation);
      }}
      options={RELATIONS.map((relation) => ({ id: relation, label: enumLabel('relation', relation) }))}
      help={t('relationTypes.categoryHelp')}
    />
  );
}

function TypeRow({ type, canEdit, onDelete }: { type: RelationType; canEdit: boolean; onDelete: (type: RelationType) => void }) {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  const { wedding } = useCurrentWedding();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const nameError = useNameError();
  const update = useUpdateRelationType();
  const [editing, setEditing] = useState<{ name: string; category: Relation }>();
  const [error, setError] = useState<string>();

  const save = () => {
    if (editing === undefined) return;
    const code = tagNameCode(editing.name);
    if (code !== undefined) {
      setError(code);
      return;
    }
    update.mutate(
      { weddingId: wedding.id, relationTypeId: type.id, data: { name: editing.name.trim(), category: editing.category, version: type.version } },
      {
        onSuccess: (saved) => {
          setEditing(undefined);
          setError(undefined);
          toast('success', t('relationTypes.saved', { name: saved.name }));
          void refresh.wedding(wedding.id);
        },
        onError: (failure) => {
          if (failure instanceof ApiProblemError && failure.code === 'STALE_VERSION') {
            setError('STALE');
            void queryClient.invalidateQueries({ queryKey: getListRelationTypesQueryKey(wedding.id) });
            return;
          }
          const failed = nameErrorFrom(failure);
          if (failed !== undefined) setError(failed);
          else onActionError(failure);
        },
      },
    );
  };

  if (editing !== undefined) {
    return (
      <li className="flex flex-col gap-2 bg-surface px-4 py-3">
        <Form
          validationBehavior="aria"
          className="flex flex-col gap-2"
          onSubmit={(event) => {
            event.preventDefault();
            save();
          }}
        >
          <TextInput
            id={`relation-type-${type.id}`}
            label={t('relationTypes.renameLabel', { name: type.name })}
            value={editing.name}
            maxLength={TAG_NAME_MAX}
            onChange={(name) => {
              setEditing({ ...editing, name });
              setError(undefined);
            }}
            error={nameError(error, editing.name)}
            required
          />
          <CategorySelect
            id={`relation-type-${type.id}-category`}
            value={editing.category}
            onChange={(category) => {
              setEditing({ ...editing, category });
            }}
          />
          <div className="flex flex-wrap gap-2">
            <Button type="submit" isPending={update.isPending} className={primaryButton}>
              {update.isPending ? t('form.saving') : t('relationTypes.save')}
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
    <li className="flex min-h-12 flex-wrap items-center gap-2 px-4 py-2">
      <span className="min-w-0 flex-1">
        <span dir="auto">{type.name}</span> <span className="text-sm text-fg-muted">{t('relationTypes.meta', { category: enumLabel('relation', type.category), count: type.guestCount })}</span>
      </span>
      {canEdit && (
        <div className="flex flex-wrap gap-2">
          <Button
            aria-label={t('relationTypes.editLabel', { name: type.name })}
            onPress={() => {
              setEditing({ name: type.name, category: type.category });
            }}
            className={rowButton}
          >
            {t('relationTypes.edit')}
          </Button>
          <Button
            aria-label={t('relationTypes.deleteLabel', { name: type.name })}
            onPress={() => {
              onDelete(type);
            }}
            className={rowButton}
          >
            {t('relationTypes.delete')}
          </Button>
        </div>
      )}
    </li>
  );
}

/**
 * Relations (D-116, UX.md §6.11): the built-in relations (Family, Friends, Work, Other) and the
 * couple's own relation types (≤ 50), each counted as one of the built-ins for seating. Add,
 * rename or re-categorize, delete ("its 12 guests keep Friends"). VIEWERs see the list only.
 */
export function RelationTypesSection() {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  const { wedding, permissions } = useCurrentWedding();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const nameError = useNameError();
  const list = useListRelationTypes(wedding.id);
  const create = useCreateRelationType();
  const remove = useDeleteRelationType();
  const [name, setName] = useState('');
  const [category, setCategory] = useState<Relation>('OTHER');
  const [addError, setAddError] = useState<string>();
  const [deleting, setDeleting] = useState<RelationType>();

  const types = list.data ?? [];

  const add = () => {
    const code = tagNameCode(name) ?? (types.length >= RELATION_TYPES_MAX ? 'LIMIT_REACHED' : undefined);
    if (code !== undefined) {
      setAddError(code);
      return;
    }
    create.mutate(
      { weddingId: wedding.id, data: { name: name.trim(), category } },
      {
        onSuccess: (created) => {
          toast('success', t('relationTypes.added', { name: created.name }));
          setName('');
          setCategory('OTHER');
          setAddError(undefined);
          void refresh.wedding(wedding.id);
        },
        onError: (error) => {
          const failure = nameErrorFrom(error);
          if (failure !== undefined) setAddError(failure);
          else onActionError(error);
        },
      },
    );
  };

  const confirmDelete = () => {
    if (deleting === undefined) return;
    const type = deleting;
    remove.mutate(
      { weddingId: wedding.id, relationTypeId: type.id },
      {
        onSuccess: () => {
          setDeleting(undefined);
          toast('success', t('relationTypes.deleted', { name: type.name }));
          void refresh.wedding(wedding.id);
        },
        onError: (error) => {
          setDeleting(undefined);
          onActionError(error);
        },
      },
    );
  };

  if (list.isError) return <ErrorPanel error={list.error} onRetry={() => void list.refetch()} />;
  if (list.data === undefined) {
    return (
      <p aria-busy="true" className="text-fg-muted">
        {t('relationTypes.loading')}
      </p>
    );
  }

  return (
    <div className="flex max-w-narrow flex-col gap-4">
      <p>{t('relationTypes.intro', { builtIn: RELATIONS.map((relation) => enumLabel('relation', relation)).join(', ') })}</p>
      {types.length === 0 ? (
        <p className="text-fg-muted">{permissions.canEdit ? t('relationTypes.empty') : t('relationTypes.emptyReadOnly')}</p>
      ) : (
        <ul aria-label={t('relationTypes.listLabel')} className="flex flex-col divide-y divide-line-subtle overflow-hidden rounded-lg border border-line-subtle bg-canvas shadow-1">
          {types.map((type) => (
            <TypeRow key={type.id} type={type} canEdit={permissions.canEdit} onDelete={setDeleting} />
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
            id="relation-type-new"
            label={t('relationTypes.addLabel')}
            value={name}
            maxLength={TAG_NAME_MAX}
            onChange={(value) => {
              setName(value);
              setAddError(undefined);
            }}
            error={nameError(addError, name)}
            help={t('relationTypes.addHelp', { max: RELATION_TYPES_MAX })}
          />
          <CategorySelect id="relation-type-new-category" value={category} onChange={setCategory} />
          <div>
            <Button type="submit" isPending={create.isPending} className={primaryButton}>
              {create.isPending ? t('form.saving') : t('relationTypes.add')}
            </Button>
          </div>
        </Form>
      )}

      <ConfirmDialog
        isOpen={deleting !== undefined}
        onOpenChange={(open) => {
          if (!open) setDeleting(undefined);
        }}
        title={t('relationTypes.deleteTitle', { name: deleting?.name ?? '' })}
        confirmLabel={t('relationTypes.delete')}
        onConfirm={confirmDelete}
        pending={remove.isPending}
      >
        <p>{t('relationTypes.deleteBody', { count: deleting?.guestCount ?? 0, category: enumLabel('relation', deleting?.category ?? 'OTHER') })}</p>
      </ConfirmDialog>
    </div>
  );
}
