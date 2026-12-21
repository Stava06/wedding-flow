import { useQuery } from '@tanstack/react-query';
import { useId } from 'react';
import { Button } from 'react-aria-components';
import { Link } from 'react-router';
import { getGetSeatingPreferencesQueryKey, getSeatingPreferences } from '../../../api/generated/endpoints/seating/seating';
import { secondaryButton, secondaryLink } from '../../../components/buttons';
import { useI18n } from '../../../i18n/I18nProvider';
import { useCurrentWedding } from '../../../shell/WeddingContext';

/**
 * The AI seating assistant's entry in the seating toolbar (UX.md §6.10a), in every view. It opens
 * `/seating/suggest`. When the server has no Claude API key (`aiSuggestionsAvailable: false`,
 * D-101) it stays visible but disabled, with the reason next to it, so couples know it exists
 * (owner, 2026-12-21: "I dont see any option for AI assistent yet"). When the preferences fail
 * to load it falls back to a plain link. Its own component, so the toolbar's other changes merge
 * around it.
 */
export function AiAssistantButton() {
  const { t } = useI18n();
  const { wedding } = useCurrentWedding();
  const reasonId = useId();
  const preferences = useQuery({
    queryKey: getGetSeatingPreferencesQueryKey(wedding.id),
    queryFn: ({ signal }) => getSeatingPreferences(wedding.id, { signal }),
  });
  const link = (
    <Link data-ai-entry to={`/weddings/${wedding.id}/seating/suggest`} className={secondaryLink}>
      <span aria-hidden="true">✦</span>
      {t('seatingAi.entry')}
    </Link>
  );
  // If the preferences can't be loaded, the entry stays: the page itself says what went wrong.
  if (preferences.data === undefined) return preferences.isError ? link : null;
  if (!preferences.data.aiSuggestionsAvailable) {
    return (
      <span data-ai-entry className="flex flex-wrap items-center gap-2">
        <Button aria-disabled="true" aria-describedby={reasonId} className={`${secondaryButton} opacity-60`}>
          <span aria-hidden="true">✦</span>
          {t('seatingAi.entry')}
        </Button>
        <span id={reasonId} className="text-sm text-fg-muted">
          {t('seatingAi.entryOff')}
        </span>
      </span>
    );
  }
  return link;
}
