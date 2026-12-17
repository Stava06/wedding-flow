import { useEffect, useRef, useState } from 'react';
import { Button, Dialog, Heading, Modal, ModalOverlay } from 'react-aria-components';
import { useNavigate } from 'react-router';
import { setUnauthenticatedHandler } from '../api/http/fetcher';
import { LOGIN_PATH, rememberReturnTo, SIGNED_OUT_STORAGE_KEY } from '../api/session';
import { useI18n } from '../i18n/I18nProvider';

/** Routes that never need a session; a 401 there (the landing page's getMe probe) is expected. */
const PUBLIC_PATHS = ['/', '/rsvp', '/invite', '/signed-out'];

function signIn(): void {
  rememberReturnTo(window.location.pathname);
  window.location.assign(LOGIN_PATH);
}

/**
 * The 401 `unauthenticated` handling of UX.md §8.3 (API.md §A14):
 * - a read (page load, polling) → remember the path and sign in again at once (top-level navigation);
 * - a write → don't navigate away; a modal explains and offers "Sign in again" (D-53: no drafts).
 *   "Copy my changes" arrives with the first form slice.
 * Signing out in another tab sends this tab to the signed-out page.
 */
export function useSessionExpiry(): { expired: boolean } {
  const [expired, setExpired] = useState(false);
  const redirecting = useRef(false);
  const navigate = useNavigate();

  useEffect(
    () =>
      setUnauthenticatedHandler(({ method }) => {
        if (PUBLIC_PATHS.includes(window.location.pathname) || redirecting.current) return;
        if (method === 'GET' || method === 'HEAD') {
          redirecting.current = true;
          signIn();
        } else {
          setExpired(true);
        }
      }),
    [],
  );

  useEffect(() => {
    const onStorage = (event: StorageEvent) => {
      if (event.key === SIGNED_OUT_STORAGE_KEY && !PUBLIC_PATHS.includes(window.location.pathname)) {
        void navigate('/signed-out', { replace: true });
      }
    };
    window.addEventListener('storage', onStorage);
    return () => {
      window.removeEventListener('storage', onStorage);
    };
  }, [navigate]);

  return { expired };
}

export function SessionExpiredDialog({ isOpen }: { isOpen: boolean }) {
  const { t } = useI18n();
  return (
    <ModalOverlay isOpen={isOpen} className="fixed inset-0 z-(--wf-z-dialog) flex items-center justify-center bg-sunken/80 p-4">
      <Modal className="w-full max-w-narrow rounded-lg bg-canvas p-6 shadow-3">
        <Dialog role="alertdialog" className="flex flex-col gap-4 outline-none">
          <Heading slot="title" className="text-xl font-semibold">
            {t('session.expired.title')}
          </Heading>
          <p>{t('session.expired.body')}</p>
          <div className="flex justify-end gap-2">
            <Button
              onPress={signIn}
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
