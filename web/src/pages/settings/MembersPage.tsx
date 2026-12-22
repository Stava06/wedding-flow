import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Button, Form, Label, ListBox, ListBoxItem, Popover, Select, SelectValue } from 'react-aria-components';
import { useNavigate } from 'react-router';
import {
  getListMemberInvitesQueryKey,
  getListMembersQueryKey,
  useCreateMemberInvite,
  useListMemberInvites,
  useListMembers,
  useRemoveMember,
  useRevokeMemberInvite,
  useUpdateMemberRole,
} from '../../api/generated/endpoints/wedding/wedding';
import type { Member, MemberInvite } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { useMe } from '../../api/me';
import { fieldErrorMessage, mapFieldErrors } from '../../api/problemMessages';
import { useRefresh } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { primaryButton, rowButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { badgeClass, cardClass, menuCheckClass, menuItemClass, popoverClass } from '../../components/surfaces';
import { RadioChoice, TextInput } from '../../components/fields';
import { formatInstantDate } from '../../i18n/format';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { Page } from '../../shell/Page';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { CheckIcon, ChevronDownIcon } from '../../shell/icons';
import { SettingsBreadcrumb, SettingsNav } from './SettingsNav';

const ROLES = ['OWNER', 'EDITOR', 'VIEWER'] as const;
const INVITE_ROLES = ['OWNER', 'EDITOR'] as const;
const EMAIL_MAX = 320;

/** API.md §A4: ≤ 320 characters, one `@`, a dotted domain (no full RFC 5322 parsing). */
export function emailCode(value: string): string | undefined {
  const email = value.trim();
  if (email === '') return 'REQUIRED';
  if (email.length > EMAIL_MAX) return 'TOO_LONG';
  const parts = email.split('@');
  const [local, domain] = parts;
  if (parts.length !== 2 || local === undefined || local === '' || domain === undefined || !/^[^.\s]+(\.[^.\s]+)+$/.test(domain)) {
    return 'INVALID_EMAIL';
  }
  return /\s/.test(email) ? 'INVALID_EMAIL' : undefined;
}

function useMemberName() {
  const { t } = useI18n();
  return (member: Member) => member.displayName?.trim() || member.email || t('members.unnamed');
}

/** The avatar's letter: the first character of the member's name (decorative; the name is next to it). */
function initialOf(name: string): string {
  return (Array.from(name.trim())[0] ?? '').toLocaleUpperCase();
}

type Pending =
  | { kind: 'remove'; member: Member }
  | { kind: 'leave'; member: Member }
  | { kind: 'revoke'; invite: MemberInvite };

function RoleSelect({ member, onChange, isDisabled }: { member: Member; onChange: (role: Member['role']) => void; isDisabled: boolean }) {
  const { t } = useI18n();
  const label = useEnumLabel();
  const name = useMemberName();
  return (
    <Select
      value={member.role}
      isDisabled={isDisabled}
      onChange={(key) => {
        if (key !== null && key !== member.role) onChange(String(key) as Member['role']);
      }}
      className="flex flex-col"
    >
      <Label className="sr-only">{t('members.roleOf', { name: name(member) })}</Label>
      <Button className={rowButton}>
        <SelectValue />
        <ChevronDownIcon />
      </Button>
      <Popover className={popoverClass}>
        <ListBox className="outline-none">
          {ROLES.map((role) => (
            <ListBoxItem
              key={role}
              id={role}
              className={menuItemClass}
            >
              {label('role', role)}
              <span className={menuCheckClass}>
                <CheckIcon />
              </span>
            </ListBoxItem>
          ))}
        </ListBox>
      </Popover>
    </Select>
  );
}

function InviteForm({ onSent }: { onSent: () => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const label = useEnumLabel();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const create = useCreateMemberInvite();
  const [email, setEmail] = useState('');
  const [role, setRole] = useState<string>('OWNER');
  const [error, setError] = useState<string>();
  const [formError, setFormError] = useState<string>();

  const emailError = (code: string | undefined): string | undefined => {
    if (code === undefined) return undefined;
    if (code === 'ALREADY_MEMBER') return t('invites.alreadyMember', { email: email.trim() });
    if (code === 'INVITE_PENDING') return t('invites.pending');
    const message = fieldErrorMessage(code, { maxLength: EMAIL_MAX });
    return t(message.key, message.values);
  };

  const send = () => {
    setFormError(undefined);
    const code = emailCode(email);
    if (code !== undefined) {
      setError(code);
      return;
    }
    const address = email.trim();
    create.mutate(
      { weddingId: wedding.id, data: { email: address, role: role as MemberInvite['role'] } },
      {
        onSuccess: () => {
          // The address is the user's own input, shown once and not kept (UX.md §6.12).
          toast('success', t('invites.sent', { email: address }));
          setEmail('');
          setError(undefined);
          onSent();
        },
        onError: (failure) => {
          if (failure instanceof ApiProblemError && failure.code === 'INVITE_PENDING') {
            setError('INVITE_PENDING');
            onSent();
            return;
          }
          if (failure instanceof ApiProblemError && failure.code === 'RATE_LIMITED') {
            setFormError(t('invites.rateLimited'));
            return;
          }
          const field = mapFieldErrors(failure, ['email'] as const).fields.email;
          if (field !== undefined) setError(field);
          else onActionError(failure);
        },
      },
    );
  };

  return (
    <Form
      validationBehavior="aria"
      className="flex flex-col gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        send();
      }}
    >
      <TextInput
        id="invite-email"
        label={t('invites.email')}
        type="email"
        inputMode="email"
        dir="ltr"
        value={email}
        maxLength={EMAIL_MAX}
        onChange={(value) => {
          setEmail(value);
          setError(undefined);
        }}
        error={emailError(error)}
        help={t('invites.help')}
        required
      />
      <RadioChoice
        id="invite-role"
        label={t('invites.role')}
        value={role}
        onChange={setRole}
        choices={INVITE_ROLES.map((id) => ({ id, label: label('role', id) }))}
      />
      {formError !== undefined && (
        <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
          {formError}
        </p>
      )}
      <div>
        <Button type="submit" isPending={create.isPending} className={primaryButton}>
          {create.isPending ? t('form.working') : t('invites.send')}
        </Button>
      </div>
    </Form>
  );
}

function PendingInvites({ onRevoke }: { onRevoke: (invite: MemberInvite) => void }) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const label = useEnumLabel();
  const toast = useToast();
  const queryClient = useQueryClient();
  const onActionError = useActionError(wedding.id);
  const invites = useListMemberInvites(wedding.id);
  const again = useCreateMemberInvite();

  if (invites.isError) return <ErrorPanel error={invites.error} onRetry={() => void invites.refetch()} />;
  if (invites.data === undefined) return <p className="text-fg-muted">{t('invites.loading')}</p>;
  if (invites.data.length === 0) return <p className="text-fg-muted">{t('invites.none')}</p>;

  return (
    <ul className={`${cardClass} flex flex-col`}>
      {invites.data.map((invite) => (
        <li key={invite.id} className="flex flex-wrap items-center gap-3 border-t border-line-subtle px-4 py-3 first:border-t-0">
          <span dir="ltr" className="min-w-0 grow basis-label-min [overflow-wrap:anywhere]">
            {invite.email}
          </span>
          <span className={badgeClass.neutral}>{label('role', invite.role)}</span>
          <span className="text-sm text-fg-muted">
            {invite.status === 'EXPIRED'
              ? t('invites.expired')
              : t('invites.expires', { date: formatInstantDate(locale, invite.expiresAt, wedding.timeZone) })}
          </span>
          {invite.status === 'EXPIRED' ? (
            <Button
              className={rowButton}
              aria-label={t('invites.againLabel', { email: invite.email })}
              isPending={again.isPending && again.variables.data.email === invite.email}
              onPress={() => {
                // "Invite again" = a new invite; the API revokes any open one for the address (§6.12).
                again.mutate(
                  { weddingId: wedding.id, data: { email: invite.email, role: invite.role } },
                  {
                    onSuccess: () => {
                      toast('success', t('invites.sent', { email: invite.email }));
                      void queryClient.invalidateQueries({ queryKey: getListMemberInvitesQueryKey(wedding.id) });
                    },
                    onError: onActionError,
                  },
                );
              }}
            >
              {t('invites.again')}
            </Button>
          ) : (
            <Button
              className={rowButton}
              aria-label={t('invites.revokeLabel', { email: invite.email })}
              onPress={() => {
                onRevoke(invite);
              }}
            >
              {t('invites.revoke')}
            </Button>
          )}
        </li>
      ))}
    </ul>
  );
}

/**
 * `/weddings/:wid/settings/members` (UX.md §6.12): members with role changes and removal for
 * owners, "Leave" for everyone, and the owners' co-owner invites. Role changes and leaving stay
 * allowed on read-only weddings (MEMBERSHIP intent, D-47); invites don't.
 */
export function MembersPage() {
  const { t, rich } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const me = useMe();
  const myId = me.data?.user.id;
  const label = useEnumLabel();
  const name = useMemberName();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const members = useListMembers(wedding.id);
  const updateRole = useUpdateMemberRole();
  const remove = useRemoveMember();
  const revoke = useRevokeMemberInvite();
  const [pending, setPending] = useState<Pending>();
  const [dialogError, setDialogError] = useState<string>();

  const invalidateMembers = () => queryClient.invalidateQueries({ queryKey: getListMembersQueryKey(wedding.id) });
  const invalidateInvites = () => queryClient.invalidateQueries({ queryKey: getListMemberInvitesQueryKey(wedding.id) });
  const closeDialog = () => {
    setPending(undefined);
    setDialogError(undefined);
  };

  const list = members.data ?? [];
  const owners = list.filter((member) => member.role === 'OWNER');
  const iAmLastOwner = wedding.myRole === 'OWNER' && owners.length === 1 && owners[0]?.userId === myId;

  const lastOwnerText = (error: unknown, member: Member) => {
    const weddingName = error instanceof ApiProblemError ? error.problem.extensions.weddingName : undefined;
    return t('members.lastOwner', { name: name(member), wedding: typeof weddingName === 'string' ? weddingName : wedding.displayName });
  };

  const changeRole = (member: Member, role: Member['role']) => {
    updateRole.mutate(
      { weddingId: wedding.id, userId: member.userId, data: { role, version: member.version } },
      {
        onSuccess: () => {
          toast('success', t('members.roleChanged', { name: name(member), role: label('role', role) }));
          void invalidateMembers();
        },
        onError: (error) => {
          if (error instanceof ApiProblemError && error.code === 'LAST_OWNER') {
            toast('error', lastOwnerText(error, member));
            void invalidateMembers();
            return;
          }
          if (error instanceof ApiProblemError && error.code === 'STALE_VERSION') {
            toast('error', t('members.stale', { name: name(member) }));
            void invalidateMembers();
            return;
          }
          onActionError(error);
          void invalidateMembers();
        },
      },
    );
  };

  const confirm = () => {
    if (pending === undefined) return;
    if (pending.kind === 'revoke') {
      revoke.mutate(
        { weddingId: wedding.id, inviteId: pending.invite.id },
        {
          onSuccess: () => {
            toast('success', t('invites.revoked', { email: pending.invite.email }));
            closeDialog();
            void invalidateInvites();
          },
          onError: (error) => {
            closeDialog();
            onActionError(error);
          },
        },
      );
      return;
    }
    const member = pending.member;
    remove.mutate(
      { weddingId: wedding.id, userId: member.userId },
      {
        onSuccess: () => {
          if (pending.kind === 'leave') {
            toast('success', t('members.left', { wedding: wedding.displayName }));
            void navigate('/weddings', { replace: true });
            refresh.forget(wedding.id);
            void refresh.me();
            return;
          }
          toast('success', t('members.removed', { name: name(member) }));
          closeDialog();
          void invalidateMembers();
        },
        onError: (error) => {
          if (error instanceof ApiProblemError && error.code === 'LAST_OWNER') {
            setDialogError(lastOwnerText(error, member));
            void invalidateMembers();
            return;
          }
          closeDialog();
          onActionError(error);
        },
      },
    );
  };

  const readOnlyLine = permissions.readOnly
    ? wedding.myRole === 'OWNER'
      ? t('members.readOnly.owner')
      : t('members.readOnly.other')
    : undefined;

  const dialog = (() => {
    if (pending === undefined) return undefined;
    if (pending.kind === 'revoke') {
      return {
        title: t('invites.revokeTitle'),
        body: <p>{rich('invites.revokeBody', { email: pending.invite.email })}</p>,
        confirmLabel: t('invites.revoke'),
      };
    }
    if (pending.kind === 'remove') {
      return {
        title: t('members.removeTitle', { name: name(pending.member) }),
        body: <p>{t('members.removeBody')}</p>,
        confirmLabel: t('members.remove'),
      };
    }
    if (iAmLastOwner && !permissions.readOnly) {
      // Shown, but explains instead of leaving (§6.12): the last owner of a PLANNING/COMPLETED wedding.
      return { title: t('members.leaveTitle', { wedding: wedding.displayName }), body: <p>{t('members.leaveLastOwner')}</p>, confirmLabel: undefined };
    }
    return {
      title: t('members.leaveTitle', { wedding: wedding.displayName }),
      body: (
        <>
          <p>{t('members.leaveBody')}</p>
          {iAmLastOwner && <p className="font-semibold text-danger-fg">{t('members.leaveLastOwnerReadOnly')}</p>}
        </>
      ),
      confirmLabel: t('members.leave'),
    };
  })();

  return (
    <Page titleKey="members.title" back={<SettingsBreadcrumb current="members.title" />}>
      <SettingsNav />
      {readOnlyLine !== undefined && <p className="rounded-md bg-readonly-bg px-4 py-3 text-readonly-fg">{readOnlyLine}</p>}

      <section aria-labelledby="members-heading" className="flex flex-col gap-3">
        <h2 id="members-heading" className="text-lg font-medium">
          {t('members.heading')}
        </h2>
        {members.isError ? (
          <ErrorPanel error={members.error} onRetry={() => void members.refetch()} />
        ) : members.data === undefined ? (
          <p aria-busy="true" className="text-fg-muted">
            {t('members.loading')}
          </p>
        ) : (
          <ul className={`${cardClass} flex flex-col`}>
            {list.map((member) => {
              const isMe = member.userId === myId;
              return (
                <li key={member.userId} className="flex flex-wrap items-center gap-3 border-t border-line-subtle px-4 py-3 first:border-t-0">
                  <span
                    aria-hidden="true"
                    className="inline-flex size-10 shrink-0 items-center justify-center rounded-full bg-selected font-display text-lg text-fg-accent"
                  >
                    {initialOf(name(member))}
                  </span>
                  <div className="flex min-w-0 grow basis-label-min flex-col">
                    <span dir="auto" className="font-medium">
                      {name(member)}
                    </span>
                    {member.email !== null && (
                      <span dir="ltr" className="text-sm text-fg-muted [overflow-wrap:anywhere]">
                        {member.email}
                      </span>
                    )}
                  </div>
                  <span className={member.role === 'OWNER' ? badgeClass.accent : badgeClass.neutral}>
                    {isMe ? t('members.roleYou', { role: label('role', member.role) }) : label('role', member.role)}
                  </span>
                  {isMe ? (
                    <Button
                      className={rowButton}
                      onPress={() => {
                        setPending({ kind: 'leave', member });
                      }}
                    >
                      {t('members.leaveButton')}
                    </Button>
                  ) : (
                    permissions.canManageMembers && (
                      <>
                        <RoleSelect
                          member={member}
                          isDisabled={updateRole.isPending}
                          onChange={(role) => {
                            changeRole(member, role);
                          }}
                        />
                        <Button
                          className={rowButton}
                          aria-label={t('members.removeLabel', { name: name(member) })}
                          onPress={() => {
                            setPending({ kind: 'remove', member });
                          }}
                        >
                          {t('members.removeButton')}
                        </Button>
                      </>
                    )
                  )}
                </li>
              );
            })}
          </ul>
        )}
        <details className="group rounded-lg bg-surface px-4 py-3">
          <summary className="flex cursor-pointer list-none items-center gap-2 font-medium [&::-webkit-details-marker]:hidden">
            {/* Points to the end side while closed (mirrored in RTL), down while open; it turns instantly. */}
            <span aria-hidden="true" data-mirror="" className="inline-flex text-fg-muted">
              <span className="inline-flex -rotate-90 group-open:rotate-0">
                <ChevronDownIcon />
              </span>
            </span>
            {t('members.rolesExplained')}
          </summary>
          <dl className="mt-3 flex flex-col gap-3 ps-6">
            {ROLES.map((role) => (
              <div key={role}>
                <dt className="font-medium">{label('role', role)}</dt>
                <dd className="text-fg-muted">{t(`members.roleHelp.${role}`)}</dd>
              </div>
            ))}
          </dl>
        </details>
      </section>

      {permissions.canSeeInvites && (
        <>
          <section aria-labelledby="invite-heading" className={`${cardClass} flex max-w-narrow flex-col gap-4 p-5`}>
            <h2 id="invite-heading" className="text-lg font-medium">
              {t('invites.heading')}
            </h2>
            {permissions.canInvite ? (
              <InviteForm onSent={() => void invalidateInvites()} />
            ) : (
              <p className="text-fg-muted">{t('invites.readOnly')}</p>
            )}
          </section>
          {permissions.canInvite && (
            <section aria-labelledby="pending-heading" className="flex flex-col gap-3">
              <h2 id="pending-heading" className="text-lg font-medium">
                {t('invites.pendingHeading')}
              </h2>
              <PendingInvites
                onRevoke={(invite) => {
                  setPending({ kind: 'revoke', invite });
                }}
              />
            </section>
          )}
        </>
      )}

      {dialog !== undefined && (
        <ConfirmDialog
          isOpen
          onOpenChange={(open) => {
            if (!open) closeDialog();
          }}
          title={dialog.title}
          {...(dialog.confirmLabel === undefined ? {} : { confirmLabel: dialog.confirmLabel, onConfirm: confirm })}
          pending={remove.isPending || revoke.isPending}
          error={dialogError}
        >
          {dialog.body}
        </ConfirmDialog>
      )}
    </Page>
  );
}
