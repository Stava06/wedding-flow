import { useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { Button, Dialog, Form, Heading, Modal, ModalOverlay } from 'react-aria-components';
import { createGuest, deleteGuest, eraseGuest, getGetGuestQueryKey, getGuest, updateGuest } from '../../api/generated/endpoints/guest/guest';
import type { HouseholdMemberDetail, RelationType, Tag } from '../../api/generated/model';
import { usePersonName } from '../../api/guests';
import { ApiProblemError } from '../../api/http/problem';
import { mapFieldErrors } from '../../api/problemMessages';
import { useRefresh } from '../../api/weddings';
import { dangerButton, primaryButton, secondaryButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { type SummaryItem, ErrorSummary } from '../../components/ErrorSummary';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { useToast } from '../../shell/Toasts';
import { useUnsavedChanges } from '../../shell/unsavedChanges';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { fieldDomId, GuestFields, GuestReadOnly, useFieldError } from './GuestFields';
import { ReadOnlyValue, TextInput } from '../../components/fields';
import {
  describeValues,
  emptyMember,
  type Errors,
  mayBringGuests,
  MEMBER_FIELDS,
  MEMBER_LIMITS,
  type MemberField,
  memberPatch,
  memberValues,
  toNewMember,
  validateMember,
  withMemberAgeGroup,
} from './guestForms';
import { ApplyToFamily, GuestLinksSection } from './GuestLinks';
import { ConflictNote } from './versionedForm';
import { ConflictBanner, useVersionedForm } from './versionedForm';

const FORM = 'guest';

/**
 * The guest side panel of the household editor (UX.md §6.6): create (`createGuest`, the household's
 * last name pre-filled, 3.3.7) or edit (`updateGuest` with `version`, 409 merge §8.1). At the bottom,
 * "Erase personal data…" (PRV-3, EDITOR+ on every status) and "Delete member…". Erased guests are
 * read-only except deletion (`ANONYMIZED`). VIEWERs see the values as text. D-106: an adult who
 * isn't a plus-one has "Guests this person may bring" (0–10), counted apart from the household's
 * pool; a solo guest's single allowance stays on the details form.
 */
export function GuestPanel({
  householdId,
  defaultLastName,
  guest,
  solo = false,
  tags,
  relationTypes = [],
  memberIds = [],
  broughtCount = 0,
  onClose,
}: {
  householdId: string;
  defaultLastName: string;
  /** Undefined: a new member. */
  guest: HouseholdMemberDetail | undefined;
  /**
   * The household is one person (D-112): a new member is "a family member", and the person's own
   * panel has no "Delete member…" (the page's "Delete guest…" deletes them with their invitation).
   */
  solo?: boolean;
  tags: readonly Tag[];
  /** D-116: the wedding's own relation types. */
  relationTypes?: readonly RelationType[];
  /** D-116: the household's members who aren't erased, for "Apply to the whole family". */
  memberIds?: readonly string[];
  /** D-106: the plus-ones this person already named (for the "remove them first" error). */
  broughtCount?: number;
  onClose: () => void;
}) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const toast = useToast();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const fieldError = useFieldError();
  const personName = usePersonName();
  const form = useVersionedForm(MEMBER_FIELDS, guest === undefined ? emptyMember(defaultLastName) : memberValues(guest), guest?.version ?? 0);
  const [errors, setErrors] = useState<Errors<MemberField>>({});
  const [summary, setSummary] = useState<SummaryItem[]>([]);
  const [pending, setPending] = useState(false);
  const [confirm, setConfirm] = useState<'delete' | 'erase'>();
  const [confirmPending, setConfirmPending] = useState(false);
  const summaryRef = useRef<HTMLHeadingElement>(null);
  const bannerRef = useRef<HTMLDivElement>(null);

  const anonymized = guest?.anonymized === true;
  const editable = permissions.canEdit && !anonymized;
  const name = guest === undefined ? '' : personName(guest);
  // A solo guest's allowance is the household's (details form); shown here only if already set.
  const ownAllowance = mayBringGuests(form.values.ageGroup, guest?.origin) && (!solo || form.base.plusOneAllowance !== '0');

  const label = (field: MemberField) => t(`guest.${field}`);

  useUnsavedChanges(() => (form.dirty ? describeValues(MEMBER_FIELDS, form.values, label) : undefined));
  const errorText = (field: MemberField, code: string | undefined) =>
    code === 'ALLOWANCE_BELOW_PLUS_ONES'
      ? t('guest.allowanceBelowPlusOnes', { name: form.values.firstName, count: broughtCount })
      : code === 'ADULTS_ONLY'
        ? t('guest.adultsOnly')
        : fieldError(code, MEMBER_LIMITS[field]);

  const showErrors = (next: Errors<MemberField>, other: SummaryItem[] = []) => {
    setErrors(next);
    const items: SummaryItem[] = [
      ...MEMBER_FIELDS.filter((field) => next[field] !== undefined).map((field) => ({
        fieldId: fieldDomId(FORM, field),
        label: label(field),
        message: errorText(field, next[field]) ?? '',
      })),
      ...other,
    ];
    setSummary(items);
    if (items.length > 0) requestAnimationFrame(() => summaryRef.current?.focus());
  };

  const afterWrite = () => {
    void refresh.wedding(wedding.id);
  };

  const onConflict = async () => {
    if (guest === undefined) return;
    try {
      const theirs = await queryClient.query({ queryKey: getGetGuestQueryKey(wedding.id, guest.id), queryFn: () => getGuest(wedding.id, guest.id), staleTime: 0 });
      form.merge(memberValues(theirs), theirs.version);
    } catch (error) {
      if (error instanceof ApiProblemError && error.status === 404) form.setBanner('deleted');
      else onActionError(error);
    }
    requestAnimationFrame(() => bannerRef.current?.focus());
  };

  const save = async () => {
    const found = validateMember(form.values, guest?.origin);
    if (Object.keys(found).length > 0) {
      showErrors(found);
      return;
    }
    if (Object.keys(form.conflicts).length > 0) {
      form.setBanner('conflicts');
      requestAnimationFrame(() => bannerRef.current?.focus());
      return;
    }
    showErrors({});
    setPending(true);
    try {
      if (guest === undefined) {
        const created = await createGuest(wedding.id, { ...toNewMember(form.values), householdId });
        toast('success', t('guest.added', { name: personName(created) }));
      } else {
        if (!form.dirty) {
          onClose();
          return;
        }
        const updated = await updateGuest(wedding.id, guest.id, memberPatch(form.base, form.values, form.version));
        form.reset(memberValues(updated), updated.version);
        toast('success', t('guest.saved', { name: personName(updated) }));
      }
      afterWrite();
      onClose();
    } catch (error) {
      if (error instanceof ApiProblemError && error.code === 'STALE_VERSION') {
        await onConflict();
      } else if (error instanceof ApiProblemError && error.code === 'CAPACITY_EXCEEDED') {
        showErrors({ needsSeat: 'CAPACITY_EXCEEDED' });
      } else if (error instanceof ApiProblemError && error.code === 'ALLOWANCE_BELOW_PLUS_ONES') {
        showErrors({ plusOneAllowance: 'ALLOWANCE_BELOW_PLUS_ONES' });
      } else if (error instanceof ApiProblemError && error.code === 'ANONYMIZED') {
        toast('error', t('guest.anonymizedError'));
        afterWrite();
        onClose();
      } else if (error instanceof ApiProblemError && error.status === 400) {
        const mapped = mapFieldErrors(error, MEMBER_FIELDS);
        if (mapped.bug) onActionError(error);
        showErrors(mapped.fields, mapped.other.map((item) => ({ fieldId: undefined, label: undefined, message: fieldError(item.code) ?? '' })));
      } else {
        onActionError(error);
      }
    } finally {
      setPending(false);
    }
  };

  const runConfirmed = async () => {
    if (guest === undefined || confirm === undefined) return;
    setConfirmPending(true);
    try {
      if (confirm === 'delete') {
        await deleteGuest(wedding.id, guest.id);
        announce(t('guest.deleted', { name }));
        toast('success', t('guest.deleted', { name }));
      } else {
        await eraseGuest(wedding.id, guest.id);
        toast('success', t('guest.erasedDone'));
      }
      afterWrite();
      setConfirm(undefined);
      onClose();
    } catch (error) {
      setConfirm(undefined);
      onActionError(error);
    } finally {
      setConfirmPending(false);
    }
  };

  const title = guest === undefined ? (solo ? t('guest.addFamilyTitle') : t('guest.addTitle')) : editable ? t('guest.editTitle', { name }) : name;

  return (
    <ModalOverlay
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      isDismissable={!pending}
      className="fixed inset-0 z-(--wf-z-dialog) flex justify-end bg-sunken/80"
    >
      <Modal className="h-full w-full max-w-narrow overflow-auto bg-canvas p-6 shadow-3">
        <Dialog className="flex flex-col gap-4 outline-none">
          <Heading slot="title" className="text-xl font-semibold">
            {title}
          </Heading>
          <div ref={bannerRef} tabIndex={-1}>
            <ConflictBanner
              banner={form.banner}
              texts={{ conflicts: t('guest.conflict.both'), merged: t('details.conflict.merged'), deleted: t('guest.conflict.deleted') }}
            />
          </div>
          {anonymized && <p className="rounded-md bg-surface p-3">{t('guest.anonymizedNote')}</p>}
          {editable && form.banner !== 'deleted' ? (
            <Form
              validationBehavior="aria"
              className="flex flex-col gap-4"
              onSubmit={(event) => {
                event.preventDefault();
                void save();
              }}
            >
              <ErrorSummary ref={summaryRef} items={summary} />
              <GuestFields
                form={FORM}
                values={form.values}
                errors={errors}
                tags={tags}
                relationTypes={relationTypes}
                onChange={(next) => {
                  form.setValues(withMemberAgeGroup({ ...form.values, ...next }));
                }}
                conflicts={form.conflicts}
                onResolve={form.resolve}
              />
              <RelationFollowsNote guest={guest} broughtCount={broughtCount} />
              {ownAllowance && (
                <>
                  <TextInput
                    id={fieldDomId(FORM, 'plusOneAllowance')}
                    value={form.values.plusOneAllowance}
                    onChange={(value) => {
                      form.setField('plusOneAllowance', value);
                    }}
                    error={errorText('plusOneAllowance', errors.plusOneAllowance)}
                    label={t('guest.plusOneAllowance')}
                    type="number"
                    inputMode="numeric"
                    help={t('guest.plusOneAllowanceHelp')}
                    required
                  />
                  <ConflictNote
                    theirs={form.conflicts.plusOneAllowance}
                    onResolve={(useTheirs) => {
                      form.resolve('plusOneAllowance', useTheirs);
                    }}
                  />
                </>
              )}
              <div className="flex flex-wrap justify-end gap-2">
                <Button slot="close" isDisabled={pending} className={secondaryButton}>
                  {t('dialog.cancel')}
                </Button>
                <Button type="submit" isPending={pending} className={primaryButton}>
                  {pending ? t('form.saving') : guest === undefined ? t('guest.add') : t('form.saveChanges')}
                </Button>
              </div>
            </Form>
          ) : (
            <>
              {!anonymized && <GuestReadOnly values={form.values} tags={tags} relationTypes={relationTypes} />}
              {!anonymized && <RelationFollowsNote guest={guest} broughtCount={broughtCount} />}
              {!anonymized && ownAllowance && (
                <dl>
                  <ReadOnlyValue label={t('guest.plusOneAllowance')} value={form.values.plusOneAllowance} />
                </dl>
              )}
              <div className="flex justify-end">
                <Button slot="close" className={secondaryButton}>
                  {t('dialog.close')}
                </Button>
              </div>
            </>
          )}
          {guest !== undefined && editable && form.banner !== 'deleted' && !form.dirty && <ApplyToFamily memberIds={memberIds} values={form.base} />}
          {guest !== undefined && !anonymized && <GuestLinksSection guestId={guest.id} guestName={name} canEdit={editable} />}
          {guest !== undefined && (permissions.canErase || permissions.canEdit) && (
            <div className="flex flex-wrap gap-2 border-t border-line-subtle pt-4">
              {permissions.canErase && !anonymized && (
                <Button
                  onPress={() => {
                    setConfirm('erase');
                  }}
                  className={secondaryButton}
                >
                  {t('guest.erase')}
                </Button>
              )}
              {permissions.canEdit && !solo && (
                <Button
                  onPress={() => {
                    setConfirm('delete');
                  }}
                  className={dangerButton}
                >
                  {t('guest.delete')}
                </Button>
              )}
            </div>
          )}
          <ConfirmDialog
            isOpen={confirm !== undefined}
            onOpenChange={(open) => {
              if (!open) setConfirm(undefined);
            }}
            title={confirm === 'erase' ? t('guest.eraseTitle', { name }) : t('guest.deleteTitle', { name })}
            confirmLabel={confirm === 'erase' ? t('guest.eraseConfirm') : t('guest.deleteConfirm')}
            onConfirm={() => void runConfirmed()}
            pending={confirmPending}
          >
            <p>{confirm === 'erase' ? (solo ? t('guest.eraseBodySolo') : t('guest.eraseBody')) : t('guest.deleteBody')}</p>
          </ConfirmDialog>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
}

/**
 * D-122 (GST-16): plus-ones share their host's relation. On a guest who brought plus-ones, that
 * their plus-ones follow; on a plus-one with a host, whose values it follows.
 */
function RelationFollowsNote({ guest, broughtCount }: { guest: HouseholdMemberDetail | undefined; broughtCount: number }) {
  const { t, rich } = useI18n();
  if (guest === undefined || guest.anonymized) return null;
  if (guest.origin === 'PLUS_ONE' && guest.broughtByName != null) {
    return <p className="text-sm text-fg-muted">{rich('guest.relationSameAsHost', { name: guest.broughtByName })}</p>;
  }
  if (broughtCount > 0) {
    return <p className="text-sm text-fg-muted">{t('guest.relationPlusOnesFollow')}</p>;
  }
  return null;
}
