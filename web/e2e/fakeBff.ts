// An in-memory BFF for the E2E tests (D-70): Playwright intercepts every request to `/api/**`,
// the login start and `/logout`, and answers like the slice 7.2 backend (contracts/openapi.yaml,
// API.md §B1–§B3, PROBLEM_TYPES). Synthetic data only. Requests no handler knows are recorded and
// fail the test (fixtures.ts), so the SPA can't silently call something the fake doesn't model.
import type { Page, Request, Route } from '@playwright/test';
import type {
  CreateWeddingRequest,
  MealOption,
  Me,
  Member,
  MemberInvite,
  UpdateMemberRoleRequest,
  UpdateWeddingRequest,
  Wedding,
} from '../src/api/generated/model';

export const CSRF_TOKEN = 'e2e-csrf-token';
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

type Reply = { status: number; body?: unknown; headers?: Record<string, string> };

let sequence = 100;
const newId = () => `0190a1b2-0000-7000-8000-${String(sequence++).padStart(12, '0')}`;

function problem(status: number, code: string, extra: Record<string, unknown> = {}): Reply {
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
  /** Invite token → the wedding and role it grants. */
  readonly inviteTokens = new Map<string, { weddingId: string; role: 'OWNER' | 'EDITOR' }>();
  readonly requests: RecordedRequest[] = [];
  readonly unexpected: string[] = [];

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
    await page.route(/\/api\//, (route) => this.fulfill(route));
    // The BFF login start (a top-level navigation): Keycloak "signs in" at once and the BFF
    // redirects to the fixed post-login target /app (API.md §A14).
    await page.route(/\/oauth2\/authorization\//, async (route) => {
      this.signedIn = true;
      await route.fulfill({ status: 302, headers: { Location: '/app' } });
    });
    await page.route(/\/logout$/, async (route) => {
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
      ...(reply.body === undefined ? {} : { body: JSON.stringify(reply.body) }),
    });
  }

  private handle(method: string, url: URL, body: unknown, request: Request): Reply {
    const path = url.pathname;
    if (!this.signedIn) return problem(401, 'UNAUTHENTICATED');
    const unsafe = method !== 'GET' && method !== 'HEAD';
    if (unsafe && request.headers()['x-xsrf-token'] !== CSRF_TOKEN) return problem(403, 'CSRF');

    if (method === 'GET' && path === '/api/v1/users/me') return { status: 200, body: this.me() };
    if (method === 'POST' && path === '/api/v1/weddings') return this.createWedding(body as CreateWeddingRequest);
    if (method === 'POST' && path === '/api/v1/member-invites/acceptance') return this.accept(body as { token: string });

    const match = /^\/api\/v1\/weddings\/([^/]+)(?:\/(.*))?$/.exec(path);
    if (match === null) return this.unknown(method, path);
    const [, weddingId = '', rest = ''] = match;
    const wedding = this.weddings.get(weddingId);
    if (wedding === undefined) return problem(404, 'NOT_FOUND');
    const readOnly = wedding.status === 'ARCHIVED' || wedding.status === 'CANCELLED';

    if (rest === '') {
      if (method === 'GET') return { status: 200, body: wedding };
      if (method === 'PATCH') {
        if (wedding.myRole === 'VIEWER') return problem(403, 'ROLE', { requiredRole: 'EDITOR' });
        if (readOnly) return problem(409, 'WEDDING_ARCHIVED', { weddingStatus: wedding.status });
        const { version, ...changes } = body as UpdateWeddingRequest;
        if (version !== wedding.version) return problem(409, 'STALE_VERSION', { currentVersion: wedding.version });
        const updated = { ...wedding, ...(changes as Partial<Wedding>), version: wedding.version + 1 };
        this.weddings.set(weddingId, updated);
        return { status: 200, body: updated };
      }
    }
    if (method === 'POST' && rest === 'cancellation') {
      if (wedding.status !== 'PLANNING') return problem(409, 'WEDDING_NOT_PLANNING', { weddingStatus: wedding.status });
      const cancelled = { ...wedding, status: 'CANCELLED' as const, cancelledAt: '2026-12-17T10:00:00Z', version: wedding.version + 1 };
      this.weddings.set(weddingId, cancelled);
      this.invites.set(weddingId, []);
      return { status: 200, body: cancelled };
    }
    if (method === 'POST' && rest === 'deletion') {
      if ((body as { confirmName: string }).confirmName !== wedding.displayName) {
        return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '/confirmName', code: 'CONFIRMATION_MISMATCH', detail: 'x' }] });
      }
      this.weddings.delete(weddingId);
      return { status: 204 };
    }
    if (rest === 'members') {
      if (method === 'GET') return { status: 200, body: this.members.get(weddingId) ?? [] };
    }
    const memberMatch = /^members\/([^/]+)$/.exec(rest);
    if (memberMatch !== null) return this.member(method, wedding, memberMatch[1] ?? '', body);
    if (rest === 'member-invites') {
      if (wedding.myRole !== 'OWNER') return problem(403, 'ROLE', { requiredRole: 'OWNER' });
      if (method === 'GET') return { status: 200, body: this.invites.get(weddingId) ?? [] };
      if (method === 'POST') return this.createInvite(wedding, body as { email: string; role: 'OWNER' | 'EDITOR' });
    }
    const inviteMatch = /^member-invites\/([^/]+)$/.exec(rest);
    if (inviteMatch !== null && method === 'DELETE') {
      this.invites.set(
        weddingId,
        (this.invites.get(weddingId) ?? []).filter((invite) => invite.id !== inviteMatch[1]),
      );
      return { status: 204 };
    }
    if (rest === 'meal-options') {
      const meals = this.meals.get(weddingId) ?? [];
      if (method === 'GET') {
        return { status: 200, body: url.searchParams.get('includeRetired') === 'true' ? meals : meals.filter((m) => !m.retired) };
      }
      if (method === 'POST') {
        const { name, sortOrder } = body as { name: string; sortOrder?: number };
        if (meals.some((m) => !m.retired && m.name.toLowerCase() === name.toLowerCase())) return problem(409, 'NAME_TAKEN', { field: 'name' });
        const created: MealOption = { id: newId(), name, sortOrder: sortOrder ?? 0, retired: false, version: 1 };
        this.meals.set(weddingId, [...meals, created]);
        return { status: 201, body: created };
      }
    }
    return this.unknown(method, path);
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
      locale: request.locale ?? 'en',
      version: 0,
    });
    this.weddings.set(wedding.id, wedding);
    this.members.set(wedding.id, [
      { userId: ME_ID, displayName: 'Dana Levi', email: 'dana@example.test', role: 'OWNER', joinedAt: wedding.createdAt, version: 0 },
    ]);
    this.invites.set(wedding.id, []);
    this.meals.set(wedding.id, []);
    return { status: 201, body: wedding, headers: { Location: `/api/v1/weddings/${wedding.id}` } };
  }

  private member(method: string, wedding: Wedding, userId: string, body: unknown): Reply {
    const members = this.members.get(wedding.id) ?? [];
    const target = members.find((m) => m.userId === userId);
    if (target === undefined) return problem(404, 'NOT_FOUND');
    const owners = members.filter((m) => m.role === 'OWNER');
    if (method === 'PATCH') {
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

  private createInvite(wedding: Wedding, request: { email: string; role: 'OWNER' | 'EDITOR' }): Reply {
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
    return { status: 201, body: invite };
  }

  private accept({ token }: { token: string }): Reply {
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
