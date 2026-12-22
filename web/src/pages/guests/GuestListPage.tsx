import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useState } from 'react';
import { Button } from 'react-aria-components';
import { Link, useSearchParams } from 'react-router';
import {
  getListGuestsQueryKey,
  listGuests,
  searchGuests,
  useListRelationTypes,
  useListTags,
} from '../../api/generated/endpoints/guest/guest';
import type { GuestListItem, ListGuestsParams } from '../../api/generated/model';
import { downloadGuestExport, GUEST_PAGE_SIZE, GUEST_POLL_MS, usePersonName } from '../../api/guests';
import { weddingPath } from '../../api/weddings';
import { useEnumLabel } from '../../components/badges';
import { linkClass, primaryLink, rowButton, secondaryButton, secondaryLink } from '../../components/buttons';
import { CheckboxField } from '../../components/FormDialog';
import { cardClass } from '../../components/surfaces';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { ErrorPanel } from '../../shell/ErrorPanel';
import { useAnnounce } from '../../shell/LiveRegions';
import { Page } from '../../shell/Page';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { BulkDeleteDialog, BulkMoveDialog, BulkRelationsDialog, BulkTagDialog } from './BulkDialogs';
import { useRelationText } from './GuestFields';
import { BroughtBy, RsvpBadge, SeatingBadge } from './guestBadges';
import { isSolo } from './guestForms';

/** The facet filters of UX.md §6.5: query-string names are the API's (enum values and ids only, §12). */
const FILTERS = [
  { param: 'rsvpStatus', prefix: 'rsvpStatus', values: ['ATTENDING', 'DECLINED', 'NO_ANSWER'] },
  { param: 'seating', prefix: 'seating', values: ['SEATED', 'UNSEATED', 'NEEDS_ATTENTION'] },
  { param: 'ageGroup', prefix: 'ageGroup', values: ['ADULT', 'CHILD', 'INFANT'] },
  { param: 'origin', prefix: 'origin', values: ['MANUAL', 'IMPORT', 'PLUS_ONE'] },
  // D-116: NONE = not set.
  { param: 'side', prefix: 'side', values: ['BRIDE', 'GROOM', 'BOTH', 'NONE'] },
  { param: 'relation', prefix: 'relation', values: ['FAMILY', 'FRIENDS', 'WORK', 'OTHER', 'NONE'] },
] as const;

/** The first is the default (owner, 2026-12-22: "seperat by the invitation - family/group/plus 1"). */
const SORTS = ['householdName,asc', 'lastName,asc', 'firstName,asc', 'createdAt,desc'] as const;
const SEARCH_MIN = 2;
const SEARCH_MAX = 100;
const TAGS_SHOWN = 3;

type Dialog = 'addTag' | 'removeTag' | 'relations' | 'move' | 'delete' | undefined;

/** The list parameters from the query string (unknown values are dropped; the API would 400). */
function paramsFrom(search: URLSearchParams): ListGuestsParams {
  const params: ListGuestsParams = { size: GUEST_PAGE_SIZE };
  const facets = params as Record<string, unknown>;
  for (const filter of FILTERS) {
    const values = search.getAll(filter.param).filter((value) => (filter.values as readonly string[]).includes(value));
    if (values.length > 0) facets[filter.param] = values;
  }
  for (const param of ['tagId', 'householdId', 'relationTypeId'] as const) {
    const ids = search.getAll(param).filter((id) => /^[0-9a-f-]{36}$/i.test(id));
    if (ids.length > 0) params[param] = ids;
  }
  const sort = search.get('sort');
  // The default is sent too: the API's own default is lastName, not the list's (by invitation).
  params.sort = sort !== null && (SORTS as readonly string[]).includes(sort) ? sort : SORTS[0];
  const page = Number(search.get('page') ?? '1');
  params.page = Number.isInteger(page) && page > 1 ? page - 1 : 0;
  return params;
}

const FILTER_PARAMS = [...FILTERS.map((filter) => filter.param), 'tagId', 'householdId', 'relationTypeId'];

/**
 * The guest list (UX.md §6.5, GST-3, GST-8): name search (POST body, never in a URL: G-4, §12),
 * facet filters and sort in the query string, 50 per page, polling every 15 s while visible and no
 * dialog is open. EDITOR+ get Add guest (one person, D-112), Add family / group, Import and the bulk
 * actions; Export is EDITOR+ on every status. A solo guest's row says "On their own" instead of a
 * household name (D-112).
 */
export function GuestListPage() {
  const { t } = useI18n();
  const { wedding, permissions } = useCurrentWedding();
  const [search, setSearch] = useSearchParams();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const enumLabel = useEnumLabel();
  const personName = usePersonName();
  const tags = useListTags(wedding.id);
  const relationTypes = useListRelationTypes(wedding.id);
  const relationText = useRelationText();
  const [query, setQuery] = useState('');
  const [debounced, setDebounced] = useState('');
  const [selected, setSelected] = useState<Map<string, GuestListItem>>(new Map());
  const [dialog, setDialog] = useState<Dialog>();
  const [staleIds, setStaleIds] = useState<string[]>([]);
  const [exporting, setExporting] = useState(false);
  const [filtersOpen, setFiltersOpen] = useState(false);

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
    // The name stays in memory (the query key), never in a URL or storage (UX.md §12).
    queryKey: q === undefined ? getListGuestsQueryKey(wedding.id, params) : [...getListGuestsQueryKey(wedding.id, params), { q }],
    queryFn: ({ signal }) => (q === undefined ? listGuests(wedding.id, params, { signal }) : searchGuests(wedding.id, { q }, params, { signal })),
    placeholderData: keepPreviousData,
    refetchInterval: dialog === undefined ? GUEST_POLL_MS : false,
  });

  // Selection is per page and per filter set (UX.md §6.5).
  const selectionScope = `${search.toString()}|${q ?? ''}`;
  const [scope, setScope] = useState(selectionScope);
  if (scope !== selectionScope) {
    setScope(selectionScope);
    setSelected(new Map());
    setStaleIds([]);
  }

  const items = list.data?.items ?? [];
  const total = list.data?.totalItems ?? 0;
  const pageIndex = params.page ?? 0;
  const pageCount = Math.max(1, Math.ceil(total / GUEST_PAGE_SIZE));
  const filterCount = FILTER_PARAMS.reduce((count, param) => count + search.getAll(param).length, 0);
  const filtered = filterCount > 0 || q !== undefined;

  const update = (change: (next: URLSearchParams) => void) => {
    const next = new URLSearchParams(search);
    change(next);
    next.delete('page');
    setSearch(next, { replace: true });
  };

  const toggleValue = (param: string, value: string, on: boolean) => {
    update((next) => {
      const values = next.getAll(param).filter((existing) => existing !== value);
      next.delete(param);
      for (const existing of on ? [...values, value] : values) next.append(param, existing);
    });
  };

  const clearFilters = () => {
    setQuery('');
    setDebounced('');
    update((next) => {
      for (const param of FILTER_PARAMS) next.delete(param);
    });
  };

  const goToPage = (page: number) => {
    const next = new URLSearchParams(search);
    if (page <= 0) next.delete('page');
    else next.set('page', String(page + 1));
    setSearch(next);
  };

  const toggle = (guest: GuestListItem, on: boolean) => {
    setSelected((current) => {
      const next = new Map(current);
      if (on) next.set(guest.id, guest);
      else next.delete(guest.id);
      return next;
    });
  };

  // Rows of one invitation (household) share a shade, so families, groups and plus-ones read as one block.
  const byInvitation = params.sort === 'householdName,asc';
  const invitationBand: number[] = [];
  items.forEach((guest, index) => {
    const previous = invitationBand[index - 1] ?? 0;
    invitationBand.push(index === 0 ? 0 : items[index - 1]?.householdId === guest.householdId ? previous : previous + 1);
  });
  const allSelected = items.length > 0 && items.every((guest) => selected.has(guest.id));
  const selectedGuests = [...selected.values()];

  const exportCsv = async () => {
    setExporting(true);
    try {
      await downloadGuestExport(wedding.id, wedding.timeZone);
      announce(t('guests.exported'));
    } catch (error) {
      onActionError(error);
    } finally {
      setExporting(false);
    }
  };

  const done = (message: string) => {
    setDialog(undefined);
    setSelected(new Map());
    setStaleIds([]);
    announce(message);
  };

  const tooShort = query.trim().length > 0 && query.trim().length < SEARCH_MIN;

  return (
    <Page titleKey="guests.title">
      <div className="flex flex-wrap items-end gap-3">
        <div className="min-w-0 grow basis-field-min">
          <TextInput
            id="guest-search"
            label={t('guests.search')}
            value={query}
            maxLength={SEARCH_MAX}
            onChange={setQuery}
            help={tooShort ? t('guests.searchTooShort') : undefined}
          />
        </div>
        {permissions.canEdit && (
          <>
            <Link to={weddingPath(wedding.id, 'guests/new')} className={primaryLink}>
              {t('guests.addGuest')}
            </Link>
            <Link to={weddingPath(wedding.id, 'guests/add-several')} className={secondaryLink}>
              {t('several.open')}
            </Link>
            <Link to={weddingPath(wedding.id, 'households/new')} className={secondaryLink}>
              {t('guests.addHousehold')}
            </Link>
            <Link to={weddingPath(wedding.id, 'guests/from-contacts')} className={secondaryLink}>
              {t('contacts.open')}
            </Link>
            <Link to={weddingPath(wedding.id, 'import')} className={secondaryLink}>
              {t('guests.import')}
            </Link>
          </>
        )}
        {permissions.canExport && (
          <Button onPress={() => void exportCsv()} isPending={exporting} className={secondaryButton}>
            {exporting ? t('guests.exporting') : t('guests.export')}
          </Button>
        )}
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <Button
          aria-expanded={filtersOpen}
          aria-controls="guest-filters"
          onPress={() => {
            setFiltersOpen((open) => !open);
          }}
          className={rowButton}
        >
          {filterCount > 0 ? t('guests.filtersCount', { count: filterCount }) : t('guests.filters')}
        </Button>
        <Button
          onPress={() => {
            update((next) => {
              for (const param of FILTER_PARAMS) next.delete(param);
              next.append('seating', 'SEATED');
              next.append('rsvpStatus', 'NO_ANSWER');
            });
          }}
          className={rowButton}
        >
          {t('guests.quickSeatedNoAnswer')}
        </Button>
        {filtered && (
          <Button onPress={clearFilters} className={rowButton}>
            {t('guests.clearFilters')}
          </Button>
        )}
        <label className="ms-auto flex items-center gap-2">
          <span className="font-medium">{t('guests.sort')}</span>
          <select
            className="min-h-control rounded-md border border-line-strong bg-canvas px-3 text-fg"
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
                {t(`guests.sort.${sort.split(',')[0] ?? 'lastName'}` as 'guests.sort.lastName')}
              </option>
            ))}
          </select>
        </label>
      </div>

      {filtersOpen && (
        <div id="guest-filters" className="flex flex-col gap-3 rounded-md border border-line-subtle p-4">
          <p className="text-sm text-fg-muted">{t('guests.filtersHelp')}</p>
          <div className="flex flex-wrap gap-6">
            {FILTERS.map((filter) => (
              <fieldset key={filter.param} className="flex flex-col">
                <legend className="font-medium">{t(`guests.filter.${filter.param}`)}</legend>
                {filter.values.map((value) => (
                  <CheckboxField
                    key={value}
                    label={enumLabel(filter.prefix, value)}
                    checked={search.getAll(filter.param).includes(value)}
                    onChange={(on) => {
                      toggleValue(filter.param, value, on);
                    }}
                  />
                ))}
              </fieldset>
            ))}
            {(tags.data ?? []).length > 0 && (
              <fieldset className="flex max-h-64 flex-col overflow-auto">
                <legend className="font-medium">{t('guests.filter.tagId')}</legend>
                {(tags.data ?? []).map((tag) => (
                  <CheckboxField
                    key={tag.id}
                    label={<span dir="auto">{tag.name}</span>}
                    checked={search.getAll('tagId').includes(tag.id)}
                    onChange={(on) => {
                      toggleValue('tagId', tag.id, on);
                    }}
                  />
                ))}
              </fieldset>
            )}
            {(relationTypes.data ?? []).length > 0 && (
              <fieldset className="flex max-h-64 flex-col overflow-auto">
                <legend className="font-medium">{t('guests.filter.relationTypeId')}</legend>
                {(relationTypes.data ?? []).map((type) => (
                  <CheckboxField
                    key={type.id}
                    label={<span dir="auto">{type.name}</span>}
                    checked={search.getAll('relationTypeId').includes(type.id)}
                    onChange={(on) => {
                      toggleValue('relationTypeId', type.id, on);
                    }}
                  />
                ))}
              </fieldset>
            )}
          </div>
        </div>
      )}

      {staleIds.length > 0 && (
        <p role="alert" className="rounded-md border border-warning-fg bg-warning-subtle p-3 text-warning-fg">
          {t('guests.move.stale')}
        </p>
      )}

      {permissions.canEdit && selected.size > 0 && (
        <div
          role="region"
          aria-label={t('guests.bulk.label')}
          className="sticky bottom-0 z-10 flex flex-wrap items-center gap-2 rounded-md border border-line-strong bg-surface p-3"
        >
          <span className="font-medium">{t('guests.bulk.selected', { count: selected.size })}</span>
          <Button onPress={() => { setDialog('addTag'); }} className={rowButton}>
            {t('guests.bulk.addTag')}
          </Button>
          <Button onPress={() => { setDialog('removeTag'); }} className={rowButton}>
            {t('guests.bulk.removeTag')}
          </Button>
          <Button onPress={() => { setDialog('relations'); }} className={rowButton}>
            {t('guests.bulk.relations')}
          </Button>
          <Button onPress={() => { setDialog('move'); }} className={rowButton}>
            {t('guests.bulk.move')}
          </Button>
          <Button onPress={() => { setDialog('delete'); }} className={rowButton}>
            {t('guests.bulk.delete')}
          </Button>
          <Button onPress={() => { setSelected(new Map()); }} className={rowButton}>
            {t('guests.bulk.clear')}
          </Button>
        </div>
      )}

      {list.isError && list.data === undefined ? (
        <ErrorPanel error={list.error} onRetry={() => void list.refetch()} />
      ) : list.data === undefined ? (
        <p aria-busy="true" className="text-fg-muted">
          {t('guests.loading')}
        </p>
      ) : items.length === 0 ? (
        filtered ? (
          <div className="flex flex-col items-start gap-2">
            <p>{t('guests.noMatch')}</p>
            <Button onPress={clearFilters} className={secondaryButton}>
              {t('guests.clearFilters')}
            </Button>
          </div>
        ) : (
          <p>{permissions.canEdit ? t('guests.empty') : t('guests.emptyReadOnly')}</p>
        )
      ) : (
        <>
          <p className="text-fg-muted" aria-live="polite">
            {t('guests.count', { count: total })}
          </p>
          <div className={`${cardClass} relative overflow-x-auto`}>
            <table className="w-full border-collapse text-start [&_td]:whitespace-nowrap [&_th]:whitespace-nowrap">
              <caption className="sr-only">{t('guests.tableCaption')}</caption>
              <thead>
                <tr className="border-b border-line-strong bg-canvas text-start text-sm text-fg-muted">
                  {permissions.canEdit && (
                    <th scope="col" className="w-10 p-2 text-start">
                      <input
                        type="checkbox"
                        className="size-4 accent-accent"
                        aria-label={t('guests.selectPage', { count: items.length })}
                        checked={allSelected}
                        onChange={(event) => {
                          setSelected(event.target.checked ? new Map(items.map((guest) => [guest.id, guest])) : new Map());
                        }}
                      />
                    </th>
                  )}
                  <th scope="col" className="p-2 text-start">{t('guests.col.name')}</th>
                  <th scope="col" className="p-2 text-start">{t('guests.col.household')}</th>
                  <th scope="col" className="p-2 text-start">{t('guests.col.rsvp')}</th>
                  <th scope="col" className="p-2 text-start">{t('guests.col.seating')}</th>
                  <th scope="col" className="p-2 text-start">{t('guests.col.relation')}</th>
                  <th scope="col" className="p-2 text-start">{t('guests.col.ageGroup')}</th>
                  <th scope="col" className="p-2 text-start">{t('guests.col.tags')}</th>
                  <th scope="col" className="p-2 text-start">{t('guests.col.origin')}</th>
                </tr>
              </thead>
              <tbody>
                {items.map((guest, index) => {
                  const name = personName(guest, 'sort');
                  const stale = staleIds.includes(guest.id);
                  const band = byInvitation ? (invitationBand[index] ?? 0) : index;
                  const startsInvitation = byInvitation && index > 0 && items[index - 1]?.householdId !== guest.householdId;
                  return (
                    <tr
                      key={guest.id}
                      className={`${startsInvitation ? 'border-t-2 border-t-line-strong' : ''} border-b border-line-subtle ${stale ? 'bg-warning-subtle' : `${band % 2 === 0 ? 'bg-canvas' : 'bg-surface'} hover:bg-app has-checked:bg-selected`}`}
                    >
                      {permissions.canEdit && (
                        <td className="p-2">
                          <input
                            type="checkbox"
                            className="size-4 accent-accent"
                            aria-label={t('guests.select', { name })}
                            checked={selected.has(guest.id)}
                            onChange={(event) => {
                              toggle(guest, event.target.checked);
                            }}
                          />
                        </td>
                      )}
                      <th scope="row" className="p-2 text-start font-medium">
                        <span dir="auto">{name}</span>
                        <BroughtBy name={guest.broughtByName} />
                      </th>
                      <td className="p-2">
                        {isSolo(guest.householdMemberCount) ? (
                          // The visible text starts the accessible name (2.5.3); the name says whose page opens.
                          <Link
                            to={weddingPath(wedding.id, `households/${guest.householdId}`)}
                            aria-label={t('guests.soloLabel', { name })}
                            className={linkClass}
                          >
                            {t('guests.solo')}
                          </Link>
                        ) : (
                          <Link to={weddingPath(wedding.id, `households/${guest.householdId}`)} className={linkClass}>
                            <span dir="auto">{guest.householdName}</span>
                          </Link>
                        )}
                      </td>
                      <td className="p-2">
                        <RsvpBadge status={guest.rsvpStatus} />
                      </td>
                      <td className="p-2">
                        <SeatingBadge seating={guest.seating} tableName={guest.tableName} tableNumber={guest.tableNumber} />
                      </td>
                      <td className="p-2 text-sm">
                        <span dir="auto">{relationText(guest) || '—'}</span>
                      </td>
                      <td className="p-2">{enumLabel('ageGroup', guest.ageGroup)}</td>
                      <td className="p-2">
                        <ul className="flex flex-wrap gap-1" aria-label={t('guests.col.tags')}>
                          {guest.tags.slice(0, TAGS_SHOWN).map((tag) => (
                            <li key={tag.id} dir="auto" className="rounded-full bg-surface px-2 text-sm">
                              {tag.name}
                            </li>
                          ))}
                          {guest.tags.length > TAGS_SHOWN && (
                            <li className="px-1 text-sm text-fg-muted">{t('guests.moreTags', { count: guest.tags.length - TAGS_SHOWN })}</li>
                          )}
                        </ul>
                      </td>
                      <td className="p-2 text-sm">{enumLabel('origin', guest.origin)}</td>
                    </tr>
                  );
                })}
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

      {(dialog === 'addTag' || dialog === 'removeTag') && (
        <BulkTagDialog
          key={dialog}
          mode={dialog === 'removeTag' ? 'remove' : 'add'}
          isOpen
          guests={selectedGuests}
          tags={tags.data ?? []}
          onClose={() => {
            setDialog(undefined);
          }}
          onDone={done}
        />
      )}
      {dialog === 'relations' && (
        <BulkRelationsDialog
          isOpen
          guests={selectedGuests}
          relationTypes={relationTypes.data ?? []}
          onClose={() => {
            setDialog(undefined);
          }}
          onDone={done}
        />
      )}
      {dialog === 'move' && (
        <BulkMoveDialog
          isOpen
          guests={selectedGuests}
          onClose={() => {
            setDialog(undefined);
          }}
          onDone={done}
          onStale={(ids) => {
            setDialog(undefined);
            setStaleIds(ids);
            setSelected((current) => new Map([...current].filter(([id]) => !ids.includes(id))));
          }}
        />
      )}
      {dialog === 'delete' && (
        <BulkDeleteDialog
          isOpen
          guests={selectedGuests}
          onClose={() => {
            setDialog(undefined);
          }}
          onDone={done}
        />
      )}
    </Page>
  );
}
