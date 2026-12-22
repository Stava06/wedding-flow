import { useRef, useState } from 'react';
import { Button, Form } from 'react-aria-components';
import { Navigate, useNavigate } from 'react-router';
import { bulkCreateSoloGuests, listGuests, useListRelationTypes, useListTags } from '../../../api/generated/endpoints/guest/guest';
import type { BulkCreateSoloGuestsRequest, BulkCreateSoloGuestsResponse } from '../../../api/generated/model';
import { soloName } from '../../../api/guests';
import { ApiProblemError } from '../../../api/http/problem';
import { isRetryableCommitError, isTerminalCommitProblem } from '../../../api/imports';
import { useRefresh, weddingPath } from '../../../api/weddings';
import { primaryButton, rowButton, secondaryButton } from '../../../components/buttons';
import { type SummaryItem, ErrorSummary } from '../../../components/ErrorSummary';
import { CheckboxField } from '../../../components/FormDialog';
import { SelectField, TextInput } from '../../../components/fields';
import { useI18n } from '../../../i18n/I18nProvider';
import { Page } from '../../../shell/Page';
import { useToast } from '../../../shell/Toasts';
import { useActionError } from '../../../shell/useActionError';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { fieldDomId, useFieldError } from '../GuestFields';
import { GroupPresetSection, PresetSummary } from '../GroupPresetSection';
import { type GroupPreset, recallPreset, rememberPreset, samePreset, validPreset } from '../groupPreset';
import { GUEST_LIMITS } from '../guestForms';
import { Breadcrumbs } from '../HouseholdPage';
import {
  buildRows,
  type ContactRow,
  CONTACTS_MAX_PER_ADD,
  defaultCountryCode,
  fromVCard,
  guestKeys,
  isContactPickerSupported,
  pickContacts,
  type RawContact,
  rowError,
  toNewGuests,
} from './contacts';
import { parseVCards, VCARD_MAX_BYTES } from './vcard';

const FORM = 'contacts';
const ADD_ATTEMPTS = 3;
/** Pages of the guest list read for the duplicate check (100 each, so up to 5,000 guests). */
const KEY_PAGES_MAX = 50;
const FILTER_FROM = 10;

type RowField = 'firstName' | 'lastName' | 'email' | 'phone';
const rowFieldId = (row: ContactRow, field: RowField) => fieldDomId(FORM, `${row.id}-${field}`);

/** Every guest's email and phone, for the duplicate check (read in pages; held in memory only). */
async function existingGuestKeys(weddingId: string): Promise<Map<string, string>> {
  const guests: { email: string | null; phone: string | null; name: string }[] = [];
  for (let page = 0; page < KEY_PAGES_MAX; page++) {
    const result = await listGuests(weddingId, { page, size: 100 });
    guests.push(...result.items.filter((guest) => !guest.anonymized).map((guest) => ({ email: guest.email, phone: guest.phone, name: soloName(guest) })));
    if ((page + 1) * result.size >= result.totalItems || result.items.length === 0) break;
  }
  return guestKeys(guests);
}

/**
 * Add from contacts (`/weddings/:wid/guests/from-contacts`, D-119, UX.md §6.5c). The contacts come
 * from the phone's own picker (Android Chrome) or a `.vcf` file (iPhone, desktop), stay in this
 * page's memory for review, and only the checked ones are sent, each as a solo guest (D-112) with
 * the "Add them to…" preset, in one all-or-nothing `bulkCreateSoloGuests` under an
 * Idempotency-Key (retried with the same key on a network error or 503). EDITOR+ only.
 */
export function AddFromContactsPage() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const navigate = useNavigate();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const fieldError = useFieldError();
  const tags = useListTags(wedding.id);
  const relationTypes = useListRelationTypes(wedding.id);
  const [stage, setStage] = useState<'choose' | 'checking' | 'review'>('choose');
  const [rows, setRows] = useState<ContactRow[]>([]);
  const [checkFailed, setCheckFailed] = useState(false);
  const [sourceProblem, setSourceProblem] = useState<string>();
  const [truncated, setTruncated] = useState(false);
  const [filter, setFilter] = useState('');
  const [preset, setPreset] = useState<GroupPreset>(() => recallPreset(wedding.id));
  const [errors, setErrors] = useState<Map<string, Partial<Record<RowField, string>>>>(new Map());
  const [summary, setSummary] = useState<SummaryItem[]>([]);
  const [pending, setPending] = useState(false);
  const summaryRef = useRef<HTMLHeadingElement>(null);
  const reviewHeading = useRef<HTMLHeadingElement>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  /** One key per body: a retry of the same "Add" replays; a changed selection gets a new key. */
  const lastKey = useRef<{ body: string; key: string } | undefined>(undefined);
  const pickerSupported = isContactPickerSupported();

  const selected = rows.filter((row) => row.checked);

  const valid = validPreset(preset, tags.data, relationTypes.data);
  if (!samePreset(valid, preset)) setPreset(valid);

  if (!permissions.canEdit) return <Navigate to={weddingPath(wedding.id, 'guests')} replace />;

  const review = async (contacts: RawContact[], wasTruncated = false) => {
    if (contacts.length === 0) {
      setSourceProblem(t('contacts.noneChosen'));
      return;
    }
    setSourceProblem(undefined);
    setTruncated(wasTruncated);
    setStage('checking');
    let keys = new Map<string, string>();
    try {
      keys = await existingGuestKeys(wedding.id);
      setCheckFailed(false);
    } catch {
      setCheckFailed(true);
    }
    setRows(buildRows(contacts, keys, defaultCountryCode(wedding.locale)));
    setErrors(new Map());
    setSummary([]);
    setStage('review');
    requestAnimationFrame(() => reviewHeading.current?.focus());
  };

  const fromPhone = async () => {
    try {
      await review(await pickContacts());
    } catch {
      // The picker refused (no permission, another picker open): the file path still works.
      setSourceProblem(t('contacts.pickerFailed'));
    }
  };

  const fromFile = async (file: File | undefined) => {
    if (file === undefined) return;
    if (file.size > VCARD_MAX_BYTES) {
      setSourceProblem(t('contacts.fileTooLarge'));
      return;
    }
    const parsed = parseVCards(await file.text());
    if (fileInput.current !== null) fileInput.current.value = '';
    if (parsed.status === 'NOT_VCARD') {
      setSourceProblem(t('contacts.notVcard'));
      return;
    }
    if (parsed.status === 'EMPTY') {
      setSourceProblem(t('contacts.emptyFile'));
      return;
    }
    await review(parsed.cards.map(fromVCard), parsed.truncated);
  };

  const update = (id: string, change: Partial<ContactRow>) => {
    setRows((current) => current.map((row) => (row.id === id ? { ...row, ...change } : row)));
    if ('firstName' in change || 'lastName' in change || 'checked' in change) {
      setErrors((current) => {
        if (!current.has(id)) return current;
        const next = new Map(current);
        next.delete(id);
        return next;
      });
    }
  };

  const show = (next: Map<string, Partial<Record<RowField, string>>>, other: SummaryItem[] = []) => {
    setErrors(next);
    const items: SummaryItem[] = [
      ...[...next].flatMap(([id, fields]) => {
        const row = rows.find((candidate) => candidate.id === id);
        if (row === undefined) return [];
        return (Object.keys(fields) as RowField[]).map((field) => ({
          fieldId: rowFieldId(row, field),
          label: t('contacts.rowField', { name: row.firstName.trim() === '' ? t('contacts.noName') : `${row.firstName} ${row.lastName}`.trim(), field: t(`guest.${field}`) }),
          message: fieldError(fields[field], GUEST_LIMITS[field]) ?? '',
        }));
      }),
      ...other,
    ];
    setSummary(items);
    if (items.length > 0) requestAnimationFrame(() => summaryRef.current?.focus());
  };

  const add = async () => {
    const found = new Map<string, Partial<Record<RowField, string>>>();
    for (const row of selected) {
      const code = rowError(row);
      if (code !== undefined) found.set(row.id, { firstName: code });
    }
    if (found.size > 0) {
      show(found);
      return;
    }
    show(new Map());
    rememberPreset(wedding.id, preset);
    const body: BulkCreateSoloGuestsRequest = { guests: toNewGuests(rows, preset) };
    const text = JSON.stringify(body);
    if (lastKey.current?.body !== text) lastKey.current = { body: text, key: crypto.randomUUID() };
    const key = lastKey.current.key;
    setPending(true);
    let lastError: unknown;
    let created: BulkCreateSoloGuestsResponse | undefined;
    for (let attempt = 1; attempt <= ADD_ATTEMPTS && created === undefined; attempt++) {
      try {
        created = await bulkCreateSoloGuests(wedding.id, body, { headers: { 'Idempotency-Key': key } });
      } catch (error) {
        lastError = error;
        if (!isRetryableCommitError(error)) break;
      }
    }
    setPending(false);
    if (created !== undefined) {
      lastKey.current = undefined;
      toast('success', t('contacts.added', { count: created.created.length }));
      void refresh.wedding(wedding.id);
      setRows([]);
      setStage('choose');
      void navigate(weddingPath(wedding.id, 'guests'), { replace: true });
      return;
    }
    // Only successes are stored under a key (API.md §A6): after a 4xx the next try needs a new one.
    if (isTerminalCommitProblem(lastError)) lastKey.current = undefined;
    if (lastError instanceof ApiProblemError && lastError.status === 400) {
      // `/guests/<i>/<field>`: i counts the checked rows.
      const byRow = new Map<string, Partial<Record<RowField, string>>>();
      const other: SummaryItem[] = [];
      for (const item of lastError.problem.errors ?? []) {
        const [, list, index, field] = item.pointer.split('/');
        const row = list === 'guests' && index !== undefined ? selected[Number(index)] : undefined;
        if (row !== undefined && (['firstName', 'lastName', 'email', 'phone'] as const).includes(field as RowField)) {
          byRow.set(row.id, { ...byRow.get(row.id), [field as RowField]: item.code });
        } else {
          other.push({ fieldId: undefined, label: undefined, message: fieldError(item.code) ?? '' });
        }
      }
      show(byRow, other);
    } else {
      onActionError(lastError);
    }
  };

  const query = filter.trim().toLocaleLowerCase();
  const shown = query === '' ? rows : rows.filter((row) => `${row.firstName} ${row.lastName} ${row.email} ${row.phone}`.toLocaleLowerCase().includes(query));
  const overCap = selected.length > CONTACTS_MAX_PER_ADD;

  return (
    <Page titleKey="contacts.title">
      <Breadcrumbs items={[{ label: t('guests.title'), to: weddingPath(wedding.id, 'guests') }, { label: t('contacts.title') }]} />
      <div className="flex max-w-narrow flex-col gap-6">
        <p className="text-fg-muted">{t('contacts.intro')}</p>

        <section aria-labelledby="contacts-source" className="flex flex-col gap-3">
          <h2 id="contacts-source" className="text-xl font-semibold">
            {stage === 'review' ? t('contacts.sourceAgain') : t('contacts.source')}
          </h2>
          {pickerSupported && (
            <div>
              <Button onPress={() => void fromPhone()} isDisabled={stage === 'checking'} className={stage === 'review' ? secondaryButton : primaryButton}>
                {t('contacts.fromPhone')}
              </Button>
            </div>
          )}
          <div className="flex flex-col gap-1">
            <label htmlFor="contacts-file" className="font-medium">
              {t('contacts.file')}
            </label>
            <input
              ref={fileInput}
              id="contacts-file"
              type="file"
              accept=".vcf,text/vcard,text/x-vcard"
              disabled={stage === 'checking'}
              aria-describedby={sourceProblem === undefined ? 'contacts-file-help' : 'contacts-file-help contacts-source-error'}
              className="min-h-control rounded-md border border-line-strong bg-canvas p-2 text-fg"
              onChange={(event) => void fromFile(event.target.files?.[0])}
            />
            <p id="contacts-file-help" className="text-sm text-fg-muted">
              {pickerSupported ? t('contacts.fileHelpWithPicker') : t('contacts.fileHelp')}
            </p>
          </div>
          <details className="text-sm">
            <summary className="cursor-default font-medium text-fg-accent">{t('contacts.howTo')}</summary>
            <ul className="mt-2 flex list-disc flex-col gap-1 ps-5 text-fg-muted">
              <li>{t('contacts.howToIphone')}</li>
              <li>{t('contacts.howToAndroid')}</li>
              <li>{t('contacts.howToComputer')}</li>
            </ul>
          </details>
          <p className="text-sm text-fg-muted">{t('contacts.privacy')}</p>
          {sourceProblem !== undefined && (
            <p id="contacts-source-error" role="alert" className="text-sm text-danger-fg">
              {sourceProblem}
            </p>
          )}
          {stage === 'checking' && <p role="status">{t('contacts.checking')}</p>}
        </section>

        {stage === 'review' && (
          <Form
            validationBehavior="aria"
            className="flex flex-col gap-6"
            onSubmit={(event) => {
              event.preventDefault();
              void add();
            }}
          >
            <ErrorSummary ref={summaryRef} items={summary} />
            <section aria-labelledby="contacts-review" className="flex flex-col gap-3">
              <h2 id="contacts-review" ref={reviewHeading} tabIndex={-1} className="text-xl font-semibold">
                {t('contacts.review', { count: rows.length })}
              </h2>
              <p className="text-sm text-fg-muted">{t('contacts.reviewHelp')}</p>
              {checkFailed && (
                <p role="status" className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-fg">
                  {t('contacts.checkFailed')}
                </p>
              )}
              {truncated && (
                <p role="status" className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-fg">
                  {t('contacts.truncated', { max: rows.length })}
                </p>
              )}
              <div className="flex flex-wrap items-center gap-2">
                <p role="status" className="me-auto text-sm font-medium">
                  {t('contacts.selectedCount', { selected: selected.length, total: rows.length })}
                </p>
                <Button
                  onPress={() => {
                    const ids = new Set(shown.map((row) => row.id));
                    setRows((current) => current.map((row) => (ids.has(row.id) ? { ...row, checked: true } : row)));
                  }}
                  className={rowButton}
                >
                  {t('contacts.selectAll')}
                </Button>
                <Button
                  onPress={() => {
                    const ids = new Set(shown.map((row) => row.id));
                    setRows((current) => current.map((row) => (ids.has(row.id) ? { ...row, checked: false } : row)));
                    setErrors(new Map());
                  }}
                  className={rowButton}
                >
                  {t('contacts.selectNone')}
                </Button>
              </div>
              {rows.length > FILTER_FROM && <TextInput id="contacts-filter" label={t('contacts.filter')} value={filter} onChange={setFilter} />}
              <ul className="flex flex-col gap-2">
                {shown.map((row) => (
                  <ContactItem
                    key={row.id}
                    row={row}
                    errors={errors.get(row.id) ?? {}}
                    onChange={(change) => {
                      update(row.id, change);
                    }}
                  />
                ))}
              </ul>
            </section>

            <GroupPresetSection
              form={FORM}
              preset={preset}
              onChange={(next) => {
                setPreset(next);
                rememberPreset(wedding.id, next);
              }}
              tags={tags.data ?? []}
              relationTypes={relationTypes.data ?? []}
              help={t('groupPreset.helpContacts')}
            />

            <div className="flex flex-col gap-3">
              <PresetSummary preset={preset} tags={tags.data ?? []} relationTypes={relationTypes.data ?? []} />
              {overCap && (
                <p role="alert" className="text-sm text-danger-fg">
                  {t('contacts.overCap', { max: CONTACTS_MAX_PER_ADD })}
                </p>
              )}
              <div>
                <Button type="submit" isPending={pending} isDisabled={selected.length === 0 || overCap} className={primaryButton}>
                  {pending ? t('contacts.adding') : t('contacts.add', { count: selected.length })}
                </Button>
              </div>
            </div>
          </Form>
        )}
      </div>
    </Page>
  );
}

/** One contact in the review: a checkbox, and while checked its names and the chosen phone and email. */
function ContactItem({ row, errors, onChange }: { row: ContactRow; errors: Partial<Record<RowField, string>>; onChange: (change: Partial<ContactRow>) => void }) {
  const { t } = useI18n();
  const fieldError = useFieldError();
  const name = `${row.firstName} ${row.lastName}`.trim();
  const none = { id: '', label: t('contacts.none') };
  return (
    <li className={`flex flex-col gap-3 rounded-md border p-3 ${row.checked ? 'border-line-strong bg-canvas' : 'border-line-subtle bg-surface'}`}>
      <div className="flex flex-wrap items-center gap-x-3">
        <CheckboxField
          label={<span className="font-medium" dir="auto">{name === '' ? t('contacts.noName') : name}</span>}
          checked={row.checked}
          onChange={(checked) => {
            onChange({ checked });
          }}
        />
        {row.duplicate?.kind === 'GUEST' && (
          <span className="rounded-sm bg-warning-subtle px-2 py-1 text-sm text-warning-fg">
            {t('contacts.duplicateGuest', { name: row.duplicate.name })}
          </span>
        )}
        {row.duplicate?.kind === 'LIST' && <span className="rounded-sm bg-warning-subtle px-2 py-1 text-sm text-warning-fg">{t('contacts.duplicateList')}</span>}
      </div>
      {row.checked && (
        <div className="grid gap-3 sm:grid-cols-2">
          <TextInput
            id={rowFieldId(row, 'firstName')}
            label={t('guest.firstName')}
            value={row.firstName}
            onChange={(firstName) => {
              onChange({ firstName });
            }}
            error={fieldError(errors.firstName, GUEST_LIMITS.firstName)}
            maxLength={100}
            required
          />
          <TextInput
            id={rowFieldId(row, 'lastName')}
            label={t('guest.lastName')}
            value={row.lastName}
            onChange={(lastName) => {
              onChange({ lastName });
            }}
            error={fieldError(errors.lastName, GUEST_LIMITS.lastName)}
            maxLength={100}
          />
          {row.phones.length > 1 ? (
            <SelectField
              id={rowFieldId(row, 'phone')}
              label={t('guest.phone')}
              value={row.phone}
              onChange={(phone) => {
                onChange({ phone });
              }}
              options={[...row.phones.map((phone) => ({ id: phone, label: phone })), none]}
              error={fieldError(errors.phone)}
            />
          ) : (
            <ContactValue id={rowFieldId(row, 'phone')} label={t('guest.phone')} value={row.phone} error={fieldError(errors.phone)} />
          )}
          {row.emails.length > 1 ? (
            <SelectField
              id={rowFieldId(row, 'email')}
              label={t('guest.email')}
              value={row.email}
              onChange={(email) => {
                onChange({ email });
              }}
              options={[...row.emails.map((email) => ({ id: email, label: email })), none]}
              error={fieldError(errors.email)}
            />
          ) : (
            <ContactValue id={rowFieldId(row, 'email')} label={t('guest.email')} value={row.email} error={fieldError(errors.email)} />
          )}
          {row.droppedPhones > 0 && <p className="text-sm text-fg-muted sm:col-span-2">{t('contacts.droppedPhones', { count: row.droppedPhones })}</p>}
        </div>
      )}
    </li>
  );
}

function ContactValue({ id, label, value, error }: { id: string; label: string; value: string; error: string | undefined }) {
  const { t } = useI18n();
  return (
    <div id={id} tabIndex={-1} className="flex flex-col gap-1">
      <span className="text-sm font-medium">{label}</span>
      {/* LTR for the number or address, aligned to the reading direction's start like the other values. */}
      <span dir={value === '' ? 'auto' : 'ltr'} className={`self-start ${value === '' ? 'text-fg-muted' : ''}`}>
        {value === '' ? t('contacts.none') : value}
      </span>
      {error !== undefined && <span className="text-sm text-danger-fg">{error}</span>}
    </div>
  );
}
