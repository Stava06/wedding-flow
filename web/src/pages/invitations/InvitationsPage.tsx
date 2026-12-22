import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useState } from 'react';
import { Button, Menu, MenuItem, MenuTrigger, Popover } from 'react-aria-components';
import { Link, useSearchParams } from 'react-router';
import { useDashboard } from '../../api/dashboard';
import { getListInvitationsQueryKey, listInvitations, searchInvitations } from '../../api/generated/endpoints/invitation/invitation';
import type { Invitation, ListInvitationsParams } from '../../api/generated/model';
import {
  canRegenerate,
  DISPLAY_STATES,
  INVITATION_PAGE_SIZE,
  INVITATION_POLL_MS,
  linkUnreadable,
  pendingSend,
  personalTarget,
  type LinkTarget,
  type PendingSend,
} from '../../api/invitations';
import { weddingPath } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { ghostButton, iconButton, linkClass, primaryButton, rowButton, secondaryButton, secondaryLink } from '../../components/buttons';
import { EmptyState } from '../../components/EmptyState';
import { badgeClass, cardClass, menuItemClass, popoverClass } from '../../components/surfaces';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { AddEmailLink, FailureNote, InvitationStateBadge, LinksDeadNotice, useInstantDate, useInvitationActions, type InvitationAction } from './InvitationActions';
import { isSolo } from '../guests/guestForms';
import { EnvelopeIcon, MoreIcon } from '../../shell/icons';
import { STATE_LOOK } from './invitationStates';

const SORTS = ['householdName', 'lastSentAt,desc', 'lastRespondedAt,desc'] as const;
const SEARCH_MIN = 2;
const SEARCH_MAX = 100;

/** A state filter: a chip around a real checkbox (its name is the state and its count). */
const filterChip =
  'wf-press inline-flex min-h-target-min cursor-default select-none items-center gap-2 rounded-full border border-line bg-canvas py-1 pe-3 ps-2 text-sm text-fg hover:border-line-strong has-checked:border-accent has-checked:bg-selected has-checked:text-fg-accent';
/** Table cells: room to breathe, no grid lines; the rows are separated by one hairline. */
const cell = 'px-4 py-3';
/**
 * On a phone the table scrolls sideways under its first two columns (the checkbox and the name), so
 * every row keeps saying whose it is. The sticky cells take the row's (opaque) background.
 */
const stickySelect = 'max-md:sticky max-md:start-0 max-md:z-[1] bg-inherit';
const stickyName = (withSelect: boolean) => `max-md:sticky ${withSelect ? 'max-md:start-10' : 'max-md:start-0'} max-md:z-[1] bg-inherit`;

/** The list parameters from the query string (unknown values are dropped; the API would 400). */
function paramsFrom(search: URLSearchParams): ListInvitationsParams {
  const params: ListInvitationsParams = { size: INVITATION_PAGE_SIZE };
  const states = search.getAll('state').filter((value): value is (typeof DISPLAY_STATES)[number] => (DISPLAY_STATES as readonly string[]).includes(value));
  if (states.length > 0) params.state = states;
  const sort = search.get('sort');
  if (sort !== null && (SORTS as readonly string[]).includes(sort)) params.sort = sort;
  const page = Number(search.get('page') ?? '1');
  params.page = Number.isInteger(page) && page > 1 ? page - 1 : 0;
  return params;
}


/**
 * The row's actions (UX.md §6.9): Copy link · Send email (or Add email) · Regenerate · Revoke ·
 * Open household. Send, copy and regenerate need a `PLANNING` wedding (INV-7); revoke a writable
 * one. A VIEWER gets no menu (the household name is the link). D-106: a person's own link has the
 * same menu without the history (it is the household's) and with the household's page.
 */
export function InvitationMenu({ invitation, open }: { invitation: LinkTarget; open: (action: InvitationAction) => void }) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  if (!permissions.canManageInvitations) return null;
  const revoked = invitation.displayState === 'REVOKED';
  const links = permissions.canUseInvitationLinks;
  return (
    <MenuTrigger>
      <Button aria-label={t('invitations.actionsFor', { name: invitation.householdName })} className={iconButton}>
        <MoreIcon />
      </Button>
      <Popover placement="bottom end" className={popoverClass}>
        <Menu
          className="outline-none"
          aria-label={t('invitations.actionsFor', { name: invitation.householdName })}
          onAction={(key) => {
            if (key === 'copy') open({ kind: 'copy', invitation });
            else if (key === 'send') open({ kind: 'send', invitations: [invitation] });
            else if (key === 'regenerate') open({ kind: 'regenerate', invitation });
            else if (key === 'revoke') open({ kind: 'revoke', invitation });
            // 'addEmail', 'history' and 'household' are links (href).
          }}
        >
          {links && !revoked && (
            <MenuItem id="copy" className={menuItemClass}>
              {t('invitations.action.copy')}
            </MenuItem>
          )}
          {links && !revoked && invitation.hasContactEmail && !linkUnreadable(invitation) && (
            <MenuItem id="send" className={menuItemClass}>
              {t('invitations.action.sendEllipsis')}
            </MenuItem>
          )}
          {!revoked && !invitation.hasContactEmail && (
            <MenuItem id="addEmail" href={weddingPath(wedding.id, `households/${invitation.householdId}`)} className={menuItemClass}>
              {t('invitations.action.addEmail')}
            </MenuItem>
          )}
          {links && canRegenerate(invitation) && (
            <MenuItem id="regenerate" className={menuItemClass}>
              {t('invitations.action.regenerateEllipsis')}
            </MenuItem>
          )}
          {!revoked && (invitation.personal === undefined || invitation.tokenGeneration > 0) && (
            <MenuItem id="revoke" className={menuItemClass}>
              {t('invitations.action.revokeEllipsis')}
            </MenuItem>
          )}
          {invitation.personal === undefined && (
            <MenuItem id="history" href={weddingPath(wedding.id, `invitations/${invitation.id}`)} className={menuItemClass}>
              {t('invitations.action.history')}
            </MenuItem>
          )}
          <MenuItem id="household" href={weddingPath(wedding.id, `households/${invitation.householdId}`)} className={menuItemClass}>
            {invitation.personal === undefined && isSolo(invitation.memberCount) ? t('invitations.action.guest') : t('invitations.action.household')}
          </MenuItem>
        </Menu>
      </Popover>
    </MenuTrigger>
  );
}



/**
 * The invitations screen (`/weddings/:wid/invitations`, UX.md §6.9, J3, INV-3…INV-7): display state
 * per household, state filters and sort in the query string, the household-name search in a POST
 * body (never a URL, G-4), 50 per page, polling every 15 s while no dialog is open, bulk send.
 */
export function InvitationsPage() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const [search, setSearch] = useSearchParams();
  const enumLabel = useEnumLabel();
  const announce = useAnnounce();
  const [query, setQuery] = useState('');
  const [debounced, setDebounced] = useState('');
  const [selected, setSelected] = useState<Map<string, LinkTarget>>(new Map());
  const [pending, setPending] = useState<{ pending: PendingSend } | { expired: true } | undefined>(() => pendingSend(wedding.id));
  const actions = useInvitationActions({
    onSent: () => {
      setSelected(new Map());
    },
    // A new send (or the resumed one) replaces the "Check again" offer.
    onSendStart: () => {
      setPending(undefined);
    },
  });

  useEffect(() => {
    const timer = setTimeout(() => {
      setDebounced(query.trim());
    }, 300);
    return () => {
      clearTimeout(timer);
    };
  }, [query]);

  const params = useMemo(() => paramsFrom(search), [search]);
  const q = debounced.length >= SEARCH_MIN ? debounced.slice(0, SEARCH_MAX) : undefined;
  const list = useQuery({
    // The name stays in memory (the query key), never in a URL or storage (UX.md §12). It must
    // never be persisted from the query cache either: no query persister may include this key.
    queryKey: q === undefined ? getListInvitationsQueryKey(wedding.id, params) : [...getListInvitationsQueryKey(wedding.id, params), { q }],
    queryFn: ({ signal }) => (q === undefined ? listInvitations(wedding.id, params, { signal }) : searchInvitations(wedding.id, { q }, params, { signal })),
    placeholderData: keepPreviousData,
    refetchInterval: actions.active ? false : INVITATION_POLL_MS,
  });
  // The filter-chip counts (UX.md §6.9, API.md §B8): the dashboard's `invitations`, on the same
  // poll and cache entry as the dashboard. Without them (loading or failed) the chips show no count.
  const counts = useDashboard(wedding.id, { poll: !actions.active }).data?.invitations;

  // Selection is per page and per filter set (UX.md §6.5, §6.9).
  const selectionScope = `${search.toString()}|${q ?? ''}`;
  const [scope, setScope] = useState(selectionScope);
  if (scope !== selectionScope) {
    setScope(selectionScope);
    setSelected(new Map());
  }

  const items = list.data?.items ?? [];
  const total = list.data?.totalItems ?? 0;
  const pageIndex = params.page ?? 0;
  const pageCount = Math.max(1, Math.ceil(total / INVITATION_PAGE_SIZE));
  const stateFilters = search.getAll('state');
  const filtered = stateFilters.length > 0 || q !== undefined;
  const canSend = permissions.canUseInvitationLinks;

  const update = (change: (next: URLSearchParams) => void) => {
    const next = new URLSearchParams(search);
    change(next);
    next.delete('page');
    setSearch(next, { replace: true });
  };

  const toggleState = (value: string, on: boolean) => {
    update((next) => {
      const values = next.getAll('state').filter((existing) => existing !== value);
      next.delete('state');
      for (const existing of on ? [...values, value] : values) next.append('state', existing);
    });
  };

  const clearFilters = () => {
    setQuery('');
    setDebounced('');
    update((next) => {
      next.delete('state');
    });
  };

  const goToPage = (page: number) => {
    const next = new URLSearchParams(search);
    if (page <= 0) next.delete('page');
    else next.set('page', String(page + 1));
    setSearch(next);
  };

  const toggle = (invitation: LinkTarget, on: boolean) => {
    setSelected((current) => {
      const next = new Map(current);
      if (on) next.set(invitation.id, invitation);
      else next.delete(invitation.id);
      return next;
    });
  };

  const allSelected = items.length > 0 && items.every((invitation) => selected.has(invitation.id));
  // The preflight uses the rows as they are now (a poll may have changed them since the click).
  // D-106: the page's rows are the households and, under those with personal links, their people.
  const rows = new Map<string, LinkTarget>(
    items.flatMap((item) => [[item.id, item] as const, ...item.personalInvitations.map((person) => { const target = personalTarget(item, person); return [target.id, target] as const; })]),
  );
  const selectedNow = [...selected.keys()].map((id) => rows.get(id) ?? selected.get(id)).filter((item): item is LinkTarget => item !== undefined);
  const tooShort = query.trim().length > 0 && query.trim().length < SEARCH_MIN;

  return (
    <Page titleKey="invitations.title">
      <LinksDeadNotice />

      {pending !== undefined && 'pending' in pending && canSend && (
        <div role="status" className="flex flex-wrap items-center gap-3 rounded-md bg-warning-subtle px-4 py-3 text-warning-fg">
          <p className="me-auto">{t('invitations.resume.banner')}</p>
          <Button
            onPress={() => {
              // Re-read at the click: the key may have been confirmed, replaced or have aged past 23 h
              // since the page loaded. Only the exact stored key is replayed; otherwise nothing is sent.
              const now = pendingSend(wedding.id);
              if (now !== undefined && 'pending' in now) {
                setPending(undefined);
                actions.open({ kind: 'resume', pending: now.pending, names: new Map(items.map((item) => [item.id, item.householdName])) });
              } else {
                // Aged past 23 h since the page loaded: nothing is sent, and the user is told to check
                // the states (UX.md §10.3). Already confirmed or replaced: the banner just goes.
                setPending(now);
                void list.refetch();
              }
            }}
            className={secondaryButton}
          >
            {t('invitations.resume.check')}
          </Button>
        </div>
      )}
      {pending !== undefined && 'expired' in pending && (
        <div role="status" className="flex flex-wrap items-center gap-3 rounded-md bg-info-subtle px-4 py-3 text-info-fg">
          <p className="me-auto">{t('invitations.resume.expired')}</p>
          <Button
            onPress={() => {
              setPending(undefined);
            }}
            className={rowButton}
          >
            {t('dialog.close')}
          </Button>
        </div>
      )}

      <div className="flex flex-wrap items-end gap-3">
        <div className="min-w-0 grow basis-field-min">
          <TextInput
            id="invitation-search"
            label={t('invitations.search')}
            value={query}
            maxLength={SEARCH_MAX}
            onChange={setQuery}
            help={tooShort ? t('guests.searchTooShort') : undefined}
          />
        </div>
        <label className="flex items-center gap-2">
          <span className="text-sm font-medium">{t('guests.sort')}</span>
          <select
            className="min-h-control rounded-md border border-line-strong bg-canvas px-3 text-fg shadow-1 hover:border-fg-muted"
            value={params.sort ?? SORTS[0]}
            onChange={(event) => {
              update((next) => {
                if (event.target.value === SORTS[0]) next.delete('sort');
                else next.set('sort', event.target.value);
              });
            }}
          >
            {SORTS.map((sort) => (
              <option key={sort} value={sort}>
                {t(`invitations.sort.${sort.split(',')[0] ?? 'householdName'}` as 'invitations.sort.householdName')}
              </option>
            ))}
          </select>
        </label>
        {permissions.canEdit && (
          // D-119: invitations come from guests; this opens "Add from contacts" on the guests side.
          <Link to={weddingPath(wedding.id, 'guests/from-contacts')} className={secondaryLink}>
            {t('contacts.open')}
          </Link>
        )}
      </div>

      <fieldset className="flex flex-wrap items-center gap-2">
        <legend className="mb-2 text-sm font-medium">{t('invitations.filter.state')}</legend>
        {DISPLAY_STATES.map((state) => (
          <label key={state} className={filterChip}>
            <input
              type="checkbox"
              className="size-4 shrink-0 accent-accent"
              checked={stateFilters.includes(state)}
              onChange={(event) => {
                toggleState(state, event.target.checked);
              }}
            />
            <span aria-hidden="true" className="inline-flex opacity-80">
              {STATE_LOOK[state].icon}
            </span>
            <span>
              {counts === undefined
                ? enumLabel('invitationState', state)
                : t('invitations.filter.stateCount', { state: enumLabel('invitationState', state), count: counts[state] })}
            </span>
          </label>
        ))}
        {filtered && (
          <Button onPress={clearFilters} className={rowButton}>
            {t('guests.clearFilters')}
          </Button>
        )}
      </fieldset>

      {canSend && selected.size > 0 && (
        <div
          role="region"
          aria-label={t('guests.bulk.label')}
          className="sticky bottom-4 z-10 flex flex-wrap items-center gap-2 rounded-lg border border-line-subtle bg-canvas p-3 shadow-3"
        >
          <span className="me-auto ps-2 font-medium">{t('guests.bulk.selected', { count: selected.size })}</span>
          <Button
            onPress={() => {
              actions.open({ kind: 'send', invitations: selectedNow });
            }}
            className={primaryButton}
          >
            {t('invitations.action.sendEllipsis')}
          </Button>
          <Button
            onPress={() => {
              setSelected(new Map());
              announce(t('invitations.selectionCleared'));
            }}
            className={ghostButton}
          >
            {t('guests.bulk.clear')}
          </Button>
        </div>
      )}

      {list.isError && list.data === undefined ? (
        <ErrorPanel error={list.error} onRetry={() => void list.refetch()} />
      ) : list.data === undefined ? (
        <p aria-busy="true" className="text-fg-muted">
          {t('invitations.loading')}
        </p>
      ) : items.length === 0 ? (
        filtered ? (
          <EmptyState
            icon={<EnvelopeIcon />}
            title={t('invitations.noMatch')}
            action={
              <Button onPress={clearFilters} className={secondaryButton}>
                {t('guests.clearFilters')}
              </Button>
            }
          />
        ) : (
          <EmptyState
            icon={<EnvelopeIcon />}
            title={t('invitations.empty')}
            action={
              <Link to={weddingPath(wedding.id, 'guests')} className={linkClass}>
                {t('invitations.goToGuests')}
              </Link>
            }
          />
        )
      ) : (
        <>
          <p className="text-sm text-fg-muted" aria-live="polite">
            {t('invitations.count', { count: total })}
          </p>
          <div className={`${cardClass} relative overflow-x-auto`}>
            <table className="w-full border-collapse text-start [&_td]:whitespace-nowrap [&_th]:whitespace-nowrap">
              <caption className="sr-only">{t('invitations.tableCaption')}</caption>
              <thead>
                <tr className="border-b border-line bg-canvas text-start text-sm text-fg-muted">
                  {canSend && (
                    <th scope="col" className={`w-10 py-3 pe-2 ps-4 text-start ${stickySelect}`}>
                      <input
                        type="checkbox"
                        className="size-4 accent-accent"
                        aria-label={t('guests.selectPage', { count: items.length })}
                        checked={allSelected}
                        onChange={(event) => {
                          setSelected(event.target.checked ? new Map(items.map((item) => [item.id, item])) : new Map());
                        }}
                      />
                    </th>
                  )}
                  <th scope="col" className={`px-4 py-3 text-start font-medium ${stickyName(canSend)}`}>{t('invitations.col.household')}</th>
                  <th scope="col" className="px-4 py-3 text-start font-medium">{t('invitations.col.state')}</th>
                  <th scope="col" className="px-4 py-3 text-start font-medium">{t('invitations.col.email')}</th>
                  <th scope="col" className="px-4 py-3 text-start font-medium">{t('invitations.col.members')}</th>
                  <th scope="col" className="px-4 py-3 text-start font-medium">{t('invitations.col.lastSent')}</th>
                  <th scope="col" className="px-4 py-3 text-start font-medium">{t('invitations.col.responded')}</th>
                  {permissions.canManageInvitations && (
                    <th scope="col" className="px-4 py-3 text-start font-medium">
                      <span className="sr-only">{t('household.col.actions')}</span>
                    </th>
                  )}
                </tr>
              </thead>
              <tbody>
                {items.map((invitation) => (
                  <InvitationRows
                    key={invitation.id}
                    invitation={invitation}
                    canSend={canSend}
                    selected={selected}
                    toggle={toggle}
                    open={actions.open}
                  />
                ))}
              </tbody>
            </table>
          </div>
          {pageCount > 1 && (
            <nav aria-label={t('guests.pagination')} className="flex flex-wrap items-center gap-2">
              <Button isDisabled={pageIndex === 0} onPress={() => { goToPage(pageIndex - 1); }} className={rowButton}>
                {t('guests.previous')}
              </Button>
              <span>{t('guests.pageOf', { current: pageIndex + 1, pages: pageCount })}</span>
              <Button isDisabled={pageIndex + 1 >= pageCount} onPress={() => { goToPage(pageIndex + 1); }} className={rowButton}>
                {t('guests.next')}
              </Button>
            </nav>
          )}
        </>
      )}

      {actions.element}
    </Page>
  );
}

/**
 * One household's row and, with "each adult answers separately" on (D-106), a sub-row per adult
 * with their own link's state, email and menu. People can be selected for a send like households.
 */
function InvitationRows({
  invitation,
  canSend,
  selected,
  toggle,
  open,
}: {
  invitation: Invitation;
  canSend: boolean;
  selected: Map<string, LinkTarget>;
  toggle: (target: LinkTarget, on: boolean) => void;
  open: (action: InvitationAction) => void;
}) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const instantDate = useInstantDate();
  // The person's own answer, from the raw value (null = none yet), whichever link gave it.
  const answerKey = (attending: boolean | null | undefined) =>
    attending === true ? t('rsvpStatus.ATTENDING') : attending === false ? t('rsvpStatus.DECLINED') : null;
  const people = invitation.personalLinks ? invitation.personalInvitations.map((person) => personalTarget(invitation, person)) : [];
  const select = (target: LinkTarget, label: string) =>
    canSend && (
      <td className={`py-3 pe-2 ps-4 ${stickySelect}`}>
        <input
          type="checkbox"
          className="size-4 accent-accent"
          aria-label={label}
          checked={selected.has(target.id)}
          onChange={(event) => {
            toggle(target, event.target.checked);
          }}
        />
      </td>
    );
  return (
    <>
      <tr className="border-t border-line-subtle bg-canvas align-top first:border-t-0 hover:bg-app has-checked:bg-selected">
        {select(invitation, t('guests.select', { name: invitation.householdName }))}
        <th scope="row" className={`${cell} text-start font-medium ${stickyName(canSend)}`}>
          <Link to={weddingPath(wedding.id, `households/${invitation.householdId}`)} className={linkClass}>
            <span dir="auto">{invitation.householdName}</span>
          </Link>
          {invitation.personalLinks && <span className={`${badgeClass.neutral} ms-2 font-regular`}>{t('invitations.personalChip')}</span>}
        </th>
        <td className={cell}>
          <InvitationStateBadge state={invitation.displayState} />
          <FailureNote
            invitation={invitation}
            onRegenerate={() => {
              open({ kind: 'regenerate', invitation });
            }}
          />
        </td>
        <td className={cell}>
          {invitation.hasContactEmail ? (
            t('form.yes')
          ) : (
            <span className="flex flex-col items-start">
              <span className="text-fg-muted">{t('invitations.noEmail')}</span>
              {permissions.canEdit && invitation.displayState !== 'REVOKED' && <AddEmailLink invitation={invitation} />}
            </span>
          )}
        </td>
        <td className={cell}>
          {invitation.displayState === 'RESPONDED'
            ? t('invitations.attendingOf', { attending: invitation.attendingCount, count: invitation.memberCount })
            : t('invitations.members', { count: invitation.memberCount })}
        </td>
        <td className={cell}>{instantDate(invitation.lastSentAt)}</td>
        <td className={cell}>
          {instantDate(invitation.lastRespondedAt)}
          {invitation.lastRespondedAt !== null && (
            // The RSVP history (UX.md §6.9 detail panel); every role may read it.
            <Link
              to={weddingPath(wedding.id, `invitations/${invitation.id}`)}
              aria-label={t('invitations.historyFor', { name: invitation.householdName })}
              className={`${linkClass} ms-3 text-sm`}
            >
              {t('invitations.history')}
            </Link>
          )}
        </td>
        {permissions.canManageInvitations && (
          <td className={cell}>
            <InvitationMenu invitation={invitation} open={open} />
          </td>
        )}
      </tr>
      {people.map((person) => (
        <tr key={person.id} className="border-t border-line-subtle bg-surface align-top hover:bg-app has-checked:bg-selected">
          {select(person, t('invitations.selectPerson', { name: person.householdName }))}
          <th scope="row" className={`py-3 pe-4 ps-8 text-start font-regular ${stickyName(canSend)}`}>
            <span aria-hidden="true" className="me-1 text-fg-muted rtl:-scale-x-100 inline-block">↳</span>
            {/* Says what the row is, so an adult named like the household doesn't read as a duplicate;
                hidden from assistive tech, whose name for the row ends with `invitations.personalOf`. */}
            <span aria-hidden="true" className="text-sm text-fg-muted">
              {t('invitations.personalLink')}
              <span className="mx-1">·</span>
            </span>
            <span dir="auto">{person.householdName}</span>
            <span className="sr-only">{t('invitations.personalOf', { household: invitation.householdName })}</span>
          </th>
          <td className={cell}>
            <InvitationStateBadge state={person.displayState} />
            <FailureNote
              invitation={person}
              onRegenerate={() => {
                open({ kind: 'regenerate', invitation: person });
              }}
            />
          </td>
          <td className={cell}>{person.hasContactEmail ? t('form.yes') : t('invitations.noEmail')}</td>
          <td className={cell}>
            {answerKey(invitation.personalInvitations.find((candidate) => candidate.guestId === person.personal?.guestId)?.attending)}
          </td>
          <td className={cell}>{instantDate(person.lastSentAt)}</td>
          <td className={cell}>{instantDate(person.lastRespondedAt)}</td>
          {permissions.canManageInvitations && (
            <td className={cell}>
              <InvitationMenu invitation={person} open={open} />
            </td>
          )}
        </tr>
      ))}
    </>
  );
}
