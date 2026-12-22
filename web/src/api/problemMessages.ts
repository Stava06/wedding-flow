// Problem Details → UI text (UX.md §7). The SPA switches on `code` and `errors[].code`, never on
// `title`/`detail` (PROBLEM_TYPES §1); every text comes from the catalog (ACCESSIBILITY_AND_I18N §4.1).
import { isMessageKey, type MessageKey } from '../i18n/locale';
import type { MessageValues } from '../i18n/richTags';
import { ApiNetworkError, ApiProblemError, type FieldError } from './http/problem';

export interface Message {
  key: MessageKey;
  values?: MessageValues;
}

/** Limits a form knows for its fields (the DTO constraints, API.md §B2–§B3), for TOO_LONG etc. */
export interface FieldLimits {
  maxLength?: number;
  min?: number;
  max?: number;
}

/**
 * The text for a field error code (PROBLEM_TYPES §5). Codes without their own text fall back to
 * "This value isn't valid." Limits come from the form, not the Problem (§5 items carry none).
 */
export function fieldErrorMessage(code: string, limits: FieldLimits = {}): Message {
  if (code === 'TOO_LONG' && limits.maxLength !== undefined) {
    return { key: 'fieldError.TOO_LONG_MAX', values: { max: limits.maxLength } };
  }
  if (code === 'OUT_OF_RANGE' && limits.min !== undefined && limits.max !== undefined) {
    return { key: 'fieldError.OUT_OF_RANGE_BETWEEN', values: { min: limits.min, max: limits.max } };
  }
  const key = `fieldError.${code}`;
  return { key: isMessageKey(key) ? key : 'fieldError.UNKNOWN' };
}

/** Field errors that are programming errors: never shown on a field (UX.md §7). */
const PROGRAMMING_ERRORS = new Set(['VERSION_REQUIRED', 'IDEMPOTENCY_KEY_REQUIRED', 'UNKNOWN_PROPERTY', 'MALFORMED_BODY']);

export interface MappedFieldErrors<F extends string> {
  /** Field name → field error code. */
  fields: Partial<Record<F, string>>;
  /** Errors whose pointer matches no field on the form (shown in the summary). */
  other: FieldError[];
  /** VERSION_REQUIRED and the like: a client bug, reported as a generic error. */
  bug: boolean;
}

/**
 * Maps `errors[].pointer` (`/displayName`, RFC 6901) to the form's fields. Pointers that match no
 * visible field go to the form's error summary (UX.md §7 rule 2).
 */
export function mapFieldErrors<F extends string>(error: unknown, fields: readonly F[]): MappedFieldErrors<F> {
  const result: MappedFieldErrors<F> = { fields: {}, other: [], bug: false };
  if (!(error instanceof ApiProblemError) || error.status !== 400) return result;
  for (const item of error.problem.errors ?? []) {
    if (PROGRAMMING_ERRORS.has(item.code)) {
      result.bug = true;
      continue;
    }
    const name = item.pointer.startsWith('/') ? item.pointer.slice(1).split('/')[0] : undefined;
    const field = fields.find((candidate) => candidate === name);
    if (field !== undefined && result.fields[field] === undefined) result.fields[field] = item.code;
    else if (field === undefined) result.other.push(item);
  }
  return result;
}

/**
 * The generic text for a failed action (UX.md §7 rule 4 and the table): by error class, `code`,
 * then status. Screens handle their specific codes (`last-owner`, `name-taken`, …) before this.
 */
export function actionErrorMessage(error: unknown): Message {
  if (error instanceof ApiNetworkError) return { key: 'error.network' };
  if (!(error instanceof ApiProblemError)) return { key: 'error.generic' };
  switch (error.code) {
    case 'ROLE':
      return { key: 'error.role' };
    case 'NOT_FOUND':
      return { key: 'error.itemGone' };
    case 'WEDDING_ARCHIVED':
      return { key: 'error.weddingReadOnly' };
    case 'RATE_LIMITED':
      return error.retryAfterSeconds === undefined
        ? { key: 'error.rateLimited' }
        : { key: 'error.rateLimitedFor', values: { seconds: error.retryAfterSeconds } };
    case 'TEMPORARILY_UNAVAILABLE':
      // apiFetch already retried once (D-36): the change wasn't saved.
      return { key: 'error.busy' };
    case 'STALE_VERSION':
      return { key: 'error.conflict' };
    case 'HALL_TABLE_LIMIT_REACHED': {
      // D-118: every way of adding tables answers this the same way.
      const max = error.problem.extensions.maxTables;
      return typeof max === 'number' ? { key: 'error.hallFull', values: { max } } : { key: 'error.conflict' };
    }
    default:
      break;
  }
  if (error.status === 400) return { key: 'error.invalid' };
  if (error.status === 409) return { key: 'error.conflict' };
  if (error.status === 503) return { key: 'error.busy' };
  if (error.status >= 500) return { key: 'error.server' };
  return { key: 'error.generic' };
}

export function traceIdOf(error: unknown): string | undefined {
  return error instanceof ApiProblemError ? error.problem.traceId : undefined;
}

export function problemCode(error: unknown): string | undefined {
  return error instanceof ApiProblemError ? error.code : undefined;
}

export function extensionString(error: unknown, name: string): string | undefined {
  if (!(error instanceof ApiProblemError)) return undefined;
  const value = error.problem.extensions[name];
  return typeof value === 'string' ? value : undefined;
}
