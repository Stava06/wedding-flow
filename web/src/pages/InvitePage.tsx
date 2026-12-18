import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Button } from 'react-aria-components';
import { Link, useNavigate } from 'react-router';
import { getGetMeQueryKey, getGetWeddingQueryKey, getWedding, useAcceptMemberInvite } from '../api/generated/endpoints/wedding/wedding';
import { ApiNetworkError, ApiProblemError } from '../api/http/problem';
import { captureInviteFragment, clearInvite, storedInvite } from '../api/invite';
import { ensureCsrfCookie, useMe } from '../api/me';
import { signIn } from '../api/session';
import { useRefresh, weddingPath } from '../api/weddings';
import { useEnumLabel } from '../components/badges';
import { primaryButton, secondaryButton, secondaryLink } from '../components/buttons';
import { useI18n } from '../i18n/I18nProvider';
import { ErrorPanel } from '../shell/ErrorPanel';
import { Page } from '../shell/Page';
import { SignOutForm } from '../shell/SignOutForm';
import { useToast } from '../shell/Toasts';

const INVITE_PATH = '/invite';

type Outcome =
  /** 404 `invalid-invite` (every cause identical, D-26) or another non-retryable 4xx. Token cleared. */
  | { kind: 'invalid' }
  /** 429 (bucket U2). Token cleared. */
  | { kind: 'rateLimited' }
  /** Network error or 5xx (after the D-36 retry): retryable, the token is kept. */
  | { kind: 'failed'; error: unknown }
  /** 401 on the accept: the session ended after getMe. Sign in again; the token is kept. */
  | { kind: 'signedOut' };

/** Network errors and 5xx may succeed on a retry; everything else won't. */
function isTransient(error: unknown): boolean {
  return error instanceof ApiNetworkError || (error instanceof ApiProblemError && error.status >= 500);
}

/**
 * `/invite#<token>`, co-owner invite acceptance (UX.md §6.16, flow §10.6, API.md §B2). The token is
 * taken out of the fragment and the address bar before anything else (api/invite.ts), kept for
 * this tab across sign-in, and sent once per attempt, in the body of acceptMemberInvite. A 404 looks
 * the same for every cause (D-26): "this invite can't be used with this account". A malformed
 * fragment is rejected at once, signed in or not. Nothing about the wedding is shown before
 * acceptance, because there is no unauthenticated lookup.
 */
export function InvitePage() {
  const { t, rich } = useI18n();
  const label = useEnumLabel();
  // Runs during the first render, before any request (§B2 step 1). Idempotent under StrictMode.
  const [invite] = useState(() => {
    captureInviteFragment();
    return storedInvite();
  });
  const me = useMe({ retry: false });
  const accept = useAcceptMemberInvite();
  const queryClient = useQueryClient();
  const refresh = useRefresh();
  const toast = useToast();
  const navigate = useNavigate();
  // One accept per attempt. Never re-armed by a failure: only "Try again" (a new attempt) or a new
  // page load (sign-in is a top-level navigation) sends the token again.
  const started = useRef(false);
  const [attempt, setAttempt] = useState(0);
  const signOutForm = useRef<HTMLFormElement>(null);
  const [outcome, setOutcome] = useState<Outcome | undefined>();
  const [signOutFailed, setSignOutFailed] = useState(false);

  useEffect(() => {
    if (invite.kind === 'malformed') clearInvite();
  }, [invite.kind]);

  const signedIn = me.data !== undefined;
  useEffect(() => {
    if (!signedIn || invite.kind !== 'token' || started.current) return;
    started.current = true;
    accept.mutate(
      { data: { token: invite.token } },
      {
        onSuccess: ({ weddingId, role }) => {
          void onAccepted(weddingId, role);
        },
        onError: (error) => {
          if (error instanceof ApiProblemError && error.status === 401) {
            // The session ended between getMe and the accept: show the sign-in prompt and keep the
            // token for the return trip. The cached getMe is dropped, so nothing else on this page
            // still believes it's signed in; it is not refetched in a loop.
            setOutcome({ kind: 'signedOut' });
            void queryClient.resetQueries({ queryKey: getGetMeQueryKey() });
            return;
          }
          if (isTransient(error)) {
            setOutcome({ kind: 'failed', error }); // not terminal: the token stays for "Try again" (D-71)
            return;
          }
          clearInvite(); // every terminal outcome (§B2 step 4)
          setOutcome(error instanceof ApiProblemError && error.status === 429 ? { kind: 'rateLimited' } : { kind: 'invalid' });
        },
      },
    );
    async function onAccepted(weddingId: string, role: string) {
      clearInvite();
      void refresh.me();
      let name: string | undefined;
      try {
        const wedding = await queryClient.query({ queryKey: getGetWeddingQueryKey(weddingId), queryFn: () => getWedding(weddingId) });
        name = wedding.displayName;
      } catch {
        name = undefined; // the dashboard loads it again; the toast just doesn't name it
      }
      const roleLabel = label('role', role);
      toast('success', name === undefined ? t('invite.joinedUnnamed', { role: roleLabel }) : t('invite.joined', { role: roleLabel, name }));
      void navigate(weddingPath(weddingId), { replace: true });
    }
  }, [signedIn, invite, attempt, accept, queryClient, refresh, toast, navigate, label, t]);

  const retry = () => {
    started.current = false;
    setOutcome(undefined);
    setAttempt((n) => n + 1);
  };

  const signOut = () => {
    setSignOutFailed(false);
    // prepareSignOut (SignOutForm) clears any stored invite before posting /logout (§B2 step 4).
    void ensureCsrfCookie().then(
      () => signOutForm.current?.requestSubmit(),
      () => {
        setSignOutFailed(true);
      },
    );
  };

  const unauthenticated = (me.error instanceof ApiProblemError && me.error.status === 401) || outcome?.kind === 'signedOut';

  let body;
  if (invite.kind === 'malformed') {
    // Nothing to sign in for: the link itself is broken (no request is sent).
    body = (
      <>
        <p role="alert">{t('invite.malformed')}</p>
        <p>{t('invite.invalidHelp')}</p>
        <p>
          <Link to="/weddings" className={secondaryLink}>
            {t('invite.toWeddings')}
          </Link>
        </p>
      </>
    );
  } else if (unauthenticated) {
    body =
      invite.kind === 'none' ? (
        <p>{t('invite.openAgain')}</p>
      ) : (
        <>
          <p>{rich('invite.signInFirst')}</p>
          <div className="flex flex-wrap gap-3">
            <Button
              className={primaryButton}
              onPress={() => {
                signIn(INVITE_PATH);
              }}
            >
              {t('landing.signIn')}
            </Button>
            <Button
              className={secondaryButton}
              onPress={() => {
                signIn(INVITE_PATH);
              }}
            >
              {t('landing.createAccount')}
            </Button>
          </div>
        </>
      );
  } else if (me.isError) {
    body = <ErrorPanel error={me.error} onRetry={() => void me.refetch()} />;
  } else if (me.data === undefined) {
    body = (
      <p aria-busy="true" className="text-fg-muted">
        {t('invite.checking')}
      </p>
    );
  } else if (outcome?.kind === 'failed') {
    body = <ErrorPanel error={outcome.error} onRetry={retry} />;
  } else if (outcome?.kind === 'rateLimited') {
    body = (
      <>
        <p role="alert">{t('invite.rateLimited')}</p>
        <p>
          <Link to="/weddings" className={secondaryLink}>
            {t('invite.toWeddings')}
          </Link>
        </p>
      </>
    );
  } else if (outcome?.kind === 'invalid') {
    const email = me.data.user.email ?? me.data.user.displayName ?? '';
    body = (
      <>
        <p role="alert">{rich('invite.invalid', { email })}</p>
        <p>{t('invite.invalidHelp')}</p>
        <div className="flex flex-wrap gap-3">
          <Button className={secondaryButton} onPress={signOut}>
            {t('invite.signOutOther')}
          </Button>
          <Link to="/weddings" className={secondaryLink}>
            {t('invite.toWeddings')}
          </Link>
        </div>
        {signOutFailed && (
          <p role="alert" className="text-danger-fg">
            {t('shell.account.signOutFailed')}
          </p>
        )}
        <SignOutForm ref={signOutForm} />
      </>
    );
  } else if (invite.kind === 'none') {
    // E.g. a new tab opened by the email-verification link: this tab never saw the token (§B2 step 5).
    body = (
      <>
        <p>{t('invite.openAgain')}</p>
        <p>
          <Link to="/weddings" className={secondaryLink}>
            {t('invite.toWeddings')}
          </Link>
        </p>
      </>
    );
  } else {
    body = (
      <p aria-busy="true" className="text-fg-muted">
        {t('invite.joining')}
      </p>
    );
  }

  return (
    <Page titleKey="invite.title">
      <div className="flex flex-col gap-4">{body}</div>
    </Page>
  );
}
