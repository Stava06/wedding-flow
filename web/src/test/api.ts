// A mocked BFF for component tests: `fetch` is replaced by a router over `api.routes`, and
// `document.cookie` by a jar the handlers can write to (jsdom rejects `__Host-` cookies on http).
// Installed for every test by setup.ts; tests change `api.routes` before rendering.
import { vi, type Mock } from 'vitest';
import type { Dashboard, Me, Wedding } from '../api/generated/model';
import { CSRF_COOKIE } from '../api/http/fetcher';

export const ME_PATH = 'GET /api/v1/users/me';
export const CSRF_TOKEN = 'b1f0c3a2-test-csrf-token';

export const WEDDING_ID = '0190a1b2-0000-7000-8000-000000000001';

/** Synthetic data only. */
export function me(overrides: Partial<Me> = {}): Me {
  return {
    user: {
      id: '0190a1b2-0000-7000-8000-0000000000aa',
      displayName: 'Dana Levi',
      email: 'dana@example.test',
      emailVerified: true,
      locale: 'en',
    },
    workspaces: [{ id: '0190a1b2-0000-7000-8000-0000000000bb', name: 'Dana Levi', kind: 'PERSONAL', role: 'OWNER' }],
    weddings: [],
    ...overrides,
  };
}

export function wedding(id: string, displayName: string): Me['weddings'][number] {
  return { id, displayName, eventDate: '2027-06-20', status: 'PLANNING', role: 'OWNER', inMyWorkspace: true };
}

export const WEDDING_PATH = `GET /api/v1/weddings/${WEDDING_ID}`;

/** A `Wedding` (getWedding) with the caller as OWNER, in planning. Synthetic data only. */
export function weddingDetail(overrides: Partial<Wedding> = {}): Wedding {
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
    version: 3,
    createdAt: '2026-12-01T10:00:00Z',
    updatedAt: '2026-12-01T10:00:00Z',
    ...overrides,
  };
}

/** A `Dashboard` (getDashboard) of an empty wedding; tests override what they check. Synthetic. */
export function dashboard(overrides: Partial<Dashboard> = {}): Dashboard {
  return {
    generatedAt: new Date().toISOString(),
    guests: { invited: 0, attending: 0, declined: 0, noAnswer: 0 },
    attendingByAgeGroup: { adult: 0, child: 0, infant: 0 },
    meals: [],
    attendingWithoutMeal: 0,
    households: { invited: 0, responded: 0 },
    responseRate: 0,
    rsvpDeadline: '2027-05-30',
    daysUntilDeadline: 160,
    invitations: { NOT_SENT: 0, SENDING: 0, SENT: 0, OPENED: 0, RESPONDED: 0, FAILED: 0, REVOKED: 0 },
    seating: { attendingSeated: 0, attendingUnseated: 0, needsAttention: 0, seatsTaken: 0, totalCapacity: 0 },
    ...overrides,
  };
}

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

export function problem(status: number, code: string, extra: Record<string, unknown> = {}): Response {
  const slug = code.toLowerCase().replaceAll('_', '-');
  return new Response(
    JSON.stringify({ type: `https://weddingflow.test/problems/${slug}`, title: code, status, code, ...extra }),
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
}

function urlOf(input: string | URL | Request): string {
  if (input instanceof Request) return input.url;
  return input instanceof URL ? input.href : input;
}

/** `search` is the query string (`?size=40`), for handlers that answer by it. */
type Handler = (request: { method: string; url: string; search: string; init: RequestInit }) => Response | Promise<Response>;

interface MockApi {
  /** `"<METHOD> <path>"` → handler. */
  routes: Map<string, Handler>;
  cookies: Map<string, string>;
  fetch: Mock<typeof fetch>;
  /** Requests no route answered; setup.ts fails the test if any. */
  unexpected: string[];
  /** Sets the CSRF cookie, as every BFF response does after getMe (API.md §A10, spike S10). */
  setCsrfCookie: () => void;
}

export const api: MockApi = {
  routes: new Map(),
  cookies: new Map(),
  fetch: vi.fn<typeof fetch>(),
  unexpected: [],
  setCsrfCookie() {
    api.cookies.set(CSRF_COOKIE, CSRF_TOKEN);
  },
};

/** Called by setup.ts before every test: signed in, with no weddings. */
export function installMockApi(): void {
  api.routes = new Map<string, Handler>([
    [
      ME_PATH,
      () => {
        api.setCsrfCookie();
        return json(me());
      },
    ],
    [WEDDING_PATH, () => json(weddingDetail())],
    // The guest list (the shell tests' wedding page): empty by default.
    [`GET /api/v1/weddings/${WEDDING_ID}/guests`, () => json({ items: [], page: 0, size: 50, totalItems: 0 })],
    [`GET /api/v1/weddings/${WEDDING_ID}/tags`, () => json([])],
    // D-116: no relation types and no guest links by default.
    [`GET /api/v1/weddings/${WEDDING_ID}/relation-types`, () => json([])],
    [`GET /api/v1/weddings/${WEDDING_ID}/guest-links`, () => json([])],
    // The household editor's invitation section (slice 7.4): none by default.
    [`GET /api/v1/weddings/${WEDDING_ID}/invitations`, () => json({ items: [], page: 0, size: 1, totalItems: 0 })],
    // The seating plan (slice 7.8): no tables yet by default.
    [`GET /api/v1/weddings/${WEDDING_ID}/seating`, () => json({ planId: null, defaultTableCapacity: 10, planVersion: 0, tables: [], guests: [], venueItems: [] })],
    [`GET /api/v1/weddings/${WEDDING_ID}/seating/attention`, () => json([])],
    // The AI seating assistant's preferences (the toolbar button reads `aiSuggestionsAvailable`): off by default.
    [`GET /api/v1/weddings/${WEDDING_ID}/seating/preferences`, () => json({ instructions: null, version: 0, rules: [], pins: [], aiSuggestionsAvailable: false })],
    // The dashboard (slice 7.7, the wedding's index route) and the invitations' filter-chip counts.
    [`GET /api/v1/weddings/${WEDDING_ID}/dashboard`, () => json(dashboard())],
    // Recent activity (DSH-5): no answers yet by default.
    [`GET /api/v1/weddings/${WEDDING_ID}/dashboard/activity`, () => json({ items: [], page: 0, size: 20, totalItems: 0 })],
    // The read-only banner lists members (ownerless line); by default the caller is the owner.
    [
      `GET /api/v1/weddings/${WEDDING_ID}/members`,
      () =>
        json([
          {
            userId: '0190a1b2-0000-7000-8000-0000000000aa',
            displayName: 'Dana Levi',
            email: 'dana@example.test',
            role: 'OWNER',
            joinedAt: '2026-12-01T10:00:00Z',
            version: 1,
          },
        ]),
    ],
  ]);
  api.cookies = new Map();
  api.unexpected = [];
  api.fetch = vi.fn<typeof fetch>(async (input, init = {}) => {
    const url = new URL(urlOf(input), window.location.href);
    const method = (init.method ?? 'GET').toUpperCase();
    const key = `${method} ${url.pathname}`;
    const handler = api.routes.get(key);
    if (handler === undefined) {
      api.unexpected.push(key);
      return problem(501, 'NOT_MOCKED');
    }
    return handler({ method, url: url.pathname, search: url.search, init });
  });
  vi.stubGlobal('fetch', api.fetch);
  vi.spyOn(document, 'cookie', 'get').mockImplementation(() =>
    [...api.cookies].map(([name, value]) => `${name}=${encodeURIComponent(value)}`).join('; '),
  );
}

/** Calls to a route so far. */
export function callsTo(key: string): number {
  return api.fetch.mock.calls.filter(([input, init]) => {
    const url = new URL(urlOf(input), window.location.href);
    return `${(init?.method ?? 'GET').toUpperCase()} ${url.pathname}` === key;
  }).length;
}
