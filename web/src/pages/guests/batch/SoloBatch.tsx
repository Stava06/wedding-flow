// The shared half of "Add from contacts" and "Add several guests" (D-119): the duplicate check's
// guest keys, the "Add them to…" preset, the error summary, and one all-or-nothing
// `bulkCreateSoloGuests` under an Idempotency-Key (retried with the same key on a network error or
// a 503; a new key after a 4xx, API.md §A6).
import { type RefObject, useRef, useState } from 'react';
import { Button } from 'react-aria-components';
import { useNavigate } from 'react-router';
import { bulkCreateSoloGuests, listGuests, useListRelationTypes, useListTags } from '../../../api/generated/endpoints/guest/guest';
import type { BulkCreateSoloGuestsRequest, BulkCreateSoloGuestsResponse } from '../../../api/generated/model';
import { soloName } from '../../../api/guests';
import { ApiProblemError } from '../../../api/http/problem';
import { isRetryableCommitError, isTerminalCommitProblem } from '../../../api/imports';
import { useRefresh, weddingPath } from '../../../api/weddings';
import { primaryButton } from '../../../components/buttons';
import type { SummaryItem } from '../../../components/ErrorSummary';
import { useI18n } from '../../../i18n/I18nProvider';
import { useToast } from '../../../shell/Toasts';
import { useActionError } from '../../../shell/useActionError';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { fieldDomId, useFieldError } from '../GuestFields';
import { GroupPresetSection, PresetSummary } from '../GroupPresetSection';
import { type GroupPreset, recallPreset, rememberPreset, samePreset, validPreset } from '../groupPreset';
import { GUEST_LIMITS } from '../guestForms';
import { type BatchField, type BatchPerson, type Duplicate, guestKeys, pointerTarget, type RowErrors, SOLO_BATCH_MAX, toSoloGuests } from './batch';

const ADD_ATTEMPTS = 3;
/**
 * Pages of the guest list read for the duplicate check (100 each, so up to 5,000 guests), one after
 * another before the review list can mark duplicates. Bounded by A-03 (1,000 guests per wedding,
 * so about 10 requests): raising this, or the A-03 scale, calls for a keys-only endpoint instead.
 */
const KEY_PAGES_MAX = 50;

export const batchFieldId = (form: string, rowId: string, field: BatchField) => fieldDomId(form, `${rowId}-${field}`);

/** Every guest's email and phone, for the duplicate check (read in pages; held in memory only). */
export async function existingGuestKeys(weddingId: string): Promise<Map<string, string>> {
  const guests: { email: string | null; phone: string | null; name: string }[] = [];
  for (let page = 0; page < KEY_PAGES_MAX; page++) {
    const result = await listGuests(weddingId, { page, size: 100 });
    guests.push(...result.items.filter((guest) => !guest.anonymized).map((guest) => ({ email: guest.email, phone: guest.phone, name: soloName(guest) })));
    if ((page + 1) * result.size >= result.totalItems || result.items.length === 0) break;
  }
  return guestKeys(guests);
}

/** The labels a row's errors are listed under in the summary ("Dana Levi: First name"). */
export interface RowLabel {
  id: string;
  firstName: string;
  lastName: string;
}

/**
 * State and actions of a many-solo-guests flow: the preset (remembered for the session), the row
 * errors and their summary (focused through `summaryRef`), and `send`, which adds everyone and
 * goes to the guest list.
 */
export function useSoloBatch(form: string, summaryRef: RefObject<HTMLHeadingElement | null>) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const navigate = useNavigate();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const fieldError = useFieldError();
  const tags = useListTags(wedding.id);
  const relationTypes = useListRelationTypes(wedding.id);
  const [preset, setPreset] = useState<GroupPreset>(() => recallPreset(wedding.id));
  const [errors, setErrors] = useState<RowErrors>(new Map());
  const [summary, setSummary] = useState<SummaryItem[]>([]);
  const [pending, setPending] = useState(false);
  /** One key per body: a retry of the same "Add" replays; a changed list gets a new key. */
  const lastKey = useRef<{ body: string; key: string } | undefined>(undefined);

  const valid = validPreset(preset, tags.data, relationTypes.data);
  if (!samePreset(valid, preset)) setPreset(valid);

  const changePreset = (next: GroupPreset) => {
    setPreset(next);
    rememberPreset(wedding.id, next);
  };

  const show = (next: RowErrors, rows: readonly RowLabel[], other: SummaryItem[] = []) => {
    setErrors(next);
    const items: SummaryItem[] = [
      ...[...next].flatMap(([id, fields]) => {
        const row = rows.find((candidate) => candidate.id === id);
        if (row === undefined) return [];
        const name = `${row.firstName} ${row.lastName}`.trim();
        return (Object.keys(fields) as BatchField[]).map((field) => ({
          fieldId: batchFieldId(form, row.id, field),
          label: t('soloBatch.rowField', { name: name === '' ? t('soloBatch.noName') : name, field: t(`guest.${field}`) }),
          message: fieldError(fields[field], GUEST_LIMITS[field]) ?? '',
        }));
      }),
      ...other,
    ];
    setSummary(items);
    if (items.length > 0) requestAnimationFrame(() => summaryRef.current?.focus());
  };

  /** Drops a row's errors once it's edited (the summary stays until the next try). */
  const clearRow = (id: string) => {
    setErrors((current) => {
      if (!current.has(id)) return current;
      const next = new Map(current);
      next.delete(id);
      return next;
    });
  };

  /** Adds everyone; on success goes to the guest list. A 400 is shown on the rows it names. */
  const send = async (people: readonly BatchPerson[], rows: readonly RowLabel[]) => {
    show(new Map(), rows);
    rememberPreset(wedding.id, preset);
    const body: BulkCreateSoloGuestsRequest = { guests: toSoloGuests(people, preset) };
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
      toast('success', t('soloBatch.added', { count: created.created.length }));
      void refresh.wedding(wedding.id);
      void navigate(weddingPath(wedding.id, 'guests'), { replace: true });
      return;
    }
    // Only successes are stored under a key (API.md §A6): after a 4xx the next try needs a new one.
    if (isTerminalCommitProblem(lastError)) lastKey.current = undefined;
    if (lastError instanceof ApiProblemError && lastError.status === 400) {
      const byRow: RowErrors = new Map();
      const other: SummaryItem[] = [];
      for (const item of lastError.problem.errors ?? []) {
        const target = pointerTarget(item.pointer, people);
        if (target !== undefined) byRow.set(target.id, { ...byRow.get(target.id), [target.field]: item.code });
        else other.push({ fieldId: undefined, label: undefined, message: fieldError(item.code) ?? '' });
      }
      show(byRow, rows, other);
    } else {
      onActionError(lastError);
    }
  };

  return {
    preset,
    changePreset,
    tags: tags.data ?? [],
    relationTypes: relationTypes.data ?? [],
    errors,
    summary,
    pending,
    show,
    clearRow,
    send,
  };
}

export type SoloBatch = ReturnType<typeof useSoloBatch>;

/**
 * The end of the flow: "Add them to…", the active preset, the over-the-cap alert and
 * "Add N guests" (the form's submit button).
 */
export function SoloBatchFooter({ form, batch, count, help, overCapMessage }: { form: string; batch: SoloBatch; count: number; help: string; overCapMessage: string }) {
  const { t } = useI18n();
  const overCap = count > SOLO_BATCH_MAX;
  return (
    <>
      <GroupPresetSection form={form} preset={batch.preset} onChange={batch.changePreset} tags={batch.tags} relationTypes={batch.relationTypes} help={help} />
      <div className="flex flex-col gap-3">
        <PresetSummary preset={batch.preset} tags={batch.tags} relationTypes={batch.relationTypes} />
        {overCap && (
          <p role="alert" className="text-sm text-danger-fg">
            {overCapMessage}
          </p>
        )}
        <div>
          <Button type="submit" isPending={batch.pending} isDisabled={count === 0 || overCap} className={primaryButton}>
            {batch.pending ? t('soloBatch.adding') : t('soloBatch.add', { count })}
          </Button>
        </div>
      </div>
    </>
  );
}

/** "Already on your list: Dana Levi" or "Already earlier in this list". */
export function DuplicateBadge({ duplicate }: { duplicate: Duplicate | undefined }) {
  const { t } = useI18n();
  if (duplicate === undefined) return null;
  return (
    <span className="rounded-sm bg-warning-subtle px-2 py-1 text-sm text-warning-fg">
      {duplicate.kind === 'GUEST' ? t('soloBatch.duplicateGuest', { name: duplicate.name }) : t('soloBatch.duplicateList')}
    </span>
  );
}
