import { useRef, useState } from 'react';
import { Button, Form } from 'react-aria-components';
import { Navigate, useNavigate } from 'react-router';
import { createHousehold, useListRelationTypes, useListTags } from '../../api/generated/endpoints/guest/guest';
import { usePersonName } from '../../api/guests';
import { ApiProblemError } from '../../api/http/problem';
import { useRefresh, weddingPath } from '../../api/weddings';
import { primaryButton } from '../../components/buttons';
import { type SummaryItem, ErrorSummary } from '../../components/ErrorSummary';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { Page } from '../../shell/Page';
import { useToast } from '../../shell/Toasts';
import { useUnsavedChanges } from '../../shell/unsavedChanges';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { fieldDomId, GuestFields, useFieldError } from './GuestFields';
import {
  describeValues,
  emptyGuest,
  type Errors,
  GUEST_FIELDS,
  GUEST_LIMITS,
  HOUSEHOLD_LIMITS,
  mapSoloErrors,
  SOLO_FIELDS,
  type SoloField,
  toCreateSoloGuest,
  validateSoloGuest,
} from './guestForms';
import { Breadcrumbs } from './HouseholdPage';

const FORM = 'new-guest';

/**
 * Add guest (`/weddings/:wid/guests/new`, D-112): one person, without a household. One atomic
 * `createHousehold` with this guest and no display name, so the server names the group after them
 * ("Dana Levi") and creates its invitation in the same transaction. The page never mentions a
 * household; "Add a family member" on the person's page turns them into a family later. EDITOR+
 * on a writable wedding only.
 */
export function NewGuestPage() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const navigate = useNavigate();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const fieldError = useFieldError();
  const personName = usePersonName();
  const tags = useListTags(wedding.id);
  const relationTypes = useListRelationTypes(wedding.id);
  const [values, setValues] = useState(emptyGuest);
  const [plusOnes, setPlusOnes] = useState('0');
  const [errors, setErrors] = useState<Errors<SoloField>>({});
  const [summary, setSummary] = useState<SummaryItem[]>([]);
  const [pending, setPending] = useState(false);
  const summaryRef = useRef<HTMLHeadingElement>(null);

  const label = (field: SoloField) => (field === 'plusOneAllowance' ? t('household.soloPlusOneAllowance') : t(`guest.${field}`));
  const dirty = GUEST_FIELDS.some((field) => values[field].trim() !== emptyGuest()[field]) || plusOnes.trim() !== '0';
  useUnsavedChanges(() => (dirty ? describeValues(SOLO_FIELDS, { ...values, plusOneAllowance: plusOnes }, label) : undefined));

  if (!permissions.canEdit) return <Navigate to={weddingPath(wedding.id, 'guests')} replace />;

  const show = (next: Errors<SoloField>, other: SummaryItem[] = []) => {
    setErrors(next);
    const items: SummaryItem[] = [
      ...SOLO_FIELDS.filter((field) => next[field] !== undefined).map((field) => ({
        fieldId: fieldDomId(FORM, field),
        label: label(field),
        message: fieldError(next[field], field === 'plusOneAllowance' ? HOUSEHOLD_LIMITS.plusOneAllowance : GUEST_LIMITS[field]) ?? '',
      })),
      ...other,
    ];
    setSummary(items);
    if (items.length > 0) requestAnimationFrame(() => summaryRef.current?.focus());
  };

  const submit = async () => {
    const found = validateSoloGuest(values, plusOnes);
    if (Object.keys(found).length > 0) {
      show(found);
      return;
    }
    show({});
    setPending(true);
    try {
      const created = await createHousehold(wedding.id, toCreateSoloGuest(values, plusOnes));
      const person = created.members[0];
      toast('success', t('guest.added', { name: person === undefined ? created.displayName : personName(person) }));
      void refresh.wedding(wedding.id);
      setValues(emptyGuest());
      setPlusOnes('0');
      void navigate(weddingPath(wedding.id, `households/${created.id}`), { replace: true });
    } catch (error) {
      if (error instanceof ApiProblemError && error.status === 400) {
        const mapped = mapSoloErrors(error.problem.errors ?? []);
        show(
          mapped.fields,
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
    <Page titleKey="guestNew.title">
      <Breadcrumbs items={[{ label: t('guests.title'), to: weddingPath(wedding.id, 'guests') }, { label: t('guestNew.title') }]} />
      <p className="max-w-narrow text-fg-muted">{t('guestNew.intro')}</p>
      <Form
        validationBehavior="aria"
        className="flex max-w-narrow flex-col gap-6"
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <ErrorSummary ref={summaryRef} items={summary} />
        <GuestFields
          form={FORM}
          values={values}
          errors={errors}
          tags={tags.data ?? []}
          relationTypes={relationTypes.data ?? []}
          emailHelp={t('guestNew.emailHelp')}
          onChange={(next) => {
            setValues(next);
          }}
        />
        <TextInput
          id={fieldDomId(FORM, 'plusOneAllowance')}
          label={t('household.soloPlusOneAllowance')}
          type="number"
          inputMode="numeric"
          value={plusOnes}
          onChange={(value) => {
            setPlusOnes(value);
            setErrors((current) => ({ ...current, plusOneAllowance: undefined }));
          }}
          help={t('guestNew.plusOneAllowanceHelp')}
          error={fieldError(errors.plusOneAllowance, HOUSEHOLD_LIMITS.plusOneAllowance)}
        />
        <div>
          <Button type="submit" isPending={pending} className={primaryButton}>
            {pending ? t('form.saving') : t('guestNew.create')}
          </Button>
        </div>
      </Form>
    </Page>
  );
}
