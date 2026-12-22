// Household and guest forms (UX.md §6.6, API.md §B4): values as strings, client-side validation
// with the server's field codes (UX.md §7 rule 1, PROBLEM_TYPES §5), request bodies, and the 409
// merge of UX.md §8.1. Pure functions, unit tested (guestForms.test.ts).
import type {
  CreateHouseholdRequest,
  Guest,
  Household,
  NewGuest,
  UpdateGuestRequest,
  UpdateHouseholdRequest,
} from '../../api/generated/model';
import type { FieldLimits } from '../../api/problemMessages';

/** API.md §B4 limits (DBD §4.3). */
export const DISPLAY_NAME_MAX = 200;
export const NAME_MAX = 100;
export const EMAIL_MAX = 320;
export const NOTES_MAX = 2000;
export const PLUS_ONES_MIN = 0;
export const PLUS_ONES_MAX = 10;
export const MEMBERS_MAX = 20;
export const TAG_NAME_MAX = 50;
export const TAGS_MAX = 200;

const PHONE = /^\+[1-9][0-9]{1,14}$/;
/** API.md §A4: one `@`, a dotted domain, no spaces (the server has the last word). */
const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s.]+$/;
/** C0/C1 control characters (API.md §A4); `\n` is allowed in notes only. */
// eslint-disable-next-line no-control-regex
const CONTROL = /[\u0000-\u0009\u000B-\u001F\u007F-\u009F]/;
// eslint-disable-next-line no-control-regex
const CONTROL_SINGLE_LINE = /[\u0000-\u001F\u007F-\u009F]/;

export type AgeGroup = 'ADULT' | 'CHILD' | 'INFANT';
export const AGE_GROUPS: readonly AgeGroup[] = ['ADULT', 'CHILD', 'INFANT'];

/** D-116: whose guest, the built-in relations, and how close. */
export type Side = 'BRIDE' | 'GROOM' | 'BOTH';
export const SIDES: readonly Side[] = ['BRIDE', 'GROOM', 'BOTH'];
export type Relation = 'FAMILY' | 'FRIENDS' | 'WORK' | 'OTHER';
export const RELATIONS: readonly Relation[] = ['FAMILY', 'FRIENDS', 'WORK', 'OTHER'];
export type Closeness = 'IMMEDIATE' | 'EXTENDED' | 'ACQUAINTANCE';
export const CLOSENESS: readonly Closeness[] = ['IMMEDIATE', 'EXTENDED', 'ACQUAINTANCE'];
/** API.md §B4a: relation types per wedding, and their name's length (like a tag's). */
export const RELATION_TYPES_MAX = 50;
const TYPE_PREFIX = 'type:';

/** The form's one `relation` value for a guest's built-in relation or relation type. */
export function relationValue(guest: { relation: string | null; relationTypeId: string | null }): string {
  if (guest.relationTypeId !== null) return `${TYPE_PREFIX}${guest.relationTypeId}`;
  return guest.relation ?? '';
}

/** The API's pair for the form's `relation` value: at most one of them is set. */
export function relationFields(value: string): { relation: Relation | null; relationTypeId: string | null } {
  if (value.startsWith(TYPE_PREFIX)) return { relation: null, relationTypeId: value.slice(TYPE_PREFIX.length) };
  return { relation: (RELATIONS as readonly string[]).includes(value) ? (value as Relation) : null, relationTypeId: null };
}

/** The relation type a form value names, or undefined for a built-in relation or none. */
export function relationTypeIdOf(value: string): string | undefined {
  return value.startsWith(TYPE_PREFIX) ? value.slice(TYPE_PREFIX.length) : undefined;
}

export function relationTypeValue(id: string): string {
  return `${TYPE_PREFIX}${id}`;
}

export const HOUSEHOLD_FIELDS = ['displayName', 'contactEmail', 'contactPhone', 'plusOneAllowance', 'notes'] as const;
export type HouseholdField = (typeof HOUSEHOLD_FIELDS)[number];
export type HouseholdValues = Record<HouseholdField, string>;

/**
 * `tagIds` is kept as sorted, comma-joined ids so the merge treats it like any other field. D-116:
 * `relation` is a built-in code or `type:<relation type id>` (one choice, so one field to merge);
 * `side`, `relation` and `closeness` are '' when not set.
 */
export const GUEST_FIELDS = ['firstName', 'lastName', 'ageGroup', 'needsSeat', 'email', 'phone', 'side', 'relation', 'closeness', 'tagIds', 'notes'] as const;
export type GuestField = (typeof GUEST_FIELDS)[number];
export type GuestValues = Record<GuestField, string>;

export type Errors<F extends string> = Partial<Record<F, string>>;

export const HOUSEHOLD_LIMITS: Partial<Record<HouseholdField, FieldLimits>> = {
  displayName: { maxLength: DISPLAY_NAME_MAX },
  contactEmail: { maxLength: EMAIL_MAX },
  plusOneAllowance: { min: PLUS_ONES_MIN, max: PLUS_ONES_MAX },
  notes: { maxLength: NOTES_MAX },
};

export const GUEST_LIMITS: Partial<Record<GuestField, FieldLimits>> = {
  firstName: { maxLength: NAME_MAX },
  lastName: { maxLength: NAME_MAX },
  email: { maxLength: EMAIL_MAX },
  notes: { maxLength: NOTES_MAX },
};

/** Spaces, dashes, dots and brackets people type in phone numbers are dropped before checking E.164. */
export function normalizePhone(value: string): string {
  return value.replace(/[\s\-().]/g, '');
}

function text(value: string, { required = false, max, multiline = false }: { required?: boolean; max: number; multiline?: boolean }): string | undefined {
  const trimmed = value.trim();
  if (trimmed === '') return required ? 'REQUIRED' : undefined;
  if (trimmed.length > max) return 'TOO_LONG';
  if ((multiline ? CONTROL : CONTROL_SINGLE_LINE).test(trimmed)) return 'INVALID_CHARACTERS';
  return undefined;
}

function email(value: string): string | undefined {
  const trimmed = value.trim();
  if (trimmed === '') return undefined;
  if (trimmed.length > EMAIL_MAX || !EMAIL.test(trimmed)) return 'INVALID_EMAIL';
  return undefined;
}

function phone(value: string): string | undefined {
  const normalized = normalizePhone(value);
  if (normalized === '') return undefined;
  return PHONE.test(normalized) ? undefined : 'INVALID_PHONE';
}

function compact<F extends string>(errors: Record<F, string | undefined>): Errors<F> {
  return Object.fromEntries(Object.entries(errors).filter(([, code]) => code !== undefined)) as Errors<F>;
}

// ---------------------------------------------------------------------------------------------
// Households

export function emptyHousehold(): HouseholdValues {
  return { displayName: '', contactEmail: '', contactPhone: '', plusOneAllowance: '0', notes: '' };
}

export function householdValues(household: Household): HouseholdValues {
  return {
    displayName: household.displayName,
    contactEmail: household.contactEmail ?? '',
    contactPhone: household.contactPhone ?? '',
    plusOneAllowance: String(household.plusOneAllowance),
    notes: household.notes ?? '',
  };
}

/** "Extra guests allowed": a whole number from 0 to 10. */
export function allowanceCode(value: string): string | undefined {
  const allowance = value.trim();
  const count = Number(allowance);
  if (allowance === '') return 'REQUIRED';
  if (!/^\d+$/.test(allowance)) return 'INVALID_FORMAT';
  return count < PLUS_ONES_MIN || count > PLUS_ONES_MAX ? 'OUT_OF_RANGE' : undefined;
}

export function validateHousehold(values: HouseholdValues): Errors<HouseholdField> {
  return compact<HouseholdField>({
    displayName: text(values.displayName, { required: true, max: DISPLAY_NAME_MAX }),
    contactEmail: email(values.contactEmail),
    contactPhone: phone(values.contactPhone),
    plusOneAllowance: allowanceCode(values.plusOneAllowance),
    notes: text(values.notes, { max: NOTES_MAX, multiline: true }),
  });
}

/**
 * D-112: a group of one is shown as just the person, without "household" wording. In the portal
 * that is a household with exactly one member now (erased members excluded, as `memberCount` and
 * `householdMemberCount` count them).
 */
export function isSolo(memberCount: number): boolean {
  return memberCount === 1;
}

function householdApiValue(field: HouseholdField, value: string): string | number | null {
  const trimmed = value.trim();
  if (field === 'plusOneAllowance') return Number(trimmed);
  if (field === 'contactPhone') return trimmed === '' ? null : normalizePhone(trimmed);
  if (field === 'notes') return value.trim() === '' ? null : value.trim();
  return trimmed === '' ? null : trimmed;
}

// ---------------------------------------------------------------------------------------------
// Guests

export function defaultNeedsSeat(ageGroup: string): boolean {
  return ageGroup !== 'INFANT';
}

export function emptyGuest(lastName = ''): GuestValues {
  return { firstName: '', lastName, ageGroup: 'ADULT', needsSeat: 'true', email: '', phone: '', side: '', relation: '', closeness: '', tagIds: '', notes: '' };
}

export function joinIds(ids: readonly string[]): string {
  return [...ids].sort().join(',');
}

export function splitIds(value: string): string[] {
  return value === '' ? [] : value.split(',');
}

export function guestValues(
  guest: Pick<Guest, 'firstName' | 'lastName' | 'ageGroup' | 'needsSeat' | 'email' | 'phone' | 'tags' | 'notes' | 'side' | 'relation' | 'relationTypeId' | 'closeness'>,
): GuestValues {
  return {
    firstName: guest.firstName,
    lastName: guest.lastName ?? '',
    ageGroup: guest.ageGroup,
    needsSeat: String(guest.needsSeat),
    email: guest.email ?? '',
    phone: guest.phone ?? '',
    side: guest.side ?? '',
    relation: relationValue(guest),
    closeness: guest.closeness ?? '',
    tagIds: joinIds(guest.tags.map((tag) => tag.id)),
    notes: guest.notes ?? '',
  };
}

/** A new age group resets "needs a seat" to that group's default (D-19). */
export function withAgeGroup(values: GuestValues, ageGroup: string): GuestValues {
  return { ...values, ageGroup, needsSeat: String(defaultNeedsSeat(ageGroup)) };
}

export function validateGuest(values: GuestValues): Errors<GuestField> {
  return compact<GuestField>({
    firstName: text(values.firstName, { required: true, max: NAME_MAX }),
    lastName: text(values.lastName, { max: NAME_MAX }),
    ageGroup: AGE_GROUPS.includes(values.ageGroup as AgeGroup) ? undefined : 'UNKNOWN_VALUE',
    // D-19: only infants may go without a seat.
    needsSeat: values.ageGroup !== 'INFANT' && values.needsSeat !== 'true' ? 'NEEDS_SEAT_REQUIRED' : undefined,
    email: email(values.email),
    phone: phone(values.phone),
    side: values.side === '' || (SIDES as readonly string[]).includes(values.side) ? undefined : 'UNKNOWN_VALUE',
    relation: undefined,
    closeness: values.closeness === '' || (CLOSENESS as readonly string[]).includes(values.closeness) ? undefined : 'UNKNOWN_VALUE',
    tagIds: splitIds(values.tagIds).length > TAGS_MAX ? 'TOO_MANY_ITEMS' : undefined,
    notes: text(values.notes, { max: NOTES_MAX, multiline: true }),
  });
}

/** A member of `createHousehold` or the body of `createGuest` (without `householdId`). */
export function toNewGuest(values: GuestValues): NewGuest {
  const guest: NewGuest = {
    firstName: values.firstName.trim(),
    ageGroup: values.ageGroup as AgeGroup,
    needsSeat: values.ageGroup === 'INFANT' ? values.needsSeat === 'true' : true,
  };
  if (values.lastName.trim() !== '') guest.lastName = values.lastName.trim();
  if (values.email.trim() !== '') guest.email = values.email.trim();
  if (values.phone.trim() !== '') guest.phone = normalizePhone(values.phone.trim());
  if (values.notes.trim() !== '') guest.notes = values.notes.trim();
  if (values.side !== '') guest.side = values.side as Side;
  const { relation, relationTypeId } = relationFields(values.relation);
  if (relation !== null) guest.relation = relation;
  if (relationTypeId !== null) guest.relationTypeId = relationTypeId;
  if (values.closeness !== '') guest.closeness = values.closeness as Closeness;
  const tagIds = splitIds(values.tagIds);
  if (tagIds.length > 0) guest.tagIds = tagIds;
  return guest;
}

function guestApiValue(field: GuestField, values: GuestValues): unknown {
  const value = values[field];
  const trimmed = value.trim();
  switch (field) {
    case 'firstName':
    case 'ageGroup':
      return trimmed;
    case 'needsSeat':
      return values.ageGroup === 'INFANT' ? value === 'true' : true;
    case 'tagIds':
      return splitIds(value);
    case 'phone':
      return trimmed === '' ? null : normalizePhone(trimmed);
    default:
      return trimmed === '' ? null : trimmed;
  }
}

// ---------------------------------------------------------------------------------------------
// Household members (D-106): a guest plus the guests this person may bring

/** The household editor's member panel: the guest's fields and their own plus-one allowance. */
export const MEMBER_FIELDS = [...GUEST_FIELDS, 'plusOneAllowance'] as const;
export type MemberField = (typeof MEMBER_FIELDS)[number];
export type MemberValues = Record<MemberField, string>;

export const MEMBER_LIMITS: Partial<Record<MemberField, FieldLimits>> = { ...GUEST_LIMITS, plusOneAllowance: { min: PLUS_ONES_MIN, max: PLUS_ONES_MAX } };

/** Only an adult who isn't a plus-one may bring guests of their own (the V15 CHECK, `ADULTS_ONLY`). */
export function mayBringGuests(ageGroup: string, origin: string | undefined): boolean {
  return ageGroup === 'ADULT' && origin !== 'PLUS_ONE';
}

export function emptyMember(lastName = ''): MemberValues {
  return { ...emptyGuest(lastName), plusOneAllowance: '0' };
}

export function memberValues(guest: Parameters<typeof guestValues>[0] & Pick<Guest, 'plusOneAllowance'>): MemberValues {
  return { ...guestValues(guest), plusOneAllowance: String(guest.plusOneAllowance) };
}

/** A change of age group away from adult also drops the person's own allowance to 0. */
export function withMemberAgeGroup(values: MemberValues): MemberValues {
  return values.ageGroup === 'ADULT' ? values : { ...values, plusOneAllowance: '0' };
}

export function validateMember(values: MemberValues, origin: string | undefined): Errors<MemberField> {
  const errors: Errors<MemberField> = { ...validateGuest(values) };
  if (mayBringGuests(values.ageGroup, origin)) {
    const code = allowanceCode(values.plusOneAllowance);
    if (code !== undefined) errors.plusOneAllowance = code;
  } else if (values.plusOneAllowance.trim() !== '0') {
    errors.plusOneAllowance = 'ADULTS_ONLY';
  }
  return errors;
}

/** `createGuest`'s body without `householdId`; a 0 allowance is the default and isn't sent. */
export function toNewMember(values: MemberValues): NewGuest {
  const guest = toNewGuest(values);
  const allowance = Number(values.plusOneAllowance.trim());
  if (values.ageGroup === 'ADULT' && allowance > 0) guest.plusOneAllowance = allowance;
  return guest;
}

/** As guestPatch, with the allowance when it changed. */
export function memberPatch(base: MemberValues, mine: MemberValues, version: number): UpdateGuestRequest {
  const body = guestPatch(base, mine, version);
  if (normalized(base.plusOneAllowance) !== normalized(mine.plusOneAllowance)) body.plusOneAllowance = Number(mine.plusOneAllowance.trim());
  return body;
}

// ---------------------------------------------------------------------------------------------
// Solo guests (D-112)

/** "Add guest" fields: the person, plus the extra guests they may bring. */
export const SOLO_FIELDS = [...GUEST_FIELDS, 'plusOneAllowance'] as const;
export type SoloField = (typeof SOLO_FIELDS)[number];

export function validateSoloGuest(guest: GuestValues, plusOneAllowance: string): Errors<SoloField> {
  const errors: Errors<SoloField> = { ...validateGuest(guest) };
  const allowance = allowanceCode(plusOneAllowance);
  if (allowance !== undefined) errors.plusOneAllowance = allowance;
  return errors;
}

/**
 * "Add guest" (D-112) is one atomic `createHousehold` with one guest and no display name: the
 * server names the household after the person. Their email and phone are also the household's
 * contact details, so the invitation goes to them.
 */
export function toCreateSoloGuest(guest: GuestValues, plusOneAllowance: string): CreateHouseholdRequest {
  const member = toNewGuest(guest);
  const body: CreateHouseholdRequest = { plusOneAllowance: Number(plusOneAllowance.trim()), guests: [member] };
  if (member.email !== undefined) body.contactEmail = member.email;
  if (member.phone !== undefined) body.contactPhone = member.phone;
  return body;
}

/**
 * `createHousehold`'s field errors for "Add guest": the member's go to the person's fields; the
 * household's contact email and phone are copies of the person's, so their errors go there too.
 */
export function mapSoloErrors(errors: readonly { pointer: string; code: string }[]): { fields: Errors<SoloField>; other: { pointer: string; code: string }[] } {
  const mapped = mapHouseholdErrors(errors);
  const fields: Errors<SoloField> = { ...(mapped.members.get(0) ?? {}) };
  if (mapped.household.contactEmail !== undefined) fields.email ??= mapped.household.contactEmail;
  if (mapped.household.contactPhone !== undefined) fields.phone ??= mapped.household.contactPhone;
  if (mapped.household.plusOneAllowance !== undefined) fields.plusOneAllowance = mapped.household.plusOneAllowance;
  const other = [...mapped.other];
  for (const field of ['displayName', 'notes'] as const) {
    const code = mapped.household[field];
    if (code !== undefined) other.push({ pointer: `/${field}`, code });
  }
  return { fields, other };
}

// ---------------------------------------------------------------------------------------------
// Shared: create, patch, merge

export function toCreateHousehold(values: HouseholdValues, members: readonly GuestValues[]): CreateHouseholdRequest {
  const body: CreateHouseholdRequest = { displayName: values.displayName.trim(), plusOneAllowance: Number(values.plusOneAllowance.trim()) };
  for (const field of ['contactEmail', 'contactPhone', 'notes'] as const) {
    const value = householdApiValue(field, values[field]);
    if (value !== null) body[field] = value as string;
  }
  if (members.length > 0) body.guests = members.map(toNewGuest);
  return body;
}

function normalized(value: string): string {
  return value.trim();
}

export function changedFields<F extends string>(fields: readonly F[], base: Record<F, string>, mine: Record<F, string>): F[] {
  return fields.filter((field) => normalized(base[field]) !== normalized(mine[field]));
}

/** The changed fields only, as a JSON Merge Patch with `version` (API.md §A5): `null` clears. */
export function householdPatch(base: HouseholdValues, mine: HouseholdValues, version: number): UpdateHouseholdRequest {
  const body: Record<string, unknown> = { version };
  for (const field of changedFields(HOUSEHOLD_FIELDS, base, mine)) body[field] = householdApiValue(field, mine[field]);
  return body as unknown as UpdateHouseholdRequest;
}

/** As householdPatch. A changed age group also sends `needsSeat` (D-19), so the pair stays consistent. */
export function guestPatch(base: GuestValues, mine: GuestValues, version: number): UpdateGuestRequest {
  const body: Record<string, unknown> = { version };
  const changed = changedFields(GUEST_FIELDS, base, mine);
  if (changed.includes('ageGroup') && !changed.includes('needsSeat')) changed.push('needsSeat');
  for (const field of changed) {
    if (field === 'relation') Object.assign(body, relationFields(mine.relation));
    else body[field] = guestApiValue(field, mine);
  }
  return body as unknown as UpdateGuestRequest;
}

export interface MergeResult<F extends string> {
  values: Record<F, string>;
  /** Fields both sides changed to different values: the user picks (UX.md §8.1). */
  conflicts: F[];
}

/**
 * The 409 merge of UX.md §8.1: a field changed only by me keeps my value; only by them takes
 * theirs; by both to different values is a conflict (my value stays until the user resolves it).
 */
export function mergeValues<F extends string>(fields: readonly F[], base: Record<F, string>, mine: Record<F, string>, theirs: Record<F, string>): MergeResult<F> {
  const values = { ...mine };
  const conflicts: F[] = [];
  for (const field of fields) {
    const iChanged = normalized(mine[field]) !== normalized(base[field]);
    const theyChanged = normalized(theirs[field]) !== normalized(base[field]);
    if (theyChanged && !iChanged) values[field] = theirs[field];
    else if (theyChanged && iChanged && normalized(theirs[field]) !== normalized(mine[field])) conflicts.push(field);
  }
  return { values, conflicts };
}

/** Plain text of a form, for "Copy my changes" (UX.md §8.3, D-53: never stored). */
export function describeValues<F extends string>(fields: readonly F[], values: Record<F, string>, labelOf: (field: F) => string): string {
  return fields
    .filter((field) => values[field].trim() !== '')
    .map((field) => `${labelOf(field)}: ${values[field]}`)
    .join('\n');
}

/**
 * `createHousehold`'s field errors: `/displayName` → the household; `/guests/2/email` → member 2's
 * email (UX.md §7 rule 2). Everything else goes to the summary.
 */
export function mapHouseholdErrors(
  errors: readonly { pointer: string; code: string }[],
): { household: Errors<HouseholdField>; members: Map<number, Errors<GuestField>>; other: { pointer: string; code: string }[] } {
  const household: Errors<HouseholdField> = {};
  const members = new Map<number, Errors<GuestField>>();
  const other: { pointer: string; code: string }[] = [];
  for (const item of errors) {
    const parts = item.pointer.split('/').slice(1);
    const [first, index, field] = parts;
    if (parts.length === 1 && HOUSEHOLD_FIELDS.includes(first as HouseholdField)) {
      household[first as HouseholdField] ??= item.code;
    } else if (first === 'guests' && index !== undefined && /^\d+$/.test(index) && GUEST_FIELDS.includes(field as GuestField)) {
      const member = members.get(Number(index)) ?? {};
      member[field as GuestField] ??= item.code;
      members.set(Number(index), member);
    } else {
      other.push(item);
    }
  }
  return { household, members, other };
}

/** Tag names (API.md §B4, D-73): 1–50 characters, no control characters and no `;`. */
export function tagNameCode(name: string): string | undefined {
  const trimmed = name.trim();
  if (trimmed === '') return 'REQUIRED';
  if (trimmed.length > TAG_NAME_MAX) return 'TOO_LONG';
  if (trimmed.includes(';') || CONTROL_SINGLE_LINE.test(trimmed)) return 'INVALID_CHARACTERS';
  return undefined;
}
