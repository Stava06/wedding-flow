import { beforeEach, describe, expect, it } from 'vitest';
import { api, json, problem, WEDDING_ID } from '../test/api';
import { ApiNetworkError, ApiProblemError } from './http/problem';
import { checkImportFile, commitKeyFor, commitWithRetries, forgetImport, IMPORT_MAX_BYTES, isTerminalCommitProblem, loadExcluded, saveExcluded } from './imports';

const IMPORT_ID = '0190a1b2-0000-7000-8000-0000000000f1';
const COMMIT = `POST /api/v1/weddings/${WEDDING_ID}/imports/${IMPORT_ID}/commit`;
const RESULT = { householdsCreated: 1, guestsCreated: 2, tagsCreated: 0, rowsImported: 2, rowsExcluded: 1 };

function keysSent(): (string | null)[] {
  return api.fetch.mock.calls.map(([, init]) => new Headers(init?.headers).get('Idempotency-Key'));
}

beforeEach(() => {
  sessionStorage.clear();
  api.setCsrfCookie();
});

describe('client check before upload (UX.md §6.7)', () => {
  it('wants a non-empty .csv of at most 1 MB', () => {
    expect(checkImportFile({ name: 'guests.CSV', size: 10 })).toBeUndefined();
    expect(checkImportFile({ name: 'guests.xlsx', size: 10 })).toBe('NOT_CSV');
    expect(checkImportFile({ name: 'guests.csv', size: 0 })).toBe('EMPTY');
    expect(checkImportFile({ name: 'guests.csv', size: IMPORT_MAX_BYTES + 1 })).toBe('TOO_LARGE');
  });
});

describe('excluded rows and the Idempotency-Key in sessionStorage (§10.2, §12)', () => {
  it('keeps the excluded row numbers per import', () => {
    saveExcluded(IMPORT_ID, [9, 3]);
    expect(loadExcluded(IMPORT_ID)).toEqual([3, 9]);
    forgetImport(IMPORT_ID);
    expect(loadExcluded(IMPORT_ID)).toEqual([]);
  });

  it('reuses the key for the same body and makes a new one for another body', () => {
    let n = 0;
    const newKey = () => `key-${String(++n)}`;
    expect(commitKeyFor(IMPORT_ID, 1, [3], newKey)).toBe('key-1');
    expect(commitKeyFor(IMPORT_ID, 1, [3], newKey)).toBe('key-1'); // a reload or "Try again"
    expect(commitKeyFor(IMPORT_ID, 1, [3, 4], newKey)).toBe('key-2'); // other excluded rows
    forgetImport(IMPORT_ID);
    expect(commitKeyFor(IMPORT_ID, 1, [3, 4], newKey)).toBe('key-3');
  });
});

describe('commitWithRetries (API.md §A7, UX.md §8.2)', () => {
  it('retries a network error and a 503 with the same key, up to three attempts', async () => {
    let calls = 0;
    api.routes.set(COMMIT, () => {
      calls += 1;
      if (calls === 1) throw new TypeError('Failed to fetch');
      if (calls === 2) return problem(503, 'TEMPORARILY_UNAVAILABLE');
      return json(RESULT);
    });
    const attempts: number[] = [];
    const result = await commitWithRetries(WEDDING_ID, IMPORT_ID, { version: 1, excludedRows: [] }, { onAttempt: (a) => attempts.push(a), newKey: () => 'k-1' });
    expect(result).toEqual(RESULT);
    expect(attempts).toEqual([2, 3]);
    expect(keysSent()).toEqual(['k-1', 'k-1', 'k-1']);
  });

  it('stops at once on other errors and keeps the key for "Try again"', async () => {
    api.routes.set(COMMIT, () => problem(409, 'IMPORT_NOT_COMMITTABLE'));
    await expect(commitWithRetries(WEDDING_ID, IMPORT_ID, { version: 1, excludedRows: [] }, { newKey: () => 'k-2' })).rejects.toMatchObject({ code: 'IMPORT_NOT_COMMITTABLE' });
    expect(keysSent()).toEqual(['k-2']);
    expect(commitKeyFor(IMPORT_ID, 1, [], () => 'other')).toBe('k-2');
  });
});

describe('isTerminalCommitProblem (which failures drop the key)', () => {
  const problemOf = (status: number, code: string) => new ApiProblemError({ type: 'about:blank', title: code, status, code, extensions: {} });

  it('is true for a non-retryable 4xx other than 401', () => {
    for (const [status, code] of [[400, 'VALIDATION_FAILED'], [403, 'FORBIDDEN'], [409, 'WEDDING_ARCHIVED'], [422, 'IDEMPOTENCY_KEY_REUSED'], [429, 'RATE_LIMITED']] as const) {
      expect(isTerminalCommitProblem(problemOf(status, code))).toBe(true);
    }
  });

  it('is false for 401, a 5xx and a network error, so the key stays for the same body', () => {
    expect(isTerminalCommitProblem(problemOf(401, 'UNAUTHENTICATED'))).toBe(false);
    expect(isTerminalCommitProblem(problemOf(500, 'INTERNAL_ERROR'))).toBe(false);
    expect(isTerminalCommitProblem(problemOf(503, 'TEMPORARILY_UNAVAILABLE'))).toBe(false);
    expect(isTerminalCommitProblem(new ApiNetworkError({ cause: new TypeError('Failed to fetch') }))).toBe(false);
  });
});
