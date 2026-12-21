// The wedding details form, shared by create (UX.md §6.3) and settings (§6.11): values as strings,
// client-side validation with the same codes as the server (PROBLEM_TYPES §5, UX.md §7 rule 1),
// the request bodies, and the three-way merge of a 409 `stale-version` (§8.1).
import type { CreateWeddingRequest, UpdateWeddingRequest, Wedding } from '../../api/generated/model';
import type { FieldLimits } from '../../api/problemMessages';
import { todayIn } from '../../i18n/format';

export const WEDDING_FIELDS = [
  'partner1Name',
  'partner2Name',
  'displayName',
  'eventDate',
  'startTime',
  'timeZone',
  'venueName',
  'venueAddress',
  'rsvpDeadline',
  'locale',
  'currency',
  'expectedGuestCount',
  'invitationMessage',
  'contactEmail',
] as const;

export type WeddingField = (typeof WEDDING_FIELDS)[number];
export type WeddingValues = Record<WeddingField, string>;
export type FieldErrors = Partial<Record<WeddingField, string>>;

/** Step 1 "The basics" and step 2 "Details for guests" of the create form (§6.3). */
export const STEP_1: readonly WeddingField[] = ['partner1Name', 'partner2Name', 'displayName', 'eventDate', 'startTime', 'timeZone'];
export const STEP_2: readonly WeddingField[] = [
  'venueName',
  'venueAddress',
  'rsvpDeadline',
  'locale',
  'currency',
  'expectedGuestCount',
  'invitationMessage',
  'contactEmail',
];

const CONTACT_EMAIL_MAX = 320;

/** The DTO limits of API.md §B3 (DBD §4.2). */
export const LIMITS: Partial<Record<WeddingField, FieldLimits>> = {
  displayName: { maxLength: 200 },
  partner1Name: { maxLength: 200 },
  partner2Name: { maxLength: 200 },
  venueName: { maxLength: 200 },
  venueAddress: { maxLength: 500 },
  invitationMessage: { maxLength: 2000 },
  contactEmail: { maxLength: CONTACT_EMAIL_MAX },
  expectedGuestCount: { min: 0, max: 5000 },
};

const REQUIRED: readonly WeddingField[] = ['partner1Name', 'displayName', 'eventDate', 'timeZone', 'currency', 'locale'];
/** Fields the API accepts as `null` (cleared). */
const NULLABLE: readonly WeddingField[] = [
  'partner2Name',
  'startTime',
  'venueName',
  'venueAddress',
  'rsvpDeadline',
  'expectedGuestCount',
  'invitationMessage',
  'contactEmail',
];

export function isRequired(field: WeddingField): boolean {
  return REQUIRED.includes(field);
}

export function emptyValues(defaults: { timeZone: string; currency: string | undefined }): WeddingValues {
  return {
    partner1Name: '',
    partner2Name: '',
    displayName: '',
    eventDate: '',
    startTime: '',
    timeZone: defaults.timeZone,
    venueName: '',
    venueAddress: '',
    rsvpDeadline: '',
    locale: 'en',
    currency: defaults.currency ?? '',
    expectedGuestCount: '',
    invitationMessage: '',
    contactEmail: '',
  };
}

export function valuesOf(wedding: Wedding): WeddingValues {
  return {
    partner1Name: wedding.partner1Name,
    partner2Name: wedding.partner2Name ?? '',
    displayName: wedding.displayName,
    eventDate: wedding.eventDate,
    startTime: wedding.startTime ?? '',
    timeZone: wedding.timeZone,
    venueName: wedding.venueName ?? '',
    venueAddress: wedding.venueAddress ?? '',
    rsvpDeadline: wedding.rsvpDeadline ?? '',
    locale: wedding.locale,
    currency: wedding.currency,
    expectedGuestCount: wedding.expectedGuestCount === null ? '' : String(wedding.expectedGuestCount),
    invitationMessage: wedding.invitationMessage ?? '',
    contactEmail: wedding.contactEmail ?? '',
  };
}

/** "Dana & Alex" from the partner names, as the create form prefills the display name (§6.3). */
export function suggestedDisplayName(partner1: string, partner2: string): string {
  return [partner1.trim(), partner2.trim()].filter((name) => name !== '').join(' & ');
}

const DATE = /^\d{4}-\d{2}-\d{2}$/;
const TIME = /^\d{2}:\d{2}$/;
const CURRENCY = /^[A-Z]{3}$/;
/**
 * The couple's contact email becomes the Reply-To of guest emails (D-85), so the server accepts
 * only the HTML Standard's "valid email address" (an ASCII dot-atom local part and a dotted host
 * name, `ContactEmailAddress`); the same rule here, without a leading, trailing or doubled dot.
 */
const LABEL = '[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?';
const ATOM = "[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+";
const CONTACT_EMAIL = new RegExp(`^${ATOM}(?:\\.${ATOM})*@${LABEL}(?:\\.${LABEL})+$`);

export function isContactEmail(value: string): boolean {
  return value.length <= CONTACT_EMAIL_MAX && CONTACT_EMAIL.test(value);
}
// eslint-disable-next-line no-control-regex -- API.md §A4 rejects C0/C1 controls (except \n where allowed)
const CONTROL = /[\u0000-\u0009\u000b-\u001f\u007f-\u009f]/;
// eslint-disable-next-line no-control-regex -- the same, without the \n exemption
const CONTROL_SINGLE_LINE = /[\u0000-\u001f\u007f-\u009f]/;

/** Client-side checks (UX.md §7 rule 1); the server repeats them all. */
export function validateWedding(values: WeddingValues, { creating, now = new Date() }: { creating: boolean; now?: Date }): FieldErrors {
  const errors: FieldErrors = {};
  for (const field of WEDDING_FIELDS) {
    const value = values[field].trim();
    if (value === '') {
      if (isRequired(field)) errors[field] = 'REQUIRED';
      continue;
    }
    const multiLine = field === 'invitationMessage';
    if ((multiLine ? CONTROL : CONTROL_SINGLE_LINE).test(values[field])) errors[field] = 'INVALID_CHARACTERS';
    const maxLength = LIMITS[field]?.maxLength;
    if (maxLength !== undefined && value.length > maxLength) errors[field] = 'TOO_LONG';
  }
  const { eventDate, rsvpDeadline, startTime, currency, expectedGuestCount, timeZone, contactEmail } = values;
  if (contactEmail.trim() !== '' && !isContactEmail(contactEmail.trim())) errors.contactEmail = 'INVALID_EMAIL';
  if (eventDate !== '' && !DATE.test(eventDate)) errors.eventDate = 'INVALID_FORMAT';
  else if (creating && eventDate !== '' && eventDate < todayIn(timeZone, now)) errors.eventDate = 'DATE_IN_PAST';
  if (rsvpDeadline !== '' && !DATE.test(rsvpDeadline)) errors.rsvpDeadline = 'INVALID_FORMAT';
  else if (rsvpDeadline !== '' && DATE.test(eventDate) && rsvpDeadline > eventDate) errors.rsvpDeadline = 'DEADLINE_AFTER_EVENT';
  if (startTime !== '' && !TIME.test(startTime)) errors.startTime = 'INVALID_FORMAT';
  if (currency !== '' && !CURRENCY.test(currency.trim())) errors.currency = 'INVALID_CURRENCY';
  if (expectedGuestCount.trim() !== '') {
    const count = Number(expectedGuestCount);
    if (!Number.isInteger(count)) errors.expectedGuestCount = 'INVALID_FORMAT';
    else if (count < 0 || count > 5000) errors.expectedGuestCount = 'OUT_OF_RANGE';
  }
  return errors;
}

/** The value as the API takes it: trimmed (the message keeps its inner line breaks), numbers as numbers, empty → null. */
function apiValue(field: WeddingField, raw: string): string | number | null {
  const value = raw.trim();
  if (value === '') return null;
  if (field === 'expectedGuestCount') return Number(value);
  if (field === 'currency') return value.toUpperCase();
  return value;
}

export function toCreateRequest(values: WeddingValues): CreateWeddingRequest {
  const body: Record<string, unknown> = {};
  for (const field of WEDDING_FIELDS) {
    const value = apiValue(field, values[field]);
    if (value !== null) body[field] = value;
  }
  return body as unknown as CreateWeddingRequest;
}

/** The changed fields only, as a JSON Merge Patch with `version` (API.md §A5): `null` clears. */
export function toPatch(base: WeddingValues, mine: WeddingValues, version: number): UpdateWeddingRequest {
  const body: Record<string, unknown> = { version };
  for (const field of WEDDING_FIELDS) {
    if (normalized(base[field]) === normalized(mine[field])) continue;
    const value = apiValue(field, mine[field]);
    if (value === null && !NULLABLE.includes(field)) continue; // a required field can't be cleared; validation says so
    body[field] = value;
  }
  return body as unknown as UpdateWeddingRequest;
}

function normalized(value: string): string {
  return value.trim();
}

export function changedFields(base: WeddingValues, mine: WeddingValues): WeddingField[] {
  return WEDDING_FIELDS.filter((field) => normalized(base[field]) !== normalized(mine[field]));
}

export interface MergeResult {
  values: WeddingValues;
  /** Fields both sides changed to different values: the user picks (UX.md §8.1). */
  conflicts: WeddingField[];
}

/**
 * The 409 merge of UX.md §8.1: a field changed only by me keeps my value; only by them takes
 * theirs; by both to different values is a conflict (my value stays in the form until resolved).
 */
export function mergeValues(base: WeddingValues, mine: WeddingValues, theirs: WeddingValues): MergeResult {
  const values = { ...mine };
  const conflicts: WeddingField[] = [];
  for (const field of WEDDING_FIELDS) {
    const iChanged = normalized(mine[field]) !== normalized(base[field]);
    const theyChanged = normalized(theirs[field]) !== normalized(base[field]);
    if (theyChanged && !iChanged) values[field] = theirs[field];
    else if (theyChanged && iChanged && normalized(theirs[field]) !== normalized(mine[field])) conflicts.push(field);
  }
  return { values, conflicts };
}

/** Plain text of the form, for "Copy my changes" (UX.md §8.3, D-53: never stored). */
export function describeValues(values: WeddingValues, labelOf: (field: WeddingField) => string, fields: readonly WeddingField[] = WEDDING_FIELDS): string {
  return fields
    .filter((field) => values[field].trim() !== '')
    .map((field) => `${labelOf(field)}: ${values[field]}`)
    .join('\n');
}

/** Changing these re-evaluates the RSVP window and the archive date (§6.11 inline note). */
export const SCHEDULE_FIELDS: readonly WeddingField[] = ['eventDate', 'timeZone', 'rsvpDeadline'];

/** A copy without one key (clearing a field's error or conflict). */
export function omit<K extends string, V>(record: Partial<Record<K, V>>, key: K): Partial<Record<K, V>> {
  return Object.fromEntries(Object.entries(record).filter(([candidate]) => candidate !== key)) as Partial<Record<K, V>>;
}
