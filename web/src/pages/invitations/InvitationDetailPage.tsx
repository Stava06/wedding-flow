import { useState } from 'react';
import { BackLink } from '../../components/BackLink';
import { Button } from 'react-aria-components';
import { Link, useParams } from 'react-router';
import { useGetHousehold } from '../../api/generated/endpoints/guest/guest';
import { useGetInvitation, useListRsvpSubmissions } from '../../api/generated/endpoints/invitation/invitation';
import { useListMealOptions } from '../../api/generated/endpoints/wedding/wedding';
import type { RsvpSubmissionChange, RsvpSubmissionView } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { INVITATION_POLL_MS } from '../../api/invitations';
import { weddingPath } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { linkClass, rowButton } from '../../components/buttons';
import { cardClass } from '../../components/surfaces';
import { useI18n } from '../../i18n/I18nProvider';
import { formatInstantDateTime } from '../../i18n/format';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { Page } from '../../shell/Page';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { NotFoundPage } from '../NotFoundPage';
import { FailureNote, InvitationStateBadge, LinksDeadNotice, useInstantDate, useInvitationActions } from './InvitationActions';
import { isSolo } from '../guests/guestForms';
import { RecordAnswerDialog } from './RecordAnswerDialog';

const HISTORY_PAGE_SIZE = 20;

/**
 * An invitation's detail (`/invitations/:invitationId`, UX.md §6.9 "Detail panel"): the state and
 * its timestamps in the wedding's zone, and the RSVP history (`listRsvpSubmissions`, RSVP-9), newest
 * first: "5 June 14:02 · link version 1 · Ruth: attending → not attending; Dan: meal Fish →
 * Vegetarian". Guest ids are resolved from the household; an id with no current guest is "a former
 * member". Scrubbed entries (PRV-3): "Details removed (erasure)". Every role may read it; a VIEWER
 * gets no dietary notes (the server leaves them out, D-67). Each entry says who entered it: "Answered
 * by the guest" or "Recorded by <member>" (D-125). EDITOR+ get "Record answer…" here (D-125).
 */
export function InvitationDetailPage() {
  const { t } = useI18n();
  const { invitationId = '' } = useParams();
  const { wedding, permissions } = useCurrentWedding();
  const actions = useInvitationActions();
  const [recording, setRecording] = useState(false);
  const instantDate = useInstantDate();
  const invitation = useGetInvitation(wedding.id, invitationId, { query: { refetchInterval: actions.active ? false : INVITATION_POLL_MS } });
  const data = invitation.data;

  if (invitation.isError && invitation.error instanceof ApiProblemError && invitation.error.status === 404) return <NotFoundPage />;

  return (
    <Page
      titleKey="invitation.title"
      title={data === undefined ? undefined : t('invitation.titleFor', { name: data.householdName })}
      back={<BackLink to={weddingPath(wedding.id, 'invitations')}>{t('invitation.back')}</BackLink>}
    >
      {invitation.isError && data === undefined ? (
        <ErrorPanel error={invitation.error} onRetry={() => void invitation.refetch()} />
      ) : data === undefined ? (
        <p aria-busy="true" className="text-fg-muted">
          {t('invitations.loading')}
        </p>
      ) : (
        <>
          <section aria-labelledby="invitation-state" className={`${cardClass} flex flex-col gap-3 p-5`}>
            <h2 id="invitation-state" className="text-lg font-medium">
              {t('invitation.timeline')}
            </h2>
            <LinksDeadNotice />
            <div>
              <InvitationStateBadge state={data.displayState} />
            </div>
            <FailureNote
              invitation={data}
              onRegenerate={() => {
                actions.open({ kind: 'regenerate', invitation: data });
              }}
            />
            <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-2 text-sm">
              <dt className="text-fg-muted">{t('invitations.col.lastSent')}</dt>
              <dd>{instantDate(data.lastSentAt)}</dd>
              <dt className="text-fg-muted">{t('invitation.opened')}</dt>
              <dd>{instantDate(data.firstOpenedAt)}</dd>
              <dt className="text-fg-muted">{t('invitations.col.responded')}</dt>
              <dd>{instantDate(data.lastRespondedAt)}</dd>
              {data.revokedAt !== null && (
                <>
                  <dt className="text-fg-muted">{t('invitation.revoked')}</dt>
                  <dd>{instantDate(data.revokedAt)}</dd>
                </>
              )}
              <dt className="text-fg-muted">{t('invitation.generation')}</dt>
              <dd>{t('invitation.generationValue', { generation: data.tokenGeneration })}</dd>
            </dl>
            <p>
              <Link to={weddingPath(wedding.id, `households/${data.householdId}`)} className={linkClass}>
                {isSolo(data.memberCount) ? t('invitations.action.guest') : t('invitations.action.household')}
              </Link>
            </p>
            {permissions.canRecordAnswers && !data.anonymized && (
              <div>
                <Button
                  className={rowButton}
                  onPress={() => {
                    setRecording(true);
                  }}
                >
                  {t('recordAnswer.action')}
                </Button>
              </div>
            )}
          </section>
          <RsvpHistory invitationId={data.id} householdId={data.householdId} />
        </>
      )}
      {actions.element}
      {recording && data !== undefined && (
        <RecordAnswerDialog
          invitationId={data.id}
          onClose={() => {
            setRecording(false);
          }}
        />
      )}
    </Page>
  );
}

function RsvpHistory({ invitationId, householdId }: { invitationId: string; householdId: string }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const [page, setPage] = useState(0);
  const history = useListRsvpSubmissions(wedding.id, invitationId, { page, size: HISTORY_PAGE_SIZE });
  const { describe, personName } = useChangeText(householdId);
  const items = history.data?.items ?? [];
  const pageCount = Math.max(1, Math.ceil((history.data?.totalItems ?? 0) / HISTORY_PAGE_SIZE));

  return (
    <section aria-labelledby="invitation-history" className="flex flex-col gap-3">
      <h2 id="invitation-history" className="text-lg font-medium">
        {t('invitation.history.title')}
      </h2>
      {history.isError && history.data === undefined ? (
        <ErrorPanel error={history.error} onRetry={() => void history.refetch()} />
      ) : history.data === undefined ? (
        <p aria-busy="true" className="text-fg-muted">
          {t('invitation.history.loading')}
        </p>
      ) : items.length === 0 ? (
        <p>{t('invitation.history.empty')}</p>
      ) : (
        <>
          <ol className="ms-2 flex flex-col border-s border-line">
            {items.map((entry) => (
              <HistoryEntry key={entry.id} entry={entry} describe={describe} personName={personName} />
            ))}
          </ol>
          {pageCount > 1 && (
            <nav aria-label={t('invitation.history.pagination')} className="flex flex-wrap items-center gap-2">
              <Button isDisabled={page === 0} onPress={() => { setPage(page - 1); }} className={rowButton}>
                {t('guests.previous')}
              </Button>
              <span>{t('guests.pageOf', { current: page + 1, pages: pageCount })}</span>
              <Button isDisabled={page + 1 >= pageCount} onPress={() => { setPage(page + 1); }} className={rowButton}>
                {t('guests.next')}
              </Button>
            </nav>
          )}
        </>
      )}
    </section>
  );
}

function HistoryEntry({
  entry,
  describe,
  personName,
}: {
  entry: RsvpSubmissionView;
  describe: (change: RsvpSubmissionChange) => string;
  personName: (guestId: string) => string;
}) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  return (
    // A timeline: a dot on the line per saved answer, newest first.
    <li className="relative flex flex-col gap-1 pb-5 ps-6 last:pb-0">
      <span aria-hidden="true" className="absolute -start-[5px] top-[9px] size-[9px] rounded-full bg-accent ring-4 ring-app" />
      <p className="font-medium">
        {t('invitation.history.entry', { when: formatInstantDateTime(locale, entry.submittedAt, wedding.timeZone), generation: entry.tokenGeneration })}
      </p>
      {/* D-125: who entered it, a member in the portal or the guests themselves. */}
      <p className="text-sm text-fg-muted">
        {entry.recordedBy === null
          ? t('invitation.history.byGuest')
          : entry.recordedBy.formerMember
            ? t('invitation.history.recordedByFormer')
            : entry.recordedBy.displayName === null
              ? t('invitation.history.recordedByMember')
              : t('invitation.history.recordedBy', { name: entry.recordedBy.displayName })}
      </p>
      {/* D-106: saved through one adult's own link rather than the household's. */}
      {entry.personalGuestId !== null && <p className="text-sm text-fg-muted">{t('invitation.history.viaPersonal', { name: personName(entry.personalGuestId) })}</p>}
      {entry.changes === null ? (
        <p className="text-fg-muted">{t('invitation.history.scrubbed')}</p>
      ) : entry.changes.length === 0 ? (
        <p className="text-fg-muted">{t('invitation.history.noChanges')}</p>
      ) : (
        <ul className="ms-5 list-disc text-fg-muted">
          {entry.changes.map((change, index) => (
            <li key={`${change.guestId}-${change.field}-${String(index)}`}>{describe(change)}</li>
          ))}
        </ul>
      )}
    </li>
  );
}

const FIELDS = ['attending', 'mealOptionId', 'dietaryNotes', 'firstName', 'lastName', 'ageGroup', 'broughtByGuestId'] as const;
type Field = (typeof FIELDS)[number];

/**
 * One change in words. Names come from the household now; meal names include retired options.
 * D-106: a plus-one someone brought reads "Gil (Dana's guest)"; a bringer change names the bringer.
 */
function useChangeText(householdId: string) {
  const { t } = useI18n();
  const label = useEnumLabel();
  const { wedding } = useCurrentWedding();
  const household = useGetHousehold(wedding.id, householdId, { query: { retry: false } });
  const meals = useListMealOptions(wedding.id, { includeRetired: true }, { query: { retry: false } });
  const members = (household.data?.members ?? []).filter((member) => !member.anonymized);
  const fullNames = new Map(members.map((member) => [member.id, [member.firstName, member.lastName ?? ''].join(' ').trim()]));
  const names = new Map(
    members.map((member) => {
      const name = fullNames.get(member.id) ?? '';
      return [member.id, member.broughtByName === null ? name : t('invitation.history.guestOf', { name, bringer: member.broughtByName })];
    }),
  );
  const mealNames = new Map((meals.data ?? []).map((meal) => [meal.id, meal.name]));

  const value = (field: Field, raw: string | null): string => {
    if (raw === null || raw === '') return t('invitation.history.none');
    switch (field) {
      case 'attending':
        return raw === 'true' ? t('invitation.history.attending') : t('invitation.history.notAttending');
      case 'mealOptionId':
        return mealNames.get(raw) ?? t('invitation.history.unknownMeal');
      case 'ageGroup':
        return label('ageGroup', raw);
      case 'broughtByGuestId':
        return fullNames.get(raw) ?? t('invitation.history.formerMember');
      default:
        return raw;
    }
  };

  const personName = (guestId: string) => fullNames.get(guestId) ?? t('invitation.history.formerMember');
  const describe = (change: RsvpSubmissionChange): string => {
    const name = names.get(change.guestId) ?? t('invitation.history.formerMember');
    const field = (FIELDS as readonly string[]).includes(change.field) ? (change.field as Field) : undefined;
    if (field === undefined) return t('invitation.history.changeOther', { name });
    const from = value(field, change.from);
    const to = value(field, change.to);
    if (field === 'attending') return t('invitation.history.changeAttending', { name, from, to });
    return t('invitation.history.change', { name, field: t(`invitation.history.field.${field}`), from, to });
  };
  return { describe, personName };
}
