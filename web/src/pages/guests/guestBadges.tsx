import { useEnumLabel } from '../../components/badges';
import { useI18n } from '../../i18n/I18nProvider';

const BADGE = 'inline-flex items-center gap-1 rounded-full px-2 text-sm font-medium';

/** RSVP state: text plus a symbol, never colour alone (1.4.1; DESIGN_TOKENS §1.2). */
export function RsvpBadge({ status }: { status: string }) {
  const label = useEnumLabel();
  const [tone, symbol] =
    status === 'ATTENDING' ? ['bg-success-subtle text-success-fg', '✓'] : status === 'DECLINED' ? ['bg-surface text-fg-muted', '✗'] : ['bg-surface text-fg-muted', '–'];
  return (
    <span className={`${BADGE} ${tone}`}>
      <span aria-hidden="true">{symbol}</span>
      {label('rsvpStatus', status)}
    </span>
  );
}

/** Seating state, with the table name once known (G-8); "Needs attention" in warning. */
export function SeatingBadge({ seating, tableName }: { seating: string; tableName: string | null }) {
  const { t } = useI18n();
  const label = useEnumLabel();
  const attention = seating === 'NEEDS_ATTENTION';
  const text = tableName !== null && seating !== 'UNSEATED' ? t('guests.seatedAt', { state: label('seating', seating), table: tableName }) : label('seating', seating);
  return (
    <span className={`${BADGE} ${attention ? 'bg-warning-subtle text-warning-fg' : 'bg-surface text-fg-muted'}`}>
      {attention && <span aria-hidden="true">⚠</span>}
      {text}
    </span>
  );
}
