// "Add them to…" (D-119, UX.md §6.5c): the preset section of the add flows, and the summary that
// keeps an active preset visible next to the add button.
import { useQueryClient } from '@tanstack/react-query';
import { type KeyboardEvent, useState } from 'react';
import { Button } from 'react-aria-components';
import { getListRelationTypesQueryKey, useCreateRelationType } from '../../api/generated/endpoints/guest/guest';
import type { RelationType, Tag } from '../../api/generated/model';
import { useEnumLabel } from '../../components/badges';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { CheckboxField } from '../../components/FormDialog';
import { RadioChoice, SelectField, TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { CategorySelect, nameErrorFrom, useNameError } from '../settings/RelationTypesSection';
import { fieldDomId, useRelationOptions } from './GuestFields';
import { emptyPreset, type GroupPreset, isPresetActive } from './groupPreset';
import { type Relation, RELATION_TYPES_MAX, relationTypeValue, SIDES, splitIds, TAG_NAME_MAX, tagNameCode } from './guestForms';

/** "Bride's side · Army · Bride friends, University": what an active preset adds. */
export function usePresetText(tags: readonly Tag[], relationTypes: readonly RelationType[]) {
  const enumLabel = useEnumLabel();
  const relationOptions = useRelationOptions(relationTypes);
  return (preset: GroupPreset): string => {
    const tagNames = splitIds(preset.tagIds)
      .map((id) => tags.find((tag) => tag.id === id)?.name)
      .filter((name): name is string => name !== undefined);
    return [
      preset.side === '' ? undefined : enumLabel('side', preset.side),
      preset.relation === '' ? undefined : relationOptions.find((option) => option.id === preset.relation)?.label,
      tagNames.length === 0 ? undefined : tagNames.join(', '),
    ]
      .filter((part): part is string => part !== undefined)
      .join(' · ');
  };
}

/** The active preset as a highlighted line ("Adding to: …"); nothing when no preset is set. */
export function PresetSummary({ preset, tags, relationTypes, id }: { preset: GroupPreset; tags: readonly Tag[]; relationTypes: readonly RelationType[]; id?: string }) {
  const { t } = useI18n();
  const text = usePresetText(tags, relationTypes);
  if (!isPresetActive(preset)) return null;
  return (
    <p id={id} className="rounded-md border-s-[4px] border-accent bg-selected px-3 py-2 text-sm font-medium text-fg">
      {t('groupPreset.active', { preset: text(preset) })}
    </p>
  );
}

/**
 * The side, relation and tags given to everyone the flow adds. `help` says how it's applied there
 * (to the person, to each new member, or to each checked contact).
 */
export function GroupPresetSection({
  form,
  preset,
  onChange,
  tags,
  relationTypes,
  help,
}: {
  form: string;
  preset: GroupPreset;
  onChange: (next: GroupPreset) => void;
  tags: readonly Tag[];
  relationTypes: readonly RelationType[];
  help: string;
}) {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  const relationOptions = useRelationOptions(relationTypes);
  const chosen = splitIds(preset.tagIds);
  const notSet = { id: '', label: t('form.notSet') };
  const headingId = fieldDomId(form, 'preset-heading');
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-4 rounded-lg border border-line-subtle bg-surface p-4">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="flex flex-col gap-1">
          <h2 id={headingId} className="text-lg font-semibold">
            {t('groupPreset.title')}
          </h2>
          <p className="text-sm text-fg-muted">{help}</p>
        </div>
        {isPresetActive(preset) && (
          <Button
            onPress={() => {
              onChange(emptyPreset());
            }}
            className={rowButton}
          >
            {t('groupPreset.clear')}
          </Button>
        )}
      </div>
      <PresetSummary preset={preset} tags={tags} relationTypes={relationTypes} />
      <RadioChoice
        id={fieldDomId(form, 'preset-side')}
        label={t('guest.side')}
        value={preset.side}
        onChange={(side) => {
          onChange({ ...preset, side });
        }}
        choices={[notSet, ...SIDES.map((side) => ({ id: side, label: enumLabel('side', side) }))]}
      />
      <SelectField
        id={fieldDomId(form, 'preset-relation')}
        label={t('guest.relation')}
        value={relationOptions.some((option) => option.id === preset.relation) ? preset.relation : ''}
        onChange={(relation) => {
          onChange({ ...preset, relation });
        }}
        options={relationOptions}
      />
      <NewRelationType
        form={form}
        count={relationTypes.length}
        onCreated={(type) => {
          onChange({ ...preset, relation: relationTypeValue(type.id) });
        }}
      />
      {tags.length > 0 ? (
        <fieldset className="flex max-h-[14rem] flex-col overflow-auto">
          <legend className="text-sm font-medium">{t('guest.tags')}</legend>
          {tags.map((tag) => (
            <CheckboxField
              key={tag.id}
              label={<span dir="auto">{tag.name}</span>}
              checked={chosen.includes(tag.id)}
              onChange={(on) => {
                const next = on ? [...chosen, tag.id] : chosen.filter((id) => id !== tag.id);
                onChange({ ...preset, tagIds: [...next].sort().join(',') });
              }}
            />
          ))}
        </fieldset>
      ) : (
        <p className="text-sm text-fg-muted">{t('groupPreset.noTags')}</p>
      )}
    </section>
  );
}

/**
 * "+ New relation type" under the preset's relation (D-119 part c): creates one of the couple's
 * relation types (D-116, `createRelationType`) without leaving the flow, and chooses it. Not a
 * nested form: Enter in the name adds the type instead of submitting the page's form.
 */
function NewRelationType({ form, count, onCreated }: { form: string; count: number; onCreated: (type: RelationType) => void }) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const create = useCreateRelationType();
  const onActionError = useActionError(wedding.id);
  const nameError = useNameError();
  const [open, setOpen] = useState(false);
  const [name, setName] = useState('');
  const [category, setCategory] = useState<Relation>('OTHER');
  const [error, setError] = useState<string>();
  const nameId = fieldDomId(form, 'preset-new-type');

  if (!permissions.canEdit) return null;

  const close = () => {
    setOpen(false);
    setName('');
    setCategory('OTHER');
    setError(undefined);
  };

  const add = () => {
    const code = tagNameCode(name) ?? (count >= RELATION_TYPES_MAX ? 'LIMIT_REACHED' : undefined);
    if (code !== undefined) {
      setError(code);
      return;
    }
    create.mutate(
      { weddingId: wedding.id, data: { name: name.trim(), category } },
      {
        onSuccess: (created) => {
          // The list must hold the new type before it's chosen (the preset drops unknown types).
          void queryClient.invalidateQueries({ queryKey: getListRelationTypesQueryKey(wedding.id) }).then(() => {
            onCreated(created);
            close();
          });
        },
        onError: (failure) => {
          const failed = nameErrorFrom(failure);
          if (failed !== undefined) setError(failed);
          else onActionError(failure);
        },
      },
    );
  };

  if (!open) {
    return (
      <div>
        <Button
          onPress={() => {
            setOpen(true);
            requestAnimationFrame(() => document.getElementById(nameId)?.focus());
          }}
          className={rowButton}
        >
          {t('groupPreset.newType')}
        </Button>
      </div>
    );
  }

  return (
    <div role="group" aria-labelledby={`${nameId}-heading`} className="flex flex-col gap-3 rounded-md border border-line-subtle bg-canvas p-3">
      <h3 id={`${nameId}-heading`} className="font-semibold">
        {t('groupPreset.newTypeTitle')}
      </h3>
      <TextInput
        id={nameId}
        label={t('relationTypes.addLabel')}
        value={name}
        maxLength={TAG_NAME_MAX}
        onChange={(value) => {
          setName(value);
          setError(undefined);
        }}
        onKeyDown={(event: KeyboardEvent<HTMLInputElement>) => {
          if (event.key !== 'Enter') return;
          event.preventDefault();
          add();
        }}
        error={nameError(error, name)}
      />
      <CategorySelect id={`${nameId}-category`} value={category} onChange={setCategory} />
      <div className="flex flex-wrap gap-2">
        <Button onPress={add} isDisabled={create.isPending} className={primaryButton}>
          {create.isPending ? t('form.saving') : t('relationTypes.add')}
        </Button>
        <Button onPress={close} className={secondaryButton}>
          {t('dialog.cancel')}
        </Button>
      </div>
    </div>
  );
}
