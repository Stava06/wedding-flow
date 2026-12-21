// The household and guest form fields (UX.md §6.6): visible labels, "(required)", help and errors
// linked by React Aria; email and phone are LTR (ACCESSIBILITY_AND_I18N §3.3).
import type { RelationType, Tag } from '../../api/generated/model';
import { fieldErrorMessage } from '../../api/problemMessages';
import { useEnumLabel } from '../../components/badges';
import { CheckboxField } from '../../components/FormDialog';
import { RadioChoice, ReadOnlyValue, SelectField, type SelectOption, TextAreaInput, TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import {
  AGE_GROUPS,
  CLOSENESS,
  DISPLAY_NAME_MAX,
  EMAIL_MAX,
  type Errors,
  GUEST_LIMITS,
  type GuestField,
  type GuestValues,
  HOUSEHOLD_LIMITS,
  type HouseholdField,
  type HouseholdValues,
  NAME_MAX,
  NOTES_MAX,
  RELATIONS,
  relationTypeIdOf,
  relationTypeValue,
  SIDES,
  splitIds,
  withAgeGroup,
} from './guestForms';
import { ConflictNote } from './versionedForm';

export const fieldDomId = (form: string, field: string) => `${form}-${field}`;

/**
 * D-116: the text of a guest's relation, e.g. "Bride's side · Family" or "Both sides · Army"
 * (a relation type shows its own name). Empty when nothing is set.
 */
export function useRelationText() {
  const enumLabel = useEnumLabel();
  return (guest: { side: string | null; relation: string | null; relationTypeName?: string | null; closeness?: string | null }, withCloseness = false): string =>
    [
      guest.side === null ? undefined : enumLabel('side', guest.side),
      guest.relationTypeName ?? (guest.relation === null ? undefined : enumLabel('relation', guest.relation)),
      withCloseness && guest.closeness != null ? enumLabel('closeness', guest.closeness) : undefined,
    ]
      .filter((part): part is string => part !== undefined)
      .join(' · ');
}

/** The relation choices: not set, the built-in relations, then the wedding's own relation types. */
export function useRelationOptions(relationTypes: readonly RelationType[]): SelectOption[] {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  return [
    { id: '', label: t('form.notSet') },
    ...RELATIONS.map((relation) => ({ id: relation, label: enumLabel('relation', relation) })),
    ...relationTypes.map((type) => ({ id: relationTypeValue(type.id), label: type.name, group: 'custom' })),
  ];
}

/** The text for a field's error code, with the form's limits; screens pass their own special codes. */
export function useFieldError() {
  const { t } = useI18n();
  return (code: string | undefined, limits: Parameters<typeof fieldErrorMessage>[1] = {}): string | undefined => {
    if (code === undefined) return undefined;
    if (code === 'ALLOWANCE_BELOW_PLUS_ONES') return t('household.allowanceBelowPlusOnes');
    if (code === 'CAPACITY_EXCEEDED') return t('guest.capacityExceeded');
    if (code === 'NEEDS_SEAT_REQUIRED') return t('fieldError.NEEDS_SEAT_REQUIRED');
    const message = fieldErrorMessage(code, limits);
    return t(message.key, message.values);
  };
}

export function HouseholdFields({
  form,
  values,
  errors,
  onChange,
  conflicts = {},
  onResolve,
  solo = false,
}: {
  form: string;
  values: HouseholdValues;
  errors: Errors<HouseholdField>;
  onChange: (field: HouseholdField, value: string) => void;
  conflicts?: Partial<Record<HouseholdField, string>>;
  onResolve?: (field: HouseholdField, useTheirs: boolean) => void;
  /** One person (D-112): the invitation's fields, without "household" wording. */
  solo?: boolean;
}) {
  const { t } = useI18n();
  const fieldError = useFieldError();
  const props = (field: HouseholdField) => ({
    id: fieldDomId(form, field),
    value: values[field],
    onChange: (value: string) => {
      onChange(field, value);
    },
    error: fieldError(errors[field], HOUSEHOLD_LIMITS[field]),
  });
  const conflict = (field: HouseholdField) => (
    <ConflictNote
      theirs={conflicts[field]}
      onResolve={(useTheirs) => {
        onResolve?.(field, useTheirs);
      }}
    />
  );
  return (
    <div className="flex flex-col gap-4">
      <TextInput
        {...props('displayName')}
        label={solo ? t('household.soloDisplayName') : t('household.displayName')}
        maxLength={DISPLAY_NAME_MAX}
        help={solo ? t('household.soloDisplayNameHelp') : undefined}
        required
      />
      {conflict('displayName')}
      <TextInput
        {...props('contactEmail')}
        label={solo ? t('household.soloContactEmail') : t('household.contactEmail')}
        type="email"
        inputMode="email"
        dir="ltr"
        maxLength={EMAIL_MAX}
        help={t('household.contactEmailHelp')}
      />
      {conflict('contactEmail')}
      <TextInput {...props('contactPhone')} label={solo ? t('household.soloContactPhone') : t('household.contactPhone')} dir="ltr" help={t('form.phoneHelp')} autoComplete="off" />
      {conflict('contactPhone')}
      <TextInput
        {...props('plusOneAllowance')}
        label={solo ? t('household.soloPlusOneAllowance') : t('household.plusOneAllowance')}
        type="number"
        inputMode="numeric"
        help={solo ? t('household.soloPlusOneAllowanceHelp') : t('household.plusOneAllowanceHelp')}
        required
      />
      {conflict('plusOneAllowance')}
      <TextAreaInput {...props('notes')} label={t('household.notes')} maxLength={NOTES_MAX} />
      {conflict('notes')}
    </div>
  );
}

export function HouseholdReadOnly({ values, solo = false }: { values: HouseholdValues; solo?: boolean }) {
  const { t } = useI18n();
  return (
    <dl className="flex flex-col gap-3">
      <ReadOnlyValue label={solo ? t('household.soloDisplayName') : t('household.displayName')} value={values.displayName} />
      <ReadOnlyValue label={solo ? t('household.soloContactEmail') : t('household.contactEmail')} value={values.contactEmail} dir="ltr" />
      <ReadOnlyValue label={solo ? t('household.soloContactPhone') : t('household.contactPhone')} value={values.contactPhone} dir="ltr" />
      <ReadOnlyValue label={solo ? t('household.soloPlusOneAllowance') : t('household.plusOneAllowance')} value={values.plusOneAllowance} />
      <ReadOnlyValue label={t('household.notes')} value={values.notes} />
    </dl>
  );
}

/**
 * A guest's fields. `compact` (the inline members of a new household) leaves out tags and notes,
 * which can be added later in the household editor.
 */
export function GuestFields({
  form,
  values,
  errors,
  onChange,
  tags = [],
  relationTypes = [],
  compact = false,
  conflicts = {},
  onResolve,
  emailHelp,
}: {
  form: string;
  values: GuestValues;
  errors: Errors<GuestField>;
  onChange: (next: GuestValues) => void;
  tags?: readonly Tag[];
  /** D-116: the wedding's own relation types. */
  relationTypes?: readonly RelationType[];
  compact?: boolean;
  /** "Add guest" (D-112): the person's email is where the invitation goes. */
  emailHelp?: string;
  conflicts?: Partial<Record<GuestField, string>>;
  onResolve?: (field: GuestField, useTheirs: boolean) => void;
}) {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  const fieldError = useFieldError();
  const set = (field: GuestField) => (value: string) => {
    onChange({ ...values, [field]: value });
  };
  const props = (field: GuestField) => ({
    id: fieldDomId(form, field),
    value: values[field],
    onChange: set(field),
    error: fieldError(errors[field], GUEST_LIMITS[field]),
  });
  const conflict = (field: GuestField, text?: (value: string) => string) => {
    const theirs = conflicts[field];
    return (
      <ConflictNote
        theirs={theirs === undefined || text === undefined ? theirs : text(theirs)}
        onResolve={(useTheirs) => {
          onResolve?.(field, useTheirs);
        }}
      />
    );
  };
  const relationOptions = useRelationOptions(relationTypes);
  const relationLabel = (value: string) => relationOptions.find((option) => option.id === value)?.label ?? t('form.notSet');
  const notSet = { id: '', label: t('form.notSet') };
  const chosenTags = splitIds(values.tagIds);
  const tagNames = (ids: string) =>
    splitIds(ids)
      .map((id) => tags.find((tag) => tag.id === id)?.name ?? '')
      .filter((name) => name !== '')
      .join(', ');
  return (
    <div className="flex flex-col gap-4">
      <TextInput {...props('firstName')} label={t('guest.firstName')} maxLength={NAME_MAX} required />
      {conflict('firstName')}
      <TextInput {...props('lastName')} label={t('guest.lastName')} maxLength={NAME_MAX} />
      {conflict('lastName')}
      <RadioChoice
        id={fieldDomId(form, 'ageGroup')}
        label={t('guest.ageGroup')}
        value={values.ageGroup}
        onChange={(value) => {
          onChange(withAgeGroup(values, value));
        }}
        choices={AGE_GROUPS.map((group) => ({ id: group, label: enumLabel('ageGroup', group) }))}
        error={fieldError(errors.ageGroup)}
      />
      {conflict('ageGroup', (value) => enumLabel('ageGroup', value))}
      {values.ageGroup === 'INFANT' && (
        <div id={fieldDomId(form, 'needsSeat')} className="flex flex-col gap-1">
          <CheckboxField
            label={t('guest.needsSeat')}
            checked={values.needsSeat === 'true'}
            onChange={(on) => {
              onChange({ ...values, needsSeat: String(on) });
            }}
          />
          {errors.needsSeat !== undefined && <p className="text-sm text-danger-fg">{fieldError(errors.needsSeat)}</p>}
        </div>
      )}
      <TextInput {...props('email')} label={t('guest.email')} type="email" inputMode="email" dir="ltr" maxLength={EMAIL_MAX} help={emailHelp} />
      {conflict('email')}
      <TextInput {...props('phone')} label={t('guest.phone')} dir="ltr" help={t('form.phoneHelp')} />
      {conflict('phone')}
      <fieldset className="flex flex-col gap-4 rounded-md border border-line-subtle p-3">
        <legend className="px-1 font-medium">{t('guest.relationGroup')}</legend>
        <RadioChoice
          id={fieldDomId(form, 'side')}
          label={t('guest.side')}
          value={values.side}
          onChange={set('side')}
          choices={[notSet, ...SIDES.map((side) => ({ id: side, label: enumLabel('side', side) }))]}
          help={t('guest.sideHelp')}
          error={fieldError(errors.side)}
        />
        {conflict('side', (value) => (value === '' ? t('form.notSet') : enumLabel('side', value)))}
        <SelectField
          id={fieldDomId(form, 'relation')}
          label={t('guest.relation')}
          value={relationOptions.some((option) => option.id === values.relation) ? values.relation : ''}
          onChange={set('relation')}
          options={relationOptions}
          error={fieldError(errors.relation)}
        />
        {conflict('relation', relationLabel)}
        <RadioChoice
          id={fieldDomId(form, 'closeness')}
          label={t('guest.closeness')}
          value={values.closeness}
          onChange={set('closeness')}
          choices={[notSet, ...CLOSENESS.map((closeness) => ({ id: closeness, label: enumLabel('closeness', closeness) }))]}
          error={fieldError(errors.closeness)}
        />
        {conflict('closeness', (value) => (value === '' ? t('form.notSet') : enumLabel('closeness', value)))}
      </fieldset>
      {!compact && tags.length > 0 && (
        <fieldset className="flex max-h-48 flex-col overflow-auto">
          <legend className="font-medium">{t('guest.tags')}</legend>
          {tags.map((tag) => (
            <CheckboxField
              key={tag.id}
              label={<span dir="auto">{tag.name}</span>}
              checked={chosenTags.includes(tag.id)}
              onChange={(on) => {
                const next = on ? [...chosenTags, tag.id] : chosenTags.filter((id) => id !== tag.id);
                onChange({ ...values, tagIds: [...next].sort().join(',') });
              }}
            />
          ))}
        </fieldset>
      )}
      {!compact && conflict('tagIds', tagNames)}
      {!compact && <TextAreaInput {...props('notes')} label={t('guest.notes')} maxLength={NOTES_MAX} />}
      {!compact && conflict('notes')}
    </div>
  );
}

export function GuestReadOnly({ values, tags, relationTypes = [] }: { values: GuestValues; tags: readonly Tag[]; relationTypes?: readonly RelationType[] }) {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  const typeId = relationTypeIdOf(values.relation);
  const relation =
    typeId !== undefined ? relationTypes.find((type) => type.id === typeId)?.name : values.relation === '' ? undefined : enumLabel('relation', values.relation);
  const tagNames = splitIds(values.tagIds)
    .map((id) => tags.find((tag) => tag.id === id)?.name)
    .filter((name): name is string => name !== undefined)
    .join(', ');
  return (
    <dl className="flex flex-col gap-3">
      <ReadOnlyValue label={t('guest.firstName')} value={values.firstName} />
      <ReadOnlyValue label={t('guest.lastName')} value={values.lastName} />
      <ReadOnlyValue label={t('guest.ageGroup')} value={enumLabel('ageGroup', values.ageGroup)} />
      <ReadOnlyValue label={t('guest.needsSeat')} value={values.needsSeat === 'true' ? t('form.yes') : t('form.no')} />
      <ReadOnlyValue label={t('guest.email')} value={values.email} dir="ltr" />
      <ReadOnlyValue label={t('guest.phone')} value={values.phone} dir="ltr" />
      <ReadOnlyValue label={t('guest.side')} value={values.side === '' ? undefined : enumLabel('side', values.side)} />
      <ReadOnlyValue label={t('guest.relation')} value={relation} />
      <ReadOnlyValue label={t('guest.closeness')} value={values.closeness === '' ? undefined : enumLabel('closeness', values.closeness)} />
      <ReadOnlyValue label={t('guest.tags')} value={tagNames} />
      <ReadOnlyValue label={t('guest.notes')} value={values.notes} />
    </dl>
  );
}
