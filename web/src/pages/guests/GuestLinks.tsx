// D-116: guest-to-guest links on the guest panel, and "apply to the whole family" (UX.md §6.6).
import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Button } from 'react-aria-components';
import { searchGuests, useBulkSetGuestRelations, useCreateGuestLink, useDeleteGuestLink, useListGuestLinks } from '../../api/generated/endpoints/guest/guest';
import type { BulkSetRelationsRequest, GuestLink } from '../../api/generated/model';
import { usePersonName } from '../../api/guests';
import { ApiProblemError } from '../../api/http/problem';
import { useRefresh } from '../../api/weddings';
import { rowButton, secondaryButton } from '../../components/buttons';
import { TextInput } from '../../components/fields';
import { useI18n } from '../../i18n/I18nProvider';
import { useAnnounce } from '../../shell/LiveRegions';
import { useToast } from '../../shell/Toasts';
import { useActionError } from '../../shell/useActionError';
import { useCurrentWedding } from '../../shell/WeddingContext';
import { relationFields, type Side, type Closeness } from './guestForms';

/** API.md §B4a: a link's optional label. */
export const LINK_LABEL_MAX = 50;
const SEARCH_MIN = 2;
const MATCHES_SHOWN = 8;

/**
 * "Seat near…" (D-116 d): the guests this guest is linked to, with their label; EDITOR+ add a link
 * by searching a name (POST search, never in a URL: UX.md §12) and remove one. A soft preference
 * for seating, weaker than keep-together and keep-apart rules.
 */
export function GuestLinksSection({ guestId, guestName, canEdit }: { guestId: string; guestName: string; canEdit: boolean }) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const toast = useToast();
  const announce = useAnnounce();
  const onActionError = useActionError(wedding.id);
  const personName = usePersonName();
  const links = useListGuestLinks(wedding.id, { guestId });
  const create = useCreateGuestLink();
  const remove = useDeleteGuestLink();
  const [query, setQuery] = useState('');
  const [debounced, setDebounced] = useState('');
  const [label, setLabel] = useState('');
  const [labelError, setLabelError] = useState<string>();

  useEffect(() => {
    const timer = setTimeout(() => {
      setDebounced(query.trim());
    }, 300);
    return () => {
      clearTimeout(timer);
    };
  }, [query]);

  const matches = useQuery({
    queryKey: ['guestLinkSearch', wedding.id, guestId, debounced],
    queryFn: ({ signal }) => searchGuests(wedding.id, { q: debounced }, { size: 20 }, { signal }),
    enabled: canEdit && debounced.length >= SEARCH_MIN,
  });

  const existing = links.data ?? [];
  const other = (link: GuestLink) => (link.a.id === guestId ? link.b : link.a);
  const linkedIds = new Set(existing.map((link) => other(link).id));
  const candidates = (matches.data?.items ?? []).filter((item) => item.id !== guestId && !linkedIds.has(item.id) && !item.anonymized).slice(0, MATCHES_SHOWN);

  const add = (otherId: string, otherName: string) => {
    const trimmed = label.trim();
    if (trimmed.length > LINK_LABEL_MAX) {
      setLabelError(t('fieldError.TOO_LONG'));
      return;
    }
    create.mutate(
      { weddingId: wedding.id, data: { guestAId: guestId, guestBId: otherId, label: trimmed === '' ? null : trimmed } },
      {
        onSuccess: () => {
          toast('success', t('links.added', { name: otherName }));
          setQuery('');
          setDebounced('');
          setLabel('');
          setLabelError(undefined);
          void refresh.wedding(wedding.id);
        },
        onError: (error) => {
          if (error instanceof ApiProblemError && error.code === 'LINK_EXISTS') {
            toast('info', t('links.exists', { name: otherName }));
            void refresh.wedding(wedding.id);
          } else onActionError(error);
        },
      },
    );
  };

  const unlink = (link: GuestLink) => {
    const name = other(link).name;
    remove.mutate(
      { weddingId: wedding.id, linkId: link.id },
      {
        onSuccess: () => {
          announce(t('links.removed', { name }));
          void refresh.wedding(wedding.id);
        },
        onError: onActionError,
      },
    );
  };

  return (
    <section aria-labelledby="guest-links" className="flex flex-col gap-3 border-t border-line-subtle pt-4">
      <h3 id="guest-links" className="font-semibold">
        {t('links.title')}
      </h3>
      <p className="text-sm text-fg-muted">{t('links.help', { name: guestName })}</p>
      {existing.length === 0 ? (
        <p className="text-fg-muted">{links.data === undefined ? t('links.loading') : t('links.empty')}</p>
      ) : (
        <ul aria-label={t('links.listLabel', { name: guestName })} className="flex flex-col gap-2">
          {existing.map((link) => (
            <li key={link.id} className="flex flex-wrap items-center gap-2 rounded-md border border-line-subtle p-2">
              <span className="min-w-0 flex-1">
                <span dir="auto">{other(link).name}</span>
                {link.label !== null && (
                  <span className="text-sm text-fg-muted">
                    {' · '}
                    <span dir="auto">{link.label}</span>
                  </span>
                )}
              </span>
              {canEdit && (
                <Button
                  aria-label={t('links.removeLabel', { name: other(link).name })}
                  onPress={() => {
                    unlink(link);
                  }}
                  isDisabled={remove.isPending}
                  className={rowButton}
                >
                  {t('links.remove')}
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {canEdit && (
        <div className="flex flex-col gap-2">
          <TextInput id="guest-link-search" label={t('links.search')} value={query} maxLength={100} onChange={setQuery} help={t('links.searchHelp')} />
          <TextInput
            id="guest-link-label"
            label={t('links.label')}
            value={label}
            maxLength={LINK_LABEL_MAX}
            onChange={(value) => {
              setLabel(value);
              setLabelError(undefined);
            }}
            error={labelError}
            help={t('links.labelHelp')}
          />
          {debounced.length >= SEARCH_MIN && matches.data !== undefined && (
            candidates.length === 0 ? (
              <p className="text-fg-muted">{t('links.noMatch')}</p>
            ) : (
              <ul aria-label={t('links.matches')} className="flex flex-col gap-1">
                {candidates.map((item) => {
                  const name = personName(item);
                  return (
                    <li key={item.id} className="flex items-center gap-2">
                      <span dir="auto" className="min-w-0 flex-1">
                        {name}
                      </span>
                      <Button
                        aria-label={t('links.addLabel', { name })}
                        onPress={() => {
                          add(item.id, name);
                        }}
                        isDisabled={create.isPending}
                        className={rowButton}
                      >
                        {t('links.add')}
                      </Button>
                    </li>
                  );
                })}
              </ul>
            )
          )}
        </div>
      )}
    </section>
  );
}

/**
 * "Apply to the whole family" (D-116): this guest's side, relation and closeness for every other
 * member of the household too, in one bulk set. Solo guests have no family to apply to.
 */
export function ApplyToFamily({
  memberIds,
  values,
}: {
  memberIds: readonly string[];
  values: { side: string; relation: string; closeness: string };
}) {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const refresh = useRefresh();
  const toast = useToast();
  const onActionError = useActionError(wedding.id);
  const bulk = useBulkSetGuestRelations();
  if (memberIds.length < 2) return null;
  const apply = () => {
    const { relation, relationTypeId } = relationFields(values.relation);
    const data: BulkSetRelationsRequest = {
      guestIds: [...memberIds],
      side: values.side === '' ? null : (values.side as Side),
      closeness: values.closeness === '' ? null : (values.closeness as Closeness),
    };
    if (relationTypeId !== null) data.relationTypeId = relationTypeId;
    else data.relation = relation;
    bulk.mutate(
      { weddingId: wedding.id, data },
      {
        onSuccess: () => {
          toast('success', t('relations.appliedToFamily', { count: memberIds.length }));
          void refresh.wedding(wedding.id);
        },
        onError: onActionError,
      },
    );
  };
  return (
    <div className="flex flex-col gap-1">
      <Button onPress={apply} isPending={bulk.isPending} className={secondaryButton}>
        {t('relations.applyToFamily')}
      </Button>
      <p className="text-sm text-fg-muted">{t('relations.applyToFamilyHelp', { count: memberIds.length })}</p>
    </div>
  );
}
