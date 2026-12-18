// The one HTTP entry point of the SPA, and the Orval mutator (orval.config.ts, D-51).
// API.md §A7 (D-36 retry), §A10 (CSRF, D-45), §A14 (401); PROBLEM_TYPES.md (RFC 9457).
import { ApiNetworkError, ApiProblemError, toProblemDetails } from './problem';

/**
 * Orval reads `ErrorType` from the mutator file and uses it as the generated hooks' error type, so
 * `useQuery(...).error` is what apiFetch really throws, not the spec's Problem schema.
 */
// eslint-disable-next-line @typescript-eslint/no-unused-vars -- the parameter is the spec's error schema, which Orval passes in
export type ErrorType<_SpecError> = ApiProblemError | ApiNetworkError;

/** D-45: Spring Security's `csrf.spa()` cookie repository, renamed with the `__Host-` prefix. */
export const CSRF_COOKIE = '__Host-XSRF-TOKEN';
export const CSRF_HEADER = 'X-XSRF-TOKEN';

/** `getMe`: its response sets the `__Host-XSRF-TOKEN` cookie (API.md §A10). */
const ME_PATH = '/api/v1/users/me';

/** RFC 9110 §9.2.1 safe methods; everything else carries the CSRF header. */
const SAFE_METHODS = new Set(['GET', 'HEAD', 'OPTIONS', 'TRACE']);

/**
 * The server sends `Retry-After: 1` (D-36). A longer delay isn't waited out inside a request (a
 * click would hang): the error is thrown with `retryAfterSeconds` and the caller decides.
 */
const MAX_RETRY_AFTER_SECONDS = 10;

export interface UnauthenticatedEvent {
  method: string;
  url: string;
}

type UnauthenticatedHandler = (event: UnauthenticatedEvent) => void;

let unauthenticatedHandler: UnauthenticatedHandler | undefined;

/**
 * Registers the app's reaction to 401 `unauthenticated` (UX.md §8.3). Returns an unregister
 * function. The fetch wrapper still throws the ApiProblemError, so the caller's state is consistent.
 */
export function setUnauthenticatedHandler(handler: UnauthenticatedHandler): () => void {
  unauthenticatedHandler = handler;
  return () => {
    if (unauthenticatedHandler === handler) unauthenticatedHandler = undefined;
  };
}

export function readCookie(name: string): string | undefined {
  for (const part of document.cookie.split(';')) {
    const separator = part.indexOf('=');
    if (separator < 0) continue;
    if (part.slice(0, separator).trim() === name) {
      try {
        return decodeURIComponent(part.slice(separator + 1).trim());
      } catch {
        return undefined; // malformed %-encoding: treat the token as absent (the server answers 403 CSRF)
      }
    }
  }
  return undefined;
}

/** `Retry-After` (RFC 9110 §10.2.3): delay-seconds or an HTTP-date. Returns seconds, or undefined if unusable. */
export function parseRetryAfter(value: string | null, now: number = Date.now()): number | undefined {
  if (value === null) return undefined;
  const trimmed = value.trim();
  if (/^\d+$/.test(trimmed)) return Number(trimmed);
  const date = Date.parse(trimmed);
  if (Number.isNaN(date)) return undefined;
  return Math.max(0, Math.ceil((date - now) / 1000));
}

function wait(milliseconds: number, signal: AbortSignal | null | undefined): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(signal.reason as Error);
      return;
    }
    const onAbort = () => {
      clearTimeout(timer);
      reject(signal?.reason as Error);
    };
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort);
      resolve();
    }, milliseconds);
    signal?.addEventListener('abort', onAbort, { once: true });
  });
}

function isJson(contentType: string | null): boolean {
  if (contentType === null) return false;
  const mediaType = contentType.split(';')[0]?.trim().toLowerCase() ?? '';
  return mediaType === 'application/json' || mediaType.endsWith('+json');
}

async function readBody(response: Response): Promise<unknown> {
  if (response.status === 204 || response.status === 205) return undefined;
  const text = await response.text();
  if (text === '') return undefined;
  if (isJson(response.headers.get('Content-Type'))) {
    try {
      return JSON.parse(text) as unknown;
    } catch {
      return undefined;
    }
  }
  return text;
}

/** The CSRF token is only ever sent to our own origin, whatever URL a caller passes. */
function isSameOrigin(url: string): boolean {
  try {
    return new URL(url, window.location.href).origin === window.location.origin;
  } catch {
    return false;
  }
}

function buildHeaders(method: string, url: string, initHeaders: HeadersInit | undefined): Headers {
  const headers = new Headers(initHeaders);
  if (!headers.has('Accept')) headers.set('Accept', 'application/json, application/problem+json');
  if (!SAFE_METHODS.has(method) && isSameOrigin(url)) {
    // Read at send time: Spring rotates the token after login and logout (API.md §A10).
    const token = readCookie(CSRF_COOKIE);
    if (token !== undefined) headers.set(CSRF_HEADER, token);
  }
  return headers;
}

/**
 * Fetch for `/api/**`. Resolves with the parsed body of a 2xx response (undefined for 204), and
 * rejects with ApiProblemError (any non-2xx, body parsed as RFC 9457) or ApiNetworkError.
 *
 * - `credentials: 'same-origin'`: the BFF session cookie is sent; nothing goes cross-origin.
 * - Unsafe methods to our own origin echo the `__Host-XSRF-TOKEN` cookie in `X-XSRF-TOKEN` (D-45).
 * - 503 with `Retry-After` ≤ 10 s is retried once after the delay (D-36): the server rolled the
 *   transaction back on a lock timeout, so repeating the request is safe for every method.
 *   Longer retry policies (the Idempotency-Key endpoints, TanStack Query's read retries) sit above.
 * - 403 `CSRF` on an unsafe method: one `getMe` (which sets a fresh cookie), then one retry with
 *   the new token (UX.md §7). A second failure rejects.
 * - 401 calls the registered unauthenticated handler before rejecting.
 */
export async function apiFetch<T>(url: string, init: RequestInit = {}): Promise<T> {
  const method = (init.method ?? 'GET').toUpperCase();
  let request: RequestInit = {
    ...init,
    method,
    credentials: 'same-origin',
    headers: buildHeaders(method, url, init.headers),
  };

  let retried = false;
  let csrfRetried = false;
  for (;;) {
    let response: Response;
    try {
      response = await fetch(url, request);
    } catch (error) {
      if (init.signal?.aborted) throw error;
      throw new ApiNetworkError({ cause: error });
    }

    if (response.ok) {
      return (await readBody(response)) as T;
    }

    const retryAfter = parseRetryAfter(response.headers.get('Retry-After'));
    if (response.status === 503 && retryAfter !== undefined && retryAfter <= MAX_RETRY_AFTER_SECONDS && !retried) {
      retried = true;
      await response.body?.cancel();
      await wait(retryAfter * 1000, init.signal);
      continue;
    }

    const error = new ApiProblemError(toProblemDetails(await readBody(response), response.status), retryAfter);
    if (response.status === 403 && error.code === 'CSRF' && !SAFE_METHODS.has(method) && !csrfRetried) {
      // UX.md §7: a missing or rotated token is silent. One getMe sets a fresh cookie (API.md §A10),
      // then the request is repeated once with it. A second CSRF failure is thrown to the caller.
      csrfRetried = true;
      try {
        await apiFetch<unknown>(ME_PATH, { signal: init.signal ?? null });
      } catch {
        throw error;
      }
      request = { ...request, headers: buildHeaders(method, url, init.headers) };
      continue;
    }
    if (response.status === 401) unauthenticatedHandler?.({ method, url });
    throw error;
  }
}
