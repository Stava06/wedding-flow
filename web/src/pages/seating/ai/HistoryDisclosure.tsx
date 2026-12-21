import { useId, useState } from 'react';
import { Button } from 'react-aria-components';
import type { SeatingSuggestionSummary } from '../../../api/generated/model';
import { rowButton } from '../../../components/buttons';
import { formatInstantDateTime } from '../../../i18n/format';
import { useI18n } from '../../../i18n/I18nProvider';
import { useCurrentWedding } from '../../../shell/WeddingContext';

/**
 * The latest runs (UX.md §6.10a, `listSeatingSuggestions`), closed by default at the bottom of the
 * page: mode, status and time, with "Open" for every run not applied (a past ready draft can be
 * reviewed and applied again; D-103's checks apply as usual).
 */
export function HistoryDisclosure({ items, currentId, onOpen }: { items: readonly SeatingSuggestionSummary[]; currentId: string | null; onOpen: (id: string) => void }) {
  const { t, locale } = useI18n();
  const { wedding } = useCurrentWedding();
  const panelId = useId();
  const [open, setOpen] = useState(false);
  if (items.length === 0) return null;
  return (
    <div className="flex flex-col gap-2">
      <h2 className="text-lg font-semibold">
        <Button
          aria-expanded={open}
          aria-controls={panelId}
          onPress={() => {
            setOpen((value) => !value);
          }}
          className="inline-flex min-h-target items-center gap-2 rounded-md text-start"
        >
          <span aria-hidden="true" data-mirror={open ? undefined : true} className="inline-block w-4 text-center">
            {open ? '▾' : '▸'}
          </span>
          {t('seatingAi.history.heading', { count: items.length })}
        </Button>
      </h2>
      <div id={panelId} hidden={!open}>
        <ul className="flex flex-col gap-2">
          {items.map((item) => {
            const text = t('seatingAi.history.line', {
              mode: t(`seatingAi.mode.${item.mode}`),
              status: t(`seatingAi.status.${item.status}`),
              time: formatInstantDateTime(locale, item.createdAt, wedding.timeZone),
            });
            const openable = item.status !== 'APPLIED' && item.id !== currentId;
            return (
              <li key={item.id} className="flex flex-wrap items-center gap-2 rounded-md border border-line-subtle px-3 py-2 text-sm">
                <span className="min-w-0 flex-1">{text}</span>
                {openable && (
                  <Button
                    aria-label={t('seatingAi.history.openLabel', { item: text })}
                    onPress={() => {
                      onOpen(item.id);
                    }}
                    className={rowButton}
                  >
                    {t('seatingAi.history.open')}
                  </Button>
                )}
              </li>
            );
          })}
        </ul>
      </div>
    </div>
  );
}
