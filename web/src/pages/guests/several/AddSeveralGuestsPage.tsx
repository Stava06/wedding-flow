import { type ClipboardEvent, type KeyboardEvent, useEffect, useRef, useState } from 'react';
import { formCardClass } from '../../../components/surfaces';
import { Button, Form } from 'react-aria-components';
import { Navigate } from 'react-router';
import { weddingPath } from '../../../api/weddings';
import { rowButton, secondaryButton } from '../../../components/buttons';
import { ErrorSummary } from '../../../components/ErrorSummary';
import { TextInput } from '../../../components/fields';
import { useI18n } from '../../../i18n/I18nProvider';
import { Page } from '../../../shell/Page';
import { useUnsavedChanges } from '../../../shell/unsavedChanges';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { type BatchField, BATCH_FIELDS, type RowErrors, SOLO_BATCH_MAX } from '../batch/batch';
import { batchFieldId, DuplicateBadge, existingGuestKeys, SoloBatchFooter, useSoloBatch } from '../batch/SoloBatch';
import { defaultCountryCode } from '../contacts/contacts';
import { useFieldError } from '../GuestFields';
import { describeValues, GUEST_LIMITS, NAME_MAX } from '../guestForms';
import { Breadcrumbs } from '../HouseholdPage';
import { emptyRow, type EnteredRow, enteredDuplicates, fillFromPaste, isBlank, parsePastedPeople, rowErrors, rowIds, STARTING_ROWS, toBatchPeople } from './several';

const FORM = 'several';

/**
 * Add several guests (`/weddings/:wid/guests/add-several`, D-119 part c, UX.md §6.5d): a list of
 * people typed by hand ("friends from school"), each added as a guest on their own with their own
 * invitation (D-112), all with the "Add them to…" preset, in one `bulkCreateSoloGuests`. Enter moves
 * to the next row (adding one after the last); a list pasted into a first name fills a row a line.
 * EDITOR+ only.
 */
export function AddSeveralGuestsPage() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const fieldError = useFieldError();
  const summaryRef = useRef<HTMLHeadingElement>(null);
  const batch = useSoloBatch(FORM, summaryRef);
  const [nextId] = useState(rowIds);
  const [rows, setRows] = useState<EnteredRow[]>(() => Array.from({ length: STARTING_ROWS }, () => emptyRow(nextId())));
  const [existing, setExisting] = useState<Map<string, string>>(new Map());
  const [checkFailed, setCheckFailed] = useState(false);
  const countryCode = defaultCountryCode(wedding.locale);

  useEffect(() => {
    let live = true;
    existingGuestKeys(wedding.id).then(
      (keys) => {
        if (live) setExisting(keys);
      },
      () => {
        if (live) setCheckFailed(true);
      },
    );
    return () => {
      live = false;
    };
  }, [wedding.id]);

  const filled = rows.filter((row) => !isBlank(row));
  const duplicates = enteredDuplicates(rows, existing, countryCode);
  useUnsavedChanges(() =>
    filled.length > 0 ? filled.map((row) => describeValues(BATCH_FIELDS, row, (field) => t(`guest.${field}`))).join('\n\n') : undefined,
  );

  if (!permissions.canEdit) return <Navigate to={weddingPath(wedding.id, 'guests')} replace />;

  const focusFirstName = (id: string) => {
    requestAnimationFrame(() => document.getElementById(batchFieldId(FORM, id, 'firstName'))?.focus());
  };

  const update = (id: string, field: BatchField, value: string) => {
    setRows((current) => current.map((row) => (row.id === id ? { ...row, [field]: value } : row)));
    batch.clearRow(id);
  };

  const addRow = () => {
    const row = emptyRow(nextId());
    setRows((current) => [...current, row]);
    focusFirstName(row.id);
  };

  const removeRow = (index: number) => {
    const id = rows[index]?.id;
    if (id === undefined) return;
    const rest = rows.filter((row) => row.id !== id);
    const kept = rest.length === 0 ? [emptyRow(nextId())] : rest;
    setRows(kept);
    batch.clearRow(id);
    const focus = kept[Math.min(index, kept.length - 1)];
    if (focus !== undefined) focusFirstName(focus.id);
  };

  /** Enter goes to the next row's first name; after the last row it adds a row. */
  const onKeyDown = (index: number) => (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.key !== 'Enter' || event.nativeEvent.isComposing) return;
    event.preventDefault();
    const following = rows[index + 1];
    if (following === undefined) addRow();
    else focusFirstName(following.id);
  };

  /** A list of names pasted into a first name fills that row and the next ones. */
  const onPaste = (index: number) => (event: ClipboardEvent<HTMLInputElement>) => {
    const people = parsePastedPeople(event.clipboardData.getData('text/plain'));
    if (people === undefined) return;
    event.preventDefault();
    setRows((current) => fillFromPaste(current, index, people, nextId));
  };

  const add = async () => {
    const found: RowErrors = new Map();
    for (const row of rows) {
      const errors = rowErrors(row, countryCode);
      if (Object.keys(errors).length > 0) found.set(row.id, errors);
    }
    if (found.size > 0) {
      batch.show(found, rows);
      return;
    }
    await batch.send(toBatchPeople(rows, countryCode), rows);
  };

  return (
    <Page titleKey="several.title" description={t('several.intro')} back={<Breadcrumbs items={[{ label: t('guests.title'), to: weddingPath(wedding.id, 'guests') }, { label: t('several.title') }]} />}>
      <Form
        validationBehavior="aria"
        className={formCardClass}
        onSubmit={(event) => {
          event.preventDefault();
          void add();
        }}
      >
        <ErrorSummary ref={summaryRef} items={batch.summary} />
        <section aria-labelledby="several-people" className="flex flex-col gap-3">
          <h2 id="several-people" className="text-lg font-semibold">
            {t('several.people')}
          </h2>
          <p className="text-sm text-fg-muted">{t('several.help')}</p>
          {checkFailed && (
            <p role="status" className="rounded-md bg-warning-subtle px-3 py-2 text-sm text-warning-fg">
              {t('soloBatch.checkFailed')}
            </p>
          )}
          <ol className="flex flex-col gap-2">
            {rows.map((row, index) => {
              const errors = batch.errors.get(row.id) ?? {};
              const position = index + 1;
              return (
                <li key={row.id} className="flex flex-col gap-3 rounded-md border border-line-strong bg-canvas p-3">
                  <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
                    <h3 id={`${FORM}-${row.id}-heading`} className="font-medium">
                      {t('several.row', { position })}
                    </h3>
                    <DuplicateBadge duplicate={duplicates.get(row.id)} />
                    <Button
                      onPress={() => {
                        removeRow(index);
                      }}
                      aria-label={t('several.removeRow', { position })}
                      className={`${rowButton} ms-auto`}
                    >
                      {t('several.remove')}
                    </Button>
                  </div>
                  <div className="grid gap-3 sm:grid-cols-2">
                    <TextInput
                      id={batchFieldId(FORM, row.id, 'firstName')}
                      label={t('guest.firstName')}
                      value={row.firstName}
                      onChange={(value) => {
                        update(row.id, 'firstName', value);
                      }}
                      onKeyDown={onKeyDown(index)}
                      onPaste={onPaste(index)}
                      error={fieldError(errors.firstName, GUEST_LIMITS.firstName)}
                      maxLength={NAME_MAX}
                      help={index === 0 ? t('several.pasteHelp') : undefined}
                    />
                    <TextInput
                      id={batchFieldId(FORM, row.id, 'lastName')}
                      label={t('guest.lastName')}
                      value={row.lastName}
                      onChange={(value) => {
                        update(row.id, 'lastName', value);
                      }}
                      onKeyDown={onKeyDown(index)}
                      error={fieldError(errors.lastName, GUEST_LIMITS.lastName)}
                      maxLength={NAME_MAX}
                    />
                    <TextInput
                      id={batchFieldId(FORM, row.id, 'email')}
                      label={t('guest.email')}
                      type="email"
                      dir="ltr"
                      inputMode="email"
                      value={row.email}
                      onChange={(value) => {
                        update(row.id, 'email', value);
                      }}
                      onKeyDown={onKeyDown(index)}
                      error={fieldError(errors.email, GUEST_LIMITS.email)}
                    />
                    <TextInput
                      id={batchFieldId(FORM, row.id, 'phone')}
                      label={t('guest.phone')}
                      dir="ltr"
                      inputMode="tel"
                      value={row.phone}
                      onChange={(value) => {
                        update(row.id, 'phone', value);
                      }}
                      onKeyDown={onKeyDown(index)}
                      error={fieldError(errors.phone, GUEST_LIMITS.phone)}
                    />
                  </div>
                </li>
              );
            })}
          </ol>
          <div>
            <Button onPress={addRow} className={secondaryButton}>
              {t('several.addRow')}
            </Button>
          </div>
          <p role="status" className="text-sm font-medium">
            {t('several.count', { count: filled.length })}
          </p>
        </section>

        <SoloBatchFooter
          form={FORM}
          batch={batch}
          count={filled.length}
          help={t('groupPreset.helpSeveral')}
          overCapMessage={t('several.overCap', { max: SOLO_BATCH_MAX })}
        />
      </Form>
    </Page>
  );
}
