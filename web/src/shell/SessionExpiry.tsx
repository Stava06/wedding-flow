import { useEffect, useRef, useState } from 'react';
import { Button, Dialog, Heading, Modal, ModalOverlay } from 'react-aria-components';
import { useLocation, useNavigate } from 'react-router';
import { setUnauthenticatedHandler } from '../api/http/fetcher';
import { isAppEntry, signIn, SIGNED_OUT_STORAGE_KEY, signInStartedRecently } from '../api/session';
import { useI18n } from '../i18n/I18nProvider';
import { useAnnounce } from './LiveRegions';
import { collectUnsavedChanges } from './unsavedChanges';

/** Routes that never need a session; a 401 there (the landing page's getMe probe) is expected. */
const PUBLIC_PATHS = ['/', '/rsvp', '/invite', '/signed-out'];

export interface SessionExpiryState {
  expired: boolean;
  /** The plain-text unsaved changes captured when the session ended (UX.md §8.3), if any. */
  unsavedChanges: string | undefined;
  signInAgain: () => void;
}

/**
 * The 401 `unauthenticated` handling of UX.md §8.3 (API.md §A14):
 * - a read (page load, polling) with no dirty form → remember the path and sign in again at once
 *   (top-level navigation to the BFF login start);
 * - a write, or any 401 while a form is dirty → don't navigate away; a modal explains and offers
 *   "Copy my changes" (when there are some) and "Sign in again" (D-53: no stored drafts).
 * - a 401 on `/app` within SIGN_IN_LOOP_WINDOW_MS of this tab's last sign-in start → no redirect: the
 *   session didn't stick, and `/app` shows "We couldn't keep you signed in" instead of looping.
 * Signing out in another tab sends this tab to the signed-out page.
 *
 * The path comes from the router (not `window.location`), so it is the route the user is on.
 */
export function useSessionExpiry(): SessionExpiryState {
  const [expired, setExpired] = useState(false);
  const [unsavedChanges, setUnsavedChanges] = useState<string | undefined>();
  const redirecting = useRef(false);
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const currentPath = useRef(pathname);
  useEffect(() => {
    currentPath.current = pathname;
  }, [pathname]);

  useEffect(
    () =>
      setUnauthenticatedHandler(({ method }) => {
        if (PUBLIC_PATHS.includes(currentPath.current) || redirecting.current) return;
        if (isAppEntry(currentPath.current) && signInStartedRecently()) return; // AppEntryPage explains
        const changes = collectUnsavedChanges();
        if ((method === 'GET' || method === 'HEAD') && changes === undefined) {
          redirecting.current = true;
          signIn(currentPath.current);
        } else {
          setUnsavedChanges(changes);
          setExpired(true);
        }
      }),
    [],
  );

  useEffect(() => {
    const onStorage = (event: StorageEvent) => {
      if (event.key === SIGNED_OUT_STORAGE_KEY && !PUBLIC_PATHS.includes(currentPath.current)) {
        void navigate('/signed-out', { replace: true });
      }
    };
    window.addEventListener('storage', onStorage);
    return () => {
      window.removeEventListener('storage', onStorage);
    };
  }, [navigate]);

  return {
    expired,
    unsavedChanges,
    signInAgain: () => {
      redirecting.current = true;
      signIn(currentPath.current);
    },
  };
}

type CopyState = 'idle' | 'copied' | 'failed';

export function SessionExpiredDialog({ expired, unsavedChanges, signInAgain }: SessionExpiryState) {
  const { t } = useI18n();
  const announce = useAnnounce();
  const [copyState, setCopyState] = useState<CopyState>('idle');

  const copy = async () => {
    if (unsavedChanges === undefined) return;
    try {
      await navigator.clipboard.writeText(unsavedChanges);
      setCopyState('copied');
      announce(t('session.expired.copied'));
    } catch {
      setCopyState('failed');
    }
  };

  const secondaryButton =
    'min-h-control rounded-md border border-line-strong px-4 font-medium text-fg data-hovered:bg-surface data-pressed:bg-sunken';

  return (
    <ModalOverlay isOpen={expired} className="fixed inset-0 z-(--wf-z-dialog) flex items-center justify-center bg-sunken/80 p-4">
      <Modal className="w-full max-w-narrow rounded-lg bg-canvas p-6 shadow-3">
        <Dialog role="alertdialog" className="flex flex-col gap-4 outline-none">
          <Heading slot="title" className="text-xl font-semibold">
            {t('session.expired.title')}
          </Heading>
          <p>{t('session.expired.body')}</p>
          {copyState === 'failed' && <p className="text-danger-fg">{t('session.expired.copyFailed')}</p>}
          <div className="flex flex-wrap justify-end gap-2">
            {unsavedChanges !== undefined && (
              <Button onPress={() => void copy()} className={secondaryButton}>
                {copyState === 'copied' ? t('session.expired.copied') : t('session.expired.copy')}
              </Button>
            )}
            <Button
              onPress={signInAgain}
              className="min-h-control rounded-md bg-accent px-4 font-medium text-on-accent data-hovered:bg-accent-hover"
            >
              {t('session.expired.signIn')}
            </Button>
          </div>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
}
