import { describe, expect, it } from 'vitest';
import { ApiNetworkError, ApiProblemError } from './http/problem';
import { shouldRetryRead } from './queryClient';

const http = (status: number) => new ApiProblemError({ type: 'about:blank', status, code: `HTTP_${status}`, extensions: {} });

describe('read retries (TanStack Query)', () => {
  it('retries network errors and transient 5xx up to 3 attempts', () => {
    expect(shouldRetryRead(0, new ApiNetworkError())).toBe(true);
    expect(shouldRetryRead(2, http(502))).toBe(true);
    expect(shouldRetryRead(0, http(408))).toBe(true);
    expect(shouldRetryRead(3, http(500))).toBe(false);
  });

  it('never retries 4xx or 503, so retries do not stack on the D-36 retry', () => {
    for (const status of [400, 401, 403, 404, 409, 422, 429, 501, 503]) {
      expect(shouldRetryRead(0, http(status)), String(status)).toBe(false);
    }
  });
});
