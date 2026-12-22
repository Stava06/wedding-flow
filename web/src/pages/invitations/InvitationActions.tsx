// The invitation actions shared by the invitations screen and the household editor (UX.md §6.9,
// §10.3; INV-4…INV-7): send with its preflight and result, copy link, regenerate and revoke. Each
// action is a modal, so the screen pauses its polling while one is open.
import { useQueries } from '@tanstack/react-query';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Button, Dialog, Heading, Modal, ModalOverlay } from 'react-aria-components';
import { Link } from 'react-router';
import {
  getGetInvitationQueryOptions,
  regenerateInvitationLink,
  regeneratePersonalInvitationLink,
  revealInvitationLink,
  revealPersonalInvitationLink,
  revokeInvitationLink,
  revokePersonalInvitationLink,
} from '../../api/generated/endpoints/invitation/invitation';
import { getGetGuestQueryOptions } from '../../api/generated/endpoints/guest/guest';
import type { SendInvitationsResponse, SkippedInvitationReason } from '../../api/generated/model';
import { ApiProblemError } from '../../api/http/problem';
import { isTerminalCommitProblem } from '../../api/imports';
import {
  canRegenerate,
  copyToClipboard,
  ExpiredSendError,
  FAILURE_CODES,
  forgetSend,
  idsToSend,
  INVITATION_POLL_MS,
  isPersonId,
  linkUnreadable,
  personGuestId,
  personName,
  personalTarget,
  preflight,
  sameIds,
  SEND_ATTEMPTS,
  SEND_MAX,
  sendWithRetries,
  skippedId,
  UnconfirmedSendError,
  type LinkTarget,
  type PendingSend,
} from '../../api/invitations';
import { actionErrorMessage } from '../../api/problemMessages';
import { useRefresh, weddingPath } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { linkClass, primaryButton, rowButton, secondaryButton } from '../../components/buttons';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { modalClass, overlayClass } from '../../components/surfaces';
import { CheckboxField } from '../../components/FormDialog';
import { useI18n } from '../../i18n/I18nProvider';
import { formatInstantDate } from '../../i18n/format';
import type { MessageKey } from '../../i18n/locale';
import { useAnnounce } from '../../shell/LiveRegions';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { isSolo } from '../guests/guestForms';
import { STATE_LOOK } from './invitationStates';
import { CheckIcon } from '../../shell/icons';

/** The display state (INV-3): text plus an icon, never colour alone (1.4.1; DESIGN_TOKENS §1.2). */
export function InvitationStateBadge({ state }: { state: string }) {
  const label = useEnumLabel();
  const look = (STATE_LOOK as Partial<Record<string, (typeof STATE_LOOK)[keyof typeof STATE_LOOK]>>)[state] ?? STATE_LOOK.NOT_SENT;
  return (
    <span className={look.badge}>
      {look.icon}
      {label('invitationState', state)}
    </span>
  );
}

/** The translated `lastFailureCode` (PROBLEM_TYPES §6, G-2); an unknown code gets the generic text. */
export function failureMessageKey(code: string | null): MessageKey {
  return code !== null && (FAILURE_CODES as readonly string[]).includes(code) ? (`invitation.failure.${code}` as MessageKey) : 'invitation.failure.UNKNOWN';
}

export type InvitationAction =
  | { kind: 'send'; invitations: LinkTarget[] }
  /** A send left unfinished before a reload (§10.3): re-sent at once with the stored key. */
  | { kind: 'resume'; pending: PendingSend; names: Map<string, string> }
  | { kind: 'copy'; invitation: LinkTarget }
  | { kind: 'regenerate'; invitation: LinkTarget }
  | { kind: 'regenerated'; invitation: LinkTarget }
  | { kind: 'revoke'; invitation: LinkTarget };

/**
 * The open action's dialog, and whether one is open (polling pauses meanwhile, UX.md §4).
 * `onSendStart` runs when a send request starts; `onSent` after its 202.
 */
export function useInvitationActions({ onSent, onSendStart }: { onSent?: () => void; onSendStart?: () => void } = {}) {
  const [action, setAction] = useState<InvitationAction>();
  const element =
    action === undefined ? null : (
      <ActionDialog
        key={`${action.kind}-${action.kind === 'send' || action.kind === 'resume' ? 'many' : action.invitation.id}`}
        action={action}
        onSwitch={setAction}
        onSent={onSent}
        onSendStart={onSendStart}
        onClose={() => {
          setAction(undefined);
        }}
      />
    );
  return { open: setAction, active: action !== undefined, element };
}

function ActionDialog({
  action,
  onSwitch,
  onSent,
  onSendStart,
  onClose,
}: {
  action: InvitationAction;
  onSwitch: (next: InvitationAction) => void;
  onSent: (() => void) | undefined;
  onSendStart: (() => void) | undefined;
  onClose: () => void;
}) {
  switch (action.kind) {
    case 'send':
      return <SendDialog invitations={action.invitations} onSent={onSent} onSendStart={onSendStart} onClose={onClose} onSwitch={onSwitch} />;
    case 'resume':
      return <SendDialog invitations={[]} resume={action} onSent={onSent} onSendStart={onSendStart} onClose={onClose} onSwitch={onSwitch} />;
    case 'copy':
      return <CopyLinkDialog invitation={action.invitation} onClose={onClose} onSwitch={onSwitch} />;
    case 'regenerate':
      return <RegenerateDialog invitation={action.invitation} onClose={onClose} onSwitch={onSwitch} />;
    case 'regenerated':
      return <RegeneratedDialog invitation={action.invitation} onClose={onClose} onSwitch={onSwitch} />;
    case 'revoke':
      return <RevokeDialog invitation={action.invitation} onClose={onClose} />;
  }
}

/** A modal `dialog` with a title and a button row (ACCESSIBILITY_AND_I18N §2.5). */
function ActionModal({
  title,
  children,
  buttons,
  pending = false,
  onClose,
}: {
  title: string;
  children: ReactNode;
  buttons: ReactNode;
  pending?: boolean;
  onClose: () => void;
}) {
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
      <Modal className={`${modalClass} max-w-narrow`}>
        <Dialog className="flex flex-col gap-4 outline-none">
          <Heading slot="title" className="text-xl font-semibold tracking-tight text-balance">
            {title}
          </Heading>
          <div className="flex flex-col gap-3 text-pretty">{children}</div>
          <div className="flex flex-wrap justify-end gap-2 border-t border-line-subtle pt-4">{buttons}</div>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
}

const NAMES_SHOWN = 5;

/**
 * Household names, isolated for bidi (ACCESSIBILITY_AND_I18N §3.4), at most five then "and N more".
 * `total` counts households beyond `names` too (those whose name couldn't be loaded).
 */
function NameList({ names, total = names.length, pending = false }: { names: string[]; total?: number; pending?: boolean }) {
  const { t } = useI18n();
  if (total === 0) return null;
  const shown = names.slice(0, NAMES_SHOWN);
  // While names are still loading, "and N more" would count them and then shrink as they arrive:
  // a neutral placeholder keeps the list from jumping (PR #58 review).
  if (pending) {
    return (
      <ul className="mt-1 list-disc rounded-md bg-surface py-2 pe-3 ps-8 text-sm" aria-busy="true">
        {shown.map((name, index) => (
          <li key={`${name}-${String(index)}`}>
            <bdi>{name}</bdi>
          </li>
        ))}
        <li className="list-none text-fg-muted">{t('invitations.namesLoading')}</li>
      </ul>
    );
  }
  return (
    <ul className="mt-1 list-disc rounded-md bg-surface py-2 pe-3 ps-8 text-sm">
      {shown.map((name, index) => (
        <li key={`${name}-${String(index)}`}>
          <bdi>{name}</bdi>
        </li>
      ))}
      {total > shown.length && <li className="list-none text-fg-muted">{t('invitations.andMore', { count: total - shown.length })}</li>}
    </ul>
  );
}

/**
 * The skipped households of a send result by name. A resumed or blocked send can skip households the
 * dialog has no name for (not in the selection, not on this page): the first five of those are
 * loaded with `getInvitation`; one that can't be loaded only counts in "and N more".
 */
function SkippedNames({ ids, names }: { ids: string[]; names: Map<string, string> }) {
  const { wedding } = useCurrentWedding();
  const shownIds = ids.slice(0, NAMES_SHOWN);
  // Names the caller doesn't hold (a resumed send after a reload): a household's from its invitation,
  // a person's (D-106) from their guest record.
  const missing = shownIds.filter((id) => !names.has(id));
  const households = missing.filter((id) => !isPersonId(id));
  const people = missing.filter(isPersonId);
  // The poll interval, not forever: a household renamed in this session shows its new name.
  const options = { query: { staleTime: INVITATION_POLL_MS, retry: false } };
  const loadedHouseholds = useQueries({ queries: households.map((id) => getGetInvitationQueryOptions(wedding.id, id, options)) });
  const loadedPeople = useQueries({ queries: people.map((id) => getGetGuestQueryOptions(wedding.id, personGuestId(id), options)) });
  const pending = [...loadedHouseholds, ...loadedPeople].some((query) => query.isPending);
  const found = new Map(names);
  households.forEach((id, index) => {
    const name = loadedHouseholds[index]?.data?.householdName;
    if (name !== undefined) found.set(id, name);
  });
  people.forEach((id, index) => {
    const guest = loadedPeople[index]?.data;
    if (guest !== undefined) found.set(id, personName(guest));
  });
  return <NameList names={shownIds.flatMap((id) => (found.has(id) ? [found.get(id) ?? ''] : []))} total={ids.length} pending={pending} />;
}

const SKIP_REASONS: { reason: SkippedInvitationReason; key: MessageKey }[] = [
  { reason: 'ALREADY_SENDING', key: 'invitations.send.skipped.ALREADY_SENDING' },
  { reason: 'NO_CONTACT_EMAIL', key: 'invitations.send.skipped.NO_CONTACT_EMAIL' },
  { reason: 'REVOKED', key: 'invitations.send.skipped.REVOKED' },
  { reason: 'LINK_UNREADABLE', key: 'invitations.send.skipped.LINK_UNREADABLE' },
  { reason: 'NOT_ELIGIBLE', key: 'invitations.send.skipped.NOT_ELIGIBLE' },
];

/**
 * Send email (UX.md §10.3): a preflight from the rows the user selected, then `sendInvitations` with
 * an Idempotency-Key per confirmation, reused on network errors and 503 (three attempts, then "Try
 * again" with the same key), and the 202 result with every skipped household and why.
 */
function SendDialog({
  invitations,
  resume,
  onSent,
  onSendStart,
  onClose,
  onSwitch,
}: {
  invitations: LinkTarget[];
  resume?: { pending: PendingSend; names: Map<string, string> };
  onSent: (() => void) | undefined;
  onSendStart: (() => void) | undefined;
  onClose: () => void;
  onSwitch: (next: InvitationAction) => void;
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const [resend, setResend] = useState(false);
  const [phase, setPhase] = useState<'preflight' | 'sending' | 'unsure' | 'expired' | 'result'>(resume === undefined ? 'preflight' : 'sending');
  const [attempt, setAttempt] = useState(1);
  const [error, setError] = useState<string>();
  const [result, setResult] = useState<SendInvitationsResponse>();
  /** An earlier send in this tab is unconfirmed: it is checked first, its key never replaced (D-33). */
  const [blocked, setBlocked] = useState<PendingSend>();
  /** The key this dialog sent with and hasn't seen a terminal outcome for: retries replay it (D-33). */
  const [used, setUsed] = useState<PendingSend>();
  const check = preflight(invitations);
  const names = new Map(resume?.names ?? invitations.map((invitation) => [invitation.id, invitation.householdName]));
  const [ids] = useState(() => resume?.pending.ids);
  const toSend = ids ?? idsToSend(check, resend);

  const send = async (sendIds: string[]) => {
    setPhase('sending');
    setError(undefined);
    setAttempt(1);
    announce(t('invitations.send.sending'));
    // A retry ("Try again", Send after a 429) replays the key already used for these ids; its age is
    // checked again in `sendWithRetries`, so a dialog left open for hours never replays an expired key.
    const replay = resume?.pending ?? (used !== undefined && sameIds(used.ids, sendIds) ? used : undefined);
    try {
      const done = await sendWithRetries(wedding.id, sendIds, {
        resume: replay,
        onKey: setUsed,
        onStart: onSendStart,
        onAttempt: (next) => {
          setAttempt(next);
          announce(t('invitations.send.retrying', { attempt: next, attempts: SEND_ATTEMPTS }));
        },
      });
      forgetSend(wedding.id);
      setUsed(undefined);
      setResult(done);
      setPhase('result');
      announce(t('invitations.send.queued', { count: done.queued.length + done.queuedGuests.length }));
      onSent?.();
      void refresh.wedding(wedding.id);
    } catch (failure) {
      if (failure instanceof ExpiredSendError) {
        // No request was made: the server may have purged the key, so the user checks the states.
        setUsed(undefined);
        setError(t('invitations.resume.expired'));
        setPhase('expired');
        void refresh.wedding(wedding.id);
      } else if (failure instanceof UnconfirmedSendError) {
        // No request was made: the earlier send must be confirmed first ("Check the last send").
        setBlocked(failure.pending);
        setPhase('preflight');
      } else if (failure instanceof ApiProblemError && failure.code === 'WEDDING_NOT_PLANNING') {
        forgetSend(wedding.id);
        setUsed(undefined);
        setError(t('invitations.error.notPlanning'));
        setPhase('preflight');
        void refresh.wedding(wedding.id);
      } else if (failure instanceof ApiProblemError && failure.code === 'RATE_LIMITED') {
        // UX.md §10.3: 429 isn't a terminal outcome; the key stays for the retry after Retry-After.
        const message = actionErrorMessage(failure);
        setError(t(message.key, message.values));
        setPhase('preflight');
      } else if (isTerminalCommitProblem(failure)) {
        // 400, 403, 404, 409 archived, 422 key reused …: nothing was stored, so the key goes.
        forgetSend(wedding.id);
        setUsed(undefined);
        onActionError(failure);
        onClose();
      } else if (failure instanceof ApiProblemError && failure.code !== 'TEMPORARILY_UNAVAILABLE') {
        // 401 (sign-in round trip) or a 5xx other than 503: the outcome is unknown, the key stays.
        onActionError(failure);
        setPhase('unsure');
      } else {
        // Network or 503 after three attempts: the key stays, so "Try again" can't send twice.
        setPhase('unsure');
      }
    }
  };

  // A resumed send starts at once (the ref keeps React's development double effect to one request;
  // a second one would replay anyway, under the same key).
  const started = useRef(false);
  useEffect(() => {
    if (ids === undefined || started.current) return;
    started.current = true;
    void send(ids);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, on open
  }, []);

  if (phase === 'result' && result !== undefined) {
    const skippedBy = (reason: SkippedInvitationReason) => result.skipped.filter((skip) => skip.reason === reason).map(skippedId);
    const queued = result.queued.length + result.queuedGuests.length;
    return (
      <ActionModal
        title={t('invitations.send.resultTitle')}
        onClose={onClose}
        buttons={
          <Button slot="close" autoFocus className={primaryButton}>
            {t('dialog.close')}
          </Button>
        }
      >
        <p className="text-lg font-medium">{t('invitations.send.queued', { count: queued })}</p>
        {SKIP_REASONS.map(({ reason, key }) => {
          const skipped = skippedBy(reason);
          if (skipped.length === 0) return null;
          return (
            <div key={reason}>
              <p>{t(key, { count: skipped.length })}</p>
              <SkippedNames ids={skipped} names={names} />
            </div>
          );
        })}
        {queued > 0 && <p className="text-sm text-fg-muted">{t('invitations.send.gradual')}</p>}
      </ActionModal>
    );
  }

  const sending = phase === 'sending';
  const count = toSend.length;
  return (
    <ActionModal
      title={resume === undefined ? t('invitations.send.title') : t('invitations.resume.title')}
      onClose={onClose}
      pending={sending}
      buttons={
        <>
          <Button slot="close" autoFocus isDisabled={sending} className={secondaryButton}>
            {t('dialog.cancel')}
          </Button>
          <Button
            onPress={() => void send(toSend)}
            isPending={sending}
            isDisabled={count === 0 || count > SEND_MAX || blocked !== undefined || phase === 'expired'}
            aria-describedby={phase === 'expired' ? 'send-expired-hint' : undefined}
            className={primaryButton}
          >
            {sending
              ? attempt > 1
                ? t('invitations.send.retrying', { attempt, attempts: SEND_ATTEMPTS })
                : t('invitations.send.sending')
              : phase === 'unsure'
                ? t('invitations.send.tryAgain')
                : t('invitations.send.confirm', { count })}
          </Button>
        </>
      }
    >
      {phase === 'unsure' && (
        <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
          {t('invitations.send.unsure')}
        </p>
      )}
      {resume !== undefined ? (
        phase !== 'unsure' && phase !== 'expired' && <p>{t('invitations.resume.body', { count })}</p>
      ) : (
        <>
          <p className="text-lg font-medium">{count === 0 ? t('invitations.send.nothing') : t('invitations.send.willSend', { count })}</p>
          {check.already.length > 0 && (
            <div className="flex flex-col gap-1">
              <CheckboxField
                label={t('invitations.send.resend', { count: check.already.length })}
                checked={resend}
                disabled={sending || phase === 'unsure' || phase === 'expired'}
                onChange={setResend}
              />
              {check.responded > 0 && <p className="text-sm text-fg-muted">{t('invitations.send.respondedNote', { count: check.responded })}</p>}
            </div>
          )}
          {check.sending.length > 0 && (
            <div>
              <p>{t('invitations.send.skipped.ALREADY_SENDING', { count: check.sending.length })}</p>
              <NameList names={check.sending.map((invitation) => invitation.householdName)} />
            </div>
          )}
          {check.noEmail.length > 0 && (
            <div>
              <p>{t('invitations.send.skipped.NO_CONTACT_EMAIL', { count: check.noEmail.length })}</p>
              <ul className="mt-1 list-disc rounded-md bg-surface py-2 pe-3 ps-8 text-sm">
                {check.noEmail.slice(0, 5).map((invitation) => (
                  <li key={invitation.id} className="py-1">
                    <span className="flex flex-wrap items-center gap-2">
                      <bdi>{invitation.householdName}</bdi>
                      <Button
                        isDisabled={sending}
                        onPress={() => {
                          onSwitch({ kind: 'copy', invitation });
                        }}
                        aria-label={t('invitations.action.copyFor', { name: invitation.householdName })}
                        className={rowButton}
                      >
                        {t('invitations.action.copy')}
                      </Button>
                    </span>
                  </li>
                ))}
                {check.noEmail.length > 5 && <li className="list-none text-fg-muted">{t('invitations.andMore', { count: check.noEmail.length - 5 })}</li>}
              </ul>
            </div>
          )}
          {check.revoked.length > 0 && (
            <div>
              <p>{t('invitations.send.skipped.REVOKED', { count: check.revoked.length })}</p>
              <NameList names={check.revoked.map((invitation) => invitation.householdName)} />
            </div>
          )}
          {check.unreadable.length > 0 && (
            <div>
              <p>{t('invitations.send.skipped.LINK_UNREADABLE', { count: check.unreadable.length })}</p>
              <NameList names={check.unreadable.map((invitation) => invitation.householdName)} />
            </div>
          )}
          {count > SEND_MAX && <p className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">{t('invitations.send.tooMany', { max: SEND_MAX })}</p>}
        </>
      )}
      {error !== undefined && (
        <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
          {error}
        </p>
      )}
      {phase === 'expired' && (
        // Send stays disabled after an expired key (§10.3: check the states first); say what to do.
        <p id="send-expired-hint" className="text-sm text-fg-muted">
          {t('invitations.send.expiredHint')}
        </p>
      )}
      {blocked !== undefined && (
        <div role="alert" className="flex flex-col items-start gap-2 rounded-md bg-warning-subtle px-3 py-3 text-warning-fg">
          <p>{t('invitations.send.blocked', { count: blocked.ids.length })}</p>
          <Button
            onPress={() => {
              onSwitch({ kind: 'resume', pending: blocked, names });
            }}
            className={secondaryButton}
          >
            {t('invitations.send.checkLast')}
          </Button>
        </div>
      )}
    </ActionModal>
  );
}

type Reveal = { status: 'loading' } | { status: 'ready'; url: string; copied: boolean } | { status: 'revoked' } | { status: 'failed'; message: string };

/**
 * Copy link (UX.md §6.9, INV-5): `revealInvitationLink` (a POST, audited, `no-store`), then the
 * Clipboard API, with the URL also in a read-only field for manual copying. The URL lives only in
 * this dialog's state: never in the query cache (a plain call, not a mutation hook), a toast,
 * storage or a log, and it is gone when the dialog closes.
 */
function CopyLinkDialog({ invitation, onClose, onSwitch }: { invitation: LinkTarget; onClose: () => void; onSwitch: (next: InvitationAction) => void }) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const refresh = useRefresh();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const [reveal, setReveal] = useState<Reveal>({ status: 'loading' });
  const alive = useRef(true);
  const started = useRef(false);

  useEffect(() => {
    alive.current = true;
    if (!started.current) {
      started.current = true;
      void (async () => {
        try {
          const link =
            invitation.personal === undefined
              ? await revealInvitationLink(wedding.id, invitation.id)
              : await revealPersonalInvitationLink(wedding.id, invitation.personal.invitationId, invitation.personal.guestId);
          const copied = await copyToClipboard(link.url);
          if (!alive.current) return;
          setReveal({ status: 'ready', url: link.url, copied });
          announce(copied ? t('invitations.copy.copied') : t('invitations.copy.manual'));
        } catch (error) {
          if (!alive.current) return;
          if (error instanceof ApiProblemError && error.code === 'INVITATION_REVOKED') {
            setReveal({ status: 'revoked' });
            void refresh.wedding(wedding.id);
          } else if (error instanceof ApiProblemError && (error.code === 'PERSONAL_LINKS_OFF' || error.code === 'NOT_ELIGIBLE')) {
            setReveal({ status: 'failed', message: t('invitations.error.notPersonal') });
            void refresh.wedding(wedding.id);
          } else if (error instanceof ApiProblemError && error.code === 'WEDDING_NOT_PLANNING') {
            setReveal({ status: 'failed', message: t('invitations.error.notPlanning') });
            void refresh.wedding(wedding.id);
          } else {
            onActionError(error);
            onClose();
          }
        }
      })();
    }
    return () => {
      alive.current = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- one reveal per opening (each is audited)
  }, []);

  const copyAgain = async (url: string) => {
    const copied = await copyToClipboard(url);
    setReveal({ status: 'ready', url, copied });
    announce(copied ? t('invitations.copy.copied') : t('invitations.copy.manual'));
  };

  return (
    <ActionModal
      title={t('invitations.copy.title', { name: invitation.householdName })}
      onClose={onClose}
      buttons={
        <>
          {reveal.status === 'revoked' && permissions.canUseInvitationLinks && (
            <Button
              onPress={() => {
                onSwitch({ kind: 'regenerate', invitation });
              }}
              className={secondaryButton}
            >
              {t('invitations.action.regenerate')}
            </Button>
          )}
          {reveal.status === 'ready' && (
            <Button onPress={() => void copyAgain(reveal.url)} className={secondaryButton}>
              {t('invitations.copy.again')}
            </Button>
          )}
          <Button slot="close" autoFocus className={primaryButton}>
            {t('dialog.close')}
          </Button>
        </>
      }
    >
      {reveal.status === 'loading' && (
        <p aria-busy="true" className="text-fg-muted">
          {t('invitations.copy.loading')}
        </p>
      )}
      {reveal.status === 'ready' && (
        <>
          <p className={reveal.copied ? 'flex items-center gap-2 font-medium text-success-fg' : ''}>
            {reveal.copied && <CheckIcon />}
            {reveal.copied ? t('invitations.copy.copied') : t('invitations.copy.manual')}
          </p>
          <label className="flex flex-col gap-1">
            <span className="font-medium">{t('invitations.copy.field')}</span>
            <input
              readOnly
              dir="ltr"
              value={reveal.url}
              onFocus={(event) => {
                event.currentTarget.select();
              }}
              className="min-h-control w-full rounded-md border border-line-strong bg-surface px-3 font-mono text-sm text-fg"
            />
          </label>
          <p className="text-sm">{isSolo(invitation.memberCount) ? t('invitations.copy.warningSolo') : t('invitations.copy.warning')}</p>
        </>
      )}
      {reveal.status === 'revoked' && (
        <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
          {t('invitations.error.revoked')}
        </p>
      )}
      {reveal.status === 'failed' && (
        <p role="alert" className="rounded-md bg-danger-subtle px-3 py-2 text-danger-fg">
          {reveal.message}
        </p>
      )}
    </ActionModal>
  );
}

/** Regenerate (INV-6): confirm, then offer "Copy new link" / "Send email". `ANONYMIZED` → no retry. */
function RegenerateDialog({ invitation, onClose, onSwitch }: { invitation: LinkTarget; onClose: () => void; onSwitch: (next: InvitationAction) => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const onActionError = useActionError(wedding.id);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string>();
  const [final, setFinal] = useState(false);

  const confirm = async () => {
    setPending(true);
    setError(undefined);
    try {
      const personal = invitation.personal;
      const updated =
        personal === undefined
          ? await regenerateInvitationLink(wedding.id, invitation.id)
          : personalTarget(
              { id: personal.invitationId, householdId: invitation.householdId },
              await regeneratePersonalInvitationLink(wedding.id, personal.invitationId, personal.guestId),
            );
      void refresh.wedding(wedding.id);
      onSwitch({ kind: 'regenerated', invitation: updated });
    } catch (failure) {
      if (failure instanceof ApiProblemError && (failure.code === 'PERSONAL_LINKS_OFF' || failure.code === 'NOT_ELIGIBLE')) {
        // D-106: the switch was turned off, or the person stopped being eligible, meanwhile.
        setError(t('invitations.error.notPersonal'));
        setFinal(true);
        void refresh.wedding(wedding.id);
      } else if (failure instanceof ApiProblemError && failure.code === 'ANONYMIZED') {
        // The link was removed for good (erasure, deletion, a move out, retention): no retry offered.
        setError(t('invitations.error.anonymized'));
        setFinal(true);
        void refresh.wedding(wedding.id);
      } else if (failure instanceof ApiProblemError && failure.code === 'WEDDING_NOT_PLANNING') {
        setError(t('invitations.error.notPlanning'));
        setFinal(true);
        void refresh.wedding(wedding.id);
      } else {
        onActionError(failure);
        onClose();
      }
    } finally {
      setPending(false);
    }
  };

  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('invitations.regenerate.title', { name: invitation.householdName })}
      {...(final ? {} : { confirmLabel: t('invitations.regenerate.confirm'), onConfirm: () => void confirm() })}
      pending={pending}
      error={error}
    >
      <p>{t('invitations.regenerate.body')}</p>
    </ConfirmDialog>
  );
}

/** After a regenerate: the new link isn't shown until asked for (each reveal is audited). */
function RegeneratedDialog({ invitation, onClose, onSwitch }: { invitation: LinkTarget; onClose: () => void; onSwitch: (next: InvitationAction) => void }) {
  const { t } = useI18n();
  const { permissions } = useCurrentWedding();
  const announce = useAnnounce();
  useEffect(() => {
    announce(t('invitations.regenerate.done'));
  }, [announce, t]);
  return (
    <ActionModal
      title={t('invitations.regenerate.doneTitle', { name: invitation.householdName })}
      onClose={onClose}
      buttons={
        <>
          <Button slot="close" className={secondaryButton}>
            {t('dialog.close')}
          </Button>
          {permissions.canUseInvitationLinks && invitation.hasContactEmail && (
            <Button
              onPress={() => {
                onSwitch({ kind: 'send', invitations: [invitation] });
              }}
              className={secondaryButton}
            >
              {t('invitations.action.send')}
            </Button>
          )}
          {permissions.canUseInvitationLinks && (
            <Button
              autoFocus
              onPress={() => {
                onSwitch({ kind: 'copy', invitation });
              }}
              className={primaryButton}
            >
              {t('invitations.regenerate.copyNew')}
            </Button>
          )}
        </>
      }
    >
      <p>{t('invitations.regenerate.done')}</p>
    </ActionModal>
  );
}

/**
 * Revoke (INV-6): confirm; the household can't answer until a new link is created. D-106: the
 * adults' personal links are separate links and keep working; a personal revoke leaves the
 * household link alone.
 */
function RevokeDialog({ invitation, onClose }: { invitation: LinkTarget; onClose: () => void }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const [pending, setPending] = useState(false);

  const confirm = async () => {
    setPending(true);
    try {
      if (invitation.personal === undefined) await revokeInvitationLink(wedding.id, invitation.id);
      else await revokePersonalInvitationLink(wedding.id, invitation.personal.invitationId, invitation.personal.guestId);
      toast('success', t('invitations.revoke.done', { name: invitation.householdName }));
      void refresh.wedding(wedding.id);
      onClose();
    } catch (failure) {
      onActionError(failure);
      onClose();
    } finally {
      setPending(false);
    }
  };

  return (
    <ConfirmDialog
      isOpen
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t('invitations.revoke.title', { name: invitation.householdName })}
      confirmLabel={t('invitations.revoke.confirm')}
      onConfirm={() => void confirm()}
      pending={pending}
    >
      <p>
        {invitation.personal !== undefined
          ? t('invitations.revoke.bodyPerson')
          : invitation.personalLinks
            ? t('invitations.revoke.bodyWithPersonal')
            : t('invitations.revoke.body')}
      </p>
    </ConfirmDialog>
  );
}

/** The "no email" remedy: a link to the household editor, where the contact email is set. */
export function AddEmailLink({ invitation }: { invitation: LinkTarget }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  return (
    <Link to={weddingPath(wedding.id, `households/${invitation.householdId}`)} className={linkClass}>
      {t('invitations.action.addEmail')}
    </Link>
  );
}

/** A wedding-zone date for an instant, or "—" (ACCESSIBILITY_AND_I18N §4.4). */
export function useInstantDate() {
  const { locale } = useI18n();
  const { wedding } = useCurrentWedding();
  return (instant: string | null) => (instant === null ? '—' : formatInstantDate(locale, instant, wedding.timeZone));
}

/**
 * A FAILED row's reason and remedies (UX.md §6.9; PROBLEM_TYPES §6). D-86: "Failed: link needs
 * regenerating" offers Regenerate right here, unless the link was removed for good (`anonymized`).
 */
export function FailureNote({ invitation, onRegenerate }: { invitation: LinkTarget; onRegenerate?: () => void }) {
  const { t } = useI18n();
  const { permissions } = useCurrentWedding();
  const unreadable = linkUnreadable(invitation);
  if (invitation.displayState !== 'FAILED' && !unreadable) return null;
  return (
    <div className="mt-1 flex flex-col items-start gap-1">
      <p className="text-sm text-warning-fg">{t(failureMessageKey(invitation.lastFailureCode))}</p>
      {unreadable && onRegenerate !== undefined && permissions.canUseInvitationLinks && canRegenerate(invitation) && (
        <Button
          onPress={onRegenerate}
          aria-label={t('invitations.action.regenerateFor', { name: invitation.householdName })}
          className={rowButton}
        >
          {t('invitations.action.regenerateEllipsis')}
        </Button>
      )}
    </div>
  );
}

/** The completed-wedding notice (UX.md §5.2): links are dead, so send, copy and regenerate are hidden. */
export function LinksDeadNotice() {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  if (wedding.status !== 'COMPLETED') return null;
  return <p className="rounded-md bg-info-subtle px-4 py-3 text-info-fg">{t('invitations.completed')}</p>;
}
