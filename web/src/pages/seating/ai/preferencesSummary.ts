import type { SeatingPreferences } from '../../../api/generated/model';
import type { useI18n } from '../../../i18n/I18nProvider';

type Translate = ReturnType<typeof useI18n>['t'];

/** Whether the couple has told the AI anything yet (step 1 of UX.md §6.10a). */
export function hasPreferences(preferences: SeatingPreferences): boolean {
  return preferences.rules.length > 0 || preferences.pins.length > 0 || (preferences.instructions ?? '').trim() !== '';
}

/** Step 1's line while it's closed: "2 rules · 1 table choice · instructions written", or "Nothing yet". */
export function preferencesSummary(t: Translate, preferences: SeatingPreferences): string {
  if (!hasPreferences(preferences)) return t('seatingAi.prefs.summary.none');
  const parts: string[] = [];
  if (preferences.rules.length > 0) parts.push(t('seatingAi.prefs.summary.rules', { count: preferences.rules.length }));
  if (preferences.pins.length > 0) parts.push(t('seatingAi.prefs.summary.pins', { count: preferences.pins.length }));
  if ((preferences.instructions ?? '').trim() !== '') parts.push(t('seatingAi.prefs.summary.instructions'));
  return parts.join(' · ');
}
