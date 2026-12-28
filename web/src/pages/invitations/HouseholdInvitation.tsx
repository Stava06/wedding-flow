import { useState } from 'react';
import { Button } from 'react-aria-components';
import { Link } from 'react-router';
import { useListInvitations } from '../../api/generated/endpoints/invitation/invitation';
import { PersonalLinks, type HouseholdOnlyMember } from './PersonalLinks';
import { FailureNote, InvitationStateBadge, LinksDeadNotice, useInstantDate, type InvitationAction } from './InvitationActions';
import { canRegenerate, INVITATION_POLL_MS, linkUnreadable } from '../../api/invitations';
import { weddingPath } from '../../api/weddings';
import { linkClass, rowButton } from '../../components/buttons';
import { useI18n } from '../../i18n/I18nProvider';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { sectionCardClass, sectionTitleClass } from '../../components/surfaces';
import { RecordAnswerDialog } from './RecordAnswerDialog';

/**
 * The household editor's invitation section (UX.md §6.6, from `listInvitations?householdId=`): the
 * display state, its timestamps in the wedding's zone, and the actions of §6.9 as buttons. A VIEWER
 * sees text only; an erased household's link is gone for good, so it gets no link actions.
 * D-106: below it, "each adult answers separately" with the adults' own links (not for a solo guest,
 * who already answers only for themselves, unless the switch is still on from when they had family).
 * D-125: EDITOR+ can "Record answer…" for the whole household, also after the deadline.
 */
export function HouseholdInvitation({
  householdId,
  anonymized,
  paused,
  open,
  solo = false,
  householdOnly = [],
}: {
  householdId: string;
  anonymized: boolean;
  paused: boolean;
  open: (action: InvitationAction) => void;
  /** One person (D-112): no "household" wording. */
  solo?: boolean;
  /** Members who can answer only through the household link (D-106). */
  householdOnly?: HouseholdOnlyMember[];
}) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const instantDate = useInstantDate();
  const list = useListInvitations(wedding.id, { householdId, size: 1 }, { query: { refetchInterval: paused ? false : INVITATION_POLL_MS } });
  const invitation = list.data?.items[0];
  const [recording, setRecording] = useState<string>();

  return (
    <section aria-labelledby="household-invitation" className={sectionCardClass}>
      <h2 id="household-invitation" className={sectionTitleClass}>
        {t('household.invitation')}
      </h2>
      {invitation === undefined ? (
        <p className="text-fg-muted" aria-busy={list.isPending}>
          {list.isPending ? t('invitations.loading') : list.isError ? t('household.invitationUnavailable') : solo ? t('household.soloNoInvitation') : t('household.noInvitation')}
        </p>
      ) : (
        <>
          <LinksDeadNotice />
          <div className="flex flex-wrap items-center gap-2">
            <InvitationStateBadge state={invitation.displayState} />
            {!invitation.hasContactEmail && invitation.displayState !== 'REVOKED' && <span className="text-sm">{solo ? t('household.soloInvitationNoEmail') : t('household.invitationNoEmail')}</span>}
          </div>
          <FailureNote
            invitation={invitation}
            {...(permissions.canManageInvitations && !anonymized ? { onRegenerate: () => { open({ kind: 'regenerate', invitation }); } } : {})}
          />
          <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-2 rounded-md bg-surface p-4 text-sm [&_dt]:text-fg-muted">
            <dt className="font-medium">{t('invitations.col.lastSent')}</dt>
            <dd>{instantDate(invitation.lastSentAt)}</dd>
            <dt className="font-medium">{t('invitation.opened')}</dt>
            <dd>{instantDate(invitation.firstOpenedAt)}</dd>
            <dt className="font-medium">{t('invitations.col.responded')}</dt>
            <dd>{instantDate(invitation.lastRespondedAt)}</dd>
            {invitation.revokedAt !== null && (
              <>
                <dt className="font-medium">{t('invitation.revoked')}</dt>
                <dd>{instantDate(invitation.revokedAt)}</dd>
              </>
            )}
            <dt className="font-medium">{t('invitation.generation')}</dt>
            <dd>{t('invitation.generationValue', { generation: invitation.tokenGeneration })}</dd>
          </dl>
          <p>
            <Link to={weddingPath(wedding.id, `invitations/${invitation.id}`)} className={linkClass}>
              {t('invitations.action.history')}
            </Link>
          </p>
          {permissions.canManageInvitations && !anonymized && (
            <div className="flex flex-wrap gap-2">
              {permissions.canUseInvitationLinks && invitation.displayState !== 'REVOKED' && (
                <Button onPress={() => { open({ kind: 'copy', invitation }); }} className={rowButton}>
                  {t('invitations.action.copy')}
                </Button>
              )}
              {permissions.canUseInvitationLinks && invitation.displayState !== 'REVOKED' && invitation.hasContactEmail && !linkUnreadable(invitation) && (
                <Button onPress={() => { open({ kind: 'send', invitations: [invitation] }); }} className={rowButton}>
                  {t('invitations.action.sendEllipsis')}
                </Button>
              )}
              {permissions.canUseInvitationLinks && canRegenerate(invitation) && (
                <Button onPress={() => { open({ kind: 'regenerate', invitation }); }} className={rowButton}>
                  {t('invitations.action.regenerateEllipsis')}
                </Button>
              )}
              {invitation.displayState !== 'REVOKED' && (
                <Button onPress={() => { open({ kind: 'revoke', invitation }); }} className={rowButton}>
                  {t('invitations.action.revokeEllipsis')}
                </Button>
              )}
            </div>
          )}
          {permissions.canRecordAnswers && !anonymized && !invitation.anonymized && (
            <div>
              <Button
                onPress={() => {
                  setRecording(invitation.id);
                }}
                className={rowButton}
              >
                {t('recordAnswer.action')}
              </Button>
            </div>
          )}
          {recording !== undefined && (
            <RecordAnswerDialog
              invitationId={recording}
              onClose={() => {
                setRecording(undefined);
              }}
            />
          )}
          {(!solo || invitation.personalLinks) && (
            <PersonalLinks
              invitation={invitation}
              householdOnly={householdOnly}
              open={open}
              canAct={permissions.canManageInvitations && !anonymized && wedding.status !== 'COMPLETED'}
            />
          )}
        </>
      )}
    </section>
  );
}
