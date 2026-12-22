import { useRef, useState } from 'react';
import { formCardClass } from '../../components/surfaces';
import { Button, Form } from 'react-aria-components';
import { Navigate, useNavigate } from 'react-router';
import { createHousehold, useListRelationTypes, useListTags } from '../../api/generated/endpoints/guest/guest';
import { ApiProblemError } from '../../api/http/problem';
import { useRefresh, weddingPath } from '../../api/weddings';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { type SummaryItem, ErrorSummary } from '../../components/ErrorSummary';
import { useI18n } from '../../i18n/I18nProvider';
import { Page } from '../../shell/Page';
import { useToast } from '../../shell/Toasts';
import { useUnsavedChanges } from '../../shell/unsavedChanges';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { fieldDomId, GuestFields, HouseholdFields, useFieldError } from './GuestFields';
import {
  describeValues,
  emptyGuest,
  emptyHousehold,
  type Errors,
  GUEST_FIELDS,
  GUEST_LIMITS,
  type GuestField,
  type GuestValues,
  HOUSEHOLD_FIELDS,
  HOUSEHOLD_LIMITS,
  type HouseholdField,
  mapHouseholdErrors,
  MEMBERS_MAX,
  toCreateHousehold,
  validateGuest,
  validateHousehold,
} from './guestForms';
import { GroupPresetSection, PresetSummary } from './GroupPresetSection';
import { type GroupPreset, recallPreset, rememberPreset, samePreset, validPreset, withPreset } from './groupPreset';
import { Breadcrumbs } from './HouseholdPage';

const FORM = 'new-household';
const memberForm = (index: number) => `${FORM}-member-${String(index)}`;

/**
 * New household (`/weddings/:wid/households/new`, UX.md §6.6): the details plus an inline member
 * list (≤ 20, API.md §B4), one `createHousehold` call. Field errors map from pointers such as
 * `/guests/2/email` to that member's field (§7 rule 2). EDITOR+ on a writable wedding only.
 */
export function NewHouseholdPage() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const navigate = useNavigate();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const fieldError = useFieldError();
  const [values, setValues] = useState(emptyHousehold);
  // D-119: "Add them to…" gives each new member its side, relation and tags; a member's own side
  // and relation fields still override it.
  const [preset, setPreset] = useState<GroupPreset>(() => recallPreset(wedding.id));
  const [members, setMembers] = useState<GuestValues[]>(() => [withPreset(emptyGuest(), preset)]);
  const relationTypes = useListRelationTypes(wedding.id);
  const tags = useListTags(wedding.id);
  const [errors, setErrors] = useState<Errors<HouseholdField>>({});
  const [memberErrors, setMemberErrors] = useState<Map<number, Errors<GuestField>>>(new Map());
  const [summary, setSummary] = useState<SummaryItem[]>([]);
  const [pending, setPending] = useState(false);
  const summaryRef = useRef<HTMLHeadingElement>(null);
  const memberHeading = useRef<(HTMLHeadingElement | null)[]>([]);

  const dirty = HOUSEHOLD_FIELDS.some((field) => values[field].trim() !== emptyHousehold()[field]) || members.some((member) => member.firstName.trim() !== '');
  useUnsavedChanges(() =>
    dirty
      ? [
          describeValues(HOUSEHOLD_FIELDS, values, (field) => t(`household.${field}`)),
          ...members.map((member) => describeValues(GUEST_FIELDS, member, (field) => t(`guest.${field}`))),
        ].join('\n\n')
      : undefined,
  );

  const valid = validPreset(preset, tags.data, relationTypes.data);
  if (!samePreset(valid, preset)) {
    setPreset(valid);
    setMembers((current) => current.map((member) => withPreset(member, valid)));
  }
  const changePreset = (next: GroupPreset) => {
    setPreset(next);
    rememberPreset(wedding.id, next);
    setMembers((current) => current.map((member) => withPreset(member, next)));
  };

  if (!permissions.canEdit) return <Navigate to={weddingPath(wedding.id, 'guests')} replace />;

  /** Blank trailing members are dropped; a member with only a last name still needs a first name. */
  // D-116: side, relation and closeness alone don't make a member (the family shortcut copies them to blank rows);
  // nor do the preset's tags (D-119).
  const filled = members.filter((member) =>
    GUEST_FIELDS.some((field) => !['ageGroup', 'needsSeat', 'side', 'relation', 'closeness', 'tagIds'].includes(field) && member[field].trim() !== ''),
  );

  const show = (household: Errors<HouseholdField>, byMember: Map<number, Errors<GuestField>>, other: SummaryItem[] = []) => {
    setErrors(household);
    setMemberErrors(byMember);
    const items: SummaryItem[] = [
      ...HOUSEHOLD_FIELDS.filter((field) => household[field] !== undefined).map((field) => ({
        fieldId: fieldDomId(FORM, field),
        label: t(`household.${field}`),
        message: fieldError(household[field], HOUSEHOLD_LIMITS[field]) ?? '',
      })),
      ...[...byMember].flatMap(([index, memberErrs]) =>
        GUEST_FIELDS.filter((field) => memberErrs[field] !== undefined).map((field) => ({
          fieldId: fieldDomId(memberForm(index), field),
          label: t('household.memberField', { number: index + 1, field: t(`guest.${field}`) }),
          message: fieldError(memberErrs[field], GUEST_LIMITS[field]) ?? '',
        })),
      ),
      ...other,
    ];
    setSummary(items);
    if (items.length > 0) requestAnimationFrame(() => summaryRef.current?.focus());
  };

  const submit = async () => {
    const household = validateHousehold(values);
    const byMember = new Map<number, Errors<GuestField>>();
    filled.forEach((member) => {
      const found = validateGuest(member);
      // Indexes of the filled members are the request's `/guests/<i>` indexes.
      if (Object.keys(found).length > 0) byMember.set(members.indexOf(member), found);
    });
    if (Object.keys(household).length > 0 || byMember.size > 0) {
      show(household, byMember);
      return;
    }
    show({}, new Map());
    setPending(true);
    try {
      const created = await createHousehold(wedding.id, toCreateHousehold(values, filled));
      toast('success', t('household.created', { name: created.displayName }));
      void refresh.wedding(wedding.id);
      setValues(emptyHousehold());
      setMembers([]);
      void navigate(weddingPath(wedding.id, `households/${created.id}`), { replace: true });
    } catch (error) {
      if (error instanceof ApiProblemError && error.status === 400) {
        const mapped = mapHouseholdErrors(error.problem.errors ?? []);
        // Map request indexes back to the form's members.
        const byForm = new Map([...mapped.members].map(([index, errs]) => [members.indexOf(filled[index] ?? emptyGuest()), errs]));
        show(
          mapped.household,
          byForm,
          mapped.other.map((item) => ({ fieldId: undefined, label: undefined, message: fieldError(item.code) ?? '' })),
        );
      } else {
        onActionError(error);
      }
    } finally {
      setPending(false);
    }
  };

  return (
    <Page titleKey="householdNew.title" back={<Breadcrumbs items={[{ label: t('guests.title'), to: weddingPath(wedding.id, 'guests') }, { label: t('householdNew.title') }]} />}>
      <Form
        validationBehavior="aria"
        className={formCardClass}
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <ErrorSummary ref={summaryRef} items={summary} />
        <section aria-labelledby="new-household-details" className="flex flex-col gap-3">
          <h2 id="new-household-details" className="text-lg font-semibold">
            {t('household.details')}
          </h2>
          <HouseholdFields
            form={FORM}
            values={values}
            errors={errors}
            onChange={(field, value) => {
              setValues((current) => ({ ...current, [field]: value }));
              setErrors((current) => ({ ...current, [field]: undefined }));
            }}
          />
        </section>
        <GroupPresetSection
          form={FORM}
          preset={preset}
          onChange={changePreset}
          tags={tags.data ?? []}
          relationTypes={relationTypes.data ?? []}
          help={t('groupPreset.helpHousehold')}
        />
        <section aria-labelledby="new-household-members" className="flex flex-col gap-4">
          <h2 id="new-household-members" className="text-lg font-semibold">
            {t('household.members', { count: members.length })}
          </h2>
          {members.map((member, index) => (
            <fieldset key={index} className="flex flex-col gap-3 rounded-md border border-line-subtle p-4">
              <legend className="px-1">
                <h3
                  ref={(element) => {
                    memberHeading.current[index] = element;
                  }}
                  tabIndex={-1}
                  className="font-semibold"
                >
                  {t('household.memberNumber', { number: index + 1 })}
                </h3>
              </legend>
              <GuestFields
                form={memberForm(index)}
                values={member}
                errors={memberErrors.get(index) ?? {}}
                relationTypes={relationTypes.data ?? []}
                compact
                onChange={(next) => {
                  setMembers((current) => current.map((candidate, i) => (i === index ? next : candidate)));
                }}
              />
              {index === 0 && members.length > 1 && (
                <div className="flex flex-col gap-1">
                  <Button
                    onPress={() => {
                      // D-116: "apply to the whole family", the first member's side, relation and closeness for everyone.
                      setMembers((current) => current.map((candidate) => ({ ...candidate, side: member.side, relation: member.relation, closeness: member.closeness })));
                      toast('success', t('relations.copiedToFamily', { count: members.length }));
                    }}
                    className={rowButton}
                  >
                    {t('relations.applyToFamily')}
                  </Button>
                </div>
              )}
              <div>
                <Button
                  aria-label={t('household.removeMemberLabel', { number: index + 1 })}
                  onPress={() => {
                    setMembers((current) => current.filter((_, i) => i !== index));
                    setMemberErrors(new Map());
                  }}
                  className={rowButton}
                >
                  {t('household.removeMember')}
                </Button>
              </div>
            </fieldset>
          ))}
          {members.length < MEMBERS_MAX ? (
            <div>
              <Button
                onPress={() => {
                  const lastName = members.find((member) => member.lastName.trim() !== '')?.lastName ?? '';
                  setMembers((current) => [...current, withPreset(emptyGuest(lastName), preset)]);
                  const next = members.length;
                  requestAnimationFrame(() => memberHeading.current[next]?.focus());
                }}
                className={secondaryButton}
              >
                {t('household.addAnotherMember')}
              </Button>
            </div>
          ) : (
            <p className="text-fg-muted">{t('household.membersMax', { max: MEMBERS_MAX })}</p>
          )}
        </section>
        <PresetSummary preset={preset} tags={tags.data ?? []} relationTypes={relationTypes.data ?? []} />
        <div>
          <Button type="submit" isPending={pending} className={primaryButton}>
            {pending ? t('form.saving') : t('household.create')}
          </Button>
        </div>
      </Form>
    </Page>
  );
}
