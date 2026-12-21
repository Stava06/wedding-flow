import { useQuery } from '@tanstack/react-query';
import { useId } from 'react';
import { Button } from 'react-aria-components';
import { Link } from 'react-router';
import { getGetSeatingPlanQueryKey, getSeatingPlan } from '../../api/generated/endpoints/seating/seating';
import { usePersonName } from '../../api/guests';
import { drawnRotation, rotatedBounds, sortTables, tableFootprint } from '../../api/seating';
import { linkClass, primaryButton } from '../../components/buttons';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { Page } from '../../shell/Page';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { FloorMap, MAP_SCALE } from './FloorMap';
import { useTableLabels } from './tableLabels';

/** One landscape page's printable area, in CSS px (A4 or Letter, with margins). */
const PAGE_WIDTH = 960;
const PAGE_HEIGHT = 600;

/**
 * The printable seating chart (`/weddings/:wid/seating/print`, UX.md §6.10, SEAT-17, D-99): the
 * floor map fitted to one landscape page, every table with its number as the large label and its
 * name and seats under it, and the venue items, each at its angle (D-108, labels upright); then, on the next page, the tables by number with
 * their guests. Black on white in print (the app's chrome is hidden), no colour-only meaning, not
 * mirrored in Hebrew. Available to VIEWERs too.
 */
export function SeatingPrintPage() {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const labels = useTableLabels();
  const personName = usePersonName();
  const listId = useId();
  const plan = useQuery({ queryKey: getGetSeatingPlanQueryKey(wedding.id), queryFn: ({ signal }) => getSeatingPlan(wedding.id, { signal }) });

  if (plan.isError && plan.data === undefined) {
    return (
      <Page titleKey="seatingPrint.title">
        <ErrorPanel error={plan.error} onRetry={() => void plan.refetch()} />
      </Page>
    );
  }
  if (plan.data === undefined) {
    return (
      <Page titleKey="seatingPrint.title">
        <p aria-busy="true" className="text-fg-muted">
          {t('seating.loading')}
        </p>
      </Page>
    );
  }

  const tables = sortTables(plan.data.tables, locale);
  // Fit the whole hall on one page: the extent of tables and items as drawn (rotated, D-108), in plan units.
  let width = 1;
  let height = 1;
  for (const table of tables) {
    const bounds = rotatedBounds(table, tableFootprint(table.shape, table.capacity), drawnRotation(table.shape, table.rotation));
    width = Math.max(width, bounds.maxX);
    height = Math.max(height, bounds.maxY);
  }
  for (const item of plan.data.venueItems) {
    const bounds = rotatedBounds(item, item, item.rotation);
    width = Math.max(width, bounds.maxX);
    height = Math.max(height, bounds.maxY);
  }
  const scale = Math.min(MAP_SCALE, PAGE_WIDTH / (width + 80), PAGE_HEIGHT / (height + 80));
  const guests = new Map(plan.data.guests.map((guest) => [guest.guestId, guest]));

  return (
    <Page titleKey="seatingPrint.title">
      <div className="flex flex-wrap items-center gap-3 print:hidden">
        <Link to={`/weddings/${wedding.id}/seating`} className={linkClass}>
          {t('seatingPrint.back')}
        </Link>
        <Button
          onPress={() => {
            window.print();
          }}
          className={primaryButton}
        >
          {t('seatingPrint.print')}
        </Button>
      </div>
      <p className="text-sm text-fg-muted print:hidden">{t('seatingPrint.help')}</p>
      <div className="seating-print-map">
        <FloorMap tables={tables} venueItems={plan.data.venueItems} scale={scale} label={t('seating.map.label')} />
      </div>
      <section aria-labelledby={listId} className="flex flex-col gap-3 print:break-before-page">
        <h2 id={listId} className="text-lg font-semibold">
          {t('seatingPrint.listHeading')}
        </h2>
        {tables.length === 0 ? (
          <p>{t('seating.emptyReadOnly')}</p>
        ) : (
          <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3 print:grid-cols-3">
            {tables.map((table) => (
              <li key={table.id} className="break-inside-avoid rounded-md border border-line-strong p-2">
                <h3 className="font-semibold">
                  <bdi>{labels.label(table)}</bdi>
                  {table.coupleTable && <span> · {t('seating.table.coupleBadge')}</span>}
                </h3>
                <p className="text-sm">
                  {t('seating.table.seatsLabel', { taken: table.seatsTaken, capacity: table.capacity })}
                </p>
                <ul className="text-sm">
                  {table.assignments.map((assignment) => {
                    const guest = guests.get(assignment.guestId);
                    return guest === undefined ? null : (
                      <li key={assignment.guestId}>
                        <bdi>{personName(guest)}</bdi>
                      </li>
                    );
                  })}
                </ul>
              </li>
            ))}
          </ul>
        )}
      </section>
    </Page>
  );
}
