import { useEffect, useState, type ReactNode } from 'react';
import { Button } from 'react-aria-components';
import { Link } from 'react-router';
import { useListMembers } from '../../api/generated/endpoints/wedding/wedding';
import type { ActivityItem, Dashboard } from '../../api/generated/model';
import {
  ACTIVITY_MAX_SIZE,
  ACTIVITY_PAGE_SIZE,
  activityParts,
  addDays,
  checklistOf,
  dismissChecklist,
  isChecklistDismissed,
  percentOf,
  secondsSince,
  useDashboard,
  useDashboardActivity,
  useNow,
  type ActivityPart,
  type ChecklistStep,
} from '../../api/dashboard';
import { DISPLAY_STATES } from '../../api/invitations';
import { weddingPath } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { linkClass, rowButton, secondaryLink } from '../../components/buttons';
import { badgeClass, cardClass } from '../../components/surfaces';
import { useI18n } from '../../i18n/I18nProvider';
import { formatInstantDateTime, formatLocalDate } from '../../i18n/format';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { AlertIcon, CalendarIcon, CheckIcon, CircleIcon, ClockIcon, CrossIcon, EnvelopeIcon } from '../../shell/icons';
import { STATE_SWATCH } from '../invitations/invitationStates';

const STILL_LOADING_MS = 10_000;
const panel = `${cardClass} flex flex-col gap-4 p-5`;
const panelHeading = 'text-lg font-medium';
/** Figures in the display face (D-117): calm, legible numbers with tabular digits. */
const figure = 'font-display font-medium tracking-tight';

/** Where each checklist step is done (UX.md §6.4); the invitations step opens the not-sent filter. */
const STEP_PATHS: Record<ChecklistStep, string> = {
  meals: 'settings',
  guests: 'guests',
  partner: 'settings/members',
  invitations: 'invitations?state=NOT_SENT',
  tables: 'seating',
};

/**
 * A progress bar that fills from the inline start (ACCESSIBILITY_AND_I18N §3); the text next to it
 * carries the number, so the bar is decoration for assistive technology. The fill is a `scaleX`
 * (styles/motion.css `wf-fill`): it grows in once when it mounts and glides when a poll changes it.
 */
function Bar({ percent, tone = 'bg-accent', size = 'h-2' }: { percent: number; tone?: string; size?: string }) {
  return (
    <div aria-hidden="true" className={`flex ${size} w-full overflow-hidden rounded-full bg-sunken`}>
      <div className={`wf-fill h-full w-full ${tone}`} style={{ transform: `scaleX(${String(percent / 100)})` }} />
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
    <p className="flex flex-wrap items-center gap-2 text-sm text-fg-muted" data-numeric="">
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
      <div aria-hidden="true" className="grid grid-cols-2 gap-3 lg:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)_minmax(0,1fr)]">
        <div className="wf-skeleton col-span-2 h-[7.5rem] rounded-lg lg:col-span-1 lg:row-span-2 lg:h-auto" />
        {[0, 1, 2, 3].map((key) => (
          <div key={key} className="wf-skeleton h-[6.5rem] rounded-lg" />
        ))}
      </div>
      <div aria-hidden="true" className="grid gap-4 lg:grid-cols-2">
        <div className="wf-skeleton h-[10rem] rounded-lg" />
        <div className="wf-skeleton h-[10rem] rounded-lg" />
      </div>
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
      <Bar percent={percentOf(done, steps.length)} size="h-[6px]" />
      <ul className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
        {steps.map(({ step, done: stepDone }) => (
          <li key={step} className="flex items-center gap-2">
            <span
              aria-hidden="true"
              className={`inline-flex size-6 shrink-0 items-center justify-center rounded-full ${stepDone ? 'bg-success-subtle text-success-fg' : 'border border-line text-fg-muted'}`}
            >
              {stepDone && <CheckIcon />}
            </span>
            {stepDone ? (
              <span className="text-fg-muted">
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

/** A compact figure: an icon in its tone (never colour alone: the label names it), the label, the number. */
function Stat({ label, value, icon, tone }: { label: string; value: string; icon: ReactNode; tone: string }) {
  return (
    <div className={`${cardClass} flex flex-col gap-2 p-4`}>
      <dt className="flex items-center gap-2 text-sm font-medium text-fg-muted">
        <span aria-hidden="true" className={`inline-flex size-6 shrink-0 items-center justify-center rounded-full ${tone}`}>
          {icon}
        </span>
        {label}
      </dt>
      <dd className={`${figure} text-3xl`}>{value}</dd>
    </div>
  );
}

function deadlineText(t: ReturnType<typeof useI18n>['t'], days: number): string {
  if (days > 0) return t('dashboard.deadline.in', { days });
  if (days === 0) return t('dashboard.deadline.today');
  return t('dashboard.deadline.passed', { days: -days });
}

/**
 * Headline figures (DSH-1, DSH-3, D-44): the response rate leads, with its progress and the deadline;
 * four compact figures follow. With no guest the figures read "—", not "0 %" (UX.md §6.4).
 */
function Headline({ dashboard }: { dashboard: Dashboard }) {
  const { t, locale } = useI18n();
  const { guests, households } = dashboard;
  const empty = guests.invited === 0;
  const number = (value: number) => (empty ? '—' : t('dashboard.number', { n: value }));
  const days = dashboard.daysUntilDeadline;
  return (
    <dl className="grid grid-cols-2 gap-3 lg:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)_minmax(0,1fr)]">
      <div className={`${cardClass} col-span-2 flex flex-col gap-3 p-5 lg:col-span-1 lg:row-span-2`}>
        <dt className="text-sm font-medium text-fg-muted">{t('dashboard.responseRate')}</dt>
        <dd className={`${figure} text-[2.75rem] leading-none text-fg-accent`}>
          {households.invited === 0 ? '—' : t('dashboard.rate', { rate: dashboard.responseRate })}
        </dd>
        <dd className="mt-auto flex flex-col gap-2">
          <Bar percent={percentOf(households.responded, households.invited)} size="h-[10px]" />
          <p className="text-sm text-fg-muted">{t('dashboard.householdsAnswered', { responded: households.responded, invited: households.invited })}</p>
        </dd>
        {days !== null && dashboard.rsvpDeadline !== null && (
          <dd>
            <span
              className={`inline-flex items-center gap-2 rounded-md px-2 py-1 text-sm ${days < 0 ? 'bg-warning-subtle text-warning-fg' : days <= 7 ? 'bg-selected text-fg-accent' : 'bg-surface text-fg-muted'}`}
            >
              <CalendarIcon />
              <span>
                {deadlineText(t, days)} <span>({formatLocalDate(locale, dashboard.rsvpDeadline)})</span>
              </span>
            </span>
          </dd>
        )}
      </div>
      <Stat label={t('dashboard.attending')} value={number(guests.attending)} icon={<CheckIcon />} tone="bg-success-subtle text-success-fg" />
      <Stat label={t('dashboard.declined')} value={number(guests.declined)} icon={<CrossIcon />} tone="bg-surface text-fg-muted" />
      <Stat label={t('dashboard.noAnswer')} value={number(guests.noAnswer)} icon={<ClockIcon />} tone="bg-warning-subtle text-warning-fg" />
      <Stat label={t('dashboard.invited')} value={number(guests.invited)} icon={<EnvelopeIcon />} tone="bg-selected text-fg-accent" />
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
      <dl className="grid grid-cols-3 gap-3">
        {(
          [
            ['dashboard.adults', adult],
            ['dashboard.children', child],
            ['dashboard.infants', infant],
          ] as const
        ).map(([key, value]) => (
          <div key={key} className="flex flex-col gap-1 rounded-md bg-surface px-3 py-2">
            <dt className="text-sm text-fg-muted">{t(key)}</dt>
            <dd className={`${figure} text-2xl`}>{t('dashboard.number', { n: value })}</dd>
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
        <ul className="flex flex-col gap-3">
          {dashboard.meals.map((meal) => (
            <li key={meal.mealOptionId} className="flex flex-col gap-[6px]">
              <span className="flex justify-between gap-2">
                <span dir="auto" className={meal.retired ? 'text-fg-muted' : undefined}>
                  {meal.retired ? t('dashboard.meals.retired', { name: meal.name }) : meal.name}
                </span>
                <span className="font-medium" data-numeric="">
                  {t('dashboard.number', { n: meal.count })}
                </span>
              </span>
              <Bar percent={percentOf(meal.count, max)} tone={meal.retired ? 'bg-line-strong' : 'bg-accent'} />
            </li>
          ))}
        </ul>
      )}
      {dashboard.attendingWithoutMeal > 0 && (
        <Link to={weddingPath(wedding.id, 'guests?rsvpStatus=ATTENDING')} className={`${linkClass} mt-auto self-start`}>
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
  const shown = DISPLAY_STATES.filter((state) => counts[state] > 0);
  return (
    <section aria-labelledby="invitations-heading" className={panel}>
      <h2 id="invitations-heading" className={panelHeading}>
        {t('invitations.title')}
      </h2>
      {total === 0 ? (
        <p className="text-fg-muted">{t('dashboard.invitations.none')}</p>
      ) : (
        <>
          <div aria-hidden="true" className="h-3 w-full overflow-hidden rounded-full bg-sunken">
            {/* Each segment grows by its count (`flex: <count>`), so the 2 px gaps come out of the shared
                width instead of pushing the last segment past the end (percent widths plus a gap overflow). */}
            <div className="wf-fill flex h-full w-full gap-[2px]">
              {shown.map((state) => (
                <div key={state} className={`h-full min-w-[2px] ${STATE_SWATCH[state]}`} style={{ flex: `${String(counts[state])} 1 0%` }} />
              ))}
            </div>
          </div>
          {/* The legend: a swatch that matches the bar, then the state's name and count (the text carries the meaning). */}
          <ul className="flex flex-wrap gap-x-1 gap-y-1">
            {shown.map((state) => (
              <li key={state}>
                <Link
                  to={weddingPath(wedding.id, `invitations?state=${state}`)}
                  className="wf-press inline-flex min-h-target-min items-center gap-2 rounded-full px-[10px] py-1 text-sm text-fg hover:bg-surface"
                >
                  <span aria-hidden="true" className={`size-[10px] shrink-0 rounded-full ${STATE_SWATCH[state]}`} />
                  <span className="underline decoration-line-strong underline-offset-[0.2em]">
                    {t('dashboard.invitations.item', { state: enumLabel('invitationState', state), count: counts[state] })}
                  </span>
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
        <div className="flex flex-col gap-2">
          <p>{t('dashboard.seating.seated', { seated: attendingSeated, attending })}</p>
          <Bar percent={percentOf(attendingSeated, attending)} tone="bg-success-fg" size="h-[10px]" />
          <p className="text-sm text-fg-muted">{t('dashboard.seating.seats', { taken: seatsTaken, capacity: totalCapacity })}</p>
        </div>
      )}
      {needsAttention > 0 && (
        <p className={`${badgeClass.warning} self-start py-[2px]`}>
          <AlertIcon />
          {t('dashboard.seating.attention', { count: needsAttention })}
        </p>
      )}
      <Link to={weddingPath(wedding.id, 'seating')} className={`${linkClass} mt-auto self-start`}>
        {t('dashboard.seating.open')}
      </Link>
    </section>
  );
}

/** The tone of each activity chip: attending in the success tone, the rest neutral (the text carries the meaning). */
const PART_TONE: Record<ActivityPart, string> = {
  attending: 'bg-success-subtle text-success-fg',
  declined: 'bg-surface text-fg-muted',
  plusOnesAdded: 'bg-selected text-fg-accent',
  plusOnesRemoved: 'bg-surface text-fg-muted',
  mealChanges: 'bg-surface text-fg-muted',
};

/**
 * One submission in the feed: who answered (the household, or one person's own link, D-106), when
 * (in the wedding's time zone), and what changed as counts. Counts only, for every role: no dietary
 * notes, meals or plus-one names (D-57, D-67); the household's RSVP history has the details.
 */
function ActivityEntry({ item }: { item: ActivityItem }) {
  const { t, rich, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const household = item.householdName ?? t('dashboard.activity.unknownHousehold');
  const parts = item.changes === null ? [] : activityParts(item.changes);
  return (
    <li className="relative flex flex-col gap-1 pb-4 ps-6 last:pb-0">
      <span aria-hidden="true" className="absolute -start-[5px] top-[9px] size-[9px] rounded-full bg-accent ring-4 ring-app" />
      <p className="flex flex-wrap items-baseline gap-x-2">
        <Link to={weddingPath(wedding.id, `invitations/${item.invitationId}`)} className={linkClass}>
          {item.personName === null
            ? rich('dashboard.activity.household', { household })
            : rich('dashboard.activity.person', { name: item.personName, household })}
        </Link>
        <time dateTime={item.submittedAt} className="text-sm text-fg-muted" data-numeric="">
          {formatInstantDateTime(locale, item.submittedAt, wedding.timeZone)}
        </time>
      </p>
      {item.changes === null ? (
        <p className="text-sm text-fg-muted">{t('dashboard.activity.scrubbed')}</p>
      ) : parts.length === 0 ? (
        <p className="text-sm text-fg-muted">{t('dashboard.activity.noChanges')}</p>
      ) : (
        <ul className="flex flex-wrap gap-2" aria-label={t('dashboard.activity.changes')}>
          {parts.map(({ part, count }) => (
            <li key={part} className={`rounded-full px-[10px] py-[2px] text-sm ${PART_TONE[part]}`}>
              {t(`dashboard.activity.${part}`, { count })}
            </li>
          ))}
        </ul>
      )}
    </li>
  );
}

/**
 * Recent activity (DSH-5): the latest RSVP submissions across the wedding, newest first, polled with
 * the dashboard (D-58). "Show more" grows the list by 20 up to 100 (the API's page maximum); each
 * entry links to the household's invitation, where the RSVP history (RSVP-9) has the details.
 */
function RecentActivity() {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const [size, setSize] = useState(ACTIVITY_PAGE_SIZE);
  const activity = useDashboardActivity(wedding.id, size);
  const data = activity.data;
  const items = data?.items ?? [];
  const more = data !== undefined && items.length < data.totalItems && size < ACTIVITY_MAX_SIZE;
  return (
    <section aria-labelledby="activity-heading" className={`${panel} lg:col-span-2`}>
      <h2 id="activity-heading" className={panelHeading}>
        {t('dashboard.activity.title')}
      </h2>
      {data === undefined ? (
        activity.isError ? (
          <ErrorPanel error={activity.error} onRetry={() => void activity.refetch()} />
        ) : (
          <p aria-busy="true" className="text-fg-muted">
            {t('dashboard.activity.loading')}
          </p>
        )
      ) : items.length === 0 ? (
        <p className="text-fg-muted">{t('dashboard.activity.empty')}</p>
      ) : (
        <>
          <ol className="ms-2 flex flex-col border-s border-line">
            {items.map((item) => (
              <ActivityEntry key={item.submissionId} item={item} />
            ))}
          </ol>
          {more && (
            <Button
              isDisabled={activity.isPlaceholderData}
              onPress={() => {
                setSize(Math.min(ACTIVITY_MAX_SIZE, size + ACTIVITY_PAGE_SIZE));
              }}
              className={`${rowButton} self-start`}
            >
              {t('dashboard.activity.more')}
            </Button>
          )}
        </>
      )}
    </section>
  );
}

/** "No guests yet": role-aware (UX.md §4); VIEWERs and read-only weddings get the text without links. */
function EmptyGuests() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  if (!permissions.canEdit) return <p className="text-fg-muted">{t('guests.emptyReadOnly')}</p>;
  return (
    <div className={`${cardClass} flex flex-wrap items-center gap-3 p-5`}>
      <span aria-hidden="true" className="inline-flex size-10 shrink-0 items-center justify-center rounded-full bg-selected text-fg-accent">
        <CircleIcon />
      </span>
      <p className="me-auto">{t('guests.empty')}</p>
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
 * The couple-portal dashboard (`/weddings/:wid`, UX.md §6.4, DSH-1…5): `getDashboard` polled every
 * 15 s while the tab is visible, with the five screen states of UX.md §4. A failed poll keeps the
 * last figures on screen and says they may be out of date (stale), with a retry.
 *
 * Hierarchy (D-117): the freshness line sits in the page header; the response rate leads the
 * figures; the panels follow. The page rises in once (Page), and the bars fill once as they mount.
 */
export function DashboardPage() {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const query = useDashboard(wedding.id);
  const dashboard = query.data;

  return (
    <Page titleKey="dashboard.title" actions={dashboard === undefined ? undefined : <Freshness generatedAt={dashboard.generatedAt} onRefresh={() => query.refetch()} />}>
      {wedding.status === 'COMPLETED' && (
        <p className="rounded-md bg-info-subtle px-4 py-3 text-info-fg">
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
            <div role="status" className="flex flex-wrap items-center gap-3 rounded-md bg-warning-subtle px-4 py-3 text-warning-fg">
              <AlertIcon />
              <p className="me-auto">{t('dashboard.stale')}</p>
              <Button onPress={() => void query.refetch()} className={rowButton}>
                {t('error.tryAgain')}
              </Button>
            </div>
          )}
          <Checklist dashboard={dashboard} />
          {dashboard.guests.invited === 0 && <EmptyGuests />}
          <Headline dashboard={dashboard} />
          <div className="grid gap-4 lg:grid-cols-2">
            <Seating dashboard={dashboard} />
            <Invitations dashboard={dashboard} />
            <Meals dashboard={dashboard} />
            <Headcount dashboard={dashboard} />
            <RecentActivity />
          </div>
        </>
      )}
    </Page>
  );
}
