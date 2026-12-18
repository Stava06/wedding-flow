import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiFetch, CSRF_HEADER, parseRetryAfter, setUnauthenticatedHandler } from './fetcher';
import { ApiNetworkError, ApiProblemError } from './problem';

const fetchMock = vi.fn<typeof fetch>();

function json(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });
}

function problem(body: Record<string, unknown>, status: number, headers: Record<string, string> = {}): Response {
  return json(body, status, { 'Content-Type': 'application/problem+json', ...headers });
}

function sentHeaders(call = 0): Headers {
  const init = fetchMock.mock.calls[call]?.[1];
  return new Headers(init?.headers);
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock);
  fetchMock.mockReset();
  vi.spyOn(document, 'cookie', 'get').mockReturnValue('other=1; __Host-XSRF-TOKEN=tok%2Ben-123; x=y');
});

afterEach(() => {
  vi.useRealTimers();
});

describe('apiFetch: request', () => {
  it('sends same-origin credentials and returns the parsed JSON body', async () => {
    fetchMock.mockResolvedValueOnce(json({ id: 'w1' }));

    await expect(apiFetch<{ id: string }>('/api/v1/weddings/w1')).resolves.toEqual({ id: 'w1' });

    expect(fetchMock.mock.calls[0]?.[1]?.credentials).toBe('same-origin');
    expect(sentHeaders().get('Accept')).toBe('application/json, application/problem+json');
  });

  it('echoes the __Host-XSRF-TOKEN cookie in X-XSRF-TOKEN on unsafe methods (D-45)', async () => {
    for (const method of ['POST', 'PUT', 'PATCH', 'DELETE']) {
      fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
      await apiFetch('/api/v1/x', { method });
    }
    for (let call = 0; call < 4; call++) {
      expect(sentHeaders(call).get(CSRF_HEADER)).toBe('tok+en-123');
    }
  });

  it('does not send the CSRF header on safe methods', async () => {
    fetchMock.mockResolvedValueOnce(json({}));
    await apiFetch('/api/v1/x', { method: 'GET' });
    expect(sentHeaders().has(CSRF_HEADER)).toBe(false);
  });

  it('never sends the CSRF token to another origin', async () => {
    fetchMock.mockResolvedValueOnce(json({}));
    await apiFetch('https://evil.example/collect', { method: 'POST' });
    expect(sentHeaders().has(CSRF_HEADER)).toBe(false);
  });

  it('treats a malformed CSRF cookie as absent instead of throwing', async () => {
    vi.spyOn(document, 'cookie', 'get').mockReturnValue('__Host-XSRF-TOKEN=%E0%A4%A');
    fetchMock.mockResolvedValueOnce(json({}));
    await expect(apiFetch('/api/v1/x', { method: 'POST' })).resolves.toEqual({});
    expect(sentHeaders().has(CSRF_HEADER)).toBe(false);
  });

  it('keeps headers set by the generated client', async () => {
    fetchMock.mockResolvedValueOnce(json({}));
    await apiFetch('/api/v1/x', { method: 'PATCH', headers: { 'Content-Type': 'application/merge-patch+json' } });
    expect(sentHeaders().get('Content-Type')).toBe('application/merge-patch+json');
    expect(sentHeaders().get(CSRF_HEADER)).toBe('tok+en-123');
  });

  it('resolves 204 to undefined', async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    await expect(apiFetch('/api/v1/x', { method: 'DELETE' })).resolves.toBeUndefined();
  });
});

describe('apiFetch: RFC 9457 Problem Details', () => {
  it('parses a Problem into a typed ApiProblemError, keeping extensions', async () => {
    fetchMock.mockResolvedValueOnce(
      problem(
        {
          type: 'https://weddingflow.example/problems/stale-version',
          title: 'Changed by someone else',
          status: 409,
          detail: 'Version 3 is not current',
          instance: '/api/v1/weddings/w1',
          code: 'STALE_VERSION',
          traceId: '4bf92f3577b34da6',
          currentVersion: 4,
        },
        409,
      ),
    );

    const error = await apiFetch('/api/v1/weddings/w1', { method: 'PATCH' }).catch((e: unknown) => e);

    expect(error).toBeInstanceOf(ApiProblemError);
    const { problem: details, status, code } = error as ApiProblemError;
    expect(status).toBe(409);
    expect(code).toBe('STALE_VERSION');
    expect(details.traceId).toBe('4bf92f3577b34da6');
    expect(details.extensions).toEqual({ currentVersion: 4 });
  });

  it('parses field errors of validation-failed', async () => {
    fetchMock.mockResolvedValueOnce(
      problem(
        {
          type: 'https://weddingflow.example/problems/validation-failed',
          status: 400,
          code: 'VALIDATION_FAILED',
          errors: [{ pointer: '/guests/2/email', code: 'INVALID_EMAIL', detail: 'not an email' }, { bogus: true }],
        },
        400,
      ),
    );

    const error = (await apiFetch('/api/v1/x', { method: 'POST' }).catch((e: unknown) => e)) as ApiProblemError;

    expect(error.problem.errors).toEqual([{ pointer: '/guests/2/email', code: 'INVALID_EMAIL', detail: 'not an email' }]);
  });

  it('derives the code from the type slug when code is missing', async () => {
    fetchMock.mockResolvedValueOnce(problem({ type: 'https://weddingflow.example/problems/wedding-archived', status: 409 }, 409));
    const error = (await apiFetch('/api/v1/x', { method: 'POST' }).catch((e: unknown) => e)) as ApiProblemError;
    expect(error.code).toBe('WEDDING_ARCHIVED');
  });

  it('synthesises a Problem for a non-JSON error body', async () => {
    fetchMock.mockResolvedValueOnce(new Response('<html>Bad Gateway</html>', { status: 502, headers: { 'Content-Type': 'text/html' } }));
    const error = (await apiFetch('/api/v1/x').catch((e: unknown) => e)) as ApiProblemError;
    expect(error.status).toBe(502);
    expect(error.code).toBe('HTTP_502');
    expect(error.problem.type).toBe('about:blank');
  });

  it('wraps a failed fetch in ApiNetworkError', async () => {
    fetchMock.mockRejectedValueOnce(new TypeError('Failed to fetch'));
    await expect(apiFetch('/api/v1/x')).rejects.toBeInstanceOf(ApiNetworkError);
  });
});

describe('apiFetch: 503 retry (D-36)', () => {
  const unavailable = () =>
    problem({ type: 'https://weddingflow.example/problems/temporarily-unavailable', status: 503, code: 'TEMPORARILY_UNAVAILABLE' }, 503, {
      'Retry-After': '1',
    });

  it('retries once after Retry-After and returns the second response', async () => {
    vi.useFakeTimers();
    fetchMock.mockResolvedValueOnce(unavailable()).mockResolvedValueOnce(json({ ok: true }));

    const result = apiFetch('/api/v1/x', { method: 'POST', body: '{}' });
    await vi.advanceTimersByTimeAsync(999);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);

    await expect(result).resolves.toEqual({ ok: true });
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(fetchMock.mock.calls[1]?.[1]?.body).toBe('{}');
    expect(sentHeaders(1).get(CSRF_HEADER)).toBe('tok+en-123');
  });

  it('retries only once: a second 503 is thrown with its Retry-After', async () => {
    vi.useFakeTimers();
    fetchMock.mockResolvedValueOnce(unavailable()).mockResolvedValueOnce(unavailable());

    const result = apiFetch('/api/v1/x', { method: 'PUT' }).catch((e: unknown) => e);
    await vi.advanceTimersByTimeAsync(1000);
    const error = (await result) as ApiProblemError;

    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(error.code).toBe('TEMPORARILY_UNAVAILABLE');
    expect(error.retryAfterSeconds).toBe(1);
  });

  it('does not wait out a Retry-After above the 10 s cap: throws with retryAfterSeconds', async () => {
    fetchMock.mockResolvedValueOnce(
      problem({ status: 503, code: 'TEMPORARILY_UNAVAILABLE' }, 503, { 'Retry-After': '3600' }),
    );
    const error = (await apiFetch('/api/v1/x', { method: 'POST' }).catch((e: unknown) => e)) as ApiProblemError;
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(error.status).toBe(503);
    expect(error.retryAfterSeconds).toBe(3600);
  });

  it('retries at the cap (Retry-After: 10)', async () => {
    vi.useFakeTimers();
    fetchMock
      .mockResolvedValueOnce(problem({ status: 503 }, 503, { 'Retry-After': '10' }))
      .mockResolvedValueOnce(json({ ok: true }));
    const result = apiFetch('/api/v1/x', { method: 'POST' });
    await vi.advanceTimersByTimeAsync(10_000);
    await expect(result).resolves.toEqual({ ok: true });
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('does not retry a 503 without Retry-After', async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 503 }));
    await expect(apiFetch('/api/v1/x', { method: 'POST' })).rejects.toBeInstanceOf(ApiProblemError);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('stops waiting when the request is aborted', async () => {
    vi.useFakeTimers();
    fetchMock.mockResolvedValueOnce(unavailable());
    const controller = new AbortController();

    const result = apiFetch('/api/v1/x', { signal: controller.signal }).catch((e: unknown) => e);
    await vi.advanceTimersByTimeAsync(10);
    controller.abort();

    expect(await result).toHaveProperty('name', 'AbortError');
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('parses Retry-After as seconds or an HTTP date', () => {
    const now = Date.parse('2027-06-01T10:00:00Z');
    expect(parseRetryAfter('1', now)).toBe(1);
    expect(parseRetryAfter('Tue, 01 Jun 2027 10:00:03 GMT', now)).toBe(3);
    expect(parseRetryAfter('soon', now)).toBeUndefined();
    expect(parseRetryAfter(null, now)).toBeUndefined();
  });
});

describe('apiFetch: 401', () => {
  it('calls the unauthenticated handler with the method, then rejects', async () => {
    const handler = vi.fn();
    const unregister = setUnauthenticatedHandler(handler);
    fetchMock.mockResolvedValueOnce(
      problem({ type: 'https://weddingflow.example/problems/unauthenticated', status: 401, code: 'UNAUTHENTICATED' }, 401),
    );

    const error = (await apiFetch('/api/v1/users/me').catch((e: unknown) => e)) as ApiProblemError;
    unregister();

    expect(error.status).toBe(401);
    expect(handler).toHaveBeenCalledWith({ method: 'GET', url: '/api/v1/users/me' });
  });
});

describe('apiFetch: 403 CSRF (UX.md §7)', () => {
  const csrfProblem = () =>
    problem({ type: 'https://weddingflow.example/problems/forbidden', status: 403, code: 'CSRF' }, 403);

  it('refetches getMe once and repeats the write with the fresh cookie', async () => {
    const cookie = vi.spyOn(document, 'cookie', 'get');
    cookie.mockReturnValue('__Host-XSRF-TOKEN=old');
    fetchMock
      .mockResolvedValueOnce(csrfProblem())
      .mockImplementationOnce(() => {
        cookie.mockReturnValue('__Host-XSRF-TOKEN=fresh');
        return Promise.resolve(json({ user: {} }));
      })
      .mockResolvedValueOnce(json({ id: 'w1' }, 201));

    await expect(apiFetch('/api/v1/weddings', { method: 'POST', body: '{}' })).resolves.toEqual({ id: 'w1' });

    expect(fetchMock.mock.calls.map(([url, init]) => `${init?.method ?? ''} ${url as string}`)).toEqual([
      'POST /api/v1/weddings',
      'GET /api/v1/users/me',
      'POST /api/v1/weddings',
    ]);
    expect(sentHeaders(0).get(CSRF_HEADER)).toBe('old');
    expect(sentHeaders(2).get(CSRF_HEADER)).toBe('fresh');
  });

  it('throws a second CSRF failure instead of looping', async () => {
    fetchMock.mockResolvedValueOnce(csrfProblem()).mockResolvedValueOnce(json({})).mockResolvedValueOnce(csrfProblem());

    const error = (await apiFetch('/api/v1/x', { method: 'DELETE' }).catch((e: unknown) => e)) as ApiProblemError;

    expect(error.code).toBe('CSRF');
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  it('does not retry a 403 ROLE', async () => {
    fetchMock.mockResolvedValueOnce(
      problem({ type: 'https://weddingflow.example/problems/forbidden', status: 403, code: 'ROLE' }, 403),
    );
    const error = (await apiFetch('/api/v1/x', { method: 'POST' }).catch((e: unknown) => e)) as ApiProblemError;
    expect(error.code).toBe('ROLE');
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});
