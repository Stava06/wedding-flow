// Many solo guests in one go (D-119, UX.md §6.5c and §6.5d): the part "Add from contacts" and
// "Add several guests" share. Each person becomes a guest on their own, with their own invitation
// (D-112), and the "Add them to…" preset. All are sent in one all-or-nothing `bulkCreateSoloGuests`.
// Pure functions, unit tested.
import type { NewGuest } from '../../../api/generated/model';
import { type GroupPreset, presetFields } from '../groupPreset';
import { NAME_MAX } from '../guestForms';

/** API.md §B4 `bulkCreateSoloGuests`: at most 200 people per request. */
export const SOLO_BATCH_MAX = 200;

export type BatchField = 'firstName' | 'lastName' | 'email' | 'phone';
export const BATCH_FIELDS: readonly BatchField[] = ['firstName', 'lastName', 'email', 'phone'];

/** Field error codes per row id. */
export type RowErrors = Map<string, Partial<Record<BatchField, string>>>;

/** One person as sent: email and phone as the API takes them ('' = none). */
export interface BatchPerson {
  id: string;
  firstName: string;
  lastName: string;
  email: string;
  phone: string;
}

/** GST-6 keys, as the server computes them (NormalizedKeys): emails lower-cased, phones digits only. */
export const emailKey = (email: string) => `e:${email.trim().toLowerCase()}`;
export const phoneKey = (phone: string) => `p:${phone.replace(/[^0-9]/g, '')}`;

/** Why a row is flagged: it matches a guest already on the list, or an earlier row. */
export type Duplicate = { kind: 'GUEST'; name: string } | { kind: 'LIST' };

/** The existing guests' email and phone keys, each with the guest's name for "Already on your list: …". */
export function guestKeys(guests: readonly { email: string | null; phone: string | null; name: string }[]): Map<string, string> {
  const keys = new Map<string, string>();
  for (const guest of guests) {
    if (guest.email !== null && guest.email.trim() !== '') keys.set(emailKey(guest.email), guest.name);
    if (guest.phone !== null && guest.phone.trim() !== '') keys.set(phoneKey(guest.phone), guest.name);
  }
  return keys;
}

/** First name is the only required value. */
export function nameError(firstName: string, lastName: string): 'REQUIRED' | 'TOO_LONG' | undefined {
  if (firstName.trim() === '') return 'REQUIRED';
  if (firstName.trim().length > NAME_MAX || lastName.trim().length > NAME_MAX) return 'TOO_LONG';
  return undefined;
}

/** The request's people, each with the preset (side, relation, tags). */
export function toSoloGuests(people: readonly BatchPerson[], preset: GroupPreset): NewGuest[] {
  const shared = presetFields(preset);
  return people.map((person) => {
    const guest: NewGuest = { firstName: person.firstName.trim(), ...shared };
    if (person.lastName.trim() !== '') guest.lastName = person.lastName.trim();
    if (person.email !== '') guest.email = person.email;
    if (person.phone !== '') guest.phone = person.phone;
    return guest;
  });
}

/** A field error from the API (`/guests/<i>/<field>`, i counting the people sent) as a row and field. */
export function pointerTarget(pointer: string, people: readonly BatchPerson[]): { id: string; field: BatchField } | undefined {
  const [, list, index, field] = pointer.split('/');
  if (list !== 'guests' || index === undefined || !/^[0-9]+$/.test(index)) return undefined;
  const person = people[Number(index)];
  if (person === undefined || !(BATCH_FIELDS as readonly string[]).includes(field ?? '')) return undefined;
  return { id: person.id, field: field as BatchField };
}
