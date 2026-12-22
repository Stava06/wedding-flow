/// <reference types="node" />
// Seeds a realistic, SYNTHETIC demo wedding into a LOCAL WeddingFlow stack, through the public REST
// API only (/api/v1 and /api/v1/public/rsvp), signed in through the real BFF login: every
// invariant, domain event, rate limit and audit entry runs exactly as when a person uses the app.
//
//   pnpm --dir web seed:demo            create the demo wedding, or complete it (idempotent)
//   pnpm --dir web seed:demo --reset    delete the demo wedding, then create it again
//   pnpm --dir web seed:demo --delete   delete the demo wedding only
//
// What it builds (infra/seed/README.md): "Demo wedding: Maya & Daniel", owned by the seed user
// alice.seed@example.test, with about 120 guests in families, couples and solo guests (D-112), a
// family with personal RSVP links (D-106), per-person plus-ones, six tags, RSVPs (about 70 %
// attending, 15 % declined, 15 % no answer) saved through the guests' own RSVP links, a venue
// (stage, dance floor, bar, entrance), 12 tables with about half the attending guests seated, one
// keep-apart rule and one pin for the AI seating assistant.
// TODO(D-116): guest relations (side, relation, closeness, links) are on the open PR #106
// (feat/guest-relations). Once it merges, set them here too (infra/seed/README.md).
//
// Synthetic only (CLAUDE.md): every name is invented, every email is on the reserved .example
// domain, and no phone numbers are set. Dev only: it refuses any origin that is not this machine.
// Needs Node 26 (type stripping), docker compose (to create the Keycloak user) and no packages.
// Only erasable TypeScript syntax here, as in check-i18n.ts.
import { execFileSync } from 'node:child_process';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

// ---------- configuration ----------

const OWNER_EMAIL = 'alice.seed@example.test';
/** The documented throwaway password of the seed user (README "Run the full stack"), local only. */
const OWNER_PASSWORD = 'seed-alice-local-stack-only';
const WEDDING_NAME = 'Demo wedding: Maya & Daniel';
const LOCAL_HOSTS = new Set(['localhost', '127.0.0.1', '[::1]']);

const args = new Set(process.argv.slice(2));
for (const arg of args) {
  if (!['--reset', '--delete', '--help'].includes(arg)) fail(`unknown option ${arg} (use --reset, --delete or --help)`);
}
if (args.has('--help')) {
  console.log('usage: pnpm --dir web seed:demo [--reset | --delete]   (WF_DEMO_URL or WF_STACK_PORT pick the local stack)');
  process.exit(0);
}

const STACK_URL = new URL(process.env.WF_DEMO_URL ?? `http://localhost:${process.env.WF_STACK_PORT ?? '8088'}`);
if (!LOCAL_HOSTS.has(STACK_URL.hostname) || STACK_URL.protocol !== 'http:') {
  fail(`refusing ${STACK_URL.origin}: the demo seed runs only against a local stack (http://localhost:<port>)`);
}
const ORIGIN = STACK_URL.origin;

function log(message: string): void {
  console.log(`seed-demo: ${message}`);
}
function fail(message: string): never {
  console.error(`seed-demo: ${message}`);
  process.exit(1);
}

// ---------- HTTP with a cookie jar (the BFF session and the CSRF cookie) ----------

/** Cookies by name. Every request goes to this machine (checked above and on every redirect). */
const jar = new Map<string, string>();

function storeCookies(response: Response): void {
  for (const header of response.headers.getSetCookie()) {
    const pair = header.split(';', 1)[0] ?? '';
    const eq = pair.indexOf('=');
    if (eq <= 0) continue;
    const name = pair.slice(0, eq).trim();
    const value = pair.slice(eq + 1).trim();
    if (value === '' || /max-age=0/i.test(header)) jar.delete(name);
    else jar.set(name, value);
  }
}

function cookieHeader(): string {
  return [...jar].map(([name, value]) => `${name}=${value}`).join('; ');
}

function assertLocal(url: string): URL {
  const parsed = new URL(url, ORIGIN);
  if (!LOCAL_HOSTS.has(parsed.hostname)) fail(`refusing to follow a redirect off this machine: ${parsed.origin}`);
  return parsed;
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

/** Tries per request while the app answers 429; the last 429 goes back to the caller, which fails. */
const RATE_LIMIT_ATTEMPTS = 20;

/** `Retry-After` in seconds (integer ≥ 1 by the contract), defensively 1 when missing or not a number, at most 120. */
function retryAfterSeconds(response: Response): number {
  const seconds = Number(response.headers.get('Retry-After'));
  return Math.min(Number.isFinite(seconds) && seconds >= 1 ? seconds : 1, 120);
}

/** Sends, and on 429 (the app's rate limits, API.md §A8) waits `Retry-After` and sends again, a bounded number of times. */
async function withRateLimitRetry(target: URL, send: () => Promise<Response>): Promise<Response> {
  for (let attempt = 1; ; attempt++) {
    const response = await send();
    if (response.status !== 429 || attempt >= RATE_LIMIT_ATTEMPTS) return response;
    const wait = retryAfterSeconds(response);
    log(`rate limited on ${target.pathname}, waiting ${wait} s`);
    await response.body?.cancel();
    await sleep(wait * 1000);
  }
}

/** One request without following redirects; waits and retries on 429. */
async function raw(url: string, init: RequestInit = {}): Promise<Response> {
  const target = assertLocal(url);
  return withRateLimitRetry(target, async () => {
    const headers = new Headers(init.headers);
    if (jar.size > 0) headers.set('Cookie', cookieHeader());
    const response = await fetch(target, { ...init, headers, redirect: 'manual' });
    storeCookies(response);
    return response;
  });
}

type Json = Record<string, unknown>;

/** The signed-in API: JSON in and out, the CSRF double submit, fails on anything but 2xx. */
async function api<T = Json>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' };
  const xsrf = jar.get('__Host-XSRF-TOKEN');
  if (xsrf !== undefined && method !== 'GET') headers['X-XSRF-TOKEN'] = xsrf;
  // PATCH is a JSON merge patch (API.md §A2).
  if (body !== undefined) headers['Content-Type'] = method === 'PATCH' ? 'application/merge-patch+json' : 'application/json';
  const response = await raw(`${ORIGIN}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  if (response.status < 200 || response.status > 299) fail(`${method} ${path} → HTTP ${response.status}: ${text.slice(0, 500)}`);
  return (text === '' ? undefined : JSON.parse(text)) as T;
}

/** The public RSVP API with an invitation token (a household's or one adult's link). */
async function publicRsvp<T = RsvpPage>(token: string, method: 'GET' | 'PUT', body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json', Authorization: `Invitation ${token}` };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  // No session cookie (a guest has none), no redirect followed (a 3xx fails below), 429 retried a bounded number of times.
  const target = assertLocal(`${ORIGIN}/api/v1/public/rsvp`);
  const response = await withRateLimitRetry(target, () =>
    fetch(target, { method, headers, body: body === undefined ? undefined : JSON.stringify(body), redirect: 'manual' }),
  );
  const text = await response.text();
  if (!response.ok) fail(`${method} /api/v1/public/rsvp → HTTP ${response.status}: ${text.slice(0, 500)}`);
  return JSON.parse(text) as T;
}

// ---------- sign-in through the BFF (as infra/seed/seed.sh does with curl) ----------

async function login(email: string, password: string): Promise<void> {
  jar.clear();
  let response = await raw(`${ORIGIN}/oauth2/authorization/keycloak`);
  const authUrl = new URL(response.headers.get('location') ?? '', ORIGIN).href;
  await response.body?.cancel();
  if (!authUrl.includes('/protocol/openid-connect/auth?')) fail(`the login start did not redirect to Keycloak (${authUrl})`);

  response = await raw(authUrl);
  const page = await response.text();
  const action = /action="([^"]*login-actions\/authenticate[^"]*)"/.exec(page)?.[1]?.replaceAll('&amp;', '&');
  if (action === undefined) fail('no Keycloak login form');

  response = await raw(action, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ username: email, password, credentialId: '' }).toString(),
  });
  const callback = new URL(response.headers.get('location') ?? '', action).href;
  await response.body?.cancel();
  if (!callback.startsWith(`${ORIGIN}/login/oauth2/code/keycloak?`)) {
    fail(`Keycloak did not accept the sign-in of ${email} (next: ${callback.split('?')[0] ?? ''})`);
  }

  response = await raw(callback);
  const landing = new URL(response.headers.get('location') ?? '', callback).href;
  await response.body?.cancel();
  if (landing !== `${ORIGIN}/app`) fail(`the BFF callback did not end at /app (${landing.split('?')[0] ?? ''})`);
  await api('GET', '/api/v1/users/me'); // also sets the __Host-XSRF-TOKEN cookie
}

/** Creates the seed user in the stack's Keycloak (or sets its password again) with the existing script. */
function ensureOwnerAccount(): void {
  const repo = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
  log(`making sure ${OWNER_EMAIL} exists in Keycloak (infra/seed/create-user.sh)`);
  try {
    execFileSync(join(repo, 'infra/seed/create-user.sh'), [OWNER_EMAIL, 'Alice', 'Seed'], {
      cwd: repo,
      stdio: ['ignore', 'ignore', 'inherit'],
      env: { ...process.env, WF_TEST_PASSWORD: OWNER_PASSWORD, WF_SIGNIN_URL: ORIGIN },
    });
  } catch {
    fail('infra/seed/create-user.sh failed: is the stack up (docker compose --profile stack up -d --wait)?');
  }
}

// ---------- API shapes used here (contracts/openapi.yaml) ----------

type AgeGroup = 'ADULT' | 'CHILD' | 'INFANT';
type Page<T> = { items: T[]; page: number; size: number; totalItems: number };
type Me = { weddings: { id: string; displayName: string; role: string }[] };
type Tag = { id: string; name: string };
type MealOption = { id: string; name: string };
type Household = { id: string; displayName: string; plusOneAllowance: number; memberCount: number };
type Member = {
  id: string;
  firstName: string;
  lastName: string | null;
  ageGroup: AgeGroup;
  needsSeat: boolean;
  origin: 'MANUAL' | 'IMPORT' | 'PLUS_ONE';
  rsvp: { attending: boolean } | null;
};
type HouseholdDetail = Household & { members: Member[] };
type Invitation = {
  id: string;
  householdId: string;
  personalLinks: boolean;
  personalInvitations: { guestId: string; firstName: string }[];
};
type RsvpPage = {
  rsvpVersion: number;
  scope: 'HOUSEHOLD' | 'PERSONAL';
  members: { guestId: string; firstName: string; origin: string; answer: unknown }[];
};
type SeatingTable = { id: string; number: number; assignments: { guestId: string }[] };
type VenueItem = { id: string; kind: string };
type SeatingPlan = { tables: SeatingTable[]; venueItems: VenueItem[]; guests: { guestId: string; tableId: string | null }[] };
type Preferences = { version: number; instructions: string | null; rules: unknown[]; pins: unknown[] };

// ---------- the demo data (all invented) ----------

const TAGS = ['School friends', 'Work', 'Army', 'Neighbors', "Bride's family", "Groom's family"] as const;
type TagName = (typeof TAGS)[number];
const MEALS = ['Meat', 'Fish', 'Vegetarian'] as const;
type Meal = (typeof MEALS)[number];

type Answer = 'yes' | 'no' | 'none';
type DemoGuest = {
  first: string;
  last?: string;
  age?: AgeGroup;
  /** An infant who takes a seat of their own (D-19). */
  needsSeat?: boolean;
  email?: string;
  /** Plus-ones this person may bring (D-106). */
  plusOnes?: number;
  /** A plus-one this person names in the RSVP ("+1"); attends with them. */
  bring?: { first: string; last: string; meal?: Meal };
  /** Overrides the household's answer for this person (only 'no' within an attending household). */
  answer?: Answer;
  meal?: Meal;
  diet?: string;
};
type DemoHousehold = {
  /** Absent for a solo guest: the app names it "First Last" (D-112). */
  name?: string;
  tags: TagName[];
  answer: Answer;
  guests: DemoGuest[];
  email?: string;
  /** The household's own plus-one pool (RSVP-4). */
  pool?: number;
  /** "Each adult answers separately" (D-106): answers go through each adult's personal link. */
  personalLinks?: boolean;
  /** The table number (1–12) its attending members sit at; absent = unseated. */
  table?: number;
};

const H: DemoHousehold[] = [
  // The couple, at the couple's table.
  { name: 'Maya & Daniel', tags: [], answer: 'yes', table: 1, email: 'maya.daniel@demo.example',
    guests: [{ first: 'Maya', last: 'Whitaker' }, { first: 'Daniel', last: 'Levi', meal: 'Fish' }] },

  // Bride's family.
  { name: 'The Whitaker family', tags: ["Bride's family"], answer: 'yes', personalLinks: true, email: 'whitaker.family@demo.example',
    guests: [
      { first: 'Richard', last: 'Whitaker', email: 'richard.whitaker@demo.example', plusOnes: 1, bring: { first: 'Patricia', last: 'Moore' } },
      { first: 'Helen', last: 'Whitaker', email: 'helen.whitaker@demo.example', diet: 'vegetarian', meal: 'Vegetarian' },
      { first: 'Oliver', last: 'Whitaker', email: 'oliver.whitaker@demo.example', plusOnes: 1 },
      { first: 'Charlotte', last: 'Whitaker', email: 'charlotte.whitaker@demo.example', answer: 'no' },
      { first: 'Henry', last: 'Whitaker', email: 'henry.whitaker@demo.example', answer: 'none' },
    ] },
  { name: 'Rose and Walter Whitaker', tags: ["Bride's family"], answer: 'yes', table: 2,
    guests: [{ first: 'Rose', last: 'Whitaker', diet: 'gluten-free' }, { first: 'Walter', last: 'Whitaker', meal: 'Fish' }] },
  { name: 'The Harrington family', tags: ["Bride's family"], answer: 'yes', table: 2, email: 'harrington@demo.example',
    guests: [
      { first: 'Robert', last: 'Harrington' }, { first: 'Elaine', last: 'Harrington', meal: 'Fish' },
      { first: 'Lucas', last: 'Harrington', age: 'CHILD' }, { first: 'Mia', last: 'Harrington', age: 'CHILD', diet: 'no nuts' },
      { first: 'Ava', last: 'Harrington', age: 'INFANT' },
    ] },
  { name: 'The Brennan family', tags: ["Bride's family"], answer: 'yes', table: 2, email: 'brennan@demo.example',
    guests: [
      { first: 'Sean', last: 'Brennan' }, { first: 'Claire', last: 'Brennan', diet: 'vegetarian', meal: 'Vegetarian' },
      { first: 'Noah', last: 'Brennan', age: 'CHILD' }, { first: 'Ella', last: 'Brennan', age: 'INFANT', needsSeat: true },
    ] },
  { tags: ["Bride's family"], answer: 'yes',
    guests: [{ first: 'Judith', last: 'Whitaker', email: 'judith.whitaker@demo.example', plusOnes: 1, bring: { first: 'Martin', last: 'Hale', meal: 'Fish' } }] },
  { name: 'The Moores', tags: ["Bride's family"], answer: 'none', guests: [{ first: 'Patrick', last: 'Moore' }, { first: 'Fiona', last: 'Moore' }] },
  { name: 'The Sullivan family', tags: ["Bride's family"], answer: 'yes', email: 'sullivan@demo.example',
    guests: [
      { first: 'Kevin', last: 'Sullivan' }, { first: 'Megan', last: 'Sullivan', meal: 'Fish' }, { first: 'Cara', last: 'Sullivan', answer: 'no' },
      { first: 'Aoife', last: 'Sullivan', age: 'CHILD' }, { first: 'Liam', last: 'Sullivan', age: 'CHILD' }, { first: 'Rory', last: 'Sullivan', age: 'CHILD' },
    ] },
  { name: 'Frank and Dolores Whitaker', tags: ["Bride's family"], answer: 'no', guests: [{ first: 'Frank', last: 'Whitaker' }, { first: 'Dolores', last: 'Whitaker' }] },

  // Groom's family (some in Hebrew, to show right-to-left names).
  { name: 'משפחת לוי', tags: ["Groom's family"], answer: 'yes', table: 3, email: 'levi.family@demo.example',
    guests: [
      { first: 'אבי', last: 'לוי' }, { first: 'רונית', last: 'לוי', diet: 'vegetarian', meal: 'Vegetarian' },
      { first: 'נועה', last: 'לוי' }, { first: 'איתי', last: 'לוי', age: 'CHILD' },
    ] },
  { name: 'משפחת כהן', tags: ["Groom's family"], answer: 'yes', table: 3,
    guests: [
      { first: 'דוד', last: 'כהן' }, { first: 'מיכל', last: 'כהן', meal: 'Fish' },
      { first: 'יעל', last: 'כהן', age: 'CHILD' }, { first: 'עומר', last: 'כהן', age: 'INFANT' },
    ] },
  { tags: ["Groom's family"], answer: 'yes', table: 3, guests: [{ first: 'חנה', last: 'לוי' }] },
  { name: 'Ruth and Samuel Mizrahi', tags: ["Groom's family"], answer: 'yes', table: 3,
    guests: [{ first: 'Ruth', last: 'Mizrahi', diet: 'gluten-free' }, { first: 'Samuel', last: 'Mizrahi' }] },
  { name: 'The Navarro family', tags: ["Groom's family"], answer: 'yes', email: 'navarro@demo.example',
    guests: [
      { first: 'Carlos', last: 'Navarro' }, { first: 'Lucia', last: 'Navarro', meal: 'Fish' }, { first: 'Elena', last: 'Navarro', answer: 'no' },
      { first: 'Mateo', last: 'Navarro', age: 'CHILD' }, { first: 'Sofia', last: 'Navarro', age: 'CHILD' }, { first: 'Diego', last: 'Navarro', age: 'CHILD' },
    ] },
  { tags: ["Groom's family"], answer: 'no', guests: [{ first: 'שירה', last: 'בן-דוד', plusOnes: 1 }] },
  { name: 'The Okafor family', tags: ["Groom's family"], answer: 'none',
    guests: [{ first: 'Emeka', last: 'Okafor' }, { first: 'Grace', last: 'Okafor' }, { first: 'Chidi', last: 'Okafor', age: 'CHILD' }] },
  { name: 'משפחת אזולאי', tags: ["Groom's family"], answer: 'yes',
    guests: [
      { first: 'משה', last: 'אזולאי' }, { first: 'אסתר', last: 'אזולאי', meal: 'Fish' },
      { first: 'אליה', last: 'אזולאי', age: 'CHILD' }, { first: 'ליה', last: 'אזולאי', age: 'CHILD' },
    ] },

  // School friends.
  { tags: ['School friends'], answer: 'yes', guests: [{ first: 'Jonah', last: 'Price', plusOnes: 1, bring: { first: 'Lena', last: 'Fischer', meal: 'Vegetarian' } }] },
  { tags: ['School friends'], answer: 'yes', guests: [{ first: 'Ethan', last: 'Cole' }] },
  { name: 'Amelia and Noah Grant', tags: ['School friends'], answer: 'yes', table: 4, guests: [{ first: 'Amelia', last: 'Grant' }, { first: 'Noah', last: 'Grant' }] },
  { tags: ['School friends'], answer: 'yes', table: 4, guests: [{ first: 'Isla', last: 'Turner', plusOnes: 1, bring: { first: 'Ben', last: 'Carter' } }] },
  { name: 'Leo and Hannah Brooks', tags: ['School friends'], answer: 'yes', table: 4,
    guests: [{ first: 'Leo', last: 'Brooks' }, { first: 'Hannah', last: 'Brooks', diet: 'vegan', meal: 'Vegetarian' }] },
  { tags: ['School friends'], answer: 'yes', table: 4, guests: [{ first: 'Tom', last: 'Walsh' }] },
  { tags: ['School friends'], answer: 'yes', guests: [{ first: 'Chloe', last: 'Adams', diet: 'vegetarian', meal: 'Vegetarian' }] },
  { tags: ['School friends'], answer: 'no', guests: [{ first: 'Ryan', last: 'Mitchell' }] },
  { name: 'Zoe and Max Fletcher', tags: ['School friends'], answer: 'none', guests: [{ first: 'Zoe', last: 'Fletcher' }, { first: 'Max', last: 'Fletcher' }] },
  { tags: ['School friends'], answer: 'no', guests: [{ first: 'Grace', last: 'Kim', plusOnes: 1 }] },
  { tags: ['School friends'], answer: 'yes', guests: [{ first: 'Sophie', last: 'Laurent', plusOnes: 1, bring: { first: 'Theo', last: 'Martin' } }] },
  { tags: ['School friends'], answer: 'none', guests: [{ first: 'Adrian', last: 'Ortiz' }] },

  // Work.
  { tags: ['Work'], answer: 'yes', table: 5, guests: [{ first: 'Priya', last: 'Sharma', diet: 'vegetarian', meal: 'Vegetarian' }] },
  { name: 'Marcus and Nadia Reed', tags: ['Work'], answer: 'yes', table: 5, guests: [{ first: 'Marcus', last: 'Reed' }, { first: 'Nadia', last: 'Reed', meal: 'Fish' }] },
  { tags: ['Work'], answer: 'yes', table: 5, guests: [{ first: 'Owen', last: 'Hughes', plusOnes: 1, bring: { first: 'Sara', last: 'Lind', meal: 'Fish' } }] },
  { tags: ['Work'], answer: 'yes', table: 5, guests: [{ first: 'Fatima', last: 'Haddad', diet: 'gluten-free' }] },
  { tags: ['Work'], answer: 'yes', table: 5, guests: [{ first: 'Nora', last: 'Quinn' }] },
  { tags: ['Work'], answer: 'no', guests: [{ first: 'Lucas', last: 'Moreau' }] },
  { name: 'Ivy Chen and Sam Patel', tags: ['Work'], answer: 'yes', guests: [{ first: 'Ivy', last: 'Chen' }, { first: 'Sam', last: 'Patel', diet: 'vegetarian', meal: 'Vegetarian' }] },
  { tags: ['Work'], answer: 'none', guests: [{ first: 'Hiro', last: 'Tanaka' }] },
  { tags: ['Work'], answer: 'no', guests: [{ first: 'Bella', last: 'Russo' }] },
  { name: 'The Peterson family', tags: ['Work'], answer: 'yes', email: 'peterson@demo.example',
    guests: [
      { first: 'Karl', last: 'Peterson' }, { first: 'Anna', last: 'Peterson' },
      { first: 'Erik', last: 'Peterson', age: 'CHILD' }, { first: 'Freya', last: 'Peterson', age: 'CHILD' },
    ] },
  { tags: ['Work'], answer: 'none', guests: [{ first: 'Rachel', last: 'Stein' }] },
  { name: 'Victor and Mei Lin', tags: ['Work'], answer: 'none', guests: [{ first: 'Victor', last: 'Lin' }, { first: 'Mei', last: 'Lin' }] },

  // Army (the groom's friends).
  { tags: ['Army'], answer: 'yes', table: 6, guests: [{ first: 'יונתן', last: 'שלום', plusOnes: 1, bring: { first: 'טל', last: 'רז' } }] },
  { tags: ['Army'], answer: 'yes', table: 6, guests: [{ first: 'עידו', last: 'פרץ' }] },
  { name: 'Gal and Noa Segal', tags: ['Army'], answer: 'yes', table: 6, guests: [{ first: 'Gal', last: 'Segal' }, { first: 'Noa', last: 'Segal', meal: 'Fish' }] },
  { tags: ['Army'], answer: 'yes', table: 6, guests: [{ first: 'אורי', last: 'ברק' }] },
  { tags: ['Army'], answer: 'yes', table: 6, guests: [{ first: 'Nadav', last: 'Katz' }] },
  { name: 'Amit and Dana Friedman', tags: ['Army'], answer: 'no', guests: [{ first: 'Amit', last: 'Friedman' }, { first: 'Dana', last: 'Friedman' }] },
  { tags: ['Army'], answer: 'none', guests: [{ first: 'רועי', last: 'גולן', plusOnes: 1 }] },
  { tags: ['Army'], answer: 'no', guests: [{ first: 'Eitan', last: 'Shapiro' }] },
  { name: 'Lior and Keren Ashkenazi', tags: ['Army'], answer: 'yes', guests: [{ first: 'Lior', last: 'Ashkenazi' }, { first: 'Keren', last: 'Ashkenazi', diet: 'vegetarian', meal: 'Vegetarian' }] },

  // Neighbors.
  { name: 'The Dawson family', tags: ['Neighbors'], answer: 'yes', email: 'dawson@demo.example',
    guests: [
      { first: 'Mike', last: 'Dawson' }, { first: 'Laura', last: 'Dawson' },
      { first: 'Ben', last: 'Dawson', age: 'CHILD' }, { first: 'Lily', last: 'Dawson', age: 'CHILD' }, { first: 'Jack', last: 'Dawson', age: 'CHILD' },
    ] },
  { name: 'Jorge and Pilar Alvarez', tags: ['Neighbors'], answer: 'no', guests: [{ first: 'Jorge', last: 'Alvarez' }, { first: 'Pilar', last: 'Alvarez' }] },
  { tags: ['Neighbors'], answer: 'no', guests: [{ first: 'Edith', last: 'Collins' }] },
  { name: 'The Novak family', tags: ['Neighbors'], answer: 'yes', pool: 1,
    guests: [{ first: 'Pavel', last: 'Novak' }, { first: 'Jana', last: 'Novak' }, { first: 'Tomas', last: 'Novak', answer: 'no' }] },
  { tags: ['Neighbors'], answer: 'none', guests: [{ first: 'Wendy', last: 'Park' }] },
  { name: 'The Beckett family', tags: ['Neighbors'], answer: 'none',
    guests: [{ first: 'Paul', last: 'Beckett' }, { first: 'Sarah', last: 'Beckett' }, { first: 'Evie', last: 'Beckett', age: 'CHILD' }] },
];

/** The household's name as the app stores it: a solo guest's is "First Last" (D-112). */
function householdName(h: DemoHousehold): string {
  if (h.name !== undefined) return h.name;
  const [only] = h.guests;
  if (only === undefined || h.guests.length !== 1) throw new Error('a household without a name needs exactly one guest');
  return [only.first, only.last].filter(Boolean).join(' ');
}

/** The venue (plan units on the map's 20-unit grid) and 12 tables: number, shape, size, place, turn (D-108). */
const VENUE = [
  { kind: 'STAGE', label: 'Stage', posX: 600, posY: 0, width: 400, height: 150, rotation: 0 },
  { kind: 'DANCE_FLOOR', label: 'Dance floor', posX: 600, posY: 320, width: 400, height: 360, rotation: 0 },
  { kind: 'BAR', label: 'Bar', posX: 1420, posY: 260, width: 300, height: 100, rotation: 90 },
  { kind: 'ENTRANCE', label: 'Entrance', posX: 700, posY: 1150, width: 200, height: 50, rotation: 0 },
] as const;
const TABLES = [
  { number: 1, shape: 'RECT', capacity: 6, posX: 740, posY: 180, rotation: 0, coupleTable: true },
  { number: 2, shape: 'ROUND', capacity: 10, posX: 380, posY: 180, rotation: 0 },
  { number: 3, shape: 'ROUND', capacity: 10, posX: 1080, posY: 180, rotation: 0 },
  { number: 4, shape: 'ROUND', capacity: 8, posX: 120, posY: 420, rotation: 0 },
  { number: 5, shape: 'RECT', capacity: 12, posX: 330, posY: 480, rotation: 90 },
  { number: 6, shape: 'ROUND', capacity: 10, posX: 1100, posY: 460, rotation: 0 },
  { number: 7, shape: 'RECT', capacity: 12, posX: 1300, posY: 640, rotation: 90 },
  { number: 8, shape: 'ROUND', capacity: 8, posX: 120, posY: 760, rotation: 0 },
  { number: 9, shape: 'ROUND', capacity: 10, posX: 360, posY: 820, rotation: 0 },
  { number: 10, shape: 'ROUND', capacity: 10, posX: 1080, posY: 820, rotation: 0 },
  { number: 11, shape: 'RECT', capacity: 10, posX: 1320, posY: 960, rotation: 30 },
  { number: 12, shape: 'ROUND', capacity: 8, posX: 640, posY: 820, rotation: 0 },
] as const;
const AI_INSTRUCTIONS = 'Seat families with small children close to the dance floor. Keep work friends together where possible.';
/** The keep-apart rule's two households, and the household pinned near the dance floor. */
const APART: [string, string] = ['Jonah Price', 'Ethan Cole'];
const PINNED_NEAR_DANCE_FLOOR = 'The Navarro family';

// ---------- the steps ----------

async function findWedding(): Promise<string | undefined> {
  const me = await api<Me>('GET', '/api/v1/users/me');
  return me.weddings.find((w) => w.displayName === WEDDING_NAME && w.role === 'OWNER')?.id;
}

async function deleteWedding(id: string): Promise<void> {
  await api('POST', `/api/v1/weddings/${id}/deletion`, { confirmName: WEDDING_NAME });
  log(`deleted the demo wedding (${id})`);
}

function isoDate(daysAhead: number): string {
  return new Date(Date.now() + daysAhead * 86_400_000).toISOString().slice(0, 10);
}

async function ensureWedding(): Promise<string> {
  const existing = await findWedding();
  if (existing !== undefined) {
    log(`the demo wedding exists (${existing}); completing what is missing`);
    return existing;
  }
  const wedding = await api<{ id: string }>('POST', '/api/v1/weddings', {
    displayName: WEDDING_NAME,
    partner1Name: 'Maya Whitaker',
    partner2Name: 'Daniel Levi',
    eventDate: isoDate(200),
    startTime: '18:30',
    timeZone: 'Asia/Jerusalem',
    currency: 'ILS',
    locale: 'en',
    venueName: 'Olive Grove Gardens',
    venueAddress: '12 Example Street, Demo Town',
    contactEmail: 'maya.daniel@demo.example',
    expectedGuestCount: 120,
    rsvpDeadline: isoDate(170),
    invitationMessage: 'We would love to celebrate with you!',
  });
  log(`created "${WEDDING_NAME}" (${wedding.id})`);
  return wedding.id;
}

async function ensureMeals(w: string): Promise<Map<Meal, string>> {
  const existing = await api<MealOption[]>('GET', `/api/v1/weddings/${w}/meal-options`);
  for (const name of MEALS) {
    if (!existing.some((m) => m.name === name)) existing.push(await api<MealOption>('POST', `/api/v1/weddings/${w}/meal-options`, { name }));
  }
  return new Map(MEALS.map((name) => [name, existing.find((m) => m.name === name)?.id ?? fail(`meal ${name} missing`)]));
}

async function ensureTags(w: string): Promise<Map<TagName, string>> {
  const existing = await api<Tag[]>('GET', `/api/v1/weddings/${w}/tags`);
  for (const name of TAGS) {
    if (!existing.some((t) => t.name === name)) existing.push(await api<Tag>('POST', `/api/v1/weddings/${w}/tags`, { name }));
  }
  return new Map(TAGS.map((name) => [name, existing.find((t) => t.name === name)?.id ?? fail(`tag ${name} missing`)]));
}

async function allHouseholds(w: string): Promise<Household[]> {
  const all: Household[] = [];
  for (let page = 0; ; page++) {
    const result = await api<Page<Household>>('GET', `/api/v1/weddings/${w}/households?size=100&page=${page}`);
    all.push(...result.items);
    if (all.length >= result.totalItems || result.items.length === 0) return all;
  }
}

/** Creates the households that don't exist yet (matched by name); returns every demo household's id. */
async function ensureHouseholds(w: string, tags: Map<TagName, string>): Promise<Map<DemoHousehold, string>> {
  const byName = new Map((await allHouseholds(w)).map((h) => [h.displayName, h.id]));
  const ids = new Map<DemoHousehold, string>();
  let created = 0;
  for (const h of H) {
    const name = householdName(h);
    let id = byName.get(name);
    if (id === undefined) {
      const detail = await api<HouseholdDetail>('POST', `/api/v1/weddings/${w}/households`, {
        displayName: h.name ?? null,
        contactEmail: h.email ?? null,
        plusOneAllowance: h.pool ?? 0,
        guests: h.guests.map((g) => ({
          firstName: g.first,
          lastName: g.last ?? null,
          ageGroup: g.age ?? 'ADULT',
          ...(g.needsSeat === undefined ? {} : { needsSeat: g.needsSeat }),
          email: g.email ?? null,
          plusOneAllowance: g.plusOnes ?? 0,
          tagIds: h.tags.map((t) => tags.get(t)),
        })),
      });
      id = detail.id;
      created++;
    }
    ids.set(h, id);
  }
  log(created === 0 ? `all ${H.length} households exist` : `created ${created} households (${H.length} in the demo)`);
  return ids;
}

async function invitationOf(w: string, householdId: string): Promise<Invitation> {
  const page = await api<Page<Invitation>>('GET', `/api/v1/weddings/${w}/invitations?householdId=${householdId}`);
  return page.items[0] ?? fail(`no invitation for household ${householdId}`);
}

/** The RSVP token from a revealed link (`<app>/rsvp#<token>`); kept in memory only, never printed. */
function tokenOf(link: { url: string }): string {
  const token = link.url.split('#')[1];
  if (token === undefined || token === '') fail('a revealed link without a token');
  return token;
}

function answerFor(h: DemoHousehold, g: DemoGuest): Answer {
  return g.answer ?? h.answer;
}

function answerInput(g: DemoGuest, guestId: string, attending: boolean, meals: Map<Meal, string>) {
  return attending
    ? { guestId, attending, mealOptionId: meals.get(g.meal ?? 'Meat'), ...(g.diet === undefined ? {} : { dietaryNotes: g.diet }) }
    : { guestId, attending };
}

function plusOneInput(g: DemoGuest, bringerId: string | undefined, meals: Map<Meal, string>) {
  if (g.bring === undefined) return [];
  return [{
    firstName: g.bring.first,
    lastName: g.bring.last,
    ageGroup: 'ADULT',
    attending: true,
    mealOptionId: meals.get(g.bring.meal ?? 'Meat'),
    ...(bringerId === undefined ? {} : { broughtByGuestId: bringerId }),
  }];
}

/** Matches the demo guests to the household's members by first name (unique within a demo household). */
function memberIds(h: DemoHousehold, detail: HouseholdDetail): Map<DemoGuest, Member> {
  const map = new Map<DemoGuest, Member>();
  for (const g of h.guests) {
    const member = detail.members.find((m) => m.origin !== 'PLUS_ONE' && m.firstName === g.first);
    if (member === undefined) fail(`${g.first} is missing from "${householdName(h)}"`);
    map.set(g, member);
  }
  return map;
}

/**
 * Answers the invitations as the guests would: reveals each household's link (or, with personal
 * links on, each adult's own link) and saves the answers through the public RSVP API. A household
 * or person who already answered is left alone, so a second run changes nothing.
 */
async function ensureRsvps(w: string, households: Map<DemoHousehold, string>, meals: Map<Meal, string>): Promise<void> {
  let saved = 0;
  for (const [h, id] of households) {
    if (h.answer === 'none' && h.personalLinks !== true) continue;
    const detail = await api<HouseholdDetail>('GET', `/api/v1/weddings/${w}/households/${id}`);
    const members = memberIds(h, detail);
    const invitation = await invitationOf(w, id);

    if (h.personalLinks === true) {
      if (!invitation.personalLinks) {
        await api('PUT', `/api/v1/weddings/${w}/invitations/${invitation.id}/personal-links`, { enabled: true });
        log(`personal RSVP links switched on for "${householdName(h)}"`);
      }
      for (const g of h.guests) {
        const member = members.get(g);
        if (member === undefined || member.rsvp !== null || answerFor(h, g) === 'none') continue;
        const link = await api<{ url: string }>('POST', `/api/v1/weddings/${w}/invitations/${invitation.id}/personal/${member.id}/link`);
        const token = tokenOf(link);
        const page = await publicRsvp(token, 'GET');
        const attending = answerFor(h, g) === 'yes';
        await publicRsvp(token, 'PUT', {
          rsvpVersion: page.rsvpVersion,
          answers: [answerInput(g, member.id, attending, meals)],
          plusOnes: attending ? plusOneInput(g, undefined, meals) : [],
        });
        saved++;
      }
      continue;
    }

    if (detail.members.some((m) => m.rsvp !== null)) continue;
    const token = tokenOf(await api<{ url: string }>('POST', `/api/v1/weddings/${w}/invitations/${invitation.id}/link`));
    const page = await publicRsvp(token, 'GET');
    const answers = h.guests.map((g) => {
      const member = members.get(g) ?? fail('unreachable');
      return answerInput(g, member.id, answerFor(h, g) === 'yes', meals);
    });
    const plusOnes = h.guests.flatMap((g) => (answerFor(h, g) === 'yes' ? plusOneInput(g, members.get(g)?.id, meals) : []));
    await publicRsvp(token, 'PUT', { rsvpVersion: page.rsvpVersion, answers, plusOnes });
    saved++;
  }
  log(saved === 0 ? 'every planned RSVP is already saved' : `saved ${saved} RSVPs through the guests' links`);
}

async function ensureVenueAndTables(w: string): Promise<SeatingPlan> {
  let plan = await api<SeatingPlan>('GET', `/api/v1/weddings/${w}/seating`);
  if (plan.venueItems.length === 0) {
    for (const item of VENUE) await api('POST', `/api/v1/weddings/${w}/seating/venue-items`, item);
    log(`created the venue: ${VENUE.map((v) => v.label.toLowerCase()).join(', ')}`);
  }
  if (plan.tables.length === 0) {
    for (const table of TABLES) await api('POST', `/api/v1/weddings/${w}/seating/tables`, table);
    log(`created ${TABLES.length} tables (the couple's table is number 1)`);
  }
  plan = await api<SeatingPlan>('GET', `/api/v1/weddings/${w}/seating`);
  return plan;
}

/** Seats each seated household's attending members at its table: adults and children first, then infants (D-111). */
async function ensureSeats(w: string, households: Map<DemoHousehold, string>, plan: SeatingPlan): Promise<void> {
  const tableIds = new Map(plan.tables.map((t) => [t.number, t.id]));
  const seated = new Set(plan.guests.filter((g) => g.tableId !== null).map((g) => g.guestId));
  let count = 0;
  for (const [h, id] of households) {
    if (h.table === undefined) continue;
    const tableId = tableIds.get(h.table);
    if (tableId === undefined) {
      log(`table ${h.table} is gone; "${householdName(h)}" stays unseated`);
      continue;
    }
    const detail = await api<HouseholdDetail>('GET', `/api/v1/weddings/${w}/households/${id}`);
    const attending = detail.members
      .filter((m) => m.rsvp?.attending === true && !seated.has(m.id))
      .sort((a, b) => Number(a.ageGroup === 'INFANT') - Number(b.ageGroup === 'INFANT'));
    for (const m of attending) {
      await api('POST', `/api/v1/weddings/${w}/seating/assignments`, { guestId: m.id, tableId });
      count++;
    }
  }
  log(count === 0 ? 'the planned seats are taken already' : `seated ${count} guests`);
}

async function ensurePreferences(w: string, households: Map<DemoHousehold, string>, plan: SeatingPlan): Promise<void> {
  const prefs = await api<Preferences>('GET', `/api/v1/weddings/${w}/seating/preferences`);
  const idOf = (name: string) => [...households].find(([h]) => householdName(h) === name)?.[1] ?? fail(`no household ${name}`);
  if (prefs.instructions === null) {
    await api('PATCH', `/api/v1/weddings/${w}/seating/preferences`, { instructions: AI_INSTRUCTIONS, version: prefs.version });
  }
  if (prefs.rules.length === 0) {
    await api('POST', `/api/v1/weddings/${w}/seating/rules`, {
      kind: 'APART',
      a: { type: 'HOUSEHOLD', id: idOf(APART[0]) },
      b: { type: 'HOUSEHOLD', id: idOf(APART[1]) },
    });
    log(`AI rule: keep ${APART[0]} and ${APART[1]} apart`);
  }
  if (prefs.pins.length === 0) {
    const danceFloor = plan.venueItems.find((v) => v.kind === 'DANCE_FLOOR') ?? fail('no dance floor');
    await api('POST', `/api/v1/weddings/${w}/seating/pins`, {
      subject: { type: 'HOUSEHOLD', id: idOf(PINNED_NEAR_DANCE_FLOOR) },
      venueItemId: danceFloor.id,
    });
    log(`AI pin: ${PINNED_NEAR_DANCE_FLOOR} near the dance floor`);
  }
}

async function summary(w: string): Promise<void> {
  const households = await allHouseholds(w);
  const statuses = new Map<string, number>();
  let guests = 0;
  let plusOnes = 0;
  let seated = 0;
  for (let page = 0; ; page++) {
    const result = await api<Page<{ rsvpStatus: string; origin: string; seating: string }>>(
      'GET',
      `/api/v1/weddings/${w}/guests?size=100&page=${page}`,
    );
    for (const g of result.items) {
      guests++;
      statuses.set(g.rsvpStatus, (statuses.get(g.rsvpStatus) ?? 0) + 1);
      if (g.origin === 'PLUS_ONE') plusOnes++;
      if (g.seating !== 'UNSEATED') seated++;
    }
    if (result.items.length === 0 || (page + 1) * 100 >= result.totalItems) break;
  }
  const plan = await api<SeatingPlan>('GET', `/api/v1/weddings/${w}/seating`);
  const prefs = await api<Preferences>('GET', `/api/v1/weddings/${w}/seating/preferences`);
  const tags = await api<Tag[]>('GET', `/api/v1/weddings/${w}/tags`);
  const pct = (n: number) => `${Math.round((100 * n) / guests)} %`;
  const attending = statuses.get('ATTENDING') ?? 0;
  const declined = statuses.get('DECLINED') ?? 0;
  const noAnswer = statuses.get('NO_ANSWER') ?? 0;
  log(`done: ${households.length} households, ${guests} guests (${plusOnes} named plus-ones), ${tags.length} tags`);
  log(`RSVP: ${attending} attending (${pct(attending)}), ${declined} declined (${pct(declined)}), ${noAnswer} no answer (${pct(noAnswer)})`);
  log(`seating: ${plan.tables.length} tables, ${plan.venueItems.length} venue items, ${seated} of ${attending} attending guests seated; ${prefs.rules.length} rule, ${prefs.pins.length} pin`);
}

// ---------- main ----------

async function main(): Promise<void> {
  log(`local stack: ${ORIGIN}`);
  const reachable = await fetch(ORIGIN).then((r) => r.ok, () => false);
  if (!reachable) fail(`no stack answers on ${ORIGIN} (docker compose --profile stack up -d --wait)`);
  ensureOwnerAccount();
  await login(OWNER_EMAIL, OWNER_PASSWORD);
  log(`signed in as ${OWNER_EMAIL} through the BFF`);

  if (args.has('--reset') || args.has('--delete')) {
    const existing = await findWedding();
    if (existing === undefined) log('no demo wedding to delete');
    else await deleteWedding(existing);
    if (args.has('--delete')) return;
  }

  const w = await ensureWedding();
  const meals = await ensureMeals(w);
  const tags = await ensureTags(w);
  const households = await ensureHouseholds(w, tags);
  await ensureRsvps(w, households, meals);
  const plan = await ensureVenueAndTables(w);
  await ensureSeats(w, households, plan);
  await ensurePreferences(w, households, plan);
  await summary(w);
  log(`sign in at ${ORIGIN} as ${OWNER_EMAIL} / ${OWNER_PASSWORD} and open "${WEDDING_NAME}"`);
}

await main();
