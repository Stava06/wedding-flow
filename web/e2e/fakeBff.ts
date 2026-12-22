// An in-memory BFF for the E2E tests (D-70): Playwright intercepts every request to `/api/**`,
// the login start and `/logout`, and answers like the slice 7.2 backend (contracts/openapi.yaml,
// API.md §B1–§B3, PROBLEM_TYPES). Synthetic data only. Requests no handler knows are recorded and
// fail the test (fixtures.ts), so the SPA can't silently call something the fake doesn't model.
import type { Page, Request, Route } from '@playwright/test';
import type {
  AcceptMemberInviteRequest,
  ActivityItem,
  CancelWeddingRequest,
  CreateMealOptionRequest,
  CreateMemberInviteRequest,
  CreateWeddingRequest,
  Dashboard,
  DeleteWeddingRequest,
  MealOption,
  Me,
  Member,
  MemberInvite,
  UpdateMealOptionRequest,
  UpdateMemberRoleRequest,
  UpdateWeddingRequest,
  Wedding,
} from '../src/api/generated/model';
import { FakeGuests } from './fakeGuests';
import { FakeInvitations } from './fakeInvitations';
import { FakeRsvp } from './fakeRsvp';
import { FakeSeating } from './fakeSeating';

export const CSRF_TOKEN = 'e2e-csrf-token';
/** The tests' fixed "today" (fixtures.ts NOW), for `daysUntilDeadline`. */
const TODAY = '2026-12-17';
export const ME_ID = '0190a1b2-0000-7000-8000-0000000000aa';
export const PARTNER_ID = '0190a1b2-0000-7000-8000-0000000000cc';
export const WEDDING_ID = '0190a1b2-0000-7000-8000-000000000001';
/** A valid invite token (43 base64url characters) the fake accepts. */
export const INVITE_TOKEN = 'E2eInviteToken0123456789abcdefghijklmnopqrs';

export interface RecordedRequest {
  method: string;
  path: string;
  body: unknown;
  csrf: string | undefined;
}

/** `raw`: a non-JSON body (the CSV export), sent as is. */
export type Reply = { status: number; body?: unknown; raw?: string; headers?: Record<string, string> };

// Request body shapes from the generated contract types. The mapped type makes each table exact:
// a property added to or removed from the contract, or one whose optionality changes, fails the
// e2e typecheck until the table follows it.
export type RequiredKeys<T> = { [K in keyof T]-?: object extends Pick<T, K> ? never : K }[keyof T];
export type Shape<T> = { [K in keyof T]-?: K extends RequiredKeys<T> ? 'required' : 'optional' };

const CREATE_WEDDING: Shape<CreateWeddingRequest> = {
  contactEmail: 'optional',
  currency: 'required',
  displayName: 'required',
  eventDate: 'required',
  expectedGuestCount: 'optional',
  invitationMessage: 'optional',
  locale: 'optional',
  partner1Name: 'required',
  partner2Name: 'optional',
  rsvpDeadline: 'optional',
  startTime: 'optional',
  timeZone: 'required',
  venueAddress: 'optional',
  venueName: 'optional',
};
const UPDATE_WEDDING: Shape<UpdateWeddingRequest> = {
  contactEmail: 'optional',
  currency: 'optional',
  displayName: 'optional',
  eventDate: 'optional',
  expectedGuestCount: 'optional',
  invitationMessage: 'optional',
  locale: 'optional',
  partner1Name: 'optional',
  partner2Name: 'optional',
  rsvpDeadline: 'optional',
  startTime: 'optional',
  timeZone: 'optional',
  venueAddress: 'optional',
  venueName: 'optional',
  version: 'required',
};
const CANCEL_WEDDING: Shape<CancelWeddingRequest> = { version: 'required' };
const DELETE_WEDDING: Shape<DeleteWeddingRequest> = { confirmName: 'required' };
const CREATE_MEAL: Shape<CreateMealOptionRequest> = { name: 'required', sortOrder: 'optional' };
const UPDATE_MEAL: Shape<UpdateMealOptionRequest> = { name: 'optional', sortOrder: 'optional', version: 'required' };
const CREATE_INVITE: Shape<CreateMemberInviteRequest> = { email: 'required', role: 'required' };
const UPDATE_ROLE: Shape<UpdateMemberRoleRequest> = { role: 'optional', version: 'required' };
const ACCEPT_INVITE: Shape<AcceptMemberInviteRequest> = { token: 'required' };

/**
 * Checks a body like the backend's strict deserialization (PROBLEM_TYPES §5): unknown properties
 * → UNKNOWN_PROPERTY, a missing `version` → VERSION_REQUIRED, other missing required ones → REQUIRED.
 */
export function invalidBody(body: unknown, shape: Record<string, 'required' | 'optional'>): Reply | undefined {
  if (typeof body !== 'object' || body === null || Array.isArray(body)) {
    return problem(400, 'MALFORMED_BODY');
  }
  const errors: { pointer: string; code: string; detail: string }[] = [];
  for (const key of Object.keys(body)) {
    if (!(key in shape)) errors.push({ pointer: `/${key}`, code: 'UNKNOWN_PROPERTY', detail: 'x' });
  }
  for (const [key, kind] of Object.entries(shape)) {
    const value = (body as Record<string, unknown>)[key];
    if (kind === 'required' && (value === undefined || value === null)) {
      errors.push({ pointer: `/${key}`, code: key === 'version' ? 'VERSION_REQUIRED' : 'REQUIRED', detail: 'x' });
    }
  }
  return errors.length === 0 ? undefined : problem(400, 'VALIDATION_FAILED', { errors });
}

const SHAPE_CODES = new Set(['UNKNOWN_PROPERTY', 'VERSION_REQUIRED', 'REQUIRED']);
const RANK: Record<string, number> = { VIEWER: 1, EDITOR: 2, OWNER: 3 };

let sequence = 100;
export const newId = () => `0190a1b2-0000-7000-8000-${String(sequence++).padStart(12, '0')}`;

export function problem(status: number, code: string, extra: Record<string, unknown> = {}): Reply {
  const slug = code.toLowerCase().replaceAll('_', '-');
  return {
    status,
    body: { type: `https://weddingflow.test/problems/${slug}`, title: code, status, code, traceId: 'e2e0000trace', ...extra },
  };
}

export function weddingFixture(overrides: Partial<Wedding> = {}): Wedding {
  return {
    id: WEDDING_ID,
    displayName: 'Dana & Noa',
    partner1Name: 'Dana',
    partner2Name: 'Noa',
    eventDate: '2027-06-20',
    startTime: '18:00',
    timeZone: 'Europe/Lisbon',
    venueName: 'Quinta do Mar',
    venueAddress: null,
    currency: 'EUR',
    rsvpDeadline: '2027-05-30',
    expectedGuestCount: 120,
    locale: 'en',
    invitationMessage: null,
    contactEmail: null,
    status: 'PLANNING',
    completedAt: null,
    archivedAt: null,
    cancelledAt: null,
    myRole: 'OWNER',
    version: 1,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    ...overrides,
  };
}

export class FakeBff {
  signedIn = true;
  readonly user: Me['user'] = { id: ME_ID, displayName: 'Dana Levi', email: 'dana@example.test', emailVerified: true, locale: 'en' };
  readonly weddings = new Map<string, Wedding>();
  readonly members = new Map<string, Member[]>();
  readonly invites = new Map<string, MemberInvite[]>();
  readonly meals = new Map<string, MealOption[]>();
  /** The guest module of each wedding (slice 7.3): households, guests, tags, imports. */
  readonly guests = new Map<string, FakeGuests>();
  /** The invitation module of each wedding (slice 7.4), over the households of `guests`. */
  readonly invitations = new Map<string, FakeInvitations>();
  /** The public RSVP endpoints (slice 7.5): token → household page. */
  readonly rsvp = new FakeRsvp();
  /** The seating module of each wedding (slice 7.8), with its own seeded guests. */
  readonly seating = new Map<string, FakeSeating>();
  /**
   * getDashboard (slice 7.7): computed from the guest and invitation stores (guests, households,
   * invitation states, meal options at 0); a test sets the figures those stores don't model (RSVP
   * answers, meals chosen, seating) here, and makes the next request fail with `dashboardFailure`.
   */
  readonly dashboards = new Map<string, Partial<Dashboard>>();
  dashboardFailure: Reply | undefined;
  /** getDashboardActivity (DSH-5): each wedding's entries, newest first; none by default. */
  readonly activity = new Map<string, ActivityItem[]>();
  /** Invite token → the wedding and role it grants. */
  readonly inviteTokens = new Map<string, { weddingId: string; role: 'OWNER' | 'EDITOR' }>();
  readonly requests: RecordedRequest[] = [];
  readonly unexpected: string[] = [];
  /** Requests whose body the real backend would reject as malformed (UNKNOWN_PROPERTY, VERSION_REQUIRED, …). */
  readonly contractViolations: string[] = [];

  /** Adds a wedding the signed-in user is a member of, with Alex as a second member. */
  addWedding(overrides: Partial<Wedding> = {}): Wedding {
    const wedding = weddingFixture(overrides);
    this.weddings.set(wedding.id, wedding);
    this.members.set(wedding.id, [
      { userId: ME_ID, displayName: 'Dana Levi', email: 'dana@example.test', role: wedding.myRole, joinedAt: wedding.createdAt, version: 1 },
      { userId: PARTNER_ID, displayName: 'Alex Cohen', email: 'alex@example.test', role: 'EDITOR', joinedAt: wedding.createdAt, version: 1 },
    ]);
    this.invites.set(wedding.id, []);
    this.meals.set(wedding.id, []);
    const guests = new FakeGuests();
    this.guests.set(wedding.id, guests);
    this.invitations.set(wedding.id, new FakeInvitations(guests, this.rsvp));
    this.seating.set(wedding.id, new FakeSeating(guests));
    return wedding;
  }

  /** A co-owner's edit made meanwhile: the stored wedding changes and its version moves on. */
  editAsPartner(weddingId: string, changes: Partial<Wedding>): void {
    const current = this.weddings.get(weddingId);
    if (current === undefined) throw new Error(`no wedding ${weddingId}`);
    this.weddings.set(weddingId, { ...current, ...changes, version: current.version + 1 });
  }

  calls(method: string, path: string): RecordedRequest[] {
    return this.requests.filter((request) => request.method === method && request.path === path);
  }

  private me(): Me {
    const weddings = [...this.weddings.values()]
      .sort((a, b) => a.eventDate.localeCompare(b.eventDate) || a.id.localeCompare(b.id))
      .map((w) => ({ id: w.id, displayName: w.displayName, eventDate: w.eventDate, status: w.status, role: w.myRole, inMyWorkspace: true }));
    return {
      user: this.user,
      workspaces: [{ id: '0190a1b2-0000-7000-8000-0000000000bb', name: 'Dana Levi', kind: 'PERSONAL', role: 'OWNER' }],
      weddings,
    };
  }

  async install(page: Page): Promise<void> {
    // Only the BFF's own paths: the dev server (rtl.spec.ts) also serves modules under /src/api/.
    await page.route((url) => url.pathname.startsWith('/api/'), (route) => this.fulfill(route));
    // The BFF login start (a top-level navigation): Keycloak "signs in" at once and the BFF
    // redirects to the fixed post-login target /app (API.md §A14).
    await page.route((url) => url.pathname.startsWith('/oauth2/authorization/'), async (route) => {
      this.signedIn = true;
      await route.fulfill({ status: 302, headers: { Location: '/app' } });
    });
    await page.route((url) => url.pathname === '/logout', async (route) => {
      this.requests.push({ method: 'POST', path: '/logout', body: route.request().postData(), csrf: undefined });
      this.signedIn = false;
      await route.fulfill({ status: 302, headers: { Location: '/signed-out' } });
    });
  }

  private async fulfill(route: Route): Promise<void> {
    const request = route.request();
    const url = new URL(request.url());
    const method = request.method();
    const body = parseBody(request);
    this.requests.push({ method, path: url.pathname, body, csrf: request.headers()['x-xsrf-token'] });
    const reply = this.handle(method, url, body, request);
    const headers: Record<string, string> = {
      'Content-Type': reply.status >= 400 ? 'application/problem+json' : 'application/json',
      'Cache-Control': 'no-store',
      ...reply.headers,
    };
    // Every BFF response after getMe carries the CSRF cookie (API.md §A10, spike S10).
    if (this.signedIn) headers['Set-Cookie'] = `__Host-XSRF-TOKEN=${CSRF_TOKEN}; Path=/; Secure; SameSite=Lax`;
    await route.fulfill({
      status: reply.status,
      headers,
      ...(reply.raw !== undefined ? { body: reply.raw } : reply.body === undefined ? {} : { body: JSON.stringify(reply.body) }),
    });
  }

  private handle(method: string, url: URL, body: unknown, request: Request): Reply {
    const reply = this.route(method, url, body, request);
    // A body the real backend would reject as malformed means an SPA bug: record it so the test
    // fails (fixtures.ts), instead of only showing an error toast.
    const answer = reply.body as { code?: string; errors?: { code: string }[] } | undefined;
    const shapeErrors = (answer?.errors ?? []).filter((e) => SHAPE_CODES.has(e.code));
    if (reply.status === 400 && (answer?.code === 'MALFORMED_BODY' || shapeErrors.length > 0)) {
      this.contractViolations.push(`${method} ${url.pathname}: ${JSON.stringify(answer)}`);
    }
    return reply;
  }

  private route(method: string, url: URL, body: unknown, request: Request): Reply {
    const path = url.pathname;
    // The public chain (API.md §B7): the invitation token, not the session; no CSRF.
    if (path === '/api/v1/public/rsvp') return this.rsvp.handle(method, body, request) ?? this.unknown(method, path);
    if (!this.signedIn) return problem(401, 'UNAUTHENTICATED');
    const unsafe = method !== 'GET' && method !== 'HEAD';
    if (unsafe && request.headers()['x-xsrf-token'] !== CSRF_TOKEN) return problem(403, 'CSRF');

    if (method === 'GET' && path === '/api/v1/users/me') return { status: 200, body: this.me() };
    if (method === 'POST' && path === '/api/v1/weddings') {
      return invalidBody(body, CREATE_WEDDING) ?? this.createWedding(body as CreateWeddingRequest);
    }
    if (method === 'POST' && path === '/api/v1/member-invites/acceptance') {
      return invalidBody(body, ACCEPT_INVITE) ?? this.accept(body as AcceptMemberInviteRequest);
    }

    const match = /^\/api\/v1\/weddings\/([^/]+)(?:\/(.*))?$/.exec(path);
    if (match === null) return this.unknown(method, path);
    const [, weddingId = '', rest = ''] = match;
    const wedding = this.weddings.get(weddingId);
    if (wedding === undefined) return problem(404, 'NOT_FOUND');
    const readOnly = wedding.status === 'ARCHIVED' || wedding.status === 'CANCELLED';
    const requireRole = (role: 'EDITOR' | 'OWNER'): Reply | undefined =>
      (RANK[wedding.myRole] ?? 0) >= (RANK[role] ?? 4) ? undefined : problem(403, 'ROLE', { requiredRole: role });
    const requireWritable = (): Reply | undefined =>
      readOnly ? problem(409, 'WEDDING_ARCHIVED', { weddingStatus: wedding.status }) : undefined;

    if (rest === '') {
      if (method === 'GET') return { status: 200, body: wedding };
      if (method === 'PATCH') {
        const refused = invalidBody(body, UPDATE_WEDDING) ?? requireRole('EDITOR') ?? requireWritable();
        if (refused !== undefined) return refused;
        const { version, ...changes } = body as UpdateWeddingRequest;
        if (version !== wedding.version) return problem(409, 'STALE_VERSION', { currentVersion: wedding.version });
        const updated = { ...wedding, ...(changes as Partial<Wedding>), version: wedding.version + 1 };
        this.weddings.set(weddingId, updated);
        return { status: 200, body: updated };
      }
    }
    if (method === 'POST' && rest === 'cancellation') {
      const refused = invalidBody(body, CANCEL_WEDDING) ?? requireRole('OWNER');
      if (refused !== undefined) return refused;
      if (wedding.status !== 'PLANNING') return problem(409, 'WEDDING_NOT_PLANNING', { weddingStatus: wedding.status });
      if ((body as CancelWeddingRequest).version !== wedding.version) {
        return problem(409, 'STALE_VERSION', { currentVersion: wedding.version });
      }
      const cancelled = { ...wedding, status: 'CANCELLED' as const, cancelledAt: '2026-12-17T10:00:00Z', version: wedding.version + 1 };
      this.weddings.set(weddingId, cancelled);
      this.invites.set(weddingId, []);
      return { status: 200, body: cancelled };
    }
    if (method === 'POST' && rest === 'deletion') {
      const refused = invalidBody(body, DELETE_WEDDING) ?? requireRole('OWNER');
      if (refused !== undefined) return refused;
      if ((body as DeleteWeddingRequest).confirmName !== wedding.displayName) {
        return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/confirmName', code: 'CONFIRMATION_MISMATCH', detail: 'x' }] });
      }
      this.weddings.delete(weddingId);
      return { status: 204 };
    }
    if (rest === 'dashboard/activity' && method === 'GET') {
      const items = this.activity.get(weddingId) ?? [];
      const size = Number(url.searchParams.get('size') ?? '20');
      return { status: 200, body: { items: items.slice(0, size), page: 0, size, totalItems: items.length } };
    }
    if (rest === 'dashboard' && method === 'GET') {
      if (this.dashboardFailure !== undefined) return this.dashboardFailure;
      return { status: 200, body: this.dashboard(wedding) };
    }
    if (rest === 'members' && method === 'GET') return { status: 200, body: this.members.get(weddingId) ?? [] };
    const memberMatch = /^members\/([^/]+)$/.exec(rest);
    if (memberMatch !== null) return this.member(method, wedding, memberMatch[1] ?? '', body);
    if (rest === 'member-invites') {
      const refused = requireRole('OWNER');
      if (refused !== undefined) return refused;
      if (method === 'GET') return { status: 200, body: this.invites.get(weddingId) ?? [] };
      if (method === 'POST') {
        return invalidBody(body, CREATE_INVITE) ?? this.createInvite(wedding, body as CreateMemberInviteRequest);
      }
    }
    const inviteMatch = /^member-invites\/([^/]+)$/.exec(rest);
    if (inviteMatch !== null && method === 'DELETE') {
      const refused = requireRole('OWNER');
      if (refused !== undefined) return refused;
      const invites = this.invites.get(weddingId) ?? [];
      if (!invites.some((invite) => invite.id === inviteMatch[1])) return problem(404, 'NOT_FOUND');
      this.invites.set(
        weddingId,
        invites.filter((invite) => invite.id !== inviteMatch[1]),
      );
      return { status: 204 };
    }
    if (rest === 'meal-options') {
      const meals = this.meals.get(weddingId) ?? [];
      if (method === 'GET') {
        return { status: 200, body: url.searchParams.get('includeRetired') === 'true' ? meals : meals.filter((m) => !m.retired) };
      }
      if (method === 'POST') {
        const refused = invalidBody(body, CREATE_MEAL) ?? requireRole('EDITOR') ?? requireWritable();
        if (refused !== undefined) return refused;
        const { name, sortOrder } = body as CreateMealOptionRequest;
        if (this.nameTaken(meals, name)) return problem(409, 'NAME_TAKEN', { field: 'name' });
        const created: MealOption = { id: newId(), name, sortOrder: sortOrder ?? 0, retired: false, version: 1 };
        this.meals.set(weddingId, [...meals, created]);
        return { status: 201, body: created, headers: { Location: `/api/v1/weddings/${weddingId}/meal-options/${created.id}` } };
      }
    }
    const mealMatch = /^meal-options\/([^/]+)$/.exec(rest);
    if (mealMatch !== null && (method === 'PATCH' || method === 'DELETE')) {
      const meals = this.meals.get(weddingId) ?? [];
      const option = meals.find((m) => m.id === mealMatch[1]);
      const refused = (method === 'PATCH' ? invalidBody(body, UPDATE_MEAL) : undefined) ?? requireRole('EDITOR') ?? requireWritable();
      if (refused !== undefined) return refused;
      if (option === undefined) return problem(404, 'NOT_FOUND');
      if (method === 'DELETE') {
        // retireMealOption: kept for the guests who chose it, no longer offered.
        this.meals.set(weddingId, meals.map((m) => (m.id === option.id ? { ...m, retired: true, version: m.version + 1 } : m)));
        return { status: 204 };
      }
      const { name, sortOrder, version } = body as UpdateMealOptionRequest;
      if (version !== option.version) return problem(409, 'STALE_VERSION', { currentVersion: option.version });
      if (name !== undefined && this.nameTaken(meals.filter((m) => m.id !== option.id), name)) {
        return problem(409, 'NAME_TAKEN', { field: 'name' });
      }
      const updated: MealOption = {
        ...option,
        ...(name === undefined ? {} : { name }),
        ...(sortOrder === undefined ? {} : { sortOrder }),
        version: option.version + 1,
      };
      this.meals.set(weddingId, meals.map((m) => (m.id === option.id ? updated : m)));
      return { status: 200, body: updated };
    }
    if (/^(guests|households|tags|imports|exports|relation-types|guest-links)(\/|$)/.test(rest)) {
      const store = this.guests.get(weddingId) ?? new FakeGuests();
      this.guests.set(weddingId, store);
      const reply = store.handle({ method, rest, url, body, request, requireRole, requireWritable });
      return reply ?? this.unknown(method, path);
    }
    if (/^invitations(\/|$)/.test(rest)) {
      const store = this.guests.get(weddingId) ?? new FakeGuests();
      this.guests.set(weddingId, store);
      const invitations = this.invitations.get(weddingId) ?? new FakeInvitations(store, this.rsvp);
      this.invitations.set(weddingId, invitations);
      const reply = invitations.handle({ method, rest, url, body, request, wedding, requireRole, requireWritable });
      return reply ?? this.unknown(method, path);
    }
    if (/^seating(\/|$)/.test(rest)) {
      const seating = this.seating.get(weddingId) ?? new FakeSeating(this.guests.get(weddingId));
      this.seating.set(weddingId, seating);
      const reply = seating.handle({ method, rest, body, query: url.searchParams, requireRole, requireWritable });
      return reply ?? this.unknown(method, path);
    }
    return this.unknown(method, path);
  }

  private dashboard(wedding: Wedding): Dashboard {
    const guests = this.guests.get(wedding.id);
    const invitations = this.invitations.get(wedding.id)?.stateCounts() ?? { NOT_SENT: 0, SENDING: 0, SENT: 0, OPENED: 0, RESPONDED: 0, FAILED: 0, REVOKED: 0 };
    const invited = guests?.guests.size ?? 0;
    const households = guests?.households.size ?? 0;
    const meals = [...(this.meals.get(wedding.id) ?? [])].sort((a, b) => a.sortOrder - b.sortOrder);
    return {
      generatedAt: new Date().toISOString(),
      guests: { invited, attending: 0, declined: 0, noAnswer: invited },
      attendingByAgeGroup: { adult: 0, child: 0, infant: 0 },
      meals: meals.map((meal) => ({ mealOptionId: meal.id, name: meal.name, retired: meal.retired, count: 0 })),
      attendingWithoutMeal: 0,
      households: { invited: households, responded: invitations.RESPONDED },
      responseRate: households === 0 ? 0 : invitations.RESPONDED / households,
      rsvpDeadline: wedding.rsvpDeadline,
      daysUntilDeadline: wedding.rsvpDeadline === null ? null : Math.round((Date.parse(wedding.rsvpDeadline) - Date.parse(TODAY)) / 86_400_000),
      invitations,
      seating: { attendingSeated: 0, attendingUnseated: 0, needsAttention: 0, seatsTaken: 0, totalCapacity: 0 },
      ...this.dashboards.get(wedding.id),
    };
  }

  private nameTaken(meals: MealOption[], name: string): boolean {
    return meals.some((m) => !m.retired && m.name.toLowerCase() === name.trim().toLowerCase());
  }

  private unknown(method: string, path: string): Reply {
    this.unexpected.push(`${method} ${path}`);
    return problem(501, 'NOT_MOCKED');
  }

  private createWedding(request: CreateWeddingRequest): Reply {
    const wedding = weddingFixture({
      ...request,
      id: newId(),
      partner2Name: request.partner2Name ?? null,
      startTime: request.startTime ?? null,
      venueName: request.venueName ?? null,
      venueAddress: request.venueAddress ?? null,
      rsvpDeadline: request.rsvpDeadline ?? null,
      expectedGuestCount: request.expectedGuestCount ?? null,
      invitationMessage: request.invitationMessage ?? null,
      contactEmail: request.contactEmail ?? null,
      locale: request.locale ?? 'en',
      version: 0,
    });
    this.weddings.set(wedding.id, wedding);
    this.members.set(wedding.id, [
      { userId: ME_ID, displayName: 'Dana Levi', email: 'dana@example.test', role: 'OWNER', joinedAt: wedding.createdAt, version: 0 },
    ]);
    this.invites.set(wedding.id, []);
    this.meals.set(wedding.id, []);
    this.guests.set(wedding.id, new FakeGuests());
    return { status: 201, body: wedding, headers: { Location: `/api/v1/weddings/${wedding.id}` } };
  }

  private member(method: string, wedding: Wedding, userId: string, body: unknown): Reply {
    const members = this.members.get(wedding.id) ?? [];
    const target = members.find((m) => m.userId === userId);
    if (target === undefined) return problem(404, 'NOT_FOUND');
    const owners = members.filter((m) => m.role === 'OWNER');
    if (method === 'PATCH') {
      const malformed = invalidBody(body, UPDATE_ROLE);
      if (malformed !== undefined) return malformed;
      if (wedding.myRole !== 'OWNER') return problem(403, 'ROLE', { requiredRole: 'OWNER' });
      const { role, version } = body as UpdateMemberRoleRequest;
      if (version !== target.version) return problem(409, 'STALE_VERSION', { currentVersion: target.version });
      if (target.role === 'OWNER' && role !== 'OWNER' && owners.length === 1) {
        return problem(409, 'LAST_OWNER', { weddingId: wedding.id, weddingName: wedding.displayName });
      }
      const updated: Member = { ...target, role: role ?? target.role, version: target.version + 1 };
      this.members.set(wedding.id, members.map((m) => (m.userId === userId ? updated : m)));
      return { status: 200, body: updated };
    }
    if (method === 'DELETE') {
      if (userId !== ME_ID && wedding.myRole !== 'OWNER') return problem(403, 'ROLE', { requiredRole: 'OWNER' });
      this.members.set(wedding.id, members.filter((m) => m.userId !== userId));
      if (userId === ME_ID) this.weddings.delete(wedding.id);
      return { status: 204 };
    }
    return this.unknown(method, `/members/${userId}`);
  }

  private createInvite(wedding: Wedding, request: CreateMemberInviteRequest): Reply {
    if (wedding.status === 'ARCHIVED' || wedding.status === 'CANCELLED') return problem(409, 'WEDDING_ARCHIVED', { weddingStatus: wedding.status });
    const email = request.email.toLowerCase();
    if ((this.members.get(wedding.id) ?? []).some((m) => m.email === email)) {
      return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/email', code: 'ALREADY_MEMBER', detail: 'x' }] });
    }
    const invite: MemberInvite = {
      id: newId(),
      email,
      role: request.role,
      status: 'PENDING',
      expiresAt: '2026-12-24T10:00:00Z',
      createdAt: '2026-12-17T10:00:00Z',
      invitedByUserId: ME_ID,
    };
    this.invites.set(wedding.id, [...(this.invites.get(wedding.id) ?? []).filter((i) => i.email !== email), invite]);
    return { status: 201, body: invite, headers: { Location: `/api/v1/weddings/${wedding.id}/member-invites/${invite.id}` } };
  }

  private accept({ token }: AcceptMemberInviteRequest): Reply {
    const grant = this.inviteTokens.get(token);
    if (grant === undefined) return problem(404, 'INVALID_INVITE');
    this.inviteTokens.delete(token); // single use
    const wedding = this.weddings.get(grant.weddingId);
    if (wedding === undefined) return problem(404, 'INVALID_INVITE');
    this.weddings.set(wedding.id, { ...wedding, myRole: grant.role });
    return { status: 200, body: { weddingId: wedding.id, role: grant.role } };
  }
}

function parseBody(request: Request): unknown {
  const text = request.postData();
  if (text === null || text === '') return undefined;
  try {
    return JSON.parse(text) as unknown;
  } catch {
    return text;
  }
}
