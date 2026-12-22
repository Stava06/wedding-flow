// "Add from contacts" (D-119, UX.md §6.5c): the two sources (the Contact Picker on Android Chrome,
// a `.vcf` file everywhere), the review rows, the duplicate check against the guest list and the
// request body. Contact data lives only in page memory until "Add N guests" (THREAT_MODEL TM-I17):
// nothing here touches storage, the network or the logs. Pure functions, unit tested.
import type { NewGuest } from '../../../api/generated/model';
import { EMAIL_MAX, NAME_MAX } from '../guestForms';
import { type GroupPreset, presetFields } from '../groupPreset';
import type { VCard } from './vcard';

/** API.md §B4 `bulkCreateSoloGuests`: at most 200 people per request. */
export const CONTACTS_MAX_PER_ADD = 200;

/** One contact from either source, before review. */
export interface RawContact {
  firstName: string;
  lastName: string;
  /** As written in the address book, best first. */
  phones: string[];
  emails: string[];
}

// ---------------------------------------------------------------------------------------------
// The Contact Picker API (https://developer.mozilla.org/docs/Web/API/Contact_Picker_API)

interface PickerContact {
  name?: string[];
  email?: string[];
  tel?: string[];
}

interface ContactsManagerLike {
  select: (properties: string[], options?: { multiple?: boolean }) => Promise<PickerContact[]>;
}

/** Android Chrome on a secure origin. Safari and desktop browsers don't have it (the `.vcf` path covers them). */
export function isContactPickerSupported(): boolean {
  return typeof navigator !== 'undefined' && 'contacts' in navigator && typeof window !== 'undefined' && 'ContactsManager' in window;
}

/** Splits "Dana Ruth Levi" into "Dana" and "Ruth Levi" (the user can fix it in the review). */
export function splitName(full: string): { firstName: string; lastName: string } {
  const [first = '', ...rest] = full.replace(/\s+/g, ' ').trim().split(' ');
  return { firstName: first, lastName: rest.join(' ') };
}

/**
 * Opens the phone's own contact list: the user picks, the browser returns only those contacts and
 * only their name, email and phone. A cancelled picker returns [].
 */
export async function pickContacts(): Promise<RawContact[]> {
  const manager = (navigator as Navigator & { contacts: ContactsManagerLike }).contacts;
  const picked = await manager.select(['name', 'email', 'tel'], { multiple: true });
  return picked.map(fromPicker);
}

export function fromPicker(contact: PickerContact): RawContact {
  const name = (contact.name ?? []).find((value) => value.trim() !== '') ?? '';
  return { ...splitName(name), phones: contact.tel ?? [], emails: contact.email ?? [] };
}

export function fromVCard(card: VCard): RawContact {
  return {
    firstName: card.firstName,
    lastName: card.lastName,
    phones: card.phones.map((phone) => phone.value),
    emails: card.emails.map((email) => email.value),
  };
}

// ---------------------------------------------------------------------------------------------
// Normalizing

const E164 = /^\+[1-9][0-9]{1,14}$/;
const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s.]+$/;

/**
 * The wedding's country code for numbers written without one (`050-…` in Israel). Only Hebrew
 * weddings get one (+972); elsewhere a local number can't be guessed and is left out.
 */
export function defaultCountryCode(locale: string): string | undefined {
  return locale === 'he' ? '972' : undefined;
}

/**
 * A phone number as the API takes it (E.164), or undefined when it can't be made one: spaces,
 * dashes, dots, brackets and slashes dropped; `00` becomes `+`; with a country code, a local number
 * starting with 0 gets it (`050-000-0101` → `+972500000101`).
 */
export function toE164(raw: string, countryCode?: string): string | undefined {
  let value = raw.replace(/[\s\-().\u00A0\u200E\u200F\u202A-\u202E/]/g, '');
  if (value.startsWith('00')) value = `+${value.slice(2)}`;
  if (!value.startsWith('+') && countryCode !== undefined && /^0[1-9][0-9]{6,}$/.test(value)) value = `+${countryCode}${value.slice(1)}`;
  return E164.test(value) ? value : undefined;
}

export function normalizeEmail(raw: string): string | undefined {
  const value = raw.trim();
  return value.length <= EMAIL_MAX && EMAIL.test(value) ? value : undefined;
}

/** GST-6 keys, as the server computes them (NormalizedKeys): emails lower-cased, phones digits only. */
export const emailKey = (email: string) => `e:${email.trim().toLowerCase()}`;
export const phoneKey = (phone: string) => `p:${phone.replace(/[^0-9]/g, '')}`;

// ---------------------------------------------------------------------------------------------
// Review rows

export type Duplicate = { kind: 'GUEST'; name: string } | { kind: 'LIST' };

export interface ContactRow {
  id: string;
  checked: boolean;
  firstName: string;
  lastName: string;
  /** The contact's numbers that could be made E.164, and how many couldn't. */
  phones: string[];
  droppedPhones: number;
  emails: string[];
  /** The chosen phone and email; '' = none. */
  phone: string;
  email: string;
  duplicate: Duplicate | undefined;
}

const cut = (value: string) => value.replace(/\s+/g, ' ').trim().slice(0, NAME_MAX);
const unique = (values: (string | undefined)[]) => [...new Set(values.filter((value): value is string => value !== undefined))];

/**
 * The review list: one row per contact, the first valid phone and email chosen. A contact whose
 * email or phone matches an existing guest (or an earlier row) is flagged and unchecked.
 */
export function buildRows(contacts: readonly RawContact[], existing: ReadonlyMap<string, string>, countryCode?: string): ContactRow[] {
  const seen = new Set<string>();
  return contacts.map((contact, index) => {
    const phones = unique(contact.phones.map((phone) => toE164(phone, countryCode)));
    const emails = unique(contact.emails.map(normalizeEmail));
    const keys = [...emails.map(emailKey), ...phones.map(phoneKey)];
    const guest = keys.map((key) => existing.get(key)).find((name) => name !== undefined);
    const duplicate: Duplicate | undefined = guest !== undefined ? { kind: 'GUEST', name: guest } : keys.some((key) => seen.has(key)) ? { kind: 'LIST' } : undefined;
    keys.forEach((key) => seen.add(key));
    const firstName = cut(contact.firstName);
    return {
      id: `contact-${String(index)}`,
      checked: duplicate === undefined && firstName !== '',
      firstName,
      lastName: cut(contact.lastName),
      phones,
      droppedPhones: contact.phones.filter((phone) => phone.trim() !== '' && toE164(phone, countryCode) === undefined).length,
      emails,
      phone: phones[0] ?? '',
      email: emails[0] ?? '',
      duplicate,
    };
  });
}

/** The existing guests' email and phone keys, each with the guest's name for "Already on your list: …". */
export function guestKeys(guests: readonly { email: string | null; phone: string | null; name: string }[]): Map<string, string> {
  const keys = new Map<string, string>();
  for (const guest of guests) {
    if (guest.email !== null && guest.email.trim() !== '') keys.set(emailKey(guest.email), guest.name);
    if (guest.phone !== null && guest.phone.trim() !== '') keys.set(phoneKey(guest.phone), guest.name);
  }
  return keys;
}

/** A checked row's problem, as a field error code; first name is the only required value. */
export function rowError(row: ContactRow): 'REQUIRED' | 'TOO_LONG' | undefined {
  if (row.firstName.trim() === '') return 'REQUIRED';
  if (row.firstName.length > NAME_MAX || row.lastName.length > NAME_MAX) return 'TOO_LONG';
  return undefined;
}

/** The request's people: the checked rows only, each with the preset (D-119: side, relation, tags). */
export function toNewGuests(rows: readonly ContactRow[], preset: GroupPreset): NewGuest[] {
  const shared = presetFields(preset);
  return rows
    .filter((row) => row.checked)
    .map((row) => {
      const guest: NewGuest = { firstName: row.firstName.trim(), ...shared };
      if (row.lastName.trim() !== '') guest.lastName = row.lastName.trim();
      if (row.email !== '') guest.email = row.email;
      if (row.phone !== '') guest.phone = row.phone;
      return guest;
    });
}
