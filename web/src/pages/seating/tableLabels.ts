import { useMemo } from 'react';
import type { SeatingTable } from '../../api/generated/model';
import { useI18n } from '../../i18n/I18nProvider';

type NamedTable = Pick<SeatingTable, 'number' | 'name' | 'nameSource' | 'nameGroups'>;

export interface TableLabels {
  /** "Table 12" in the user's language. */
  number: (number: number) => string;
  /**
   * The table's name as shown (D-97): a custom name as typed; an automatic one re-joined in the
   * user's language from `nameGroups` ("Cohen & Levi", Hebrew "כהן ולוי"); a table named by its
   * number only is "Table 12".
   */
  name: (table: NamedTable) => string;
  /** "Table 12 · Cohen & Levi", or "Table 12" alone when the table has no name (D-98). */
  label: (table: NamedTable) => string;
  /**
   * The same label from a guest-list seat reference, which carries the number and the name; the
   * server leaves the name out (null) for a table named by its number only, shown as the localized
   * "Table 12" (#78 review: no matching of the server's English text).
   */
  reference: (number: number, name: string | null) => string;
}

/**
 * Table labels (D-98: "numbers needs to be visible to owners. they need to know which table seats
 * on the map"): the number is the table's identity, so every reference outside the map reads
 * "Table <number> · <name>" (UX.md §6.10).
 */
export function useTableLabels(): TableLabels {
  const { t } = useI18n();
  return useMemo(() => {
    const number = (value: number) => t('seating.table.numberOnly', { number: String(value) });
    const name = (table: NamedTable) => {
      if (table.nameSource === 'NUMBER') return number(table.number);
      if (table.nameSource === 'GROUPS' && table.nameGroups.length > 0) {
        const [first = '', second = ''] = table.nameGroups;
        if (table.nameGroups.length === 1) return first;
        if (table.nameGroups.length === 2) return t('seating.name.two', { first, second });
        return t('seating.name.more', { first, second, count: table.nameGroups.length - 2 });
      }
      return table.name;
    };
    const withName = (value: number, tableName: string) => t('seating.table.label', { number: String(value), name: tableName });
    return {
      number,
      name,
      label: (table) => (table.nameSource === 'NUMBER' ? number(table.number) : withName(table.number, name(table))),
      reference: (value, tableName) => (tableName === null || tableName === '' ? number(value) : withName(value, tableName)),
    };
  }, [t]);
}
