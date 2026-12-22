// "Add them to…" (D-119, UX.md §6.5c): the preset section of the add flows, and the summary that
// keeps an active preset visible next to the add button.
import { Button } from 'react-aria-components';
import type { RelationType, Tag } from '../../api/generated/model';
import { useEnumLabel } from '../../components/badges';
import { rowButton } from '../../components/buttons';
import { CheckboxField } from '../../components/FormDialog';
import { RadioChoice, SelectField } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { fieldDomId, useRelationOptions } from './GuestFields';
import { emptyPreset, type GroupPreset, isPresetActive } from './groupPreset';
import { SIDES, splitIds } from './guestForms';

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
