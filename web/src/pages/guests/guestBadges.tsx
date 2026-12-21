import { useEnumLabel } from '../../components/badges';
import { useI18n } from '../../i18n/I18nProvider';
import { useTableLabels } from '../seating/tableLabels';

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

/**
 * Seating state, with the table once known: "Seated · Table 4 · Cohen & Levi" (G-8, D-98: the
 * number is how the couple finds the table on the map); "Needs attention" in warning.
 */
export function SeatingBadge({ seating, tableName, tableNumber }: { seating: string; tableName: string | null; tableNumber: number | null }) {
  const { t } = useI18n();
  const labels = useTableLabels();
  const label = useEnumLabel();
  const attention = seating === 'NEEDS_ATTENTION';
  const table = tableNumber === null ? tableName : labels.reference(tableNumber, tableName ?? '');
  const text = table !== null && seating !== 'UNSEATED' ? t('guests.seatedAt', { state: label('seating', seating), table }) : label('seating', seating);
  return (
    <span className={`${BADGE} ${attention ? 'bg-warning-subtle text-warning-fg' : 'bg-surface text-fg-muted'}`}>
      {attention && <span aria-hidden="true">⚠</span>}
      {text}
    </span>
  );
}

/**
 * D-106: "Dana Levi +1", a small caption under a plus-one someone brought (`broughtByName`);
 * nothing for an unattributed plus-one or a regular guest.
 */
export function BroughtBy({ name }: { name: string | null | undefined }) {
  const { t } = useI18n();
  if (name === null || name === undefined) return null;
  return <span className="block text-sm font-normal text-fg-muted">{t('guests.broughtBy', { name })}</span>;
}
