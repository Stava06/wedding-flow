// The household's answers (UX.md §6.15, ACCESSIBILITY_AND_I18N §2.8): one fieldset per member, the
// plus-ones within the allowance, client validation first, then `submitPublicRsvp` with the page's
// `rsvpVersion`. Errors: §10.4 (`stale-rsvp`), `rsvp-closed`, 404 → the invalid-link page, 429, 400.
import { useEffect, useRef, useState, type ReactNode } from 'react';
import type { RsvpMealOption, RsvpMember, RsvpPage } from '../api/generated/model';
import { ApiNetworkError, ApiProblemError } from '../api/http/problem';
import { getRsvp, submitRsvp } from './api';
import { useRsvpI18n, type RsvpKey } from './i18n';
import { DEFAULT_RETRY_SECONDS, RateLimited, useDeadline } from './parts';
import {
  AGE_GROUPS,
  applyChoice,
  draftFromPage,
  mealChoices,
  mergeStale,
  NAME_MAX,
  newPlusOne,
  NOTES_MAX,
  plusOneLimits,
  roomLeft,
  serverFieldErrors,
  toSubmission,
  validate,
  type AgeGroup,
  type AnswerDraft,
  type FieldErrors,
  type PlusOneDraft,
  type RsvpDraft,
} from './draft';
import { answerCard, answerLegend, choiceTile, linkButton, primaryAction, secondaryAction, textInput } from './styles';
import { CheckIcon } from '../shell/icons';

/** Meal options as radios up to this many, else a select (UX.md §6.15). */
const MEAL_RADIO_MAX = 5;

type FormError = { key: RsvpKey } | { rateLimited: number };

/** A field's element id from its JSON Pointer (`/answers/0/attending` → `rsvp-answers-0-attending`). */
function fieldId(pointer: string): string {
  return `rsvp${pointer.replaceAll('/', '-')}`;
}

function fullName(member: Pick<RsvpMember, 'firstName' | 'lastName'>): string {
  return [member.firstName, member.lastName ?? ''].join(' ').trim();
}

function isTransient(error: unknown): boolean {
  return error instanceof ApiNetworkError || (error instanceof ApiProblemError && error.status >= 500);
}

/** One automatic retry for a network error or 5xx (UX.md §10.4); `rsvpVersion` makes a replay harmless. */
async function submitWithRetry(token: string, ...args: Parameters<typeof toSubmission>) {
  const body = toSubmission(...args);
  try {
    return await submitRsvp(token, body);
  } catch (error) {
    if (!isTransient(error)) throw error;
    await new Promise((resolve) => setTimeout(resolve, 1000));
    return submitRsvp(token, body);
  }
}

const ERROR_KEYS: Record<string, RsvpKey> = {
  TOO_LONG: 'rsvp.error.TOO_LONG',
  TOO_MANY_PLUS_ONES: 'rsvp.error.TOO_MANY_PLUS_ONES',
  MEAL_NOT_ACTIVE: 'rsvp.error.MEAL_NOT_ACTIVE',
  INVALID_CHARACTERS: 'rsvp.error.INVALID_CHARACTERS',
};

/** The message of a field error, by `code` and field (never by `title`/`detail`, PROBLEM_TYPES §1). */
function errorKey(pointer: string, code: string): RsvpKey {
  if (code === 'REQUIRED') return pointer.endsWith('/firstName') ? 'rsvp.error.firstNameRequired' : 'rsvp.error.attendingRequired';
  if (code === 'TOO_LONG') return pointer.endsWith('/dietaryNotes') ? 'rsvp.error.notesTooLong' : 'rsvp.error.TOO_LONG';
  return ERROR_KEYS[code] ?? 'rsvp.error.invalid';
}

export function RsvpForm({
  page,
  token,
  onPage,
  onInvalid,
}: {
  page: RsvpPage;
  token: string;
  onPage: (page: RsvpPage) => void;
  onInvalid: () => void;
}) {
  const { t } = useRsvpI18n();
  const [draft, setDraft] = useState<RsvpDraft>(() => draftFromPage(page));
  const [errors, setErrors] = useState<FieldErrors>({});
  const [formError, setFormError] = useState<FormError>();
  const [stale, setStale] = useState<{ unsaved: Record<string, AnswerDraft>; gone: string[] }>();
  const [saving, setSaving] = useState(false);
  /** After a save: the confirmation replaces the form (`emailSent` = `confirmationEmailSent`). */
  const [saved, setSaved] = useState<{ emailSent: boolean | null }>();
  const [focusKey, setFocusKey] = useState<string>();
  const summary = useRef<HTMLDivElement>(null);
  const banner = useRef<HTMLDivElement>(null);
  const addButton = useRef<HTMLButtonElement>(null);
  // Focus moves to the error summary or the stale banner once it has rendered (a new object per request).
  const [focusRequest, setFocusRequest] = useState<{ target: 'summary' | 'banner' }>();
  const setFocusTarget = (target: 'summary' | 'banner') => {
    setFocusRequest({ target });
  };

  useEffect(() => {
    if (focusRequest?.target === 'summary') summary.current?.focus();
    if (focusRequest?.target === 'banner') banner.current?.focus();
  }, [focusRequest]);

  if (page.closed) return <ClosedSummary page={page} />;
  if (saved !== undefined) {
    return (
      <Confirmation
        page={page}
        emailSent={saved.emailSent}
        onChange={() => {
          setDraft(draftFromPage(page));
          setSaved(undefined);
        }}
      />
    );
  }

  const memberByGuestId = new Map(page.members.map((member) => [member.guestId, member]));
  // D-106: one allowance on a personal link; on the household link the pool plus each member's own.
  const limits = plusOneLimits(page);
  const room = roomLeft(limits, draft.plusOnes);
  /** The members a new guest can be "brought by", and whether the pool still has room. */
  const bringerChoices = limits.own.size === 0 ? [] : room.map(({ bringer }) => bringer);
  const firstNameOf = (guestId: string | null) => (guestId === null ? undefined : memberByGuestId.get(guestId)?.firstName);
  const update = (next: RsvpDraft) => {
    setDraft(next);
  };

  const submit = async () => {
    const found = validate(draft, limits);
    setFormError(undefined);
    if (Object.keys(found).length > 0) {
      setErrors(found);
      setFocusTarget('summary');
      return;
    }
    setErrors({});
    setSaving(true);
    try {
      const result = await submitWithRetry(token, draft, page.rsvpVersion);
      setStale(undefined);
      onPage(result);
      setSaved({ emailSent: result.confirmationEmailSent });
    } catch (error) {
      await onFailure(error);
    } finally {
      setSaving(false);
    }
  };

  const onFailure = async (error: unknown) => {
    if (!(error instanceof ApiProblemError)) {
      setFormError({ key: 'rsvp.error.network' });
      return;
    }
    if (error.status === 404) {
      onInvalid();
      return;
    }
    if (error.status === 429) {
      setFormError({ rateLimited: error.retryAfterSeconds ?? DEFAULT_RETRY_SECONDS });
      return;
    }
    if (error.code === 'STALE_RSVP' || error.code === 'RSVP_CLOSED') {
      let latest: RsvpPage;
      try {
        latest = await getRsvp(token);
      } catch (reload) {
        if (reload instanceof ApiProblemError && reload.status === 404) onInvalid();
        else if (error.code === 'RSVP_CLOSED') onPage({ ...page, closed: true });
        else setFormError({ key: draft.members.length === 1 ? 'rsvp.error.reloadFailedSolo' : 'rsvp.error.reloadFailed' });
        return;
      }
      if (error.code === 'RSVP_CLOSED' || latest.closed) {
        onPage({ ...latest, closed: true });
        return;
      }
      const merge = mergeStale(page, draft, latest);
      onPage(latest);
      if (merge.identical) {
        // The saved answers already are the guest's (a replayed save): nothing to check again.
        setSaved({ emailSent: null });
        return;
      }
      setDraft(merge.draft);
      setStale({ unsaved: merge.unsaved, gone: merge.gone });
      setFocusTarget('banner');
      return;
    }
    if (error.code === 'VALIDATION_FAILED') {
      const fromServer = serverFieldErrors(error.problem.errors);
      setErrors(Object.keys(fromServer).length > 0 ? fromServer : { '': 'INVALID' });
      setFocusTarget('summary');
      return;
    }
    setFormError({ key: error.status >= 500 ? 'rsvp.error.server' : 'rsvp.error.saveFailed' });
  };

  const atLimit = room.every(({ room: left }) => left === 0);
  // D-112: an invitation for one person (their plus-ones aside) speaks to them: "Will you attend?".
  const solo = draft.members.length === 1;
  const errorEntries = Object.entries(errors);
  const nameAt = (pointer: string): string | undefined => {
    const match = /^\/(answers|plusOnes)\/(\d+)/.exec(pointer);
    if (match === null) return undefined;
    const index = Number(match[2]);
    if (match[1] === 'answers') {
      const member = draft.members[index];
      return member === undefined ? undefined : fullName(memberByGuestId.get(member.guestId) ?? { firstName: '', lastName: null });
    }
    const plusOne = draft.plusOnes[index];
    return plusOne === undefined ? undefined : fullName(plusOne) || t('rsvp.plusOne.unnamed', { number: index + 1 });
  };

  return (
    <form
      noValidate
      aria-labelledby="rsvp-form-title"
      className="flex flex-col gap-6"
      onSubmit={(event) => {
        event.preventDefault();
        if (!saving && !(formError !== undefined && 'rateLimited' in formError)) void submit();
      }}
    >
      <h2 id="rsvp-form-title" className="font-display text-2xl font-medium tracking-tight text-balance">
        {t('rsvp.form.for', { household: page.householdName })}
      </h2>

      {stale !== undefined && (
        <div ref={banner} tabIndex={-1} role="alert" className="flex flex-col gap-2 rounded-lg border border-warning-fg bg-warning-subtle p-4 text-warning-fg">
          <p>{solo ? t('rsvp.stale.bannerSolo') : t('rsvp.stale.banner')}</p>
          {stale.gone.length > 0 && (
            <ul className="ms-5 list-disc">
              {stale.gone.map((name, index) => (
                <li key={`${name}-${String(index)}`}>{t('rsvp.stale.gone', { name })}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      {errorEntries.length > 0 && (
        <div ref={summary} tabIndex={-1} role="alert" aria-labelledby="rsvp-error-summary" className="flex flex-col gap-2 rounded-lg border border-danger-fg bg-danger-subtle p-4">
          <h3 id="rsvp-error-summary" className="font-semibold text-danger-fg">
            {t('rsvp.error.summary')}
          </h3>
          <ul className="ms-5 list-disc">
            {errorEntries.map(([pointer, code]) => {
              const name = nameAt(pointer);
              const message = t(errorKey(pointer, code), { max: pointer.endsWith('/dietaryNotes') ? NOTES_MAX : NAME_MAX, count: limits.total });
              return (
                <li key={pointer}>
                  <a href={`#${fieldId(pointer.endsWith('/attending') ? `${pointer}-yes` : pointer)}`} className="text-fg-accent underline">
                    {name === undefined ? message : t('rsvp.error.forName', { name, message })}
                  </a>
                </li>
              );
            })}
          </ul>
        </div>
      )}

      {draft.members.map((member, index) => {
        const source = memberByGuestId.get(member.guestId);
        const name = source === undefined ? '' : fullName(source);
        return (
          <fieldset key={member.guestId} className={answerCard}>
            <legend className={answerLegend}>
              <bdi>{name}</bdi>
            </legend>
            <AnswerFields
              pointer={`/answers/${String(index)}`}
              name={name}
              solo={solo}
              answer={member}
              meals={mealChoices(page, member.guestId)}
              errors={errors}
              unsaved={stale?.unsaved[member.guestId]}
              onChange={(answer) => {
                update({ ...draft, members: draft.members.map((other, i) => (i === index ? { ...other, ...answer } : other)) });
              }}
              onUseChoice={(choice) => {
                update(applyChoice(draft, member.guestId, choice));
                setStale((current) => current && { ...current, unsaved: withoutKey(current.unsaved, member.guestId) });
              }}
            />
          </fieldset>
        );
      })}

      {(limits.total > 0 || draft.plusOnes.length > 0) && (
        <section aria-labelledby="rsvp-guests" className="flex flex-col gap-4">
          <h3 id="rsvp-guests" className="font-display text-xl font-medium tracking-tight">
            {t('rsvp.plusOne.title')}
          </h3>
          <p>{t('rsvp.plusOne.allowance', { count: limits.total })}</p>
          {limits.own.size > 0 && (
            <ul className="ms-5 list-disc text-md text-fg-muted">
              {[...limits.own].map(([guestId, allowance]) => (
                <li key={guestId}>{t('rsvp.plusOne.ownAllowance', { name: firstNameOf(guestId) ?? '', count: allowance })}</li>
              ))}
              {limits.pool > 0 && <li>{t('rsvp.plusOne.poolAllowance', { count: limits.pool })}</li>}
            </ul>
          )}
          {errors['/plusOnes'] !== undefined && (
            <p id={fieldId('/plusOnes')} className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
              {t('rsvp.error.TOO_MANY_PLUS_ONES', { count: limits.total })}
            </p>
          )}
          {draft.plusOnes.map((plusOne, index) => (
            <PlusOneCard
              key={plusOne.key}
              index={index}
              plusOne={plusOne}
              meals={mealChoices(page, plusOne.existingId)}
              errors={errors}
              autoFocus={focusKey === plusOne.key}
              bringerName={page.scope === 'PERSONAL' ? undefined : firstNameOf(plusOne.broughtByGuestId)}
              bringerChoices={plusOne.existingId === undefined ? bringerChoices : []}
              bringerLabel={(guestId) => firstNameOf(guestId) ?? t('rsvp.plusOne.bringerPool')}
              bringerAvailable={(guestId) =>
                guestId === plusOne.broughtByGuestId || (room.find(({ bringer }) => bringer === guestId)?.room ?? 0) > 0
              }
              unsaved={plusOne.existingId === undefined ? undefined : stale?.unsaved[plusOne.existingId]}
              onChange={(next) => {
                update({ ...draft, plusOnes: draft.plusOnes.map((other, i) => (i === index ? next : other)) });
              }}
              onUseChoice={(choice) => {
                if (plusOne.existingId === undefined) return;
                const id = plusOne.existingId;
                update(applyChoice(draft, id, choice));
                setStale((current) => current && { ...current, unsaved: withoutKey(current.unsaved, id) });
              }}
              onRemove={() => {
                update({ ...draft, plusOnes: draft.plusOnes.filter((_, i) => i !== index) });
                addButton.current?.focus();
              }}
            />
          ))}
          <div className="flex flex-col items-start gap-1">
            <button
              ref={addButton}
              type="button"
              className={secondaryAction}
              aria-disabled={atLimit}
              aria-describedby={atLimit ? 'rsvp-plus-one-limit' : undefined}
              onClick={() => {
                if (atLimit) return;
                const added = newPlusOne(limits.own.size === 0 ? null : (room.find(({ room: left }) => left > 0)?.bringer ?? null));
                setFocusKey(added.key);
                update({ ...draft, plusOnes: [...draft.plusOnes, added] });
              }}
            >
              {t('rsvp.plusOne.add')}
            </button>
            {atLimit && limits.total > 0 && (
              <p id="rsvp-plus-one-limit" className="text-md text-fg-muted">
                {t('rsvp.plusOne.limit', { count: limits.total })}
              </p>
            )}
          </div>
        </section>
      )}

      {formError !== undefined &&
        ('rateLimited' in formError ? (
          <RateLimited
            inline
            seconds={formError.rateLimited}
            onRetry={() => {
              setFormError(undefined);
              void submit();
            }}
          />
        ) : (
          <p role="alert" className="text-danger-fg">
            {t(formError.key)}
          </p>
        ))}

      {/* Sticky on mobile; `scroll-padding` (main.tsx) keeps it from covering the focused field (2.4.11). */}
      <div className="sticky bottom-0 -mx-4 border-t border-line bg-app px-4 pb-[max(0.75rem,env(safe-area-inset-bottom))] pt-3">
        <button
          type="submit"
          className={`${primaryAction} w-full text-lg`}
          aria-disabled={saving || (formError !== undefined && 'rateLimited' in formError)}
        >
          {saving ? t('rsvp.saving') : t('rsvp.submit')}
        </button>
      </div>
    </form>
  );
}

function withoutKey<T>(record: Record<string, T>, key: string): Record<string, T> {
  return Object.fromEntries(Object.entries(record).filter(([other]) => other !== key));
}

/** "Yes, Fish" / "No": one answer in words. */
function useAnswerText(meals: RsvpMealOption[]) {
  const { t } = useRsvpI18n();
  return (answer: { attending: boolean | null; mealOptionId: string | null }): string => {
    if (answer.attending === null) return t('rsvp.answer.none');
    if (!answer.attending) return t('rsvp.answer.no');
    const meal = meals.find((option) => option.id === answer.mealOptionId)?.name;
    return meal === undefined ? t('rsvp.answer.yes') : t('rsvp.answer.yesMeal', { meal });
  };
}

function FieldError({ id, pointer, code }: { id: string; pointer: string; code: string | undefined }) {
  const { t } = useRsvpI18n();
  if (code === undefined) return null;
  return (
    <p id={id} className="text-md text-danger-fg">
      {t(errorKey(pointer, code), { max: pointer.endsWith('/dietaryNotes') ? NOTES_MAX : NAME_MAX })}
    </p>
  );
}

/** Attending (Yes / No), then meal and dietary notes when attending. */
function AnswerFields({
  pointer,
  name,
  solo = false,
  answer,
  meals,
  errors,
  unsaved,
  onChange,
  onUseChoice,
}: {
  pointer: string;
  name: string;
  /** The invitation's one person (D-112): asked as "you". Plus-ones are always asked by name. */
  solo?: boolean;
  answer: AnswerDraft;
  meals: RsvpMealOption[];
  errors: FieldErrors;
  unsaved: AnswerDraft | undefined;
  onChange: (answer: Partial<AnswerDraft>) => void;
  onUseChoice: (choice: AnswerDraft) => void;
}) {
  const { t } = useRsvpI18n();
  const answerText = useAnswerText(meals);
  const attendingError = errors[`${pointer}/attending`];
  const mealError = errors[`${pointer}/mealOptionId`];
  const notesError = errors[`${pointer}/dietaryNotes`];
  const base = fieldId(pointer);
  const radio = (value: boolean, label: string) => (
    <label className={choiceTile}>
      <input
        id={`${base}-attending-${value ? 'yes' : 'no'}`}
        type="radio"
        name={`${base}-attending`}
        className="size-5 accent-accent"
        checked={answer.attending === value}
        aria-invalid={attendingError !== undefined || undefined}
        aria-describedby={attendingError === undefined ? undefined : `${base}-attending-error`}
        onChange={() => {
          onChange({ attending: value });
        }}
      />
      {label}
    </label>
  );
  return (
    <>
      <fieldset className="flex flex-col gap-2">
        <legend className="mb-2 font-medium">{solo ? t('rsvp.attending.questionSolo') : t('rsvp.attending.question', { name })}</legend>
        <div className="flex gap-3">
          {radio(true, t('rsvp.attending.yes'))}
          {radio(false, t('rsvp.attending.no'))}
        </div>
        <FieldError id={`${base}-attending-error`} pointer={`${pointer}/attending`} code={attendingError} />
      </fieldset>

      {unsaved !== undefined && (
        <div className="flex flex-wrap items-center gap-3 rounded-md bg-surface p-3">
          <p>{t('rsvp.stale.unsaved', { answer: answerText({ attending: unsaved.attending, mealOptionId: unsaved.mealOptionId || null }) })}</p>
          <button
            type="button"
            className={secondaryAction}
            onClick={() => {
              onUseChoice(unsaved);
            }}
          >
            {t('rsvp.stale.useMine')}
          </button>
        </div>
      )}

      {answer.attending === true && meals.length > 0 && (
        <MealField
          base={base}
          label={solo ? t('rsvp.meal.labelSolo') : t('rsvp.meal.label', { name })}
          meals={meals}
          value={answer.mealOptionId}
          error={mealError === undefined ? undefined : <FieldError id={`${base}-mealOptionId-error`} pointer={`${pointer}/mealOptionId`} code={mealError} />}
          onChange={(mealOptionId) => {
            onChange({ mealOptionId });
          }}
        />
      )}

      {answer.attending === true && (
        <div className="flex flex-col gap-1">
          <label htmlFor={`${base}-dietaryNotes`} className="font-medium">
            {t('rsvp.notes.label')}
          </label>
          <p id={`${base}-dietaryNotes-help`} className="text-md text-fg-muted">
            {t('rsvp.notes.help')}
          </p>
          <textarea
            id={`${base}-dietaryNotes`}
            rows={2}
            maxLength={NOTES_MAX}
            dir="auto"
            className={`${textInput} py-2`}
            value={answer.dietaryNotes}
            aria-invalid={notesError !== undefined || undefined}
            aria-describedby={`${base}-dietaryNotes-help${notesError === undefined ? '' : ` ${base}-dietaryNotes-error`}`}
            onChange={(event) => {
              onChange({ dietaryNotes: event.target.value });
            }}
          />
          <FieldError id={`${base}-dietaryNotes-error`} pointer={`${pointer}/dietaryNotes`} code={notesError} />
        </div>
      )}
    </>
  );
}

/** Radios for up to five options, else a native select (ACCESSIBILITY_AND_I18N §2.8). Optional. */
function MealField({
  base,
  label,
  meals,
  value,
  error,
  onChange,
}: {
  base: string;
  label: string;
  meals: RsvpMealOption[];
  value: string;
  error: ReactNode;
  onChange: (mealOptionId: string) => void;
}) {
  const { t } = useRsvpI18n();
  const describedBy = error === undefined ? undefined : `${base}-mealOptionId-error`;
  if (meals.length > MEAL_RADIO_MAX) {
    return (
      <div className="flex flex-col gap-1">
        <label htmlFor={`${base}-mealOptionId`} className="font-medium">
          {label}
        </label>
        <select
          id={`${base}-mealOptionId`}
          className={textInput}
          value={value}
          aria-invalid={error !== undefined || undefined}
          aria-describedby={describedBy}
          onChange={(event) => {
            onChange(event.target.value);
          }}
        >
          <option value="">{t('rsvp.meal.none')}</option>
          {meals.map((meal) => (
            <option key={meal.id} value={meal.id}>
              {meal.retired ? `${meal.name} ${t('rsvp.meal.retired')}` : meal.name}
            </option>
          ))}
        </select>
        {error}
      </div>
    );
  }
  return (
    <fieldset className="flex flex-col gap-2">
      <legend className="mb-2 font-medium">{label}</legend>
      {meals.map((meal, index) => (
        <label
          key={meal.id}
          className={choiceTile}
        >
          <input
            id={index === 0 ? `${base}-mealOptionId` : undefined}
            type="radio"
            name={`${base}-mealOptionId`}
            className="size-5 accent-accent"
            checked={value === meal.id}
            aria-invalid={error !== undefined || undefined}
            aria-describedby={describedBy}
            onChange={() => {
              onChange(meal.id);
            }}
          />
          <span dir="auto">{meal.name}</span>
          {meal.retired && (
            <>
              {' '}
              <span className="text-fg-muted">{t('rsvp.meal.retired')}</span>
            </>
          )}
        </label>
      ))}
      {error}
    </fieldset>
  );
}

function PlusOneCard({
  index,
  plusOne,
  meals,
  errors,
  autoFocus,
  bringerName,
  bringerChoices,
  bringerLabel,
  bringerAvailable,
  unsaved,
  onChange,
  onUseChoice,
  onRemove,
}: {
  index: number;
  plusOne: PlusOneDraft;
  meals: RsvpMealOption[];
  errors: FieldErrors;
  autoFocus: boolean;
  /** D-106: the first name of the member who brings this guest ("Dana's guest"), if any. */
  bringerName: string | undefined;
  /** A new guest on the household link: who may bring them (`null` = the household's pool). */
  bringerChoices: (string | null)[];
  bringerLabel: (guestId: string | null) => string;
  bringerAvailable: (guestId: string | null) => boolean;
  unsaved: AnswerDraft | undefined;
  onChange: (next: PlusOneDraft) => void;
  onUseChoice: (choice: AnswerDraft) => void;
  onRemove: () => void;
}) {
  const { t } = useRsvpI18n();
  const pointer = `/plusOnes/${String(index)}`;
  const base = fieldId(pointer);
  const name = fullName(plusOne) || t('rsvp.plusOne.unnamed', { number: index + 1 });
  const firstNameError = errors[`${pointer}/firstName`];
  const lastNameError = errors[`${pointer}/lastName`];
  return (
    <fieldset className={answerCard}>
      <legend className={answerLegend}>
        <bdi>{name}</bdi>
      </legend>
      {bringerChoices.length > 1 ? (
        <div className="flex flex-col gap-1">
          <label htmlFor={`${base}-broughtByGuestId`} className="font-medium">
            {t('rsvp.plusOne.bringer')}
          </label>
          <select
            id={`${base}-broughtByGuestId`}
            className={textInput}
            value={plusOne.broughtByGuestId ?? ''}
            onChange={(event) => {
              onChange({ ...plusOne, broughtByGuestId: event.target.value === '' ? null : event.target.value });
            }}
          >
            {bringerChoices.filter(bringerAvailable).map((guestId) => (
              <option key={guestId ?? ''} value={guestId ?? ''}>
                {bringerLabel(guestId)}
              </option>
            ))}
          </select>
        </div>
      ) : (
        bringerName !== undefined && <p className="text-md text-fg-muted">{t('rsvp.plusOne.broughtBy', { name: bringerName })}</p>
      )}
      <div className="flex flex-col gap-1">
        <label htmlFor={`${base}-firstName`} className="font-medium">
          {t('rsvp.plusOne.firstName')}
        </label>
        <input
          id={`${base}-firstName`}
          type="text"
          // Focus moves to the first field of a guest just added (2.4.3).
          autoFocus={autoFocus}
          autoComplete="off"
          dir="auto"
          required
          maxLength={NAME_MAX}
          className={textInput}
          value={plusOne.firstName}
          aria-invalid={firstNameError !== undefined || undefined}
          aria-describedby={firstNameError === undefined ? undefined : `${base}-firstName-error`}
          onChange={(event) => {
            onChange({ ...plusOne, firstName: event.target.value });
          }}
        />
        <FieldError id={`${base}-firstName-error`} pointer={`${pointer}/firstName`} code={firstNameError} />
      </div>
      <div className="flex flex-col gap-1">
        <label htmlFor={`${base}-lastName`} className="font-medium">
          {t('rsvp.plusOne.lastName')}
        </label>
        <input
          id={`${base}-lastName`}
          type="text"
          autoComplete="off"
          dir="auto"
          maxLength={NAME_MAX}
          className={textInput}
          value={plusOne.lastName}
          aria-invalid={lastNameError !== undefined || undefined}
          aria-describedby={lastNameError === undefined ? undefined : `${base}-lastName-error`}
          onChange={(event) => {
            onChange({ ...plusOne, lastName: event.target.value });
          }}
        />
        <FieldError id={`${base}-lastName-error`} pointer={`${pointer}/lastName`} code={lastNameError} />
      </div>
      <div className="flex flex-col gap-1">
        <label htmlFor={`${base}-ageGroup`} className="font-medium">
          {t('rsvp.plusOne.ageGroup')}
        </label>
        <select
          id={`${base}-ageGroup`}
          className={textInput}
          value={plusOne.ageGroup}
          onChange={(event) => {
            onChange({ ...plusOne, ageGroup: event.target.value as AgeGroup });
          }}
        >
          {AGE_GROUPS.map((group) => (
            <option key={group} value={group}>
              {t(`rsvp.ageGroup.${group}`)}
            </option>
          ))}
        </select>
      </div>
      <AnswerFields
        pointer={pointer}
        name={name}
        answer={plusOne}
        meals={meals}
        errors={errors}
        unsaved={unsaved}
        onChange={(answer) => {
          onChange({ ...plusOne, ...answer });
        }}
        onUseChoice={onUseChoice}
      />
      <div>
        {/* The name is in the visible text, so the accessible name matches it (2.5.3) in every language. */}
        <button type="button" className={linkButton} onClick={onRemove}>
          {t('rsvp.plusOne.removeName', { name })}
        </button>
      </div>
    </fieldset>
  );
}

/** Every member's answer in words (the confirmation and the closed page). */
function AnswerSummary({ page }: { page: RsvpPage }) {
  const { t } = useRsvpI18n();
  const answerText = useAnswerText(page.mealOptions);
  const firstNames = new Map(page.members.map((member) => [member.guestId, member.firstName]));
  return (
    <ul className="flex flex-col gap-2">
      {page.members.map((member) => (
        <li key={member.guestId} className="rounded-md bg-surface px-4 py-3">
          <span className="font-medium">
            <bdi>{fullName(member)}</bdi>
          </span>
          {member.broughtByGuestId !== null && firstNames.has(member.broughtByGuestId) && (
            <span className="text-fg-muted"> ({t('rsvp.plusOne.broughtBy', { name: firstNames.get(member.broughtByGuestId) ?? '' })})</span>
          )}
          {': '}
          {answerText({ attending: member.answer?.attending ?? null, mealOptionId: member.answer?.mealOptionId ?? null })}
        </li>
      ))}
    </ul>
  );
}

/** After the deadline: a read-only summary, reason first (ACCESSIBILITY_AND_I18N §2.8, RSVP-5). */
function ClosedSummary({ page }: { page: RsvpPage }) {
  const { t } = useRsvpI18n();
  const deadline = useDeadline(page);
  return (
    <section aria-labelledby="rsvp-closed" className="flex flex-col gap-4">
      <h2 id="rsvp-closed" className="font-display text-2xl font-medium tracking-tight">
        {t('rsvp.closed.title')}
      </h2>
      <p>{deadline === undefined ? t('rsvp.closed.bodyNoDate') : t('rsvp.closed.body', { date: deadline })}</p>
      <AnswerSummary page={page} />
    </section>
  );
}

/** The confirmation replaces the form and takes focus (ACCESSIBILITY_AND_I18N §2.8). */
function Confirmation({ page, emailSent, onChange }: { page: RsvpPage; emailSent: boolean | null; onChange: () => void }) {
  const { t } = useRsvpI18n();
  const deadline = useDeadline(page);
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    heading.current?.focus();
  }, []);
  return (
    <section aria-labelledby="rsvp-confirmation" className="flex flex-col gap-4 rounded-lg border border-line-subtle bg-canvas p-5 shadow-2">
      {/* The one moment of delight on the page: a check that settles in once (styles/motion.css `wf-arrive`). */}
      <span aria-hidden="true" className="wf-arrive inline-flex size-12 items-center justify-center rounded-full bg-success-subtle text-success-fg [&>svg]:size-6">
        <CheckIcon />
      </span>
      <h2 id="rsvp-confirmation" ref={heading} tabIndex={-1} className="font-display text-2xl font-medium tracking-tight outline-none">
        {t('rsvp.confirmation.title')}
      </h2>
      <AnswerSummary page={page} />
      {deadline !== undefined && <p>{t('rsvp.confirmation.changeUntil', { date: deadline })}</p>}
      <p>{t('rsvp.confirmation.keepEmail')}</p>
      {emailSent === true && <p>{t('rsvp.confirmation.emailSummary')}</p>}
      <div>
        <button type="button" className={secondaryAction} onClick={onChange}>
          {t('rsvp.confirmation.change')}
        </button>
      </div>
    </section>
  );
}
