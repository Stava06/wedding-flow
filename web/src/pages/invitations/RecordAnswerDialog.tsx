// "Record answer" (D-125, amends D-54; UX.md §6.9a): an EDITOR or OWNER enters the answers a
// household gave by phone or in person. The form is the RSVP page's (`getRecordedRsvp`, always the
// whole household) and its rules are the guest form's (`rsvp/draft.ts`: the same validation, the
// same body, the same stale-form merge); the save is `recordRsvp`, also after the deadline. No email
// goes to the guests; the RSVP history shows "Recorded by <member>".
import { useEffect, useRef, useState } from 'react';
import { Button, Dialog, Form, Heading, Modal, ModalOverlay } from 'react-aria-components';
import { getRecordedRsvp, recordRsvp, useGetRecordedRsvp } from '../../api/generated/endpoints/invitation/invitation';
import type { RsvpMember, RsvpPage } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { actionErrorMessage } from '../../api/problemMessages';
import { useRefresh } from '../../api/weddings';
import { primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { ErrorSummary, type SummaryItem } from '../../components/ErrorSummary';
import { RadioChoice, SelectField, TextAreaInput, TextInput } from '../../components/fields';
import { modalClass, overlayClass } from '../../components/surfaces';
import { useI18n } from '../../i18n/I18nProvider';
import type { MessageKey } from '../../i18n/locale';
import {
  AGE_GROUPS,
  draftFromPage,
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
} from '../../rsvp/draft';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useToast } from '../../shell/Toasts';
import { useCurrentWedding } from '../../shell/WeddingContext';

/** A field's element id from its JSON Pointer (`/answers/0/attending` → `record-answers-0-attending`). */
function fieldIdOf(pointer: string): string {
  return `record${pointer.replaceAll('/', '-')}`;
}

function fullName(member: Pick<RsvpMember, 'firstName' | 'lastName'>): string {
  return [member.firstName, member.lastName ?? ''].join(' ').trim();
}

/** A field error's message, by `code` and field (never by `title`/`detail`, PROBLEM_TYPES §1). */
function errorKey(pointer: string, code: string): MessageKey {
  switch (code) {
    case 'REQUIRED':
      return pointer.endsWith('/firstName') ? 'recordAnswer.error.firstNameRequired' : 'recordAnswer.error.attendingRequired';
    case 'TOO_LONG':
      return 'recordAnswer.error.tooLong';
    case 'TOO_MANY_PLUS_ONES':
      return 'recordAnswer.error.tooManyPlusOnes';
    case 'MEAL_NOT_ACTIVE':
      return 'recordAnswer.error.mealNotActive';
    case 'INVALID_CHARACTERS':
      return 'recordAnswer.error.invalidCharacters';
    default:
      return 'recordAnswer.error.invalid';
  }
}

export function RecordAnswerDialog({ invitationId, onClose }: { invitationId: string; onClose: () => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  // Always the latest answers: never a cached form (the history and the guests may have moved on).
  const form = useGetRecordedRsvp(wedding.id, invitationId, { query: { staleTime: 0, gcTime: 0, retry: false, refetchOnWindowFocus: false } });
  const [pending, setPending] = useState(false);

  return (
    <ModalOverlay
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      isDismissable={!pending}
      isKeyboardDismissDisabled={pending}
      className={overlayClass}
    >
      <Modal className={`${modalClass} max-w-content`}>
        <Dialog className="outline-none" aria-labelledby="record-answer-title">
          {form.data === undefined ? (
            <div className="flex flex-col gap-4">
              <Heading id="record-answer-title" slot="title" className="text-xl font-semibold tracking-tight">
                {t('recordAnswer.titleLoading')}
              </Heading>
              {form.isError ? (
                <ErrorPanel error={form.error} onRetry={() => void form.refetch()} />
              ) : (
                <p aria-busy="true" className="text-fg-muted">
                  {t('recordAnswer.loading')}
                </p>
              )}
              <div className="flex justify-end">
                <Button slot="close" className={secondaryButton}>
                  {t('dialog.cancel')}
                </Button>
              </div>
            </div>
          ) : (
            <RecordForm initial={form.data} invitationId={invitationId} pending={pending} setPending={setPending} onClose={onClose} />
          )}
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
}

function RecordForm({
  initial,
  invitationId,
  pending,
  setPending,
  onClose,
}: {
  initial: RsvpPage;
  invitationId: string;
  pending: boolean;
  setPending: (pending: boolean) => void;
  onClose: () => void;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const toast = useToast();
  const [page, setPage] = useState(initial);
  const [draft, setDraft] = useState<RsvpDraft>(() => draftFromPage(initial));
  const [errors, setErrors] = useState<FieldErrors>({});
  const [formError, setFormError] = useState<string>();
  const [stale, setStale] = useState<{ gone: string[] }>();
  const [focusKey, setFocusKey] = useState<string>();
  const summary = useRef<HTMLHeadingElement>(null);
  const banner = useRef<HTMLDivElement>(null);
  const [focusRequest, setFocusRequest] = useState<{ target: 'summary' | 'banner' }>();

  useEffect(() => {
    if (focusRequest?.target === 'summary') summary.current?.focus();
    if (focusRequest?.target === 'banner') banner.current?.focus();
  }, [focusRequest]);

  const memberByGuestId = new Map(page.members.map((member) => [member.guestId, member]));
  const limits = plusOneLimits(page);
  const room = roomLeft(limits, draft.plusOnes);
  const bringerChoices = limits.own.size === 0 ? [] : room.map(({ bringer }) => bringer);
  const firstNameOf = (guestId: string | null) => (guestId === null ? undefined : memberByGuestId.get(guestId)?.firstName);
  const atLimit = room.every(({ room: left }) => left === 0);
  const mealOptions = [{ id: '', label: t('recordAnswer.mealNone') }, ...page.mealOptions.map((meal) => ({ id: meal.id, label: meal.name }))];
  const message = (pointer: string, code: string) =>
    t(errorKey(pointer, code), { max: pointer.endsWith('/dietaryNotes') ? NOTES_MAX : NAME_MAX, count: limits.total });
  const errorAt = (pointer: string) => {
    const code = errors[pointer];
    return code === undefined ? undefined : message(pointer, code);
  };
  const nameAt = (pointer: string): string | undefined => {
    const match = /^\/(answers|plusOnes)\/(\d+)/.exec(pointer);
    if (match === null) return undefined;
    const index = Number(match[2]);
    if (match[1] === 'answers') {
      const member = draft.members[index];
      const source = member === undefined ? undefined : memberByGuestId.get(member.guestId);
      return source === undefined ? undefined : fullName(source);
    }
    const plusOne = draft.plusOnes[index];
    return plusOne === undefined ? undefined : fullName(plusOne) || t('recordAnswer.plusOneUnnamed', { number: index + 1 });
  };
  const summaryItems: SummaryItem[] = Object.entries(errors).map(([pointer, code]) => ({
    fieldId: pointer === '' ? undefined : fieldIdOf(pointer),
    label: nameAt(pointer),
    message: pointer === '' ? t('recordAnswer.error.invalid') : message(pointer, code),
  }));

  const save = async () => {
    const found = validate(draft, limits);
    setFormError(undefined);
    if (Object.keys(found).length > 0) {
      setErrors(found);
      setFocusRequest({ target: 'summary' });
      return;
    }
    setErrors({});
    setPending(true);
    try {
      await recordRsvp(wedding.id, invitationId, toSubmission(draft, page.rsvpVersion));
      toast('success', t('recordAnswer.done', { name: page.householdName }));
      void refresh.wedding(wedding.id);
      onClose();
    } catch (error) {
      await onFailure(error);
    } finally {
      setPending(false);
    }
  };

  const onFailure = async (error: unknown) => {
    if (error instanceof ApiProblemError && error.code === 'STALE_RSVP') {
      // UX.md §10.4, as on the guest's form: the latest answers become the form; check, then save.
      try {
        const latest = await getRecordedRsvp(wedding.id, invitationId);
        const merge = mergeStale(page, draft, latest);
        setPage(latest);
        setDraft(merge.draft);
        setStale({ gone: merge.gone });
        setFocusRequest({ target: 'banner' });
      } catch {
        setFormError(t('recordAnswer.error.reloadFailed'));
      }
      return;
    }
    if (error instanceof ApiProblemError && error.code === 'VALIDATION_FAILED') {
      const fromServer = serverFieldErrors(error.problem.errors);
      setErrors(Object.keys(fromServer).length > 0 ? fromServer : { '': 'INVALID' });
      setFocusRequest({ target: 'summary' });
      return;
    }
    if (error instanceof ApiProblemError && error.code === 'CONFLICT') {
      setFormError(t('recordAnswer.error.anonymized'));
      return;
    }
    const failure = actionErrorMessage(error);
    setFormError(t(failure.key, failure.values));
  };

  const updatePlusOne = (index: number, next: PlusOneDraft) => {
    setDraft({ ...draft, plusOnes: draft.plusOnes.map((other, i) => (i === index ? next : other)) });
  };

  return (
    <Form
      validationBehavior="aria"
      className="flex flex-col gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!pending) void save();
      }}
    >
      <Heading id="record-answer-title" slot="title" className="text-xl font-semibold tracking-tight text-balance">
        {t('recordAnswer.title', { name: page.householdName })}
      </Heading>
      <div className="flex flex-col gap-1 text-sm text-fg-muted">
        <p>{t('recordAnswer.intro')}</p>
        {page.closed && <p>{t('recordAnswer.afterDeadline')}</p>}
      </div>

      {stale !== undefined && (
        <div ref={banner} tabIndex={-1} role="alert" className="flex flex-col gap-2 rounded-md border border-warning-fg bg-warning-subtle p-4 text-warning-fg">
          <p>{t('recordAnswer.stale')}</p>
          {stale.gone.length > 0 && (
            <ul className="ms-5 list-disc">
              {stale.gone.map((name, index) => (
                <li key={`${name}-${String(index)}`}>{t('recordAnswer.staleGone', { name })}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      <ErrorSummary ref={summary} items={summaryItems} />

      {draft.members.map((member, index) => {
        const source = memberByGuestId.get(member.guestId);
        const name = source === undefined ? '' : fullName(source);
        const pointer = `/answers/${String(index)}`;
        return (
          <fieldset key={member.guestId} className="flex flex-col gap-3 rounded-md border border-line-subtle p-4">
            <legend className="px-1 font-medium">
              <bdi>{name}</bdi>
            </legend>
            <AnswerFields
              pointer={pointer}
              name={name}
              answer={member}
              mealOptions={mealOptions}
              errorAt={errorAt}
              onChange={(answer) => {
                setDraft({ ...draft, members: draft.members.map((other, i) => (i === index ? { ...other, ...answer } : other)) });
              }}
            />
          </fieldset>
        );
      })}

      {(limits.total > 0 || draft.plusOnes.length > 0) && (
        <section aria-labelledby="record-guests" className="flex flex-col gap-3">
          <h3 id="record-guests" className="text-lg font-medium">
            {t('recordAnswer.plusOnes')}
          </h3>
          <p className="text-sm text-fg-muted">{t('recordAnswer.allowance', { count: limits.total })}</p>
          {errors['/plusOnes'] !== undefined && (
            <p id={fieldIdOf('/plusOnes')} className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
              {message('/plusOnes', errors['/plusOnes'])}
            </p>
          )}
          {draft.plusOnes.map((plusOne, index) => {
            const pointer = `/plusOnes/${String(index)}`;
            const label = fullName(plusOne) || t('recordAnswer.plusOneUnnamed', { number: index + 1 });
            const bringerName = firstNameOf(plusOne.broughtByGuestId);
            const choices = plusOne.existingId === undefined ? bringerChoices : [];
            return (
              <fieldset key={plusOne.key} className="flex flex-col gap-3 rounded-md border border-line-subtle p-4">
                <legend className="px-1 font-medium">
                  <bdi>{label}</bdi>
                  {bringerName !== undefined && choices.length === 0 && (
                    <span className="ms-2 text-sm font-normal text-fg-muted">{t('recordAnswer.broughtBy', { name: bringerName })}</span>
                  )}
                </legend>
                <div className="grid gap-3 sm:grid-cols-2">
                  <AutoFocusText
                    autoFocus={focusKey === plusOne.key}
                    id={fieldIdOf(`${pointer}/firstName`)}
                    label={t('recordAnswer.firstName')}
                    value={plusOne.firstName}
                    maxLength={NAME_MAX}
                    error={errorAt(`${pointer}/firstName`)}
                    onChange={(firstName) => {
                      updatePlusOne(index, { ...plusOne, firstName });
                    }}
                  />
                  <TextInput
                    id={fieldIdOf(`${pointer}/lastName`)}
                    label={t('recordAnswer.lastName')}
                    value={plusOne.lastName}
                    maxLength={NAME_MAX}
                    error={errorAt(`${pointer}/lastName`)}
                    onChange={(lastName) => {
                      updatePlusOne(index, { ...plusOne, lastName });
                    }}
                  />
                  <SelectField
                    id={fieldIdOf(`${pointer}/ageGroup`)}
                    label={t('recordAnswer.ageGroup')}
                    value={plusOne.ageGroup}
                    options={AGE_GROUPS.map((group) => ({ id: group, label: t(`recordAnswer.ageGroup.${group}`) }))}
                    onChange={(ageGroup) => {
                      updatePlusOne(index, { ...plusOne, ageGroup: ageGroup as AgeGroup });
                    }}
                  />
                  {choices.length > 0 && (
                    <SelectField
                      id={fieldIdOf(`${pointer}/broughtByGuestId`)}
                      label={t('recordAnswer.bringer')}
                      value={plusOne.broughtByGuestId ?? ''}
                      options={choices
                        .filter((bringer) => bringer === plusOne.broughtByGuestId || (room.find((r) => r.bringer === bringer)?.room ?? 0) > 0)
                        .map((bringer) => ({ id: bringer ?? '', label: firstNameOf(bringer) ?? t('recordAnswer.bringerPool') }))}
                      onChange={(bringer) => {
                        updatePlusOne(index, { ...plusOne, broughtByGuestId: bringer === '' ? null : bringer });
                      }}
                    />
                  )}
                </div>
                <AnswerFields
                  pointer={pointer}
                  name={label}
                  answer={plusOne}
                  mealOptions={mealOptions}
                  errorAt={errorAt}
                  onChange={(answer) => {
                    updatePlusOne(index, { ...plusOne, ...answer });
                  }}
                />
                <div>
                  <Button
                    className={rowButton}
                    onPress={() => {
                      setDraft({ ...draft, plusOnes: draft.plusOnes.filter((_, i) => i !== index) });
                    }}
                  >
                    {t('recordAnswer.removePlusOne', { name: label })}
                  </Button>
                </div>
              </fieldset>
            );
          })}
          <div className="flex flex-col items-start gap-1">
            <Button
              className={secondaryButton}
              isDisabled={atLimit}
              onPress={() => {
                const added = newPlusOne(limits.own.size === 0 ? null : (room.find(({ room: left }) => left > 0)?.bringer ?? null));
                setFocusKey(added.key);
                setDraft({ ...draft, plusOnes: [...draft.plusOnes, added] });
              }}
            >
              {t('recordAnswer.addPlusOne')}
            </Button>
            {atLimit && limits.total > 0 && <p className="text-sm text-fg-muted">{t('recordAnswer.limit', { count: limits.total })}</p>}
          </div>
        </section>
      )}

      {formError !== undefined && (
        <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
          {formError}
        </p>
      )}

      <div className="flex flex-wrap justify-end gap-2 pt-2">
        <Button slot="close" isDisabled={pending} className={secondaryButton}>
          {t('dialog.cancel')}
        </Button>
        <Button type="submit" isPending={pending} className={primaryButton}>
          {pending ? t('form.working') : t('recordAnswer.save')}
        </Button>
      </div>
    </Form>
  );
}

/** A plus-one's first name, focused when the guest was just added. */
function AutoFocusText({ autoFocus, ...props }: Parameters<typeof TextInput>[0] & { autoFocus: boolean }) {
  useEffect(() => {
    if (!autoFocus) return;
    // The id is on the React Aria field or on its input, as in ErrorSummary.
    const element = document.getElementById(props.id);
    const input = element?.matches('input') === true ? element : element?.querySelector('input');
    input?.focus();
  }, [autoFocus, props.id]);
  return <TextInput {...props} />;
}

function AnswerFields({
  pointer,
  name,
  answer,
  mealOptions,
  errorAt,
  onChange,
}: {
  pointer: string;
  name: string;
  answer: AnswerDraft;
  mealOptions: { id: string; label: string }[];
  errorAt: (pointer: string) => string | undefined;
  onChange: (answer: Partial<AnswerDraft>) => void;
}) {
  const { t } = useI18n();
  return (
    <>
      <RadioChoice
        id={fieldIdOf(`${pointer}/attending`)}
        label={t('recordAnswer.attendingLabel', { name })}
        value={answer.attending === null ? '' : answer.attending ? 'yes' : 'no'}
        choices={[
          { id: 'yes', label: t('recordAnswer.attending') },
          { id: 'no', label: t('recordAnswer.notAttending') },
        ]}
        error={errorAt(`${pointer}/attending`)}
        onChange={(value) => {
          onChange({ attending: value === 'yes' });
        }}
      />
      {answer.attending === true && (
        <div className="grid gap-3 sm:grid-cols-2">
          <SelectField
            id={fieldIdOf(`${pointer}/mealOptionId`)}
            label={t('recordAnswer.meal', { name })}
            value={answer.mealOptionId}
            options={mealOptions}
            error={errorAt(`${pointer}/mealOptionId`)}
            onChange={(mealOptionId) => {
              onChange({ mealOptionId });
            }}
          />
          <TextAreaInput
            id={fieldIdOf(`${pointer}/dietaryNotes`)}
            label={t('recordAnswer.notes', { name })}
            value={answer.dietaryNotes}
            maxLength={NOTES_MAX}
            error={errorAt(`${pointer}/dietaryNotes`)}
            onChange={(dietaryNotes) => {
              onChange({ dietaryNotes });
            }}
          />
        </div>
      )}
    </>
  );
}
