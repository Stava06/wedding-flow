// CSV import helpers (UX.md §6.7, §10.2; API.md §B5; D-33): the client checks before an upload,
// the excluded row numbers and the commit's Idempotency-Key kept per import in sessionStorage (ids
// and numbers only, never row content, UX.md §12), and the commit with its retries.
import { commitImport } from './generated/endpoints/guest/guest';
import type { ImportResult } from './generated/model';
import { ApiNetworkError, ApiProblemError } from './http/problem';

/** API.md §B5: at most 1 MB (Spring's 1 MB = 1,048,576 bytes) and 2,000 rows. */
export const IMPORT_MAX_BYTES = 1024 * 1024;
export const IMPORT_MAX_ROWS = 2000;
export const COMMIT_ATTEMPTS = 3;

/** The template columns, in order (API.md §B5 "CSV format"). The import template = the export's columns. */
export const IMPORT_COLUMNS = [
  'household',
  'first_name',
  'last_name',
  'age_group',
  'needs_seat',
  'email',
  'phone',
  'tags',
  'household_email',
  'household_phone',
  'plus_one_allowance',
  'notes',
  'side',
  'relation',
  'closeness',
] as const;

/** The downloadable template: the header, one synthetic family row and one solo guest (no household, D-112). */
export const IMPORT_TEMPLATE = `${IMPORT_COLUMNS.join(',')}\r\nThe Example family,Sam,Example,ADULT,true,sam@example.com,+15555550100,Family;Friends,family@example.com,+15555550101,1,,BRIDE,FAMILY,IMMEDIATE\r\n,Alex,Sample,ADULT,true,alex@example.com,,Work,,,0,,BOTH,FRIENDS,\r\n`;

export type FileProblem = 'NOT_CSV' | 'TOO_LARGE' | 'EMPTY';

/** The SPA's check before uploading (§6.7); the server still enforces every limit. */
export function checkImportFile(file: Pick<File, 'name' | 'size'>): FileProblem | undefined {
  if (!file.name.toLowerCase().endsWith('.csv')) return 'NOT_CSV';
  if (file.size === 0) return 'EMPTY';
  if (file.size > IMPORT_MAX_BYTES) return 'TOO_LARGE';
  return undefined;
}

const excludedKey = (importId: string) => `wf.import.${importId}.excluded`;
const commitKey = (importId: string) => `wf.import.${importId}.commit`;

function read(key: string): unknown {
  try {
    const raw = sessionStorage.getItem(key);
    return raw === null ? undefined : (JSON.parse(raw) as unknown);
  } catch {
    return undefined;
  }
}

function write(key: string, value: unknown): void {
  try {
    if (value === undefined) sessionStorage.removeItem(key);
    else sessionStorage.setItem(key, JSON.stringify(value));
  } catch {
    // Storage full or disabled: the choices last only while the page is open.
  }
}

export function loadExcluded(importId: string): number[] {
  const value = read(excludedKey(importId));
  return Array.isArray(value) ? value.filter((n): n is number => Number.isInteger(n)) : [];
}

export function saveExcluded(importId: string, rows: readonly number[]): void {
  write(excludedKey(importId), rows.length === 0 ? undefined : [...rows].sort((a, b) => a - b));
}

interface StoredCommit {
  key: string;
  /** The body the key was used with: a changed body needs a new key (same key + other body → 422). */
  version: number;
  excludedRows: number[];
}

function sameRows(a: readonly number[], b: readonly number[]): boolean {
  return a.length === b.length && a.every((value, index) => value === b[index]);
}

/**
 * The Idempotency-Key for this commit (§10.2): kept in sessionStorage with the import id until a
 * terminal outcome, so a reload during the request can't produce a second import under a new key.
 * The same body reuses the stored key; a different body gets a new one.
 */
export function commitKeyFor(importId: string, version: number, excludedRows: readonly number[], newKey: () => string = () => crypto.randomUUID()): string {
  const rows = [...excludedRows].sort((a, b) => a - b);
  const stored = read(commitKey(importId)) as StoredCommit | undefined;
  if (stored !== undefined && typeof stored.key === 'string' && stored.version === version && Array.isArray(stored.excludedRows) && sameRows(stored.excludedRows, rows)) {
    return stored.key;
  }
  const key = newKey();
  write(commitKey(importId), { key, version, excludedRows: rows } satisfies StoredCommit);
  return key;
}

/** A terminal outcome (result, expired, cancelled, any non-retryable 4xx): forget the key and the choices. */
export function forgetImport(importId: string, { keepExcluded = false }: { keepExcluded?: boolean } = {}): void {
  write(commitKey(importId), undefined);
  if (!keepExcluded) write(excludedKey(importId), undefined);
}

/** Network errors and 503 are retried with the same key (API.md §A7, UX.md §8.2). */
export function isRetryableCommitError(error: unknown): boolean {
  return error instanceof ApiNetworkError || (error instanceof ApiProblemError && error.code === 'TEMPORARILY_UNAVAILABLE');
}

/**
 * A terminal 4xx Problem on commit (400, 403, 404, 409, 422, 429; not 401, which is a sign-in round
 * trip): the server stores only successes under a key (API.md §A6), so nothing was stored and the
 * key is dropped; the next click gets a new one. 5xx and network errors keep it (the outcome may be
 * unknown, so "Try again" must replay the same key).
 */
export function isTerminalCommitProblem(error: unknown): error is ApiProblemError {
  return error instanceof ApiProblemError && error.status >= 400 && error.status < 500 && error.status !== 401;
}

/**
 * `commitImport` with up to three attempts under one key. `onAttempt` reports attempts 2 and 3
 * ("Still working… (attempt 2 of 3)"). The last error is thrown; the key stays stored for "Try again".
 */
export async function commitWithRetries(
  weddingId: string,
  importId: string,
  body: { version: number; excludedRows: number[] },
  { onAttempt, newKey }: { onAttempt?: (attempt: number) => void; newKey?: () => string } = {},
): Promise<ImportResult> {
  const key = commitKeyFor(importId, body.version, body.excludedRows, newKey);
  let lastError: unknown;
  for (let attempt = 1; attempt <= COMMIT_ATTEMPTS; attempt++) {
    if (attempt > 1) onAttempt?.(attempt);
    try {
      return await commitImport(weddingId, importId, body, { headers: { 'Idempotency-Key': key } });
    } catch (error) {
      lastError = error;
      if (!isRetryableCommitError(error)) break;
    }
  }
  throw lastError;
}
