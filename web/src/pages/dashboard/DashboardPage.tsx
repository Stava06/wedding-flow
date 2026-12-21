import { useEffect, useState, type ReactNode } from 'react';
import { Button } from 'react-aria-components';
import { Link } from 'react-router';
import { useListMembers } from '../../api/generated/endpoints/wedding/wedding';
import type { Dashboard } from '../../api/generated/model';
import { addDays, checklistOf, dismissChecklist, isChecklistDismissed, percentOf, secondsSince, useDashboard, useNow, type ChecklistStep } from '../../api/dashboard';
import { DISPLAY_STATES } from '../../api/invitations';
import { weddingPath } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { linkClass, rowButton, secondaryLink } from '../../components/buttons';
import { useI18n } from '../../i18n/I18nProvider';
import { formatLocalDate } from '../../i18n/format';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useCurrentWedding } from '../../shell/WeddingContext';

const STILL_LOADING_MS = 10_000;
const panel = 'flex flex-col gap-3 rounded-md border border-line-subtle bg-canvas p-4';
const panelHeading = 'text-lg font-semibold';

/** Where each checklist step is done (UX.md §6.4); the invitations step opens the not-sent filter. */
const STEP_PATHS: Record<ChecklistStep, string> = {
  meals: 'settings',
  guests: 'guests',
  partner: 'settings/members',
  invitations: 'invitations?state=NOT_SENT',
  tables: 'seating',
};

/** The display-state symbols of the invitation badge (InvitationActions), so colour is never alone (1.4.1). */
const STATE_STYLE: Record<(typeof DISPLAY_STATES)[number], { symbol: string; bar: string }> = {
  NOT_SENT: { symbol: '○', bar: 'bg-line-strong' },
  SENDING: { symbol: '●', bar: 'bg-info-subtle' },
  SENT: { symbol: '●', bar: 'bg-info-fg' },
  OPENED: { symbol: '●', bar: 'bg-accent' },
  RESPONDED: { symbol: '✓', bar: 'bg-success-fg' },
  FAILED: { symbol: '⚠', bar: 'bg-warning-fg' },
  REVOKED: { symbol: '⊘', bar: 'bg-fg-muted' },
};

/** A horizontal bar that fills from the inline start (ACCESSIBILITY_AND_I18N §3); the text next to it carries the number. */
function Bar({ percent }: { percent: number }) {
  return (
    <div aria-hidden="true" className="flex h-2 w-full overflow-hidden rounded-full bg-sunken">
      <div className="h-full rounded-full bg-accent" style={{ width: `${String(percent)}%` }} />
    </div>
  );
}

/**
 * "Updated 12 s ago · Refresh" (UX.md §4, §8.4): `generatedAt` drives the age. Refresh announces
 * "Updated" only when the refetch succeeded, and the stale message when it failed (TanStack's
 * `refetch()` resolves either way, with the error in its result).
 */
function Freshness({ generatedAt, onRefresh }: { generatedAt: string; onRefresh: () => Promise<{ isError: boolean }> }) {
  const { t } = useI18n();
  const announce = useAnnounce();
  const now = useNow();
  const seconds = secondsSince(generatedAt, now);
  return (
    <p className="flex flex-wrap items-center gap-2 text-sm text-fg-muted">
      <span>{seconds < 60 ? t('dashboard.updatedSeconds', { seconds }) : t('dashboard.updatedMinutes', { minutes: Math.floor(seconds / 60) })}</span>
      <span aria-hidden="true">·</span>
      <Button
        onPress={() => {
          void onRefresh().then((result) => {
            announce(result.isError ? t('dashboard.stale') : t('dashboard.refreshed'));
          });
        }}
        className={rowButton}
      >
        {t('dashboard.refresh')}
      </Button>
    </p>
  );
}

/** The first-load skeleton (UX.md §4): the layout's shape, "Still loading…" after 10 s, `aria-busy`. */
function DashboardSkeleton() {
  const { t } = useI18n();
  const [slow, setSlow] = useState(false);
  useEffect(() => {
    const timer = setTimeout(() => {
      setSlow(true);
    }, STILL_LOADING_MS);
    return () => {
      clearTimeout(timer);
    };
  }, []);
  return (
    <div aria-busy="true" className="flex flex-col gap-4">
      <p className="text-fg-muted">{slow ? t('dashboard.stillLoading') : t('dashboard.loading')}</p>
      <div aria-hidden="true" className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        {[0, 1, 2, 3].map((key) => (
          <div key={key} className="h-24 rounded-md bg-sunken" />
        ))}
      </div>
      <div aria-hidden="true" className="h-40 rounded-md bg-sunken" />
    </div>
  );
}

/** The getting-started checklist (UX.md §6.4): until every step is done or it is dismissed (per wedding, localStorage). */
function Checklist({ dashboard }: { dashboard: Dashboard }) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const owner = wedding.myRole === 'OWNER';
  const members = useListMembers(wedding.id, { query: { enabled: owner && permissions.canEdit } });
  const [dismissed, setDismissed] = useState(() => isChecklistDismissed(wedding.id));
  // An owner's checklist waits for the member list (no flash, no jump from 4 to 5 steps); if that
  // list fails, the partner step is left out.
  if (!permissions.canEdit || dismissed || (owner && members.isPending)) return null;
  const steps = checklistOf(dashboard, owner ? members.data?.length : undefined);
  const done = steps.filter((step) => step.done).length;
  if (done === steps.length) return null;
  return (
    <section aria-labelledby="checklist-heading" className={panel}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 id="checklist-heading" className={panelHeading}>
          {t('dashboard.checklist.title', { done, total: steps.length })}
        </h2>
        <Button
          onPress={() => {
            dismissChecklist(wedding.id);
            setDismissed(true);
          }}
          className={rowButton}
        >
          {t('dashboard.checklist.dismiss')}
        </Button>
      </div>
      <ul className="flex flex-wrap gap-x-6 gap-y-2">
        {steps.map(({ step, done: stepDone }) => (
          <li key={step} className="flex items-center gap-2">
            <span aria-hidden="true">{stepDone ? '✓' : '○'}</span>
            {stepDone ? (
              <span>
                {t(`dashboard.checklist.${step}`)} <span className="sr-only">{t('dashboard.checklist.done')}</span>
              </span>
            ) : (
              <Link to={weddingPath(wedding.id, STEP_PATHS[step])} className={linkClass}>
                {t(`dashboard.checklist.${step}`)}
              </Link>
            )}
          </li>
        ))}
      </ul>
    </section>
  );
}

function Card({ label, value, detail }: { label: string; value: string; detail?: ReactNode }) {
  return (
    <div className="flex flex-col gap-1 rounded-md border border-line-subtle bg-canvas p-4">
      <dt className="text-sm text-fg-muted">{label}</dt>
      <dd className="text-2xl font-semibold">{value}</dd>
      {detail !== undefined && <dd className="text-sm text-fg-muted">{detail}</dd>}
    </div>
  );
}

function deadlineText(t: ReturnType<typeof useI18n>['t'], days: number): string {
  if (days > 0) return t('dashboard.deadline.in', { days });
  if (days === 0) return t('dashboard.deadline.today');
  return t('dashboard.deadline.passed', { days: -days });
}

/** Headline cards (DSH-1, DSH-3, D-44): with no guest the figures read "—", not "0 %" (UX.md §6.4). */
function Headline({ dashboard }: { dashboard: Dashboard }) {
  const { t, locale } = useI18n();
  const { guests, households } = dashboard;
  const empty = guests.invited === 0;
  const number = (value: number) => (empty ? '—' : t('dashboard.number', { n: value }));
  return (
    <dl className="grid grid-cols-2 gap-4 lg:grid-cols-5">
      <Card label={t('dashboard.attending')} value={number(guests.attending)} />
      <Card label={t('dashboard.declined')} value={number(guests.declined)} />
      <Card label={t('dashboard.noAnswer')} value={number(guests.noAnswer)} />
      <Card label={t('dashboard.invited')} value={number(guests.invited)} />
      <Card
        label={t('dashboard.responseRate')}
        value={households.invited === 0 ? '—' : t('dashboard.rate', { rate: dashboard.responseRate })}
        detail={
          <>
            {t('dashboard.householdsAnswered', { responded: households.responded, invited: households.invited })}
            {dashboard.daysUntilDeadline !== null && dashboard.rsvpDeadline !== null && (
              <>
                <br />
                {deadlineText(t, dashboard.daysUntilDeadline)}{' '}
                <span>({formatLocalDate(locale, dashboard.rsvpDeadline)})</span>
              </>
            )}
          </>
        }
      />
    </dl>
  );
}

function Headcount({ dashboard }: { dashboard: Dashboard }) {
  const { t } = useI18n();
  const { adult, child, infant } = dashboard.attendingByAgeGroup;
  return (
    <section aria-labelledby="headcount-heading" className={panel}>
      <h2 id="headcount-heading" className={panelHeading}>
        {t('dashboard.headcount')}
      </h2>
      <dl className="flex flex-wrap gap-x-6 gap-y-1">
        {(
          [
            ['dashboard.adults', adult],
            ['dashboard.children', child],
            ['dashboard.infants', infant],
          ] as const
        ).map(([key, value]) => (
          <div key={key} className="flex gap-2">
            <dt>{t(key)}</dt>
            <dd className="font-semibold">{t('dashboard.number', { n: value })}</dd>
          </div>
        ))}
      </dl>
    </section>
  );
}

/** Meals (DSH-2): every option, retired ones marked, plus the attending guests without a choice. */
function Meals({ dashboard }: { dashboard: Dashboard }) {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const max = Math.max(0, ...dashboard.meals.map((meal) => meal.count), dashboard.attendingWithoutMeal);
  return (
    <section aria-labelledby="meals-heading" className={panel}>
      <h2 id="meals-heading" className={panelHeading}>
        {t('dashboard.meals')}
      </h2>
      {dashboard.meals.length === 0 ? (
        <p className="text-fg-muted">
          {t('dashboard.meals.none')}{' '}
          {permissions.canEdit && (
            <Link to={weddingPath(wedding.id, 'settings')} className={linkClass}>
              {t('dashboard.checklist.meals')}
            </Link>
          )}
        </p>
      ) : (
        <ul className="flex flex-col gap-2">
          {dashboard.meals.map((meal) => (
            <li key={meal.mealOptionId} className="flex flex-col gap-1">
              <span className="flex justify-between gap-2">
                <span dir="auto">{meal.retired ? t('dashboard.meals.retired', { name: meal.name }) : meal.name}</span>
                <span className="font-semibold">{t('dashboard.number', { n: meal.count })}</span>
              </span>
              <Bar percent={percentOf(meal.count, max)} />
            </li>
          ))}
        </ul>
      )}
      {dashboard.attendingWithoutMeal > 0 && (
        <Link to={weddingPath(wedding.id, 'guests?rsvpStatus=ATTENDING')} className={linkClass}>
          {t('dashboard.meals.without', { count: dashboard.attendingWithoutMeal })}
        </Link>
      )}
    </section>
  );
}

/** Invitations per display state (J3): a stacked bar and a legend whose items open the filtered list. */
function Invitations({ dashboard }: { dashboard: Dashboard }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const enumLabel = useEnumLabel();
  const counts = dashboard.invitations;
  const total = DISPLAY_STATES.reduce((sum, state) => sum + counts[state], 0);
  return (
    <section aria-labelledby="invitations-heading" className={panel}>
      <h2 id="invitations-heading" className={panelHeading}>
        {t('invitations.title')}
      </h2>
      {total === 0 ? (
        <p className="text-fg-muted">{t('dashboard.invitations.none')}</p>
      ) : (
        <>
          <div aria-hidden="true" className="flex h-3 w-full overflow-hidden rounded-full bg-sunken">
            {DISPLAY_STATES.filter((state) => counts[state] > 0).map((state) => (
              <div key={state} className={`h-full ${STATE_STYLE[state].bar}`} style={{ width: `${String(percentOf(counts[state], total))}%` }} />
            ))}
          </div>
          <ul className="flex flex-wrap gap-x-4 gap-y-1">
            {DISPLAY_STATES.filter((state) => counts[state] > 0).map((state) => (
              <li key={state}>
                <Link to={weddingPath(wedding.id, `invitations?state=${state}`)} className={linkClass}>
                  <span aria-hidden="true">{STATE_STYLE[state].symbol} </span>
                  {t('dashboard.invitations.item', { state: enumLabel('invitationState', state), count: counts[state] })}
                </Link>
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}

/** Seating progress (DSH-4). Attention items carry ids only (gap G-8), so only the count is shown. */
function Seating({ dashboard }: { dashboard: Dashboard }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const { attendingSeated, attendingUnseated, needsAttention, seatsTaken, totalCapacity } = dashboard.seating;
  const attending = attendingSeated + attendingUnseated;
  return (
    <section aria-labelledby="seating-heading" className={panel}>
      <h2 id="seating-heading" className={panelHeading}>
        {t('seating.title')}
      </h2>
      {totalCapacity === 0 ? (
        <p className="text-fg-muted">{t('dashboard.seating.noTables')}</p>
      ) : (
        <>
          <p>{t('dashboard.seating.seated', { seated: attendingSeated, attending })}</p>
          <Bar percent={percentOf(attendingSeated, attending)} />
          <p>{t('dashboard.seating.seats', { taken: seatsTaken, capacity: totalCapacity })}</p>
        </>
      )}
      {needsAttention > 0 && (
        <p className="flex items-center gap-2 text-warning-fg">
          <span aria-hidden="true">⚠</span>
          {t('dashboard.seating.attention', { count: needsAttention })}
        </p>
      )}
      <Link to={weddingPath(wedding.id, 'seating')} className={linkClass}>
        {t('dashboard.seating.open')}
      </Link>
    </section>
  );
}

/** "No guests yet": role-aware (UX.md §4); VIEWERs and read-only weddings get the text without links. */
function EmptyGuests() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  if (!permissions.canEdit) return <p className="text-fg-muted">{t('guests.emptyReadOnly')}</p>;
  return (
    <div className="flex flex-wrap items-center gap-3">
      <p>{t('guests.empty')}</p>
      <Link to={weddingPath(wedding.id, 'guests/new')} className={secondaryLink}>
        {t('dashboard.addGuest')}
      </Link>
      <Link to={weddingPath(wedding.id, 'households/new')} className={secondaryLink}>
        {t('dashboard.addHousehold')}
      </Link>
      <Link to={weddingPath(wedding.id, 'import')} className={secondaryLink}>
        {t('dashboard.importCsv')}
      </Link>
    </div>
  );
}

/**
 * The couple-portal dashboard (`/weddings/:wid`, UX.md §6.4, DSH-1…4): `getDashboard` polled every
 * 15 s while the tab is visible, with the five screen states of UX.md §4. A failed poll keeps the
 * last figures on screen and says they may be out of date (stale), with a retry.
 */
export function DashboardPage() {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const query = useDashboard(wedding.id);
  const dashboard = query.data;

  return (
    <Page titleKey="dashboard.title">
      {dashboard !== undefined && <Freshness generatedAt={dashboard.generatedAt} onRefresh={() => query.refetch()} />}
      {wedding.status === 'COMPLETED' && (
        <p className="rounded-md border border-info-fg bg-info-subtle p-3 text-info-fg">
          {t('dashboard.archivesOn', { date: formatLocalDate(locale, addDays(wedding.eventDate, 30)) })}
        </p>
      )}
      {dashboard === undefined ? (
        query.isError ? (
          <ErrorPanel error={query.error} onRetry={() => void query.refetch()} />
        ) : (
          <DashboardSkeleton />
        )
      ) : (
        <>
          {query.isError && (
            <div role="status" className="flex flex-wrap items-center gap-3 rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
              <p>{t('dashboard.stale')}</p>
              <Button onPress={() => void query.refetch()} className={rowButton}>
                {t('error.tryAgain')}
              </Button>
            </div>
          )}
          <Checklist dashboard={dashboard} />
          {dashboard.guests.invited === 0 && <EmptyGuests />}
          <Headline dashboard={dashboard} />
          <div className="grid gap-4 lg:grid-cols-2">
            <Headcount dashboard={dashboard} />
            <Meals dashboard={dashboard} />
            <Invitations dashboard={dashboard} />
            <Seating dashboard={dashboard} />
          </div>
        </>
      )}
    </Page>
  );
}

