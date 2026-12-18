import { describe, expect, it } from 'vitest';
import { ApiNetworkError, ApiProblemError, toProblemDetails } from './http/problem';
import { actionErrorMessage, fieldErrorMessage, mapFieldErrors } from './problemMessages';

const problem = (status: number, body: Record<string, unknown>, retryAfter?: number) =>
  new ApiProblemError(toProblemDetails({ type: 'https://x/problems/p', status, ...body }, status), retryAfter);

describe('field errors (PROBLEM_TYPES §5, UX.md §7)', () => {
  it('maps pointers to the form fields and keeps the rest for the summary', () => {
    const error = problem(400, {
      code: 'VALIDATION_FAILED',
      errors: [
        { pointer: '/displayName', code: 'TOO_LONG' },
        { pointer: '/rsvpDeadline', code: 'DEADLINE_AFTER_EVENT' },
        { pointer: '', code: 'LIMIT_REACHED' },
        { pointer: '#/query/sort', code: 'UNKNOWN_VALUE' },
      ],
    });
    const mapped = mapFieldErrors(error, ['displayName', 'rsvpDeadline', 'eventDate'] as const);
    expect(mapped.fields).toEqual({ displayName: 'TOO_LONG', rsvpDeadline: 'DEADLINE_AFTER_EVENT' });
    expect(mapped.other.map((item) => item.code)).toEqual(['LIMIT_REACHED', 'UNKNOWN_VALUE']);
    expect(mapped.bug).toBe(false);
  });

  it('never shows programming errors on a field', () => {
    const mapped = mapFieldErrors(problem(400, { code: 'VALIDATION_FAILED', errors: [{ pointer: '/version', code: 'VERSION_REQUIRED' }] }), [
      'version',
    ] as const);
    expect(mapped.fields).toEqual({});
    expect(mapped.bug).toBe(true);
  });

  it('ignores errors that are not 400s', () => {
    expect(mapFieldErrors(problem(409, { code: 'NAME_TAKEN' }), ['name'] as const).fields).toEqual({});
  });

  it('chooses a catalog text per code, with the form limits, and a fallback', () => {
    expect(fieldErrorMessage('REQUIRED')).toEqual({ key: 'fieldError.REQUIRED' });
    expect(fieldErrorMessage('TOO_LONG', { maxLength: 200 })).toEqual({ key: 'fieldError.TOO_LONG_MAX', values: { max: 200 } });
    expect(fieldErrorMessage('OUT_OF_RANGE', { min: 0, max: 5000 })).toEqual({
      key: 'fieldError.OUT_OF_RANGE_BETWEEN',
      values: { min: 0, max: 5000 },
    });
    expect(fieldErrorMessage('SOMETHING_NEW')).toEqual({ key: 'fieldError.UNKNOWN' });
  });
});

describe('action errors (UX.md §7)', () => {
  it('switches on the code, then falls back by status', () => {
    expect(actionErrorMessage(new ApiNetworkError())).toEqual({ key: 'error.network' });
    expect(actionErrorMessage(problem(403, { code: 'ROLE' }))).toEqual({ key: 'error.role' });
    expect(actionErrorMessage(problem(404, { code: 'NOT_FOUND' }))).toEqual({ key: 'error.itemGone' });
    expect(actionErrorMessage(problem(409, { code: 'WEDDING_ARCHIVED' }))).toEqual({ key: 'error.weddingReadOnly' });
    expect(actionErrorMessage(problem(429, { code: 'RATE_LIMITED' }, 30))).toEqual({ key: 'error.rateLimitedFor', values: { seconds: 30 } });
    expect(actionErrorMessage(problem(503, { code: 'TEMPORARILY_UNAVAILABLE' }))).toEqual({ key: 'error.busy' });
    expect(actionErrorMessage(problem(409, { code: 'SOMETHING_NEW' }))).toEqual({ key: 'error.conflict' });
    expect(actionErrorMessage(problem(400, { code: 'VALIDATION_FAILED' }))).toEqual({ key: 'error.invalid' });
    expect(actionErrorMessage(problem(500, { code: 'INTERNAL_ERROR' }))).toEqual({ key: 'error.server' });
    expect(actionErrorMessage(problem(502, {}))).toEqual({ key: 'error.server' });
  });
});
