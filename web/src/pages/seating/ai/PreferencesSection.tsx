import { useQueryClient } from '@tanstack/react-query';
import { useId, useMemo, useState } from 'react';
import { Button, Label, RadioButton, RadioField, RadioGroup, Text } from 'react-aria-components';
import {
  createSeatingPin,
  createSeatingRule,
  deleteSeatingPin,
  deleteSeatingRule,
  getGetSeatingPreferencesQueryKey,
  updateSeatingPreferences,
} from '../../../api/generated/endpoints/seating/seating';
import type { SeatingPin, SeatingPlan, SeatingPreferences, SeatingRule, SeatingSubject, SeatingTable, Tag } from '../../../api/generated/model';
import { ApiProblemError } from '../../../api/http/problem';
import { usePersonName } from '../../../api/guests';
import { INSTRUCTIONS_MAX, parseSubjectKey, PINS_MAX, RULES_MAX, subjectChoices, type SubjectChoice } from '../../../api/seatingAi';
import { rowButton, secondaryButton } from '../../../components/buttons';
import { TextAreaInput } from '../../../components/fields';
import { FormDialog } from '../../../components/FormDialog';
import { useI18n } from '../../../i18n/I18nProvider';
import { useAnnounce } from '../../../shell/LiveRegions';
import { useActionError } from '../../../shell/useActionError';
import { useCurrentWedding } from '../../../shell/WeddingContext';
import { useTableLabels } from '../tableLabels';
import { SubjectPicker, type PickerGroup } from './SubjectPicker';

type Translate = ReturnType<typeof useI18n>['t'];

/** A rule's or pin's subject by name ("Cohen family"); a deleted one reads "(deleted)" (D-104). */
function subjectText(t: Translate, subject: SeatingSubject): string {
  return subject.label ?? t('seatingAi.subject.deleted');
}

/** "Keep Dana and Avi together" / "Keep Dana and Avi apart". */
function ruleText(t: Translate, kind: SeatingRule['kind'], first: string, second: string): string {
  return t(kind === 'TOGETHER' ? 'seatingAi.rule.together' : 'seatingAi.rule.apart', { first, second });
}

const rowClass = 'flex flex-wrap items-center gap-2 rounded-md border border-line-subtle bg-surface px-3 py-2';

/** The sentence a rule or pin form adds, shown under its fields once they're filled in. */
function Preview({ text }: { text: string | undefined }) {
  const { t } = useI18n();
  if (text === undefined) return null;
  return (
    <p className="rounded-md bg-surface p-3">
      <span className="font-medium">{t('seatingAi.preview')}</span> <bdi>{text}</bdi>
    </p>
  );
}

function hasFieldCode(error: unknown, code: string): boolean {
  return error instanceof ApiProblemError && error.problem.errors?.some((item) => item.code === code) === true;
}

/**
 * Step 1, "Tell it what matters" (UX.md §6.10a, D-104, SEAT-19): keep-together / keep-apart rules,
 * table choices (pins: "seat at / near"), and the free-text instructions with the privacy hint
 * (D-102). Each rule and pin is saved on its own; the instructions with "Save". VIEWERs see them
 * read-only. The step's heading and its open/closed toggle are the page's.
 */
export function PreferencesSection({
  preferences,
  plan,
  tables,
  tags,
  canEdit,
  refetch,
}: {
  preferences: SeatingPreferences;
  plan: SeatingPlan;
  tables: readonly SeatingTable[];
  tags: readonly Tag[];
  canEdit: boolean;
  refetch: () => Promise<unknown>;
}) {
  const { t, locale } = useI18n();
  const personName = usePersonName();
  const choices = useMemo(() => subjectChoices(plan, tags, (guest) => personName(guest), locale), [plan, tags, personName, locale]);
  // Kept here, not in the box: a stale save remounts the box with the server's text (keyed by version).
  const [instructionsNotice, setInstructionsNotice] = useState<string>();
  return (
    <div className="flex min-w-0 flex-col gap-6">
      <p className="text-fg-muted">{t('seatingAi.prefs.intro')}</p>
      <div className="grid gap-6 lg:grid-cols-2">
        <RulesList rules={preferences.rules} choices={choices} canEdit={canEdit} refetch={refetch} />
        <PinsList pins={preferences.pins} plan={plan} tables={tables} choices={choices} canEdit={canEdit} refetch={refetch} />
      </div>
      {/* Keyed by the plan's version: someone else's save restarts the box from the server's text. */}
      <InstructionsBox
        key={preferences.version}
        preferences={preferences}
        canEdit={canEdit}
        refetch={refetch}
        notice={instructionsNotice}
        setNotice={setInstructionsNotice}
      />
    </div>
  );
}

/** The pickers' groups (households, tags, guests), each without the subject picked in the other blank. */
function subjectGroups(t: Translate, choices: readonly SubjectChoice[], exclude: string): PickerGroup[] {
  return SUBJECT_TYPES.map((type) => ({
    id: type,
    heading: (count: number) => t(`seatingAi.pick.group.${type}`, { count }),
    items: choices.filter((choice) => choice.type === type && choice.id !== exclude),
  }));
}

const SUBJECT_TYPES = ['HOUSEHOLD', 'TAG', 'GUEST'] as const;

function RulesList({ rules, choices, canEdit, refetch }: { rules: SeatingRule[]; choices: readonly SubjectChoice[]; canEdit: boolean; refetch: () => Promise<unknown> }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const headingId = useId();
  const [adding, setAdding] = useState(false);
  const [removing, setRemoving] = useState<string>();
  const text = (rule: SeatingRule) =>
    ruleText(t, rule.kind, subjectText(t, rule.a), subjectText(t, rule.b));
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2">
      <h3 id={headingId} className="text-lg font-semibold">
        {t('seatingAi.rule.heading')}
      </h3>
      {rules.length === 0 ? (
        <p className="text-sm text-fg-muted">{t('seatingAi.rule.none')}</p>
      ) : (
        <ul className="flex flex-col gap-2">
          {rules.map((rule) => {
            const dead = rule.a.label === null || rule.b.label === null;
            return (
              <li key={rule.id} className={rowClass}>
                <span className={`min-w-0 flex-1 ${dead ? 'text-fg-muted' : ''}`}>
                  <bdi>{text(rule)}</bdi>
                  {dead && <span className="block text-sm">{t('seatingAi.subject.deletedHint')}</span>}
                </span>
                {canEdit && (
                  <Button
                    aria-label={t('seatingAi.rule.removeLabel', { rule: text(rule) })}
                    isDisabled={removing === rule.id}
                    onPress={() => {
                      setRemoving(rule.id);
                      deleteSeatingRule(wedding.id, rule.id)
                        .then(async () => {
                          await refetch();
                          announce(t('seatingAi.rule.removed'));
                        })
                        .catch(onActionError)
                        .finally(() => {
                          setRemoving(undefined);
                        });
                    }}
                    className={rowButton}
                  >
                    {t('seatingAi.remove')}
                  </Button>
                )}
              </li>
            );
          })}
        </ul>
      )}
      {canEdit && (
        <Button
          onPress={() => {
            setAdding(true);
          }}
          className={`${secondaryButton} self-start`}
        >
          {t('seatingAi.rule.add')}
        </Button>
      )}
      {adding && (
        <AddRuleDialog
          choices={choices}
          atLimit={rules.length >= RULES_MAX}
          onClose={() => {
            setAdding(false);
          }}
          onSaved={async () => {
            await refetch();
            announce(t('seatingAi.rule.added'));
          }}
        />
      )}
    </section>
  );
}

function AddRuleDialog({ choices, atLimit, onClose, onSaved }: { choices: readonly SubjectChoice[]; atLimit: boolean; onClose: () => void; onSaved: () => Promise<void> }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const onActionError = useActionError(wedding.id);
  const [kind, setKind] = useState<'TOGETHER' | 'APART'>('TOGETHER');
  const [a, setA] = useState('');
  const [b, setB] = useState('');
  const [errors, setErrors] = useState<{ a?: string; b?: string; form?: string }>({});
  const [pending, setPending] = useState(false);
  const name = (key: string) => choices.find((choice) => choice.id === key)?.name;
  const firstName = name(a);
  const secondName = name(b);
  return (
    <FormDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('seatingAi.rule.dialogTitle')}
      submitLabel={t('seatingAi.rule.save')}
      pending={pending}
      error={errors.form}
      onSubmit={() => {
        const first = parseSubjectKey(a);
        const second = parseSubjectKey(b);
        const next: typeof errors = {};
        if (first === undefined) next.a = t('seatingAi.pick.required');
        if (second === undefined) next.b = t('seatingAi.pick.required');
        else if (a === b) next.b = t('seatingAi.rule.sameTwice');
        if (atLimit) next.form = t('seatingAi.rule.limit', { max: RULES_MAX });
        setErrors(next);
        if (first === undefined || second === undefined || Object.keys(next).length > 0) return;
        setPending(true);
        createSeatingRule(wedding.id, { kind, a: first, b: second })
          .then(async () => {
            await onSaved();
            onClose();
          })
          .catch((error: unknown) => {
            if (error instanceof ApiProblemError && error.code === 'SEATING_RULE_EXISTS') setErrors({ form: t('seatingAi.rule.exists') });
            else if (hasFieldCode(error, 'LIMIT_REACHED')) setErrors({ form: t('seatingAi.rule.limit', { max: RULES_MAX }) });
            else if (hasFieldCode(error, 'DUPLICATE_VALUE')) setErrors({ b: t('seatingAi.rule.sameTwice') });
            else onActionError(error);
          })
          .finally(() => {
            setPending(false);
          });
      }}
    >
      <RadioGroup
        value={kind}
        onChange={(value) => {
          setKind(value === 'APART' ? 'APART' : 'TOGETHER');
        }}
        className="flex flex-col gap-2"
      >
        <Label className="font-medium">{t('seatingAi.rule.kind')}</Label>
        <div className="grid gap-2 sm:grid-cols-2">
          {(['TOGETHER', 'APART'] as const).map((value) => (
            <RadioField
              key={value}
              value={value}
              className="flex flex-col gap-1 rounded-md border-2 border-line-strong p-3 has-checked:border-accent has-checked:bg-selected"
            >
              <RadioButton className="group flex min-h-target-min cursor-default items-center gap-3 text-lg font-semibold">
                <span
                  aria-hidden="true"
                  className="inline-flex size-5 shrink-0 items-center justify-center rounded-full border-2 border-line-strong bg-canvas group-data-selected:border-accent"
                >
                  <span className="hidden size-2 rounded-full bg-accent group-data-selected:inline-block" />
                </span>
                {t(value === 'TOGETHER' ? 'seatingAi.rule.kindTogether' : 'seatingAi.rule.kindApart')}
              </RadioButton>
              <Text slot="description" className="ps-8 text-sm text-fg-muted">
                {t(value === 'TOGETHER' ? 'seatingAi.rule.kindTogetherExample' : 'seatingAi.rule.kindApartExample')}
              </Text>
            </RadioField>
          ))}
        </div>
      </RadioGroup>
      <SubjectPicker
        label={t('seatingAi.rule.first')}
        help={t('seatingAi.pick.oneSubject')}
        placeholder={t('seatingAi.pick.search')}
        groups={subjectGroups(t, choices, b)}
        value={a}
        onChange={setA}
        error={errors.a}
      />
      <SubjectPicker
        label={t(kind === 'TOGETHER' ? 'seatingAi.rule.secondTogether' : 'seatingAi.rule.secondApart')}
        help={t('seatingAi.pick.oneSubject')}
        placeholder={t('seatingAi.pick.search')}
        groups={subjectGroups(t, choices, a)}
        value={b}
        onChange={setB}
        error={errors.b}
      />
      <Preview text={firstName !== undefined && secondName !== undefined ? ruleText(t, kind, firstName, secondName) : undefined} />
    </FormDialog>
  );
}

function PinsList({
  pins,
  plan,
  tables,
  choices,
  canEdit,
  refetch,
}: {
  pins: SeatingPin[];
  plan: SeatingPlan;
  tables: readonly SeatingTable[];
  choices: readonly SubjectChoice[];
  canEdit: boolean;
  refetch: () => Promise<unknown>;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const labels = useTableLabels();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const headingId = useId();
  const [adding, setAdding] = useState(false);
  const [removing, setRemoving] = useState<string>();
  const target = (pin: SeatingPin) => {
    if (pin.tableId !== null) {
      const table = tables.find((candidate) => candidate.id === pin.tableId);
      return table === undefined ? labels.number(pin.tableNumber ?? 0) : labels.label(table);
    }
    return pin.venueItemLabel ?? (pin.venueItemKind === null ? '' : t(`seating.venue.kind.${pin.venueItemKind}`));
  };
  const text = (pin: SeatingPin) =>
    t(pin.tableId !== null ? 'seatingAi.pin.at' : 'seatingAi.pin.near', { subject: subjectText(t, pin.subject), target: target(pin) });
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2">
      <h3 id={headingId} className="text-lg font-semibold">
        {t('seatingAi.pin.heading')}
      </h3>
      {pins.length === 0 ? (
        <p className="text-sm text-fg-muted">{t('seatingAi.pin.none')}</p>
      ) : (
        <ul className="flex flex-col gap-2">
          {pins.map((pin) => (
            <li key={pin.id} className={rowClass}>
              <span className={`min-w-0 flex-1 ${pin.subject.label === null ? 'text-fg-muted' : ''}`}>
                <bdi>{text(pin)}</bdi>
                {pin.subject.label === null && <span className="block text-sm">{t('seatingAi.subject.deletedHint')}</span>}
              </span>
              {canEdit && (
                <Button
                  aria-label={t('seatingAi.pin.removeLabel', { pin: text(pin) })}
                  isDisabled={removing === pin.id}
                  onPress={() => {
                    setRemoving(pin.id);
                    deleteSeatingPin(wedding.id, pin.id)
                      .then(async () => {
                        await refetch();
                        announce(t('seatingAi.pin.removed'));
                      })
                      .catch(onActionError)
                      .finally(() => {
                        setRemoving(undefined);
                      });
                  }}
                  className={rowButton}
                >
                  {t('seatingAi.remove')}
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {canEdit && (
        <Button
          isDisabled={tables.length === 0 && plan.venueItems.length === 0}
          onPress={() => {
            setAdding(true);
          }}
          className={`${secondaryButton} self-start`}
        >
          {t('seatingAi.pin.add')}
        </Button>
      )}
      {adding && (
        <AddPinDialog
          plan={plan}
          tables={tables}
          choices={choices}
          atLimit={pins.length >= PINS_MAX}
          onClose={() => {
            setAdding(false);
          }}
          onSaved={async () => {
            await refetch();
            announce(t('seatingAi.pin.added'));
          }}
        />
      )}
    </section>
  );
}

function AddPinDialog({
  plan,
  tables,
  choices,
  atLimit,
  onClose,
  onSaved,
}: {
  plan: SeatingPlan;
  tables: readonly SeatingTable[];
  choices: readonly SubjectChoice[];
  atLimit: boolean;
  onClose: () => void;
  onSaved: () => Promise<void>;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const labels = useTableLabels();
  const onActionError = useActionError(wedding.id);
  const [subject, setSubject] = useState('');
  const [place, setPlace] = useState('');
  const [errors, setErrors] = useState<{ subject?: string; place?: string; form?: string }>({});
  const [pending, setPending] = useState(false);
  // Tables by number ("Table 3 · Family"), then the venue items to sit near.
  const places: PickerGroup[] = [
    { id: 'tables', heading: (count: number) => t('seatingAi.pick.group.TABLE', { count }), items: tables.map((table) => ({ id: `table:${table.id}`, name: labels.label(table) })) },
    {
      id: 'items',
      heading: (count: number) => t('seatingAi.pick.group.ITEM', { count }),
      items: plan.venueItems.map((item) => ({ id: `item:${item.id}`, name: item.label ?? t(`seating.venue.kind.${item.kind}`) })),
    },
  ];
  const who = choices.find((choice) => choice.id === subject)?.name;
  const table = tables.find((candidate) => `table:${candidate.id}` === place);
  const item = plan.venueItems.find((candidate) => `item:${candidate.id}` === place);
  let preview: string | undefined;
  if (who !== undefined && table !== undefined) preview = t('seatingAi.pin.at', { subject: who, target: labels.label(table) });
  else if (who !== undefined && item !== undefined) preview = t('seatingAi.pin.near', { subject: who, target: item.label ?? t(`seating.venue.kind.${item.kind}`) });
  return (
    <FormDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('seatingAi.pin.dialogTitle')}
      submitLabel={t('seatingAi.pin.save')}
      pending={pending}
      error={errors.form}
      onSubmit={() => {
        const who = parseSubjectKey(subject);
        const next: typeof errors = {};
        if (who === undefined) next.subject = t('seatingAi.pick.required');
        if (place === '') next.place = t('seatingAi.pick.required');
        if (atLimit) next.form = t('seatingAi.pin.limit', { max: PINS_MAX });
        setErrors(next);
        if (who === undefined || Object.keys(next).length > 0) return;
        const [kind, id = ''] = place.split(':');
        setPending(true);
        createSeatingPin(wedding.id, kind === 'table' ? { subject: who, tableId: id } : { subject: who, venueItemId: id })
          .then(async () => {
            await onSaved();
            onClose();
          })
          .catch((error: unknown) => {
            if (error instanceof ApiProblemError && error.code === 'SEATING_RULE_EXISTS') setErrors({ form: t('seatingAi.pin.exists') });
            else if (hasFieldCode(error, 'LIMIT_REACHED')) setErrors({ form: t('seatingAi.pin.limit', { max: PINS_MAX }) });
            else onActionError(error);
          })
          .finally(() => {
            setPending(false);
          });
      }}
    >
      <SubjectPicker
        label={t('seatingAi.pin.subject')}
        help={t('seatingAi.pick.oneSubject')}
        placeholder={t('seatingAi.pick.search')}
        groups={subjectGroups(t, choices, '')}
        value={subject}
        onChange={setSubject}
        error={errors.subject}
      />
      <SubjectPicker
        label={t('seatingAi.pin.place')}
        help={t('seatingAi.pin.placeHelp')}
        placeholder={t('seatingAi.pin.placeSearch')}
        groups={places}
        value={place}
        onChange={setPlace}
        error={errors.place}
      />
      <Preview text={preview} />
    </FormDialog>
  );
}

/** The free-text instructions (≤ 2,000), with the privacy hint always visible (D-102). */
function InstructionsBox({
  preferences,
  canEdit,
  refetch,
  notice,
  setNotice,
}: {
  preferences: SeatingPreferences;
  canEdit: boolean;
  refetch: () => Promise<unknown>;
  notice: string | undefined;
  setNotice: (notice: string | undefined) => void;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const queryClient = useQueryClient();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const headingId = useId();
  const [value, setValue] = useState(preferences.instructions ?? '');
  const [error, setError] = useState<string>();
  const [pending, setPending] = useState(false);
  const saved = preferences.instructions ?? '';
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2">
      <h3 id={headingId} className="text-lg font-semibold">
        {t('seatingAi.instructions.heading')}
      </h3>
      {canEdit ? (
        <>
          <TextAreaInput
            id="ai-instructions"
            label={t('seatingAi.instructions.label')}
            value={value}
            onChange={(next) => {
              setValue(next);
              setError(undefined);
              setNotice(undefined);
            }}
            maxLength={INSTRUCTIONS_MAX}
            error={error}
            help={t('seatingAi.instructions.privacy')}
            placeholder={t('seatingAi.instructions.placeholder')}
          />
          {value !== saved && <p className="text-sm text-warning-fg">{t('seatingAi.instructions.unsaved')}</p>}
          {notice !== undefined && (
            <p role="alert" className="text-warning-fg">
              {notice}
            </p>
          )}
          <Button
            isPending={pending}
            isDisabled={value === saved}
            onPress={() => {
              if (value.length > INSTRUCTIONS_MAX) {
                setError(t('fieldError.TOO_LONG_MAX', { max: INSTRUCTIONS_MAX }));
                return;
              }
              setNotice(undefined);
              setPending(true);
              updateSeatingPreferences(wedding.id, { instructions: value.trim() === '' ? null : value, version: preferences.version })
                .then((next) => {
                  queryClient.setQueryData(getGetSeatingPreferencesQueryKey(wedding.id), next);
                  announce(t('seatingAi.instructions.saved'));
                })
                .catch(async (caught: unknown) => {
                  if (caught instanceof ApiProblemError && caught.code === 'STALE_VERSION') {
                    // The refetch remounts this box (keyed by version) with the other person's text.
                    setNotice(t('seatingAi.instructions.stale'));
                    await refetch();
                  } else {
                    onActionError(caught);
                  }
                })
                .finally(() => {
                  setPending(false);
                });
            }}
            className={`${secondaryButton} self-start`}
          >
            {pending ? t('form.working') : t('seatingAi.instructions.save')}
          </Button>
        </>
      ) : (
        <p dir="auto" className="whitespace-pre-line text-fg-muted">
          {saved === '' ? t('seatingAi.instructions.empty') : saved}
        </p>
      )}
    </section>
  );
}
