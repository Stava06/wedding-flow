import { useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { Button, Form } from 'react-aria-components';
import { getGetWeddingQueryKey, getWedding, useUpdateWedding } from '../../api/generated/endpoints/wedding/wedding';
import type { Wedding } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { mapFieldErrors } from '../../api/problemMessages';
import { useRefresh } from '../../api/weddings';
import { primaryButton, secondaryButton } from '../../components/buttons';
import { cardClass } from '../../components/surfaces';
import { ErrorSummary, type SummaryItem } from '../../components/ErrorSummary';
import { fieldId, ReadOnlyValue } from '../../components/fields';
import { currencyName, formatLocalDate } from '../../i18n/format';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { useUnsavedChanges } from '../../shell/unsavedChanges';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { FIELD_LABEL, useFieldError, WeddingFields, type Conflict } from '../wedding/WeddingFields';
import {
  changedFields,
  describeValues,
  mergeValues,
  omit,
  SCHEDULE_FIELDS,
  toPatch,
  validateWedding,
  valuesOf,
  WEDDING_FIELDS,
  type FieldErrors,
  type WeddingField,
  type WeddingValues,
} from '../wedding/weddingForm';

const FORM = 'wedding-details';

type Banner = 'merged' | 'conflicts' | 'deleted' | undefined;

/** Read-only details (VIEWER, or an ARCHIVED/CANCELLED wedding): text, not disabled inputs (UX.md §5.2). */
function DetailsReadOnly({ wedding }: { wedding: Wedding }) {
  const { t, locale } = useI18n();
  const values = valuesOf(wedding);
  const shown = (field: WeddingField): string => {
    const value = values[field];
    if (value === '') return '';
    if (field === 'eventDate' || field === 'rsvpDeadline') return formatLocalDate(locale, value);
    if (field === 'locale') return value === 'he' ? 'עברית' : 'English';
    if (field === 'currency') return `${value} · ${currencyName(locale, value)}`;
    return value;
  };
  return (
    <dl className="grid gap-4 md:grid-cols-2">
      {WEDDING_FIELDS.map((field) => (
        <ReadOnlyValue
          key={field}
          label={t(FIELD_LABEL[field])}
          value={shown(field)}
          dir={field === 'timeZone' || field === 'currency' || field === 'startTime' || field === 'contactEmail' ? 'ltr' : 'auto'}
        />
      ))}
    </dl>
  );
}

/** Kept input after the wedding turned read-only while editing (UX.md §5.2 last bullet). */
function LostChanges({ text, onDismiss }: { text: string; onDismiss: () => void }) {
  const { t } = useI18n();
  const announce = useAnnounce();
  const [copied, setCopied] = useState(false);
  return (
    <section aria-labelledby="lost-changes" className="flex flex-col gap-2 rounded-md bg-warning-subtle p-4">
      <h3 id="lost-changes" className="font-semibold text-warning-fg">
        {t('details.lost.title')}
      </h3>
      <p>{t('details.lost.body')}</p>
      <pre dir="auto" className="whitespace-pre-wrap rounded-md bg-canvas p-2 font-sans text-sm">
        {text}
      </pre>
      <div className="flex flex-wrap gap-2">
        <Button
          className={secondaryButton}
          onPress={() => {
            void navigator.clipboard.writeText(text).then(() => {
              setCopied(true);
              announce(t('session.expired.copied'));
            });
          }}
        >
          {copied ? t('session.expired.copied') : t('session.expired.copy')}
        </Button>
        <Button className={secondaryButton} onPress={onDismiss}>
          {t('dialog.close')}
        </Button>
      </div>
    </section>
  );
}

/**
 * Wedding details (UX.md §6.11): `updateWedding` as a JSON Merge Patch of the changed fields with
 * `version`. A 409 `stale-version` merges with the refetched wedding (§8.1); a 409
 * `wedding-archived` switches to read-only and keeps the input to copy (§5.2).
 */
export function WeddingDetailsSection() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const errorText = useFieldError();
  const update = useUpdateWedding();

  const [base, setBase] = useState<WeddingValues>(() => valuesOf(wedding));
  const [version, setVersion] = useState(wedding.version);
  const [values, setValues] = useState<WeddingValues>(base);
  const [errors, setErrors] = useState<FieldErrors>({});
  const [summary, setSummary] = useState<SummaryItem[]>([]);
  const [conflicts, setConflicts] = useState<Partial<Record<WeddingField, string>>>({});
  const [banner, setBanner] = useState<Banner>();
  const [savedAt, setSavedAt] = useState<string>();
  const [noChanges, setNoChanges] = useState(false);
  const [lostChanges, setLostChanges] = useState<string>();
  const summaryHeading = useRef<HTMLHeadingElement>(null);
  const bannerRef = useRef<HTMLDivElement>(null);

  const dirty = changedFields(base, values).length > 0;
  const describe = () => describeValues(values, (field) => t(FIELD_LABEL[field]), changedFields(base, values));
  useUnsavedChanges(() => (dirty ? describe() : undefined));

  // A newer wedding from a refetch replaces an untouched form; edits are never overwritten
  // silently (a save then gets 409 and merges, §8.1). Adjusting state while rendering, not in an effect.
  const [seenVersion, setSeenVersion] = useState(wedding.version);
  if (wedding.version !== seenVersion) {
    setSeenVersion(wedding.version);
    if (!dirty && Object.keys(conflicts).length === 0 && wedding.version !== version) {
      const next = valuesOf(wedding);
      setBase(next);
      setValues(next);
      setVersion(wedding.version);
    }
  }

  if (!permissions.canEdit) {
    return (
      <div className="flex flex-col gap-4">
        {lostChanges !== undefined && (
          <LostChanges
            text={lostChanges}
            onDismiss={() => {
              setLostChanges(undefined);
            }}
          />
        )}
        <DetailsReadOnly wedding={wedding} />
      </div>
    );
  }

  const onChange = (field: WeddingField, value: string) => {
    // The fields are read-only while a save is in flight (its success replaces the values); this
    // guard keeps it that way for any input that slips past.
    if (update.isPending) return;
    setValues((current) => ({ ...current, [field]: value }));
    setSavedAt(undefined);
    setNoChanges(false);
    if (errors[field] !== undefined) {
      setErrors((current) => omit(current, field));
    }
  };

  const showErrors = (found: FieldErrors) => {
    setErrors(found);
    setSummary(
      WEDDING_FIELDS.filter((field) => found[field] !== undefined).map((field) => ({
        fieldId: fieldId(FORM, field),
        label: t(FIELD_LABEL[field]),
        message: errorText(field, found[field]) ?? '',
      })),
    );
    requestAnimationFrame(() => summaryHeading.current?.focus());
  };

  const onConflict = async () => {
    let theirs: Wedding;
    try {
      theirs = await queryClient.query({ queryKey: getGetWeddingQueryKey(wedding.id), queryFn: () => getWedding(wedding.id), staleTime: 0 });
    } catch (error) {
      if (error instanceof ApiProblemError && error.status === 404) setBanner('deleted');
      else onActionError(error);
      return;
    }
    const theirValues = valuesOf(theirs);
    const merged = mergeValues(base, values, theirValues);
    setBase(theirValues);
    setVersion(theirs.version);
    setValues(merged.values);
    setConflicts(Object.fromEntries(merged.conflicts.map((field) => [field, theirValues[field]])));
    setBanner(merged.conflicts.length > 0 ? 'conflicts' : 'merged');
    requestAnimationFrame(() => bannerRef.current?.focus());
  };

  const save = () => {
    setNoChanges(false);
    if (Object.keys(conflicts).length > 0) {
      setBanner('conflicts');
      return;
    }
    const found = validateWedding(values, { creating: false });
    if (Object.keys(found).length > 0) {
      showErrors(found);
      return;
    }
    setErrors({});
    setSummary([]);
    if (!dirty) {
      setNoChanges(true);
      return;
    }
    update.mutate(
      { weddingId: wedding.id, data: toPatch(base, values, version) },
      {
        onSuccess: (saved) => {
          queryClient.setQueryData(getGetWeddingQueryKey(saved.id), saved);
          void refresh.me();
          const next = valuesOf(saved);
          setBase(next);
          setValues(next);
          setVersion(saved.version);
          setBanner(undefined);
          const time = new Intl.DateTimeFormat(undefined, { timeStyle: 'short' }).format(new Date());
          setSavedAt(time);
          announce(t('details.saved', { time }));
        },
        onError: (error) => {
          if (error instanceof ApiProblemError && error.code === 'STALE_VERSION') {
            void onConflict();
            return;
          }
          if (error instanceof ApiProblemError && error.code === 'WEDDING_ARCHIVED') {
            setLostChanges(describe());
            onActionError(error);
            return;
          }
          const mapped = mapFieldErrors(error, WEDDING_FIELDS);
          if (Object.keys(mapped.fields).length > 0) {
            showErrors(mapped.fields);
            return;
          }
          onActionError(error);
        },
      },
    );
  };

  const conflictProps: Partial<Record<WeddingField, Conflict>> = {};
  for (const field of WEDDING_FIELDS) {
    const theirs = conflicts[field];
    if (theirs === undefined) continue;
    const resolve = (value: string) => {
      setValues((current) => ({ ...current, [field]: value }));
      const remaining = omit(conflicts, field);
      setConflicts(remaining);
      if (Object.keys(remaining).length === 0) setBanner('merged');
    };
    conflictProps[field] = {
      theirs,
      onUseTheirs: () => {
        resolve(theirs);
      },
      onKeepMine: () => {
        resolve(values[field]);
      },
    };
  }

  const scheduleChanged = SCHEDULE_FIELDS.some((field) => base[field].trim() !== values[field].trim());

  return (
    <div className="flex flex-col gap-4">
      {banner !== undefined && (
        <div ref={bannerRef} tabIndex={-1} role="alert" className="rounded-md bg-warning-subtle px-4 py-3 text-warning-fg">
          {banner === 'conflicts' && t('details.conflict.both')}
          {banner === 'merged' && t('details.conflict.merged')}
          {banner === 'deleted' && t('details.conflict.deleted')}
        </div>
      )}
      <ErrorSummary ref={summaryHeading} items={summary} />
      <Form
        validationBehavior="aria"
        className={`${cardClass} flex max-w-narrow flex-col gap-6 p-5 sm:p-6`}
        onSubmit={(event) => {
          event.preventDefault();
          save();
        }}
      >
        <WeddingFields
          form={FORM}
          fields={WEDDING_FIELDS}
          values={values}
          errors={errors}
          onChange={onChange}
          conflicts={conflictProps}
          readOnly={update.isPending}
        />
        {scheduleChanged && <p className="rounded-md bg-info-subtle px-4 py-3 text-info-fg">{t('details.scheduleNote')}</p>}
        <div className="flex flex-wrap items-center gap-3 border-t border-line-subtle pt-5">
          <Button type="submit" isPending={update.isPending} className={primaryButton}>
            {update.isPending ? t('form.saving') : t('details.save')}
          </Button>
          {dirty && (
            <Button
              className={secondaryButton}
              isDisabled={update.isPending}
              onPress={() => {
                setValues(base);
                setConflicts({});
                setErrors({});
                setSummary([]);
                setBanner(undefined);
              }}
            >
              {t('details.discard')}
            </Button>
          )}
          <p className="text-sm text-fg-muted">
            {savedAt !== undefined && !dirty && t('details.saved', { time: savedAt })}
            {noChanges && t('details.noChanges')}
          </p>
        </div>
      </Form>
    </div>
  );
}

