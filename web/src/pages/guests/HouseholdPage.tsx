import { useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { Button, Form } from 'react-aria-components';
import { Link, useNavigate, useParams } from 'react-router';
import {
  deleteHousehold,
  getGetHouseholdQueryKey,
  getHousehold,
  updateHousehold,
  useGetHousehold,
  useListGuests,
  useListRelationTypes,
  useListTags,
} from '../../api/generated/endpoints/guest/guest';
import type { HouseholdDetail, HouseholdMemberDetail } from '../../api/generated/model';
import { GUEST_POLL_MS, usePersonName } from '../../api/guests';
import { ApiProblemError } from '../../api/http/problem';
import { mapFieldErrors } from '../../api/problemMessages';
import { useRefresh, weddingPath } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { dangerButton, primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { breadcrumbLinkClass, breadcrumbListClass } from '../../components/BackLink';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { sectionCardClass, sectionHelpClass, sectionTitleClass, tableCellClass, tableClass, tableHeadCellClass, tableHeadRowClass } from '../../components/surfaces';
import { type SummaryItem, ErrorSummary } from '../../components/ErrorSummary';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { NotFoundPage } from '../NotFoundPage';
import { HouseholdInvitation } from '../invitations/HouseholdInvitation';
import { useInvitationActions } from '../invitations/InvitationActions';
import { Page } from '../../shell/Page';
import { useToast } from '../../shell/Toasts';
import { useUnsavedChanges } from '../../shell/unsavedChanges';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { fieldDomId, HouseholdFields, HouseholdReadOnly, useFieldError, useRelationText } from './GuestFields';
import { GuestPanel } from './GuestPanel';
import { HouseholdRelationSection } from './HouseholdRelationSection';
import { BroughtBy, RsvpBadge, SeatingBadge } from './guestBadges';
import {
  describeValues,
  type Errors,
  HOUSEHOLD_FIELDS,
  HOUSEHOLD_LIMITS,
  type HouseholdField,
  householdPatch,
  householdValues,
  isSolo,
  validateHousehold,
} from './guestForms';
import { ConflictBanner, useVersionedForm } from './versionedForm';

const FORM = 'household';

export function Breadcrumbs({ items }: { items: { label: string; to?: string }[] }) {
  const { t } = useI18n();
  return (
    <nav aria-label={t('breadcrumbs')}>
      <ol className={breadcrumbListClass}>
        {items.map((item, index) => (
          <li key={`${item.label}-${String(index)}`} className="flex min-w-0 items-center gap-2">
            {index > 0 && (
              <span aria-hidden="true" className="text-line-strong">
                ›
              </span>
            )}
            {item.to === undefined ? (
              <span aria-current="page" dir="auto" className="truncate text-fg">
                {item.label}
              </span>
            ) : (
              <Link to={item.to} className={breadcrumbLinkClass}>
                <span dir="auto">{item.label}</span>
              </Link>
            )}
          </li>
        ))}
      </ol>
    </nav>
  );
}

/** Household details (`updateHousehold` with `version`; 409 merge, §8.1; allowance error, §6.6). */
function DetailsForm({ household, solo }: { household: HouseholdDetail; solo: boolean }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const fieldError = useFieldError();
  const form = useVersionedForm(HOUSEHOLD_FIELDS, householdValues(household), household.version);
  const [errors, setErrors] = useState<Errors<HouseholdField>>({});
  const [summary, setSummary] = useState<SummaryItem[]>([]);
  const [pending, setPending] = useState(false);
  const summaryRef = useRef<HTMLHeadingElement>(null);
  const bannerRef = useRef<HTMLDivElement>(null);
  const label = (field: HouseholdField) =>
    solo && field === 'displayName' ? t('household.soloDisplayName') : solo && field === 'contactEmail' ? t('household.soloContactEmail') : solo && field === 'contactPhone' ? t('household.soloContactPhone') : solo && field === 'plusOneAllowance' ? t('household.soloPlusOneAllowance') : t(`household.${field}`);

  // A partner's save while this form is clean: take it silently (a dirty form merges on 409).
  if (!form.dirty && Object.keys(form.conflicts).length === 0 && form.banner === undefined && household.version !== form.version) {
    form.reset(householdValues(household), household.version);
  }

  useUnsavedChanges(() => (form.dirty ? describeValues(HOUSEHOLD_FIELDS, form.values, label) : undefined));

  const showErrors = (next: Errors<HouseholdField>, other: SummaryItem[] = []) => {
    setErrors(next);
    const items: SummaryItem[] = [
      ...HOUSEHOLD_FIELDS.filter((field) => next[field] !== undefined).map((field) => ({
        fieldId: fieldDomId(FORM, field),
        label: label(field),
        message: fieldError(next[field], HOUSEHOLD_LIMITS[field]) ?? '',
      })),
      ...other,
    ];
    setSummary(items);
    if (items.length > 0) requestAnimationFrame(() => summaryRef.current?.focus());
  };

  const save = async () => {
    const found = validateHousehold(form.values);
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
    if (!form.dirty) return;
    setPending(true);
    try {
      const updated = await updateHousehold(wedding.id, household.id, householdPatch(form.base, form.values, form.version));
      form.reset(householdValues(updated), updated.version);
      toast('success', solo ? t('household.soloSaved') : t('household.saved'));
      void refresh.wedding(wedding.id);
    } catch (error) {
      if (error instanceof ApiProblemError && error.code === 'STALE_VERSION') {
        try {
          const theirs = await queryClient.query({
            queryKey: getGetHouseholdQueryKey(wedding.id, household.id),
            queryFn: () => getHousehold(wedding.id, household.id),
            staleTime: 0,
          });
          form.merge(householdValues(theirs), theirs.version);
        } catch (refetch) {
          if (refetch instanceof ApiProblemError && refetch.status === 404) form.setBanner('deleted');
          else onActionError(refetch);
        }
        requestAnimationFrame(() => bannerRef.current?.focus());
      } else if (error instanceof ApiProblemError && error.code === 'ALLOWANCE_BELOW_PLUS_ONES') {
        showErrors({ plusOneAllowance: 'ALLOWANCE_BELOW_PLUS_ONES' });
      } else if (error instanceof ApiProblemError && error.status === 400) {
        const mapped = mapFieldErrors(error, HOUSEHOLD_FIELDS);
        if (mapped.bug) onActionError(error);
        showErrors(mapped.fields, mapped.other.map((item) => ({ fieldId: undefined, label: undefined, message: fieldError(item.code) ?? '' })));
      } else {
        onActionError(error);
      }
    } finally {
      setPending(false);
    }
  };

  return (
    <Form
      validationBehavior="aria"
      className="flex max-w-narrow flex-col gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        void save();
      }}
    >
      <div ref={bannerRef} tabIndex={-1}>
        <ConflictBanner
          banner={form.banner}
          texts={{
            conflicts: solo ? t('household.conflict.bothSolo') : t('household.conflict.both'),
            merged: t('details.conflict.merged'),
            deleted: solo ? t('household.conflict.deletedSolo') : t('household.conflict.deleted'),
          }}
        />
      </div>
      <ErrorSummary ref={summaryRef} items={summary} />
      <HouseholdFields
        form={FORM}
        values={form.values}
        errors={errors}
        onChange={(field, value) => {
          form.setField(field, value);
          setErrors((current) => ({ ...current, [field]: undefined }));
        }}
        conflicts={form.conflicts}
        onResolve={form.resolve}
        solo={solo}
      />
      <div className="flex flex-wrap gap-2">
        <Button type="submit" isPending={pending} isDisabled={form.banner === 'deleted'} className={primaryButton}>
          {pending ? t('form.saving') : t('form.saveChanges')}
        </Button>
        {form.dirty && (
          <Button
            onPress={() => {
              form.reset(householdValues(household), household.version);
              showErrors({});
            }}
            className={secondaryButton}
          >
            {t('dialog.cancel')}
          </Button>
        )}
      </div>
    </Form>
  );
}

/**
 * The household editor (`/weddings/:wid/households/:hid`, UX.md §6.6): details, the members with
 * their RSVP and seat (from `listGuests?householdId=`, joined by id), the guest side panel, and
 * "Delete household…", and the invitation section (slice 7.4). VIEWERs see everything as text.
 * D-112: a household of one shows just the person (a solo guest): "Invitation details", "Guest",
 * "Add a family member" (which turns it into a family) and "Delete guest…", never "household".
 */
export function HouseholdPage() {
  const { t } = useI18n();
  const { householdId = '' } = useParams();
  const { wedding, permissions } = useCurrentWedding();
  const navigate = useNavigate();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const enumLabel = useEnumLabel();
  const personName = usePersonName();
  const [panel, setPanel] = useState<{ guest: HouseholdMemberDetail | undefined } | undefined>();
  const [deleting, setDeleting] = useState(false);
  const [deletePending, setDeletePending] = useState(false);
  const invitationActions = useInvitationActions();
  // Polling pauses while the guest panel or an invitation dialog is open (UX.md §4).
  const paused = panel !== undefined || invitationActions.active;
  const household = useGetHousehold(wedding.id, householdId, { query: { refetchInterval: paused ? false : GUEST_POLL_MS } });
  const states = useListGuests(wedding.id, { householdId: [householdId], size: 100 }, { query: { refetchInterval: paused ? false : GUEST_POLL_MS } });
  const tags = useListTags(wedding.id);
  const relationTypes = useListRelationTypes(wedding.id);
  const relationText = useRelationText();

  if (household.isError && household.error instanceof ApiProblemError && household.error.status === 404) return <NotFoundPage />;
  if (household.isError && household.data === undefined) {
    return (
      <Page titleKey="household.title">
        <ErrorPanel error={household.error} onRetry={() => void household.refetch()} />
      </Page>
    );
  }
  const data = household.data;
  if (data === undefined) {
    return (
      <Page titleKey="household.title">
        <p aria-busy="true" className="text-fg-muted">
          {t('household.loading')}
        </p>
      </Page>
    );
  }

  const stateOf = new Map((states.data?.items ?? []).map((item) => [item.id, item]));
  const editable = permissions.canEdit && !data.anonymized;
  const displayName = data.anonymized ? t('household.erased') : data.displayName;
  const solo = !data.anonymized && isSolo(data.members.length);

  const confirmDelete = async () => {
    setDeletePending(true);
    try {
      await deleteHousehold(wedding.id, data.id);
      toast('success', t('household.deleted', { name: displayName }));
      void refresh.wedding(wedding.id);
      void navigate(weddingPath(wedding.id, 'guests'));
    } catch (error) {
      setDeleting(false);
      onActionError(error);
    } finally {
      setDeletePending(false);
    }
  };

  return (
    <Page
      titleKey="household.title"
      title={displayName}
      back={<Breadcrumbs items={[{ label: t('guests.title'), to: weddingPath(wedding.id, 'guests') }, { label: displayName }]} />}
    >
      <section aria-labelledby="household-details" className={sectionCardClass}>
        <h2 id="household-details" className={sectionTitleClass}>
          {solo ? t('household.soloDetails') : t('household.details')}
        </h2>
        {data.anonymized && <p className="rounded-md bg-surface p-3">{t('household.anonymizedNote')}</p>}
        {editable ? <DetailsForm key={data.id} household={data} solo={solo} /> : <HouseholdReadOnly values={householdValues(data)} solo={solo} />}
      </section>

      {!solo && !data.anonymized && <HouseholdRelationSection householdId={data.id} members={data.members} relationTypes={relationTypes.data ?? []} editable={editable} />}

      <section aria-labelledby="household-members" className={sectionCardClass}>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2 id="household-members" className={sectionTitleClass}>
            {solo ? t('household.soloMember') : t('household.members', { count: data.members.length })}
          </h2>
          {editable && (
            <Button
              onPress={() => {
                setPanel({ guest: undefined });
              }}
              className={secondaryButton}
            >
              {solo ? t('household.addFamilyMember') : t('household.addMember')}
            </Button>
          )}
        </div>
        {solo && editable && <p className={sectionHelpClass}>{t('household.soloHelp')}</p>}
        {data.members.length === 0 ? (
          <p className="text-fg-muted">{t('household.noMembers')}</p>
        ) : (
          <div className="relative -mx-4 overflow-x-auto sm:-mx-6">
            {/* The cells' outer padding matches the card's, so the table lines up with the section title. */}
            <table className={`${tableClass} [&_th]:whitespace-nowrap sm:[&_tr>*:first-child]:ps-6 sm:[&_tr>*:last-child]:pe-6`}>
              <caption className="sr-only">{solo ? t('household.soloCaption', { name: displayName }) : t('household.membersCaption', { name: displayName })}</caption>
              <thead>
                <tr className={tableHeadRowClass}>
                  <th scope="col" className={tableHeadCellClass}>{t('guests.col.name')}</th>
                  <th scope="col" className={tableHeadCellClass}>{t('guests.col.ageGroup')}</th>
                  <th scope="col" className={tableHeadCellClass}>{t('household.col.seat')}</th>
                  <th scope="col" className={tableHeadCellClass}>{t('guests.col.relation')}</th>
                  <th scope="col" className={tableHeadCellClass}>{t('guests.col.rsvp')}</th>
                  <th scope="col" className={tableHeadCellClass}>{t('guests.col.seating')}</th>
                  <th scope="col" className={tableHeadCellClass}>{t('guests.col.origin')}</th>
                  <th scope="col" className={tableHeadCellClass}>
                    <span className="sr-only">{t('household.col.actions')}</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {data.members.map((member) => {
                  const name = personName(member);
                  const state = stateOf.get(member.id);
                  const rsvp = member.rsvp === null ? 'NO_ANSWER' : member.rsvp.attending ? 'ATTENDING' : 'DECLINED';
                  return (
                    <tr key={member.id} className="border-b border-line-subtle last:border-b-0">
                      <th scope="row" className={`${tableCellClass} text-start font-medium`}>
                        <span dir="auto">{name}</span>
                        <BroughtBy name={member.broughtByName} />
                      </th>
                      <td className={tableCellClass}>{enumLabel('ageGroup', member.ageGroup)}</td>
                      <td className={tableCellClass}>{member.needsSeat ? t('form.yes') : t('form.no')}</td>
                      <td className={`${tableCellClass} text-sm`}>
                        <span dir="auto">{relationText(member) || '—'}</span>
                      </td>
                      <td className={tableCellClass}>
                        <RsvpBadge status={state?.rsvpStatus ?? rsvp} />
                      </td>
                      <td className={tableCellClass}>{state === undefined ? '—' : <SeatingBadge seating={state.seating} tableName={state.tableName} tableNumber={state.tableNumber} />}</td>
                      <td className={`${tableCellClass} text-sm`}>{enumLabel('origin', member.origin)}</td>
                      <td className={tableCellClass}>
                        <Button
                          aria-label={t(editable && !member.anonymized ? 'household.editMember' : 'household.viewMember', { name })}
                          onPress={() => {
                            setPanel({ guest: member });
                          }}
                          className={rowButton}
                        >
                          {editable && !member.anonymized ? t('household.edit') : t('household.view')}
                        </Button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <HouseholdInvitation
        householdId={data.id}
        anonymized={data.anonymized}
        paused={paused}
        open={invitationActions.open}
        solo={solo}
        householdOnly={data.members
          .filter((member) => !member.anonymized && (member.ageGroup !== 'ADULT' || member.origin === 'PLUS_ONE'))
          .map((member) => ({ id: member.id, name: personName(member) }))}
      />

      {permissions.canEdit && (
        <section aria-labelledby="household-more" className="flex flex-col items-start gap-3 rounded-lg border border-line-subtle p-4 sm:p-6">
          <h2 id="household-more" className={sectionTitleClass}>
            {t('household.more')}
          </h2>
          <Button
            onPress={() => {
              setDeleting(true);
            }}
            className={dangerButton}
          >
            {solo ? t('household.soloDelete') : t('household.delete')}
          </Button>
        </section>
      )}

      {panel !== undefined && (
        <GuestPanel
          householdId={data.id}
          defaultLastName={data.members.find((member) => !member.anonymized && member.lastName !== null)?.lastName ?? ''}
          guest={panel.guest}
          solo={solo}
          tags={tags.data ?? []}
          relationTypes={relationTypes.data ?? []}
          memberIds={data.members.filter((member) => !member.anonymized).map((member) => member.id)}
          broughtCount={panel.guest === undefined ? 0 : data.members.filter((member) => member.broughtByGuestId === panel.guest?.id).length}
          onClose={() => {
            setPanel(undefined);
          }}
        />
      )}

      {invitationActions.element}

      <ConfirmDialog
        isOpen={deleting}
        onOpenChange={setDeleting}
        title={solo ? t('household.soloDeleteTitle', { name: displayName }) : t('household.deleteTitle', { name: displayName, count: data.members.length })}
        confirmLabel={solo ? t('household.soloDeleteConfirm') : t('household.deleteConfirm')}
        onConfirm={() => void confirmDelete()}
        pending={deletePending}
      >
        <p>{solo ? t('household.soloDeleteBody') : t('household.deleteBody')}</p>
      </ConfirmDialog>
    </Page>
  );
}
