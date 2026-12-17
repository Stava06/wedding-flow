import { useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router';
import { ApiProblemError } from '../api/http/problem';
import { entryTarget, useMe } from '../api/me';
import { APP_ENTRY_PATH, signIn, signInStartedRecently, signInSucceeded, takeReturnTo } from '../api/session';
import { useI18n } from '../i18n/I18nProvider';
import { ErrorPanel } from '../shell/ErrorPanel';
import { Page } from '../shell/Page';

const STILL_LOADING_AFTER_MS = 10_000;

/**
 * `/app`, the fixed post-login target (UX.md §6.2, API.md §A14). Shows a skeleton while `getMe`
 * provisions the user (IAM-3) and sets the CSRF cookie (§A10), then goes to the remembered path
 * (`wf.returnTo`) or by wedding count. A 401 is handled globally: sign in, then back here. A 401
 * right after a sign-in (the session didn't stick) shows an error instead of looping (useSessionExpiry).
 */
export function AppEntryPage() {
  const { t } = useI18n();
  const me = useMe();
  const navigate = useNavigate();
  const routed = useRef(false);
  const [stillLoading, setStillLoading] = useState(false);

  useEffect(() => {
    // The ref keeps StrictMode's double effect from reading the (already cleared) returnTo twice.
    if (me.data === undefined || routed.current) return;
    routed.current = true;
    signInSucceeded();
    void navigate(takeReturnTo() ?? entryTarget(me.data), { replace: true });
  }, [me.data, navigate]);

  useEffect(() => {
    const timer = setTimeout(() => {
      setStillLoading(true);
    }, STILL_LOADING_AFTER_MS);
    return () => {
      clearTimeout(timer);
    };
  }, []);

  // Decided at load: a sign-in this page starts itself (the redirect below) must not count.
  const [cameBackFromSignIn] = useState(signInStartedRecently);
  const unauthenticated = me.error instanceof ApiProblemError && me.error.status === 401;
  // The 401 handler skipped the redirect for the same reason (useSessionExpiry).
  const signInLoop = unauthenticated && cameBackFromSignIn;
  // Any other 401 navigates away (useSessionExpiry); keep the skeleton up until the browser leaves.
  const failed = me.isError && (!unauthenticated || signInLoop);

  return (
    <Page titleKey="app.title">
      {failed ? (
        <ErrorPanel
          error={me.error}
          {...(signInLoop
            ? {
                messageKey: 'error.signInLoop' as const,
                // A deliberate new attempt (it restarts the loop window, so a repeat failure shows this again).
                onRetry: () => {
                  signIn(APP_ENTRY_PATH);
                },
              }
            : {
                onRetry: () => void me.refetch(),
              })}
        />
      ) : (
        <div aria-busy="true" className="flex flex-col gap-3">
          <p className="text-fg-muted">{t(stillLoading ? 'app.stillLoading' : 'app.loading')}</p>
          <div aria-hidden="true" className="h-8 w-full max-w-narrow rounded-md bg-sunken" />
          <div aria-hidden="true" className="h-8 w-full max-w-narrow rounded-md bg-sunken" />
        </div>
      )}
    </Page>
  );
}
