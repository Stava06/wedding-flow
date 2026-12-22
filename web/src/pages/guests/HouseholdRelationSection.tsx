import { useState } from 'react';
import { Button, Form } from 'react-aria-components';
import { getHousehold, useBulkSetGuestRelations } from '../../api/generated/endpoints/guest/guest';
import type { BulkSetRelationsRequest, HouseholdMemberDetail, RelationType } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { useRefresh } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { primaryButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { RadioChoice, ReadOnlyValue, SelectField } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { useRelationOptions } from './GuestFields';
import { CLOSENESS, type Closeness, relationFields, relationValue, SIDES, type Side } from './guestForms';
import { sectionCardClass, sectionHelpClass, sectionTitleClass } from '../../components/surfaces';

/** The members' current value differs: "Mixed", left as it is unless the couple picks a value. */
const MIXED = '__mixed';

type Values = { side: string; relation: string; closeness: string };
type Part = keyof Values;
const PARTS: readonly Part[] = ['side', 'relation', 'closeness'];

/** Each part's common value over the members, or {@link MIXED} when they differ. */
export function commonValues(members: readonly HouseholdMemberDetail[]): Values {
  const common = (value: (member: HouseholdMemberDetail) => string) => {
    const values = new Set(members.map(value));
    const [only] = values;
    return values.size === 1 && only !== undefined ? only : MIXED;
  };
  return {
    side: common((member) => member.side ?? ''),
    relation: common((member) => relationValue(member)),
    closeness: common((member) => member.closeness ?? ''),
  };
}

/** The live members and each one's values, in id order: what a save is decided on. */
function membersSignature(members: readonly HouseholdMemberDetail[]): string {
  return JSON.stringify(
    members
      .filter((member) => !member.anonymized)
      .map((member) => [member.id, member.side ?? '', relationValue(member), member.closeness ?? ''])
      .sort(([a], [b]) => (a ?? '').localeCompare(b ?? '')),
  );
}

/**
 * The household's relation (D-122 (b)): side, relation (or one of the couple's relation types) and
 * closeness for every member at once, through `bulkSetGuestRelations` (no household-level field).
 * Each part shows the members' common value, or "Mixed". Saving sends only the parts changed; when
 * a changed part was mixed, a confirmation first. The endpoint takes no versions (D-116), so the
 * household is read again just before: if a member moved, was erased or added, or a value changed
 * since the page loaded, nothing is sent and the section shows the current members. Plus-ones follow their host on the server (D-122).
 * VIEWERs (or an erased household) see the values as text.
 */
export function HouseholdRelationSection({
  householdId,
  members,
  relationTypes,
  editable,
}: {
  householdId: string;
  members: readonly HouseholdMemberDetail[];
  relationTypes: readonly RelationType[];
  editable: boolean;
}) {
  const { t } = useI18n();
  const enumLabel = useEnumLabel();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const bulk = useBulkSetGuestRelations();
  const relationOptions = useRelationOptions(relationTypes);
  const live = members.filter((member) => !member.anonymized);
  const base = commonValues(live);
  const signature = JSON.stringify(base);
  const [values, setValues] = useState<Values>(base);
  const [seen, setSeen] = useState(signature);
  const [confirm, setConfirm] = useState(false);
  const [error, setError] = useState<string>();
  const [checking, setChecking] = useState(false);

  // The page's data refreshed (this save, an edit in the guest panel, a co-owner): start again from
  // it. A "members changed" notice stays until the next save.
  if (seen !== signature) {
    setSeen(signature);
    setValues(base);
  }

  if (live.length === 0) return null;

  const mixed = { id: MIXED, label: t('householdRelation.mixed') };
  const notSet = { id: '', label: t('form.notSet') };
  const withMixed = (part: Part) => (base[part] === MIXED ? [mixed] : []);
  const changed = PARTS.filter((part) => values[part] !== base[part]);
  const replacesMixed = changed.some((part) => base[part] === MIXED);

  const label = (part: Part, value: string) => {
    if (value === MIXED) return t('householdRelation.mixed');
    if (value === '') return t('form.notSet');
    if (part === 'relation') return relationOptions.find((option) => option.id === value)?.label ?? value;
    return enumLabel(part, value);
  };

  const showChanged = () => {
    setError(t('householdRelation.stale'));
    void refresh.wedding(wedding.id);
  };

  /** Reads the household again: false (and the notice) when its members or their values changed meanwhile. */
  const stillCurrent = async (): Promise<boolean> => {
    setChecking(true);
    let fresh;
    try {
      fresh = await getHousehold(wedding.id, householdId);
    } catch (failure) {
      onActionError(failure);
      return false;
    } finally {
      setChecking(false);
    }
    if (membersSignature(fresh.members) !== membersSignature(members)) {
      showChanged();
      return false;
    }
    return true;
  };

  const submit = async () => {
    if (changed.length === 0 || checking) return;
    setError(undefined);
    if (!(await stillCurrent())) return;
    if (replacesMixed) setConfirm(true);
    else save();
  };

  /** The confirmation may stay open a while, so the household is read again before the save. */
  const confirmed = async () => {
    if (checking) return;
    if (await stillCurrent()) save();
    else setConfirm(false);
  };

  const save = () => {
    const data: BulkSetRelationsRequest = { guestIds: live.map((member) => member.id) };
    if (changed.includes('side')) data.side = values.side === '' ? null : (values.side as Side);
    if (changed.includes('closeness')) data.closeness = values.closeness === '' ? null : (values.closeness as Closeness);
    if (changed.includes('relation')) {
      const fields = relationFields(values.relation);
      if (fields.relationTypeId !== null) data.relationTypeId = fields.relationTypeId;
      else data.relation = fields.relation;
    }
    bulk.mutate(
      { weddingId: wedding.id, data },
      {
        onSuccess: () => {
          setConfirm(false);
          toast('success', t('householdRelation.saved', { count: data.guestIds.length }));
          void refresh.wedding(wedding.id);
        },
        onError: (failure) => {
          setConfirm(false);
          // A member was erased (409 `anonymized`), or deleted or moved to another household (404),
          // between the check and the save: show the current members and their values.
          if (failure instanceof ApiProblemError && (failure.code === 'ANONYMIZED' || failure.code === 'NOT_FOUND')) {
            showChanged();
          } else {
            onActionError(failure);
          }
        },
      },
    );
  };

  return (
    <section aria-labelledby="household-relation" className={sectionCardClass}>
      <h2 id="household-relation" className={sectionTitleClass}>
        {t('householdRelation.title')}
      </h2>
      {editable ? (
        <Form
          validationBehavior="aria"
          className="flex flex-col gap-4"
          onSubmit={(event) => {
            event.preventDefault();
            void submit();
          }}
        >
          <p className={sectionHelpClass}>{t('householdRelation.help', { count: live.length })}</p>
          {error !== undefined && (
            <p role="alert" className="text-danger-fg">
              {error}
            </p>
          )}
          <RadioChoice
            id="household-relation-side"
            label={t('guest.side')}
            value={values.side}
            onChange={(side) => {
              setValues({ ...values, side });
            }}
            choices={[...withMixed('side'), notSet, ...SIDES.map((side) => ({ id: side, label: enumLabel('side', side) }))]}
          />
          <div className="max-w-narrow">
          <SelectField
            id="household-relation-relation"
            label={t('guest.relation')}
            value={values.relation}
            onChange={(relation) => {
              setValues({ ...values, relation });
            }}
            options={[...withMixed('relation'), ...relationOptions]}
          />
          </div>
          <RadioChoice
            id="household-relation-closeness"
            label={t('guest.closeness')}
            value={values.closeness}
            onChange={(closeness) => {
              setValues({ ...values, closeness });
            }}
            choices={[...withMixed('closeness'), notSet, ...CLOSENESS.map((closeness) => ({ id: closeness, label: enumLabel('closeness', closeness) }))]}
          />
          <div className="flex justify-end border-t border-line-subtle pt-4">
            <Button type="submit" isDisabled={changed.length === 0} isPending={checking || (bulk.isPending && !confirm)} className={primaryButton}>
              {t('householdRelation.save')}
            </Button>
          </div>
        </Form>
      ) : (
        <dl className="flex flex-col gap-2">
          {PARTS.map((part) => (
            <ReadOnlyValue key={part} label={t(`guest.${part}`)} value={label(part, base[part])} />
          ))}
        </dl>
      )}
      <ConfirmDialog
        isOpen={confirm}
        onOpenChange={(open) => {
          if (!open) setConfirm(false);
        }}
        title={t('householdRelation.confirmTitle')}
        confirmLabel={t('householdRelation.save')}
        onConfirm={() => {
          void confirmed();
        }}
        destructive={false}
        pending={checking || bulk.isPending}
      >
        <p>{t('householdRelation.confirmBody', { count: live.length })}</p>
      </ConfirmDialog>
    </section>
  );
}
