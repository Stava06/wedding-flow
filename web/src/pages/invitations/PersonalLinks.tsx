import { useState } from 'react';
import { Button, SwitchButton, SwitchField } from 'react-aria-components';
import { setPersonalLinks } from '../../api/generated/endpoints/invitation/invitation';
import type { Invitation, PersonalInvitation } from '../../api/generated/model';
import { canRegenerate, linkUnreadable, personalTarget, type LinkTarget } from '../../api/invitations';
import { ApiProblemError } from '../../api/http/problem';
import { useRefresh } from '../../api/weddings';
import { rowButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { FailureNote, InvitationStateBadge, type InvitationAction } from './InvitationActions';

/** A member the household link answers for but who can't have a link of their own (D-106). */
export interface HouseholdOnlyMember {
  id: string;
  name: string;
}

/**
 * "Each adult answers separately" (UX.md §6.6, D-106): the per-household switch and, while it is
 * on, one row per eligible adult with their own link's state and actions. Children, infants and
 * plus-ones answer through the household link only. Turning the switch off asks first: the personal
 * links stop working at once (answers stay).
 */
export function PersonalLinks({
  invitation,
  householdOnly,
  open,
  canAct,
}: {
  invitation: Invitation;
  /** Members who answer only through the household link (children, infants, plus-ones). */
  householdOnly: HouseholdOnlyMember[];
  open: (action: InvitationAction) => void;
  /** E+ on a wedding whose links work and an un-erased household. */
  canAct: boolean;
}) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const refresh = useRefresh();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const [pending, setPending] = useState(false);
  const [confirmOff, setConfirmOff] = useState(false);
  const enabled = invitation.personalLinks;

  const change = async (next: boolean) => {
    setPending(true);
    try {
      await setPersonalLinks(wedding.id, invitation.id, { enabled: next });
      announce(next ? t('personalLinks.turnedOn') : t('personalLinks.turnedOff'));
      setConfirmOff(false);
      await refresh.wedding(wedding.id);
    } catch (error) {
      setConfirmOff(false);
      if (error instanceof ApiProblemError && error.code === 'ANONYMIZED') announce(t('invitations.error.anonymized'));
      onActionError(error);
    } finally {
      setPending(false);
    }
  };

  return (
    <div className="flex flex-col gap-3 border-t border-line-subtle pt-3">
      <h3 className="text-lg font-semibold">{t('personalLinks.title')}</h3>
      {canAct ? (
        <SwitchField
          isSelected={enabled}
          isDisabled={pending}
          onChange={(next) => {
            if (next) void change(true);
            else setConfirmOff(true);
          }}
          aria-describedby="personal-links-help"
          className="self-start"
        >
          <SwitchButton className="group flex min-h-target-min cursor-default items-center gap-3 outline-none">
            <span
              aria-hidden="true"
              className="flex h-6 w-11 shrink-0 items-center rounded-full border-2 border-line-strong bg-surface px-0.5 transition-colors group-data-[focus-visible]:outline-2 group-data-[focus-visible]:outline-offset-2 group-data-[focus-visible]:outline-focus group-data-[selected]:border-accent group-data-[selected]:bg-accent"
            >
              <span className="size-4 rounded-full bg-fg-muted transition-transform group-data-[selected]:translate-x-5 group-data-[selected]:bg-canvas rtl:group-data-[selected]:-translate-x-5" />
            </span>
            <span className="font-medium">{t('personalLinks.switch')}</span>
          </SwitchButton>
        </SwitchField>
      ) : (
        <p className="font-medium">{enabled ? t('personalLinks.isOn') : t('personalLinks.isOff')}</p>
      )}
      <p id="personal-links-help" className="text-sm text-fg-muted">
        {t('personalLinks.help')}
      </p>
      {enabled && (
        <>
          {invitation.personalInvitations.length === 0 ? (
            <p>{t('personalLinks.noAdults')}</p>
          ) : (
            <ul className="flex flex-col gap-3" aria-label={t('personalLinks.listLabel')}>
              {invitation.personalInvitations.map((person) => (
                <PersonRow
                  key={person.guestId}
                  target={personalTarget(invitation, person)}
                  person={person}
                  open={open}
                  canAct={canAct && permissions.canManageInvitations}
                />
              ))}
            </ul>
          )}
          {householdOnly.length > 0 && (
            <div className="text-sm">
              <p>{t('personalLinks.householdOnly')}</p>
              <ul className="ms-5 list-disc">
                {householdOnly.map((member) => (
                  <li key={member.id}>
                    <bdi>{member.name}</bdi>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </>
      )}
      <ConfirmDialog
        isOpen={confirmOff}
        onOpenChange={setConfirmOff}
        title={t('personalLinks.offTitle')}
        confirmLabel={t('personalLinks.offConfirm')}
        onConfirm={() => void change(false)}
        pending={pending}
      >
        <p>{t('personalLinks.offBody')}</p>
      </ConfirmDialog>
    </div>
  );
}

/** One adult's own link: state, email yes/no, and Copy link · Send email · Regenerate · Revoke. */
function PersonRow({ target, person, open, canAct }: { target: LinkTarget; person: PersonalInvitation; open: (action: InvitationAction) => void; canAct: boolean }) {
  const { t } = useI18n();
  const { permissions } = useCurrentWedding();
  const name = target.householdName;
  const revoked = target.displayState === 'REVOKED';
  const links = canAct && permissions.canUseInvitationLinks;
  return (
    <li className="flex flex-col gap-2 rounded-md border border-line-subtle p-3">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-medium">
          <bdi>{name}</bdi>
        </span>
        <InvitationStateBadge state={target.displayState} />
        {!person.hasEmail && !revoked && <span className="text-sm">{t('personalLinks.noEmail')}</span>}
        {person.plusOneAllowance > 0 && <span className="text-sm text-fg-muted">{t('personalLinks.allowance', { count: person.plusOneAllowance })}</span>}
      </div>
      <FailureNote invitation={target} {...(canAct ? { onRegenerate: () => { open({ kind: 'regenerate', invitation: target }); } } : {})} />
      {canAct && (
        <div className="flex flex-wrap gap-2">
          {links && !revoked && (
            <Button onPress={() => { open({ kind: 'copy', invitation: target }); }} aria-label={t('invitations.action.copyFor', { name })} className={rowButton}>
              {t('invitations.action.copy')}
            </Button>
          )}
          {links && !revoked && !linkUnreadable(target) && (
            <Button
              onPress={() => { open({ kind: 'send', invitations: [target] }); }}
              isDisabled={!person.hasEmail}
              aria-label={t('personalLinks.sendFor', { name })}
              className={rowButton}
            >
              {t('invitations.action.sendEllipsis')}
            </Button>
          )}
          {links && canRegenerate(target) && (
            <Button onPress={() => { open({ kind: 'regenerate', invitation: target }); }} aria-label={t('invitations.action.regenerateFor', { name })} className={rowButton}>
              {t('invitations.action.regenerateEllipsis')}
            </Button>
          )}
          {!revoked && person.id !== null && (
            <Button onPress={() => { open({ kind: 'revoke', invitation: target }); }} aria-label={t('personalLinks.revokeFor', { name })} className={rowButton}>
              {t('invitations.action.revokeEllipsis')}
            </Button>
          )}
        </div>
      )}
    </li>
  );
}
