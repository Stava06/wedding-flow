import { useMemo, type ReactNode } from 'react';
import { Button } from 'react-aria-components';
import { fieldErrorMessage } from '../../api/problemMessages';
import { rowButton } from '../../components/buttons';
import { fieldId, RadioChoice, SearchableSelect, TextAreaInput, TextInput, type Choice } from '../../components/fields';
import { currencyCodes, currencyName, timeZoneIds, utcOffsetLabel } from '../../i18n/format';
import { useI18n } from '../../i18n/I18nProvider';
import type { MessageKey } from '../../i18n/locale';
import { isRequired, LIMITS, type FieldErrors, type WeddingField, type WeddingValues } from './weddingForm';

export const FIELD_LABEL: Record<WeddingField, MessageKey> = {
  partner1Name: 'wedding.field.partner1Name',
  partner2Name: 'wedding.field.partner2Name',
  displayName: 'wedding.field.displayName',
  eventDate: 'wedding.field.eventDate',
  startTime: 'wedding.field.startTime',
  timeZone: 'wedding.field.timeZone',
  venueName: 'wedding.field.venueName',
  venueAddress: 'wedding.field.venueAddress',
  rsvpDeadline: 'wedding.field.rsvpDeadline',
  locale: 'wedding.field.locale',
  currency: 'wedding.field.currency',
  expectedGuestCount: 'wedding.field.expectedGuestCount',
  invitationMessage: 'wedding.field.invitationMessage',
  contactEmail: 'wedding.field.contactEmail',
};

/** The guest-page languages, each named in its own language (ACCESSIBILITY_AND_I18N §3.1). */
const LOCALE_CHOICES: readonly Choice[] = [
  { id: 'en', label: 'English', lang: 'en' },
  { id: 'he', label: 'עברית', lang: 'he' },
];

export function useFieldError() {
  const { t } = useI18n();
  return (field: WeddingField, code: string | undefined): string | undefined => {
    if (code === undefined) return undefined;
    const message = fieldErrorMessage(code, LIMITS[field]);
    return t(message.key, message.values);
  };
}

export interface Conflict {
  theirs: string;
  onUseTheirs: () => void;
  onKeepMine: () => void;
}

/**
 * The wedding detail fields (§6.3, §6.11). `fields` picks which ones (a create step, or all).
 * Conflicted fields of a 409 merge show "Their value: …" with "Use theirs" / "Keep mine" (§8.1).
 */
export function WeddingFields({
  form,
  fields,
  values,
  errors,
  onChange,
  conflicts = {},
  readOnly = false,
}: {
  form: string;
  fields: readonly WeddingField[];
  values: WeddingValues;
  errors: FieldErrors;
  onChange: (field: WeddingField, value: string) => void;
  conflicts?: Partial<Record<WeddingField, Conflict>>;
  /** Every field read-only, e.g. while a save is in flight so nothing typed meanwhile is lost. */
  readOnly?: boolean;
}) {
  const { t, rich, locale } = useI18n();
  const errorText = useFieldError();
  const timeZones = useMemo<Choice[]>(() => {
    const now = new Date();
    return timeZoneIds().map((zone) => ({ id: zone, label: `${zone} (${utcOffsetLabel(zone, now)})` }));
  }, []);
  const currencies = useMemo<Choice[]>(
    () => currencyCodes().map((code) => ({ id: code, label: `${code} · ${currencyName(locale, code)}` })),
    [locale],
  );

  const render = (field: WeddingField): ReactNode => {
    const common = {
      id: fieldId(form, field),
      label: t(FIELD_LABEL[field]),
      value: values[field],
      onChange: (value: string) => {
        onChange(field, value);
      },
      error: errorText(field, errors[field]),
      required: isRequired(field),
      readOnly,
    };
    const maxLength = LIMITS[field]?.maxLength;
    switch (field) {
      case 'eventDate':
        return <TextInput {...common} type="date" dir="ltr" />;
      case 'rsvpDeadline':
        return (
          <TextInput
            {...common}
            type="date"
            dir="ltr"
            help={rich('wedding.help.rsvpDeadline', { zone: values.timeZone })}
          />
        );
      case 'startTime':
        return <TextInput {...common} type="time" dir="ltr" />;
      case 'timeZone':
        return <SearchableSelect {...common} options={timeZones} help={t('wedding.help.timeZone')} />;
      case 'currency':
        return <SearchableSelect {...common} options={currencies} />;
      case 'locale':
        return <RadioChoice {...common} choices={LOCALE_CHOICES} help={t('wedding.help.locale')} />;
      case 'expectedGuestCount':
        return <TextInput {...common} inputMode="numeric" dir="ltr" />;
      case 'contactEmail':
        return (
          <TextInput
            {...common}
            type="email"
            inputMode="email"
            dir="ltr"
            autoComplete="email"
            {...(maxLength === undefined ? {} : { maxLength })}
            help={t('wedding.help.contactEmail')}
          />
        );
      case 'invitationMessage':
        return (
          <>
            <TextAreaInput {...common} {...(maxLength === undefined ? {} : { maxLength })} help={t('wedding.help.invitationMessage')} />
            {values.invitationMessage.trim() !== '' && (
              <figure className="flex flex-col gap-1 rounded-md border border-line-subtle bg-surface p-3">
                <figcaption className="text-sm font-medium text-fg-muted">{t('wedding.preview')}</figcaption>
                {/* Plain text as guests will see it: escaped, line breaks kept, never auto-linked (TM-A5). */}
                <p dir="auto" className="whitespace-pre-line">
                  {values.invitationMessage}
                </p>
              </figure>
            )}
          </>
        );
      default:
        return <TextInput {...common} {...(maxLength === undefined ? {} : { maxLength })} />;
    }
  };

  return (
    <div className="flex flex-col gap-4">
      {fields.map((field) => {
        const conflict = conflicts[field];
        return (
          <div key={field} className="flex flex-col gap-2">
            {render(field)}
            {conflict !== undefined && (
              <div className="flex flex-wrap items-center gap-2 rounded-md border border-warning-fg bg-warning-subtle p-2 text-sm">
                <p className="text-warning-fg">
                  {rich('conflict.theirValue', { value: conflict.theirs === '' ? t('form.notSet') : conflict.theirs })}
                </p>
                <Button onPress={conflict.onUseTheirs} isDisabled={readOnly} className={rowButton}>
                  {t('conflict.useTheirs')}
                </Button>
                <Button onPress={conflict.onKeepMine} isDisabled={readOnly} className={rowButton}>
                  {t('conflict.keepMine')}
                </Button>
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}
