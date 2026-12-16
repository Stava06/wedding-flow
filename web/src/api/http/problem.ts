// RFC 9457 Problem Details as WeddingFlow uses them (docs/api/PROBLEM_TYPES.md §1).
// The SPA switches on `code` (or `type`), never on `title`/`detail` (RFC 9457 §3.1.1, §3.1.4).

export interface FieldError {
  /** RFC 6901 JSON Pointer into the request body, or `#/query/<name>`, `#/header/<name>`, `#/path/<name>`. */
  pointer: string;
  code: string;
  detail?: string;
}

export interface ProblemDetails {
  type: string;
  title?: string;
  status: number;
  detail?: string;
  instance?: string;
  /** UPPER_SNAKE machine code; equal to the slug unless the type has sub-codes (`forbidden`: `ROLE`, `CSRF`). */
  code: string;
  traceId?: string;
  errors?: FieldError[];
  /** Type-specific extension members (`currentVersion`, `weddingStatus`, …). Unknown ones are kept, not interpreted. */
  extensions: Record<string, unknown>;
}

const STANDARD_MEMBERS = new Set(['type', 'title', 'status', 'detail', 'instance', 'code', 'traceId', 'errors']);

/** Thrown for every non-2xx response. `problem` is always populated, synthesised when the body isn't a Problem. */
export class ApiProblemError extends Error {
  readonly status: number;
  readonly problem: ProblemDetails;
  /** `Retry-After` in seconds, when the response carried a usable one (429, 503). */
  readonly retryAfterSeconds: number | undefined;

  constructor(problem: ProblemDetails, retryAfterSeconds?: number) {
    super(`HTTP ${problem.status} ${problem.code}`);
    this.name = 'ApiProblemError';
    this.status = problem.status;
    this.problem = problem;
    this.retryAfterSeconds = retryAfterSeconds;
  }

  get code(): string {
    return this.problem.code;
  }
}

/** The request never got an HTTP response (offline, DNS, CORS, aborted). UX.md §7 "Network error". */
export class ApiNetworkError extends Error {
  constructor(options?: { cause?: unknown }) {
    super('Network error', options);
    this.name = 'ApiNetworkError';
  }
}

export function isApiProblemError(error: unknown): error is ApiProblemError {
  return error instanceof ApiProblemError;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function optionalString(value: unknown): string | undefined {
  return typeof value === 'string' ? value : undefined;
}

/** Slug from a type URI (`https://<domain>/problems/stale-version` → `STALE_VERSION`). */
function codeFromType(type: string): string | undefined {
  const slug = type.split('/').pop();
  if (!slug || slug === 'about:blank') return undefined;
  return slug.replaceAll('-', '_').toUpperCase();
}

function parseFieldErrors(value: unknown): FieldError[] | undefined {
  if (!Array.isArray(value)) return undefined;
  const errors: FieldError[] = [];
  for (const item of value) {
    if (isRecord(item) && typeof item.pointer === 'string' && typeof item.code === 'string') {
      const detail = optionalString(item.detail);
      errors.push(detail === undefined ? { pointer: item.pointer, code: item.code } : { pointer: item.pointer, code: item.code, detail });
    }
  }
  return errors;
}

/**
 * Builds a ProblemDetails from a parsed body and the HTTP status. Tolerant by design: a body that
 * isn't a Problem (a proxy's HTML 502, an empty 503) still yields a typed error, with
 * `code = HTTP_<status>` so the UI falls back to the per-status message (UX.md §7 rule 4).
 */
export function toProblemDetails(body: unknown, status: number): ProblemDetails {
  if (!isRecord(body)) {
    return { type: 'about:blank', status, code: `HTTP_${status}`, extensions: {} };
  }
  const type = optionalString(body.type) ?? 'about:blank';
  const code = optionalString(body.code) ?? codeFromType(type) ?? `HTTP_${status}`;
  const extensions: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(body)) {
    if (!STANDARD_MEMBERS.has(key)) extensions[key] = value;
  }
  const problem: ProblemDetails = { type, status, code, extensions };
  const title = optionalString(body.title);
  const detail = optionalString(body.detail);
  const instance = optionalString(body.instance);
  const traceId = optionalString(body.traceId);
  const errors = parseFieldErrors(body.errors);
  if (title !== undefined) problem.title = title;
  if (detail !== undefined) problem.detail = detail;
  if (instance !== undefined) problem.instance = instance;
  if (traceId !== undefined) problem.traceId = traceId;
  if (errors !== undefined) problem.errors = errors;
  return problem;
}
