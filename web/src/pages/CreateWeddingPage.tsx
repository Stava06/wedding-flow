import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Button, Form } from 'react-aria-components';
import { useNavigate } from 'react-router';
import { getGetWeddingQueryKey, useCreateWedding } from '../api/generated/endpoints/wedding/wedding';
import { fieldErrorMessage, mapFieldErrors } from '../api/problemMessages';
import { useRefresh, weddingPath } from '../api/weddings';
import { primaryButton, secondaryButton } from '../components/buttons';
import { ErrorSummary, type SummaryItem } from '../components/ErrorSummary';
import { fieldId } from '../components/fields';
import { browserTimeZone, defaultCurrency } from '../i18n/format';
import { useI18n } from '../i18n/I18nProvider';
import { Page } from '../shell/Page';
import { useToast } from '../shell/Toasts';
import { useUnsavedChanges } from '../shell/unsavedChanges';
import { useActionError } from '../shell/useActionError';
import { FIELD_LABEL, useFieldError, WeddingFields } from './wedding/WeddingFields';
import {
  describeValues,
  emptyValues,
  omit,
  STEP_1,
  STEP_2,
  suggestedDisplayName,
  toCreateRequest,
  validateWedding,
  WEDDING_FIELDS,
  type FieldErrors,
  type WeddingField,
  type WeddingValues,
} from './wedding/weddingForm';

const FORM = 'create-wedding';

/**
 * `/weddings/new` (UX.md §6.3, flow §10.1): two steps, "The basics" and "Details for guests".
 * Values are kept when going back (3.3.7); "Create wedding" is on step 2. A 400 opens the step
 * with the first error. On success → the new wedding's dashboard.
 */
export function CreateWeddingPage() {
  const { t } = useI18n();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError();
  const errorText = useFieldError();
  const create = useCreateWedding();

  const [initial] = useState(() => emptyValues({ timeZone: browserTimeZone(), currency: defaultCurrency() }));
  const [values, setValues] = useState<WeddingValues>(initial);
  const [errors, setErrors] = useState<FieldErrors>({});
  const [summary, setSummary] = useState<SummaryItem[]>([]);
  const [step, setStep] = useState<1 | 2>(1);
  const displayNameEdited = useRef(false);
  const summaryHeading = useRef<HTMLHeadingElement>(null);
  const stepHeading = useRef<HTMLHeadingElement>(null);
  const focusSummary = useRef(false);
  const focusStep = useRef(false);

  const dirty = WEDDING_FIELDS.some((field) => values[field] !== initial[field]);
  useUnsavedChanges(() => (dirty ? describeValues(values, (field) => t(FIELD_LABEL[field])) : undefined));

  useEffect(() => {
    if (focusSummary.current) summaryHeading.current?.focus();
    else if (focusStep.current) stepHeading.current?.focus();
    focusSummary.current = false;
    focusStep.current = false;
  });

  const onChange = (field: WeddingField, value: string) => {
    setValues((current) => {
      const next = { ...current, [field]: value };
      if (field === 'displayName') displayNameEdited.current = value.trim() !== '';
      // The display name follows the partner names until the user edits it (§6.3).
      if ((field === 'partner1Name' || field === 'partner2Name') && !displayNameEdited.current) {
        next.displayName = suggestedDisplayName(next.partner1Name, next.partner2Name);
      }
      return next;
    });
    if (errors[field] !== undefined) {
      setErrors((current) => omit(current, field));
    }
  };

  const showErrors = (found: FieldErrors, other: SummaryItem[] = []) => {
    setErrors(found);
    const fields = WEDDING_FIELDS.filter((field) => found[field] !== undefined);
    const items: SummaryItem[] = fields.map((field) => ({
      fieldId: fieldId(FORM, field),
      label: t(FIELD_LABEL[field]),
      message: errorText(field, found[field]) ?? '',
    }));
    setSummary([...items, ...other]);
    if (fields.some((field) => STEP_1.includes(field))) setStep(1);
    else if (fields.length > 0) setStep(2);
    focusSummary.current = true;
  };

  const validate = (fields: readonly WeddingField[]): FieldErrors => {
    const all = validateWedding(values, { creating: true });
    return Object.fromEntries(Object.entries(all).filter(([field]) => fields.includes(field as WeddingField)));
  };

  const next = () => {
    const found = validate(STEP_1);
    if (Object.keys(found).length > 0) {
      showErrors(found);
      return;
    }
    setErrors({});
    setSummary([]);
    setStep(2);
    focusStep.current = true;
  };

  const submit = () => {
    const found = validate(WEDDING_FIELDS);
    if (Object.keys(found).length > 0) {
      showErrors(found);
      return;
    }
    create.mutate(
      { data: toCreateRequest(values) },
      {
        onSuccess: (wedding) => {
          queryClient.setQueryData(getGetWeddingQueryKey(wedding.id), wedding);
          void refresh.me();
          toast('success', t('weddingNew.created', { name: wedding.displayName }));
          void navigate(weddingPath(wedding.id));
        },
        onError: (error) => {
          const mapped = mapFieldErrors(error, WEDDING_FIELDS);
          const fields = Object.keys(mapped.fields).length;
          if (fields > 0 || mapped.other.length > 0) {
            showErrors(
              mapped.fields,
              mapped.other.map((item) => {
                const message = fieldErrorMessage(item.code);
                return { fieldId: undefined, label: undefined, message: t(message.key, message.values) };
              }),
            );
            return;
          }
          onActionError(error);
        },
      },
    );
  };

  return (
    <Page titleKey="weddingNew.title">
      <p className="text-fg-muted">{t('weddingNew.intro')}</p>
      <ErrorSummary ref={summaryHeading} items={summary} />
      <Form
        validationBehavior="aria"
        className="flex max-w-narrow flex-col gap-6"
        onSubmit={(event) => {
          event.preventDefault();
          if (step === 1) next();
          else submit();
        }}
      >
        <p className="text-sm text-fg-muted">{t('weddingNew.step', { step, total: 2 })}</p>
        <h2 ref={stepHeading} tabIndex={-1} className="text-xl font-semibold">
          {t(step === 1 ? 'weddingNew.step1' : 'weddingNew.step2')}
        </h2>
        <WeddingFields form={FORM} fields={step === 1 ? STEP_1 : STEP_2} values={values} errors={errors} onChange={onChange} />
        <div className="flex flex-wrap gap-2">
          {step === 2 && (
            <Button
              className={secondaryButton}
              isDisabled={create.isPending}
              onPress={() => {
                setStep(1);
                setSummary([]);
                focusStep.current = true;
              }}
            >
              {t('weddingNew.back')}
            </Button>
          )}
          <Button type="submit" isPending={create.isPending} className={primaryButton}>
            {step === 1 ? t('weddingNew.next') : create.isPending ? t('weddingNew.creating') : t('weddingNew.create')}
          </Button>
        </div>
      </Form>
    </Page>
  );
}
