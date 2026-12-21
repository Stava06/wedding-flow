import { useI18n } from '../i18n/I18nProvider';
import { isMessageKey } from '../i18n/locale';
import { LockIcon } from '../shell/icons';

/** Enum labels from the catalog; a value from a newer API renders as "Other" (API.md §A2). */
export function useEnumLabel() {
  const { t } = useI18n();
  return (prefix: 'role' | 'weddingStatus' | 'inviteStatus' | 'ageGroup' | 'rsvpStatus' | 'seating' | 'origin' | 'invitationState' | 'side' | 'relation' | 'closeness', value: string) => {
    const key = `${prefix}.${value}`;
    return isMessageKey(key) ? t(key) : t('enum.other');
  };
}

/**
 * The wedding status badge (DESIGN_TOKENS §1.2): text and an icon, never colour alone (1.4.1).
 * `PLANNING` has no badge in the navigation (UX.md §3), but the picker shows every status.
 */
export function WeddingStatusBadge({ status }: { status: string }) {
  const label = useEnumLabel();
  const readOnly = status === 'ARCHIVED' || status === 'CANCELLED';
  const tone = readOnly ? 'bg-readonly-bg text-readonly-fg' : status === 'COMPLETED' ? 'bg-info-subtle text-info-fg' : 'bg-surface text-fg-muted';
  return (
    <span className={`inline-flex items-center gap-1 rounded-full px-2 text-sm font-medium ${tone}`}>
      {readOnly && <LockIcon />}
      {label('weddingStatus', status)}
    </span>
  );
}
