import { keepPreviousData, useQueryClient } from '@tanstack/react-query';
import { tableCellClass, tableClass, tableHeadCellClass, tableHeadRowClass, tableWrapClass } from '../../components/surfaces';
import { useRef, useState } from 'react';
import { Button, Tab, TabList, TabPanel, Tabs } from 'react-aria-components';
import { Link, useNavigate, useParams } from 'react-router';
import {
  cancelImport,
  getGetImportQueryKey,
  getImport,
  useGetImport,
  useListImportRows,
} from '../../api/generated/endpoints/guest/guest';
import type { ImportBatch, ImportResult, ImportRow, ListImportRowsFilter } from '../../api/generated/model';
import { usePersonName } from '../../api/guests';
import { ApiProblemError } from '../../api/http/problem';
import { commitWithRetries, COMMIT_ATTEMPTS, forgetImport, isTerminalCommitProblem, loadExcluded, saveExcluded } from '../../api/imports';
import { fieldErrorMessage } from '../../api/problemMessages';
import { useRefresh, weddingPath } from '../../api/weddings';
import { primaryButton, primaryLink, rowButton, secondaryButton, secondaryLink } from '../../components/buttons';
import { CheckboxField } from '../../components/FormDialog';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { Breadcrumbs } from '../guests/HouseholdPage';

const ROWS_PAGE_SIZE = 100;
const FILTER_TABS: readonly ListImportRowsFilter[] = ['ALL', 'ERRORS', 'DUPLICATES'];

/**
 * `ImportBatch.result` and `ImportDuplicate.matchedGuestName` are nullable in the contract, but
 * Orval drops `nullable` next to a `$ref`, so the generated types say they're always set.
 */
function nullable<T>(value: T): T | null {
  return value;
}
const SHOWN_COLUMNS = ['household', 'first_name', 'last_name', 'email', 'phone', 'tags'] as const;

const tabClass =
  'min-h-target cursor-default rounded-t-md border-b-2 border-transparent px-4 py-2 font-medium text-fg-muted outline-none data-hovered:text-fg data-selected:border-accent data-selected:text-fg-accent';

function ResultView({ result }: { result: ImportResult }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const heading = useRef<HTMLHeadingElement>(null);
  return (
    <section aria-labelledby="import-result" className="flex flex-col gap-3">
      <h2 id="import-result" ref={heading} tabIndex={-1} className="text-lg font-semibold">
        {t('import.result.title')}
      </h2>
      <p role="status">
        {t('import.result.summary', { guests: result.guestsCreated, households: result.householdsCreated })}{' '}
        {result.rowsExcluded > 0 && t('import.result.skipped', { count: result.rowsExcluded })}{' '}
        {result.tagsCreated > 0 && t('import.result.tags', { count: result.tagsCreated })}
      </p>
      <div className="flex flex-wrap gap-2">
        <Link to={weddingPath(wedding.id, 'guests')} className={primaryLink}>
          {t('import.result.toGuests')}
        </Link>
        <Link to={weddingPath(wedding.id, 'invitations')} className={secondaryLink}>
          {t('import.result.toInvitations')}
        </Link>
      </div>
    </section>
  );
}

function Gone() {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  return (
    <div className="flex flex-col items-start gap-3">
      <p role="alert">{t('import.gone')}</p>
      <Link to={weddingPath(wedding.id, 'import')} className={primaryLink}>
        {t('import.uploadAgain')}
      </Link>
    </div>
  );
}

/** The row's problems: errors (always excluded), duplicate warnings (G-8 names), household-value warnings (D-74). */
function RowStatus({ row }: { row: ImportRow }) {
  const { t } = useI18n();
  const personName = usePersonName();
  const items: string[] = [];
  for (const error of row.errors) {
    const message = fieldErrorMessage(error.code);
    items.push(t('import.row.error', { column: error.column, message: t(message.key, message.values) }));
  }
  for (const duplicate of row.duplicates) {
    if (duplicate.matchedRowNo !== null) items.push(t('import.row.duplicateRow', { row: duplicate.matchedRowNo }));
    else if (nullable(duplicate.matchedGuestName) !== null) items.push(t('import.row.duplicateGuest', { name: personName(duplicate.matchedGuestName) }));
    else items.push(t('import.row.duplicateUnknown'));
  }
  for (const warning of row.warnings) {
    items.push(t('import.row.householdConflict', { column: warning.column, value: warning.keptValue, row: warning.keptRowNo }));
  }
  if (items.length === 0) return <span className="text-success-fg">{t('import.row.ready')}</span>;
  return (
    <ul className={`flex flex-col gap-1 text-sm ${row.status === 'ERROR' ? 'text-danger-fg' : 'text-warning-fg'}`}>
      {items.map((item, index) => (
        <li key={index}>{item}</li>
      ))}
    </ul>
  );
}

function Preview({ batch }: { batch: ImportBatch }) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const refresh = useRefresh();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const [filter, setFilter] = useState<ListImportRowsFilter>('ALL');
  const [page, setPage] = useState(0);
  const [excluded, setExcluded] = useState<number[]>(() => loadExcluded(batch.id));
  const [committing, setCommitting] = useState(false);
  const [attempt, setAttempt] = useState(1);
  const [commitError, setCommitError] = useState<string>();
  /** The last commit ended without an answer: "Try again" reuses the stored key. */
  const [unsure, setUnsure] = useState(false);
  const [result, setResult] = useState<ImportResult>();
  const [gone, setGone] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const rows = useListImportRows(wedding.id, batch.id, { filter, page, size: ROWS_PAGE_SIZE }, { query: { placeholderData: keepPreviousData, enabled: result === undefined && !gone } });

  if (result !== undefined) return <ResultView result={result} />;
  if (gone || (rows.error instanceof ApiProblemError && rows.error.code === 'IMPORT_NOT_COMMITTABLE')) return <Gone />;

  const toImport = Math.max(0, batch.validCount - excluded.length);
  const skipped = batch.errorCount + excluded.length;
  const expires = new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short', timeZone: wedding.timeZone }).format(new Date(batch.expiresAt));

  const setExcludedRow = (rowNo: number, on: boolean) => {
    const next = on ? [...excluded, rowNo] : excluded.filter((value) => value !== rowNo);
    setExcluded(next);
    saveExcluded(batch.id, next);
  };

  const commit = async () => {
    setCommitting(true);
    setCommitError(undefined);
    setUnsure(false);
    setAttempt(1);
    announce(t('import.committing'));
    try {
      const done = await commitWithRetries(
        wedding.id,
        batch.id,
        { version: batch.version, excludedRows: [...excluded].sort((a, b) => a - b) },
        {
          onAttempt: (next) => {
            setAttempt(next);
            announce(t('import.retrying', { attempt: next, attempts: COMMIT_ATTEMPTS }));
          },
        },
      );
      forgetImport(batch.id);
      setResult(done);
      void refresh.wedding(wedding.id);
    } catch (error) {
      if (error instanceof ApiProblemError && error.code === 'IMPORT_NOT_COMMITTABLE') {
        forgetImport(batch.id);
        setGone(true);
      } else if (error instanceof ApiProblemError && error.code === 'STALE_VERSION') {
        // §10.2: reload the batch; a COMMITTED one shows its result, otherwise the preview again.
        forgetImport(batch.id, { keepExcluded: true });
        try {
          const fresh = await queryClient.query({ queryKey: getGetImportQueryKey(wedding.id, batch.id), queryFn: () => getImport(wedding.id, batch.id), staleTime: 0 });
          if (fresh.status === 'COMMITTED' && nullable(fresh.result) !== null) setResult(fresh.result);
          else if (fresh.status === 'PREVIEWED') setCommitError(t('import.stale'));
          else setGone(true);
        } catch (refetch) {
          onActionError(refetch);
        }
      } else if (isTerminalCommitProblem(error)) {
        // Any other terminal 4xx (422 key reused, 400, 403, 409 archived, 429 …): nothing was
        // stored under the key, so drop it and keep the excluded rows; the next click uses a new key.
        forgetImport(batch.id, { keepExcluded: true });
        onActionError(error);
      } else if (error instanceof ApiProblemError && error.code !== 'TEMPORARILY_UNAVAILABLE') {
        // 401 (sign-in round trip) or a 5xx other than 503: the key stays for the same body.
        onActionError(error);
      } else {
        // Network or 503 after three attempts: the key stays, so "Try again" can't import twice.
        setUnsure(true);
        setCommitError(t('import.unsure'));
      }
    } finally {
      setCommitting(false);
    }
  };

  const cancel = async () => {
    setCancelling(true);
    try {
      await cancelImport(wedding.id, batch.id);
      forgetImport(batch.id);
      void navigate(weddingPath(wedding.id, 'guests'));
    } catch (error) {
      if (error instanceof ApiProblemError && error.code === 'IMPORT_NOT_COMMITTABLE') {
        void queryClient.invalidateQueries({ queryKey: getGetImportQueryKey(wedding.id, batch.id) });
      } else onActionError(error);
    } finally {
      setCancelling(false);
    }
  };

  const pageCount = Math.max(1, Math.ceil((rows.data?.totalItems ?? 0) / ROWS_PAGE_SIZE));
  // One panel per tab (each tab needs its panel, ARIA 1.2); only the selected one renders.
  const rowsTable =
    rows.isError && rows.data === undefined ? (
        <ErrorPanel error={rows.error} onRetry={() => void rows.refetch()} />
      ) : rows.data === undefined ? (
        <p aria-busy="true" className="text-fg-muted">
          {t('import.loadingRows')}
        </p>
      ) : rows.data.items.length === 0 ? (
        <p>{t('import.noRows')}</p>
      ) : (
        <div className={tableWrapClass}>
          <table className={`${tableClass} [&_th]:whitespace-nowrap`}>
            <caption className="sr-only">{t('import.tableCaption')}</caption>
            <thead>
              <tr className={tableHeadRowClass}>
                <th scope="col" className={tableHeadCellClass}>{t('import.col.row')}</th>
                {SHOWN_COLUMNS.map((column) => (
                  <th key={column} scope="col" className={tableHeadCellClass}>
                    {t(`import.col.${column}`)}
                  </th>
                ))}
                <th scope="col" className={tableHeadCellClass}>{t('import.col.status')}</th>
                <th scope="col" className={tableHeadCellClass}>{t('import.col.exclude')}</th>
              </tr>
            </thead>
            <tbody>
              {rows.data.items.map((row) => (
                <tr key={row.rowNo} className={`border-b border-line-subtle align-top last:border-b-0 ${row.status === 'ERROR' ? 'bg-danger-subtle' : ''}`}>
                  <th scope="row" className={`${tableCellClass} text-start font-medium`}>
                    {row.rowNo}
                  </th>
                  {SHOWN_COLUMNS.map((column) => (
                    <td key={column} className={tableCellClass} dir={column === 'email' || column === 'phone' ? 'ltr' : 'auto'}>
                      {column === 'household' && (row.values.household ?? '') === '' ? (
                        // D-112: no household value = a solo guest, named after them.
                        <span className="text-fg-muted">{t('guests.solo')}</span>
                      ) : (
                        (row.values[column] ?? '')
                      )}
                    </td>
                  ))}
                  <td className={tableCellClass}>
                    <RowStatus row={row} />
                  </td>
                  <td className={tableCellClass}>
                    {row.status === 'ERROR' ? (
                      <CheckboxField label={t('import.excludedLocked', { row: row.rowNo })} checked disabled onChange={() => undefined} />
                    ) : (
                      <CheckboxField
                        label={t('import.exclude', { row: row.rowNo })}
                        checked={excluded.includes(row.rowNo)}
                        disabled={committing}
                        onChange={(on) => {
                          setExcludedRow(row.rowNo, on);
                        }}
                      />
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      );

  return (
    <div className="flex flex-col gap-4">
      <p>{t('import.summary', { rows: batch.rowCount, ready: batch.validCount, errors: batch.errorCount, duplicates: batch.duplicateCount })}</p>
      <p className="text-fg-muted">{t('import.expires', { time: expires })}</p>

      <Tabs
        selectedKey={filter}
        onSelectionChange={(key) => {
          setFilter(key as ListImportRowsFilter);
          setPage(0);
        }}
      >
        <TabList aria-label={t('import.filterLabel')} className="flex gap-2 border-b border-line-subtle">
          <Tab id="ALL" className={tabClass}>
            {t('import.filter.all', { count: batch.rowCount })}
          </Tab>
          <Tab id="ERRORS" className={tabClass}>
            {t('import.filter.errors', { count: batch.errorCount })}
          </Tab>
          <Tab id="DUPLICATES" className={tabClass}>
            {t('import.filter.duplicates', { count: batch.duplicateCount })}
          </Tab>
        </TabList>
        {FILTER_TABS.map((tab) => (
          <TabPanel key={tab} id={tab} className="pt-4 outline-none">
            {rowsTable}
          </TabPanel>
        ))}
      </Tabs>

      {pageCount > 1 && (
        <nav aria-label={t('import.pagination')} className="flex flex-wrap items-center gap-2">
          <Button isDisabled={page === 0} onPress={() => { setPage(page - 1); }} className={rowButton}>
            {t('guests.previous')}
          </Button>
          <span>{t('guests.pageOf', { current: page + 1, pages: pageCount })}</span>
          <Button isDisabled={page + 1 >= pageCount} onPress={() => { setPage(page + 1); }} className={rowButton}>
            {t('guests.next')}
          </Button>
        </nav>
      )}

      <div className="sticky bottom-0 flex flex-wrap items-center gap-3 rounded-md border border-line-strong bg-surface p-3">
        <Button onPress={() => void commit()} isPending={committing} isDisabled={toImport === 0} className={primaryButton}>
          {committing
            ? attempt > 1
              ? t('import.retrying', { attempt, attempts: COMMIT_ATTEMPTS })
              : t('import.committing')
            : unsure
              ? t('import.tryAgain')
              : t('import.commit', { count: toImport })}
        </Button>
        <span>{t('import.skipped', { count: skipped })}</span>
        <Button onPress={() => void cancel()} isPending={cancelling} isDisabled={committing} className={secondaryButton}>
          {t('import.cancel')}
        </Button>
        {commitError !== undefined && (
          <p role="alert" className="basis-full text-danger-fg">
            {commitError}
          </p>
        )}
      </div>
    </div>
  );
}

/**
 * Import, preview and result (`/weddings/:wid/import/:iid`, UX.md §6.7, §10.2): reload-safe, the
 * state comes from `ImportBatch.status`. PREVIEWED → rows with errors and warnings, excludes, commit
 * with an Idempotency-Key per attempt; COMMITTED → the result; CANCELLED/EXPIRED → upload again.
 */
export function ImportPreviewPage() {
  const { t } = useI18n();
  const { importId = '' } = useParams();
  const { wedding } = useCurrentWedding();
  const batch = useGetImport(wedding.id, importId);

  let content;
  if (batch.isError && batch.data === undefined) {
    const error = batch.error;
    content =
      error instanceof ApiProblemError && error.code === 'ROLE' ? (
        <p role="alert">{t('import.error.role')}</p>
      ) : error instanceof ApiProblemError && error.status === 404 ? (
        <Gone />
      ) : (
        <ErrorPanel error={error} onRetry={() => void batch.refetch()} />
      );
  } else if (batch.data === undefined) {
    content = (
      <p aria-busy="true" className="text-fg-muted">
        {t('import.loading')}
      </p>
    );
  } else if (batch.data.status === 'COMMITTED' && nullable(batch.data.result) !== null) {
    content = <ResultView result={batch.data.result} />;
  } else if (batch.data.status === 'PREVIEWED') {
    content = <Preview key={batch.data.id} batch={batch.data} />;
  } else {
    content = <Gone />;
  }

  return (
    <Page
      titleKey="importResult.title"
      back={
        <Breadcrumbs
          items={[
            { label: t('guests.title'), to: weddingPath(wedding.id, 'guests') },
            { label: t('import.title'), to: weddingPath(wedding.id, 'import') },
            { label: t('importResult.title') },
          ]}
        />
      }
    >
      {content}
    </Page>
  );
}
