import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Button, Form } from 'react-aria-components';
import { getListTagsQueryKey, useCreateTag, useDeleteTag, useListTags, useUpdateTag } from '../../api/generated/endpoints/guest/guest';
import type { Tag } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { fieldErrorMessage, mapFieldErrors } from '../../api/problemMessages';
import { useRefresh } from '../../api/weddings';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { TAG_NAME_MAX, TAGS_MAX, tagNameCode } from '../guests/guestForms';

function useTagNameError() {
  const { t } = useI18n();
  return (code: string | undefined, name: string): string | undefined => {
    if (code === undefined) return undefined;
    if (code === 'NAME_TAKEN') return t('tags.nameTaken', { name: name.trim() });
    if (code === 'LIMIT_REACHED') return t('tags.limit', { max: TAGS_MAX });
    if (code === 'INVALID_CHARACTERS') return t('tags.invalidCharacters');
    if (code === 'STALE') return t('tags.stale');
    const message = fieldErrorMessage(code, { maxLength: TAG_NAME_MAX });
    return t(message.key, message.values);
  };
}

/** The server's code for a failed name write: field codes, `name-taken`, or the cap (pointer ""). */
function nameErrorFrom(error: unknown): string | undefined {
  if (!(error instanceof ApiProblemError)) return undefined;
  if (error.code === 'NAME_TAKEN') return 'NAME_TAKEN';
  const mapped = mapFieldErrors(error, ['name'] as const);
  return mapped.fields.name ?? mapped.other.find((item) => item.code === 'LIMIT_REACHED')?.code;
}

function TagRow({ tag, canEdit, onDelete }: { tag: Tag; canEdit: boolean; onDelete: (tag: Tag) => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const nameError = useTagNameError();
  const update = useUpdateTag();
  const [editing, setEditing] = useState<string>();
  const [error, setError] = useState<string>();

  const save = () => {
    if (editing === undefined) return;
    const code = tagNameCode(editing);
    if (code !== undefined) {
      setError(code);
      return;
    }
    update.mutate(
      { weddingId: wedding.id, tagId: tag.id, data: { name: editing.trim(), version: tag.version } },
      {
        onSuccess: () => {
          setEditing(undefined);
          setError(undefined);
          toast('success', t('tags.renamed', { name: editing.trim() }));
          // Guests carry tag names: refresh the whole wedding's guest data.
          void refresh.wedding(wedding.id);
        },
        onError: (failure) => {
          if (failure instanceof ApiProblemError && failure.code === 'STALE_VERSION') {
            setError('STALE');
            void queryClient.invalidateQueries({ queryKey: getListTagsQueryKey(wedding.id) });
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
            id={`tag-${tag.id}`}
            label={t('tags.renameLabel', { name: tag.name })}
            value={editing}
            maxLength={TAG_NAME_MAX}
            onChange={(value) => {
              setEditing(value);
              setError(undefined);
            }}
            error={nameError(error, editing)}
            required
          />
          <div className="flex flex-wrap gap-2">
            <Button type="submit" isPending={update.isPending} className={primaryButton}>
              {update.isPending ? t('form.saving') : t('tags.save')}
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
        <span dir="auto">{tag.name}</span> <span className="text-sm text-fg-muted">{t('tags.guestCount', { count: tag.guestCount })}</span>
      </span>
      {canEdit && (
        <div className="flex flex-wrap gap-2">
          <Button
            aria-label={t('tags.renameLabel', { name: tag.name })}
            onPress={() => {
              setEditing(tag.name);
            }}
            className={rowButton}
          >
            {t('tags.rename')}
          </Button>
          <Button
            aria-label={t('tags.deleteLabel', { name: tag.name })}
            onPress={() => {
              onDelete(tag);
            }}
            className={rowButton}
          >
            {t('tags.delete')}
          </Button>
        </div>
      )}
    </li>
  );
}

/**
 * Tags (UX.md §6.11, GST-4): the list with guest counts (by name, from the API), add (≤ 200),
 * rename, delete ("Removes the tag from 23 guests"). `;` is refused (D-73). VIEWERs and read-only
 * weddings see the list only.
 */
export function TagsSection() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const nameError = useTagNameError();
  const list = useListTags(wedding.id);
  const create = useCreateTag();
  const remove = useDeleteTag();
  const [name, setName] = useState('');
  const [addError, setAddError] = useState<string>();
  const [deleting, setDeleting] = useState<Tag>();

  const tags = list.data ?? [];

  const add = () => {
    const code = tagNameCode(name) ?? (tags.length >= TAGS_MAX ? 'LIMIT_REACHED' : undefined);
    if (code !== undefined) {
      setAddError(code);
      return;
    }
    create.mutate(
      { weddingId: wedding.id, data: { name: name.trim() } },
      {
        onSuccess: (created) => {
          toast('success', t('tags.added', { name: created.name }));
          setName('');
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
    const tag = deleting;
    remove.mutate(
      { weddingId: wedding.id, tagId: tag.id },
      {
        onSuccess: () => {
          setDeleting(undefined);
          toast('success', t('tags.deleted', { name: tag.name }));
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
        {t('tags.loading')}
      </p>
    );
  }

  return (
    <div className="flex max-w-narrow flex-col gap-4">
      {tags.length === 0 ? (
        <p>{permissions.canEdit ? t('tags.empty') : t('tags.emptyReadOnly')}</p>
      ) : (
        <ul aria-label={t('tags.listLabel')} className="flex flex-col divide-y divide-line-subtle overflow-hidden rounded-lg border border-line-subtle bg-canvas shadow-1">
          {tags.map((tag) => (
            <TagRow key={tag.id} tag={tag} canEdit={permissions.canEdit} onDelete={setDeleting} />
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
            id="tag-new"
            label={t('tags.addLabel')}
            value={name}
            maxLength={TAG_NAME_MAX}
            onChange={(value) => {
              setName(value);
              setAddError(undefined);
            }}
            error={nameError(addError, name)}
            help={t('tags.addHelp', { max: TAGS_MAX })}
          />
          <div>
            <Button type="submit" isPending={create.isPending} className={primaryButton}>
              {create.isPending ? t('form.saving') : t('tags.add')}
            </Button>
          </div>
        </Form>
      )}

      <ConfirmDialog
        isOpen={deleting !== undefined}
        onOpenChange={(open) => {
          if (!open) setDeleting(undefined);
        }}
        title={t('tags.deleteTitle', { name: deleting?.name ?? '' })}
        confirmLabel={t('tags.delete')}
        onConfirm={confirmDelete}
        pending={remove.isPending}
      >
        <p>{t('tags.deleteBody', { count: deleting?.guestCount ?? 0 })}</p>
      </ConfirmDialog>
    </div>
  );
}
