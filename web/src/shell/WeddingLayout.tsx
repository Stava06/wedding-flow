import { useEffect, useMemo, useRef, useState } from 'react';
import { Button, Dialog, Modal, ModalOverlay } from 'react-aria-components';
import { NavLink, Outlet, useParams } from 'react-router';
import { useGetWedding, useListMembers } from '../api/generated/endpoints/wedding/wedding';
import type { Wedding } from '../api/generated/model';
import { ApiProblemError } from '../api/http/problem';
import { anonymizationDate, hasRole, isReadOnly, permissionsOf } from '../api/weddingAccess';
import { useEnumLabel, WeddingStatusBadge } from '../components/badges';
import { formatInstantDate, formatLocalDate } from '../i18n/format';
import { useI18n } from '../i18n/I18nProvider';
import type { MessageKey } from '../i18n/locale';
import { NotFoundPage } from '../pages/NotFoundPage';
import { ErrorPanel } from './ErrorPanel';
import { CalendarIcon, CloseIcon, LockIcon, MenuIcon } from './icons';
import { Page } from './Page';
import { PortalMain } from './PortalMain';
import { useToast } from './Toasts';
import { WeddingContext } from './WeddingContext';

const NAV_ITEMS: readonly { path: string; label: MessageKey; end?: boolean }[] = [
  { path: '', label: 'shell.nav.dashboard', end: true },
  { path: 'guests', label: 'shell.nav.guests' },
  { path: 'invitations', label: 'shell.nav.invitations' },
  { path: 'seating', label: 'shell.nav.seating' },
  { path: 'settings', label: 'shell.nav.settings' },
];

function WeddingContextHeader({ wedding }: { wedding: Wedding | undefined }) {
  const { t, locale } = useI18n();
  if (wedding === undefined) return <p className="px-3 font-semibold">{t('shell.wedding.placeholder')}</p>;
  return (
    <div className="flex flex-col gap-1 px-3">
      <p dir="auto" className="font-semibold">
        {wedding.displayName}
      </p>
      <p className="flex items-center gap-1 text-sm text-fg-muted">
        <CalendarIcon />
        {formatLocalDate(locale, wedding.eventDate, 'medium')}
      </p>
      {wedding.status !== 'PLANNING' && (
        <p>
          <WeddingStatusBadge status={wedding.status} />
        </p>
      )}
    </div>
  );
}

function WeddingNav({ weddingId, onNavigate }: { weddingId: string; onNavigate?: () => void }) {
  const { t } = useI18n();
  const wedding = useWeddingQuery(weddingId).data;
  return (
    <nav aria-label={t('shell.nav.label')} className="flex flex-col gap-4">
      {/* Wedding context (UX.md §3): display name, event date and the status badge when not PLANNING. */}
      <WeddingContextHeader wedding={wedding} />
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

/** `getWedding` for the subtree (UX.md §2.2); refetched on window focus, so a role or status change shows up. */
export function useWeddingQuery(weddingId: string) {
  return useGetWedding(weddingId);
}

/** The read-only banner (UX.md §5.2): `readonly.banner` tokens, a lock icon, announced on first show. */
/**
 * The read-only banner (UX.md §5.2), on every page of an `ARCHIVED`/`CANCELLED` wedding. When the
 * last OWNER has left (D-47) it adds the ownerless line with the anonymization date; the member list
 * is loaded only for read-only weddings (and shared with the members page's cache).
 */
function ReadOnlyBanner({ wedding }: { wedding: Wedding }) {
  const { t, locale } = useI18n();
  const readOnly = isReadOnly(wedding.status);
  const members = useListMembers(wedding.id, { query: { enabled: readOnly } });
  if (!readOnly) return null;
  const ownerless = members.data !== undefined && !members.data.some((member) => member.role === 'OWNER');
  const anonymizeOn = anonymizationDate(wedding);
  const at = wedding.status === 'CANCELLED' ? wedding.cancelledAt : wedding.archivedAt;
  const date = at === null ? undefined : formatInstantDate(locale, at, wedding.timeZone, 'long');
  const headline =
    wedding.status === 'CANCELLED'
      ? date === undefined
        ? t('wedding.readOnly.cancelledUndated')
        : t('wedding.readOnly.cancelled', { date })
      : date === undefined
        ? t('wedding.readOnly.archivedUndated')
        : t('wedding.readOnly.archived', { date });
  const roleLine =
    wedding.status === 'CANCELLED'
      ? undefined
      : hasRole(wedding.myRole, 'EDITOR')
        ? t('wedding.readOnly.archivedEditor')
        : t('wedding.readOnly.archivedViewer');
  return (
    <div role="status" className="flex items-start gap-2 border-b border-line-subtle bg-readonly-bg px-4 py-3 text-readonly-fg">
      <span className="pt-1">
        <LockIcon />
      </span>
      <div className="flex flex-col gap-1">
        <p>
          {headline}
          {roleLine !== undefined && <> {roleLine}</>}
        </p>
        {ownerless && anonymizeOn !== undefined && <p>{t('members.ownerless', { date: formatLocalDate(locale, anonymizeOn) })}</p>}
      </div>
    </div>
  );
}

/** "Your role on this wedding is now Viewer." when a refetch shows another role (UX.md §5.1). */
function useRoleChangeToast(wedding: Wedding | undefined) {
  const { t } = useI18n();
  const toast = useToast();
  const label = useEnumLabel();
  const previous = useRef<{ id: string; role: string } | undefined>(undefined);
  useEffect(() => {
    if (wedding === undefined) return;
    const before = previous.current;
    if (before !== undefined && before.id === wedding.id && before.role !== wedding.myRole) {
      toast('info', t('wedding.roleChanged', { role: label('role', wedding.myRole) }));
    }
    previous.current = { id: wedding.id, role: wedding.myRole };
  }, [wedding, toast, t, label]);
}

/** `/weddings/:weddingId/*`: persistent side navigation at `bp.lg` and wider. */
export function WeddingLayout() {
  const { t } = useI18n();
  const { weddingId = '' } = useParams();
  const query = useWeddingQuery(weddingId);
  const wedding = query.data;
  useRoleChangeToast(wedding);
  const current = useMemo(() => (wedding === undefined ? null : { wedding, permissions: permissionsOf(wedding) }), [wedding]);

  if (query.error instanceof ApiProblemError && query.error.status === 404) {
    // A wedding the user can't access looks like an unknown page (IAM-5, UX.md §2.2 `*`).
    return (
      <PortalMain>
        <NotFoundPage />
      </PortalMain>
    );
  }

  return (
    <div className="flex flex-1 flex-col">
      {wedding !== undefined && <ReadOnlyBanner wedding={wedding} />}
      <div className="flex flex-1">
        <aside className="hidden w-sidebar shrink-0 border-e border-line-subtle bg-surface p-4 lg:block">
          <WeddingNav weddingId={weddingId} />
        </aside>
        <PortalMain>
          {current !== null ? (
            <WeddingContext value={current}>
              <Outlet />
            </WeddingContext>
          ) : query.isError ? (
            <Page titleKey="wedding.loadFailed.title">
              <ErrorPanel error={query.error} onRetry={() => void query.refetch()} />
            </Page>
          ) : (
            <div aria-busy="true" className="flex flex-col gap-3">
              <p className="text-fg-muted">{t('wedding.loading')}</p>
              <div aria-hidden="true" className="h-8 w-full max-w-narrow rounded-md bg-sunken" />
              <div aria-hidden="true" className="h-8 w-full max-w-narrow rounded-md bg-sunken" />
            </div>
          )}
        </PortalMain>
      </div>
    </div>
  );
}
