// "Add several guests" (D-119 part c, UX.md §6.5d): people typed by hand, a row each, every row its
// own solo guest with its own invitation. Rows, pasting a list, the duplicate warnings and the
// people sent. Pure functions, unit tested.
import { type BatchField, type BatchPerson, type Duplicate, emailKey, nameError, phoneKey } from '../batch/batch';
import { normalizeEmail, splitName, toE164 } from '../contacts/contacts';
import { NAME_MAX } from '../guestForms';

/** A row as typed ('' = empty). */
export interface EnteredRow {
  id: string;
  firstName: string;
  lastName: string;
  email: string;
  phone: string;
}

export const STARTING_ROWS = 3;

/** Row ids are unique for the page's life (never reused after a row is removed). */
export function rowIds(): () => string {
  let next = 0;
  return () => `row-${String(next++)}`;
}

export const emptyRow = (id: string): EnteredRow => ({ id, firstName: '', lastName: '', email: '', phone: '' });

export const isBlank = (row: EnteredRow) => row.firstName.trim() === '' && row.lastName.trim() === '' && row.email.trim() === '' && row.phone.trim() === '';

type Person = Omit<EnteredRow, 'id'>;

/**
 * A pasted list, one person a line: "Dana Levi" (first word the first name, the rest the last), or
 * columns copied from a spreadsheet (first name, last name, email, phone, separated by tabs).
 * Undefined for a single line, which is pasted as usual.
 */
export function parsePastedPeople(text: string): Person[] | undefined {
  const lines = text
    .split(/\r\n|\r|\n/)
    .map((line) => line.trim())
    .filter((line) => line !== '');
  if (lines.length < 2) return undefined;
  return lines.map((line) => {
    if (line.includes('\t')) {
      const [firstName = '', lastName = '', email = '', phone = ''] = line.split('\t').map((cell) => cell.trim());
      return { firstName: firstName.slice(0, NAME_MAX), lastName: lastName.slice(0, NAME_MAX), email, phone };
    }
    const { firstName, lastName } = splitName(line);
    return { firstName: firstName.slice(0, NAME_MAX), lastName: lastName.slice(0, NAME_MAX), email: '', phone: '' };
  });
}

/**
 * Puts pasted people into the rows from `index` on: into that row and the blank rows after it,
 * then into new rows. Rows that already hold someone are kept and skipped.
 */
export function fillFromPaste(rows: readonly EnteredRow[], index: number, people: readonly Person[], newId: () => string): EnteredRow[] {
  const next = [...rows];
  let at = index;
  for (const person of people) {
    while (at < next.length && at !== index && !isBlank(next[at] as EnteredRow)) at++;
    const row = next[at];
    // The row pasted into keeps an email or phone already typed there.
    next[at] =
      row === undefined
        ? { id: newId(), ...person }
        : { id: row.id, firstName: person.firstName, lastName: person.lastName, email: person.email === '' ? row.email : person.email, phone: person.phone === '' ? row.phone : person.phone };
    at++;
  }
  return next;
}

/** The row's email and phone as the API takes them, or undefined where what was typed isn't one. */
function contactOf(row: EnteredRow, countryCode: string | undefined) {
  const email = row.email.trim() === '' ? '' : normalizeEmail(row.email);
  const phone = row.phone.trim() === '' ? '' : toE164(row.phone, countryCode);
  return { email, phone };
}

/** A filled row's problems as field error codes (blank rows are skipped, never an error). */
export function rowErrors(row: EnteredRow, countryCode: string | undefined): Partial<Record<BatchField, string>> {
  if (isBlank(row)) return {};
  const errors: Partial<Record<BatchField, string>> = {};
  const name = nameError(row.firstName, row.lastName);
  if (name === 'REQUIRED') errors.firstName = name;
  else if (name === 'TOO_LONG') errors[row.firstName.trim().length > NAME_MAX ? 'firstName' : 'lastName'] = name;
  const { email, phone } = contactOf(row, countryCode);
  if (email === undefined) errors.email = 'INVALID_EMAIL';
  if (phone === undefined) errors.phone = 'INVALID_PHONE';
  return errors;
}

/**
 * Rows whose email or phone matches a guest already on the list (or an earlier row), as in "Add
 * from contacts". A warning only: what was typed by hand is still added.
 */
export function enteredDuplicates(rows: readonly EnteredRow[], existing: ReadonlyMap<string, string>, countryCode: string | undefined): Map<string, Duplicate> {
  const seen = new Set<string>();
  const found = new Map<string, Duplicate>();
  for (const row of rows) {
    const { email, phone } = contactOf(row, countryCode);
    const keys = [email === undefined || email === '' ? undefined : emailKey(email), phone === undefined || phone === '' ? undefined : phoneKey(phone)].filter(
      (key): key is string => key !== undefined,
    );
    const guest = keys.map((key) => existing.get(key)).find((name) => name !== undefined);
    if (guest !== undefined) found.set(row.id, { kind: 'GUEST', name: guest });
    else if (keys.some((key) => seen.has(key))) found.set(row.id, { kind: 'LIST' });
    keys.forEach((key) => seen.add(key));
  }
  return found;
}

/** The people to send: the filled rows, in order, email and phone normalized. Call after `rowErrors` found none. */
export function toBatchPeople(rows: readonly EnteredRow[], countryCode: string | undefined): BatchPerson[] {
  return rows
    .filter((row) => !isBlank(row))
    .map((row) => {
      const { email, phone } = contactOf(row, countryCode);
      return { id: row.id, firstName: row.firstName.trim(), lastName: row.lastName.trim(), email: email ?? '', phone: phone ?? '' };
    });
}
