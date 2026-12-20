// Guest-module helpers shared by the guest list, the household editor and the import (UX.md §6.5–6.7).
import { useCallback } from 'react';
import { exportGuests } from './generated/endpoints/dashboard/dashboard';
import { useI18n } from '../i18n/I18nProvider';
import { todayIn } from '../i18n/format';

/** Polling interval of the guest list (UX.md §4, A-11). */
export const GUEST_POLL_MS = 15_000;
export const GUEST_PAGE_SIZE = 50;
/** API.md §B4: bulk endpoints take ≤ 1,000 ids; move ≤ 100 (the page size keeps both far below). */
export const MOVE_MAX = 100;

/** A UTF-8 byte-order mark (D-72): `Response.text()` drops the server's, so the Blob gets it back. */
const BOM = '\uFEFF';

/** Saves text as a file through a temporary `<a download>` (same origin; a Blob URL, revoked at once). */
export function saveTextFile(text: string, fileName: string, type = 'text/csv;charset=utf-8'): void {
  const url = URL.createObjectURL(new Blob([text.startsWith(BOM) ? text : `${BOM}${text}`], { type }));
  const link = document.createElement('a');
  link.href = url;
  link.download = fileName;
  link.rel = 'noopener';
  link.style.display = 'none';
  document.body.append(link);
  link.click();
  link.remove();
  // Revoked after the click has started the download.
  setTimeout(() => {
    URL.revokeObjectURL(url);
  }, 0);
}

/**
 * The guest CSV export (UX.md §6.5, GST-7, D-42): `fetch` through apiFetch so 401/429/503 get the
 * normal Problem handling, then a download. The file name follows the server's
 * `guests-<yyyy-mm-dd>.csv` (apiFetch doesn't expose `Content-Disposition`).
 */
export async function downloadGuestExport(weddingId: string, timeZone: string): Promise<void> {
  const csv = await exportGuests(weddingId, { headers: { Accept: 'text/csv, application/problem+json' } });
  saveTextFile(typeof csv === 'string' ? csv : '', `guests-${todayIn(timeZone)}.csv`);
}

/** A person's name for display; "Erased guest" for anonymized records (UX.md §6.6). */
export function usePersonName() {
  const { t } = useI18n();
  return useCallback(
    (person: { firstName: string; lastName: string | null; anonymized?: boolean }, order: 'display' | 'sort' = 'display') => {
      if (person.anonymized === true) return t('guest.erased');
      const last = person.lastName?.trim() ?? '';
      if (last === '') return person.firstName;
      return order === 'sort' ? t('person.sortName', { first: person.firstName, last }) : t('person.name', { first: person.firstName, last });
    },
    [t],
  );
}
