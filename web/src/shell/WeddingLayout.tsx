import { useState } from 'react';
import { Button, Dialog, Modal, ModalOverlay } from 'react-aria-components';
import { NavLink, Outlet, useParams } from 'react-router';
import { useI18n } from '../i18n/I18nProvider';
import type { MessageKey } from '../i18n/locale';
import { CloseIcon, MenuIcon } from './icons';
import { PortalMain } from './PortalMain';

const NAV_ITEMS: readonly { path: string; label: MessageKey; end?: boolean }[] = [
  { path: '', label: 'shell.nav.dashboard', end: true },
  { path: 'guests', label: 'shell.nav.guests' },
  { path: 'invitations', label: 'shell.nav.invitations' },
  { path: 'seating', label: 'shell.nav.seating' },
  { path: 'settings', label: 'shell.nav.settings' },
];

function WeddingNav({ weddingId, onNavigate }: { weddingId: string; onNavigate?: () => void }) {
  const { t } = useI18n();
  return (
    <nav aria-label={t('shell.nav.label')} className="flex flex-col gap-4">
      {/* Wedding context (UX.md §3): display name, event date and status badge come from getWedding. */}
      <p className="px-3 font-semibold">{t('shell.wedding.placeholder')}</p>
      <ul className="flex flex-col gap-1">
        {NAV_ITEMS.map((item) => (
          <li key={item.path}>
            <NavLink
              to={`/weddings/${weddingId}${item.path === '' ? '' : `/${item.path}`}`}
              end={item.end ?? false}
              onClick={onNavigate}
              className={({ isActive }) =>
                `flex min-h-target items-center rounded-md px-3 ${isActive ? 'bg-selected font-semibold text-fg-accent' : 'text-fg hover:bg-sunken'}`
              }
            >
              {t(item.label)}
            </NavLink>
          </li>
        ))}
      </ul>
    </nav>
  );
}

/** Below `bp.lg` the side navigation is a drawer behind a menu button (UX.md §3). */
export function WeddingNavDrawer({ weddingId }: { weddingId: string }) {
  const { t } = useI18n();
  const [isOpen, setOpen] = useState(false);
  return (
    <>
      <Button
        aria-label={t('shell.nav.open')}
        onPress={() => {
          setOpen(true);
        }}
        className="inline-flex size-control items-center justify-center rounded-md data-hovered:bg-surface lg:hidden"
      >
        <MenuIcon />
      </Button>
      <ModalOverlay isOpen={isOpen} onOpenChange={setOpen} isDismissable className="fixed inset-0 z-(--wf-z-dialog) bg-sunken/80 lg:hidden">
        <Modal className="fixed inset-y-0 start-0 w-sidebar bg-surface p-4 shadow-3">
          <Dialog aria-label={t('shell.nav.label')} className="flex flex-col gap-4 outline-none">
            <Button
              aria-label={t('shell.nav.close')}
              slot="close"
              className="inline-flex size-control items-center justify-center self-end rounded-md data-hovered:bg-sunken"
            >
              <CloseIcon />
            </Button>
            <WeddingNav
              weddingId={weddingId}
              onNavigate={() => {
                setOpen(false);
              }}
            />
          </Dialog>
        </Modal>
      </ModalOverlay>
    </>
  );
}

/** `/weddings/:weddingId/*`: persistent side navigation at `bp.lg` and wider. */
export function WeddingLayout() {
  const { weddingId = '' } = useParams();
  return (
    <div className="flex flex-1">
      <aside className="hidden w-sidebar shrink-0 border-e border-line-subtle bg-surface p-4 lg:block">
        <WeddingNav weddingId={weddingId} />
      </aside>
      <PortalMain>
        <Outlet />
      </PortalMain>
    </div>
  );
}
