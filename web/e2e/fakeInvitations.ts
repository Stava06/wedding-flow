// The invitation module of the in-memory BFF (slice 7.4; API.md §B6, contracts/openapi.yaml): one
// invitation per household of the guest store (INV-1), the display state (INV-3), send with
// Idempotency-Key (202, skips reported), reveal, revoke and regenerate, and INV-7 on COMPLETED.
// Synthetic data only; delivery outcomes are applied by the test (`deliver`).
import type { Request } from '@playwright/test';
import type { Invitation, InvitationStateCounts, SearchRequest, SendInvitationsRequest, SendInvitationsResponse, Wedding } from '../src/api/generated/model';
import type { FakeGuests } from './fakeGuests';
import { invalidBody, newId, problem, type Reply, type Shape } from './fakeBff';

const SEND: Shape<SendInvitationsRequest> = { invitationIds: 'optional', guestIds: 'optional' };
const SEARCH: Shape<SearchRequest> = { q: 'required' };
const NOW = '2026-12-17T10:00:00Z';

interface StoredInvitation {
  id: string;
  householdId: string;
  deliveryStatus: Invitation['deliveryStatus'];
  lastSentAt: string | null;
  lastFailureCode: string | null;
  firstOpenedAt: string | null;
  lastRespondedAt: string | null;
  revokedAt: string | null;
  tokenGeneration: number;
  /** An anonymized household's link is gone for good: regenerate → 409 conflict ANONYMIZED. */
  anonymized: boolean;
}

export interface InvitationRequestContext {
  method: string;
  rest: string;
  url: URL;
  body: unknown;
  request: Request;
  wedding: Wedding;
  requireRole: (role: 'EDITOR' | 'OWNER') => Reply | undefined;
  requireWritable: () => Reply | undefined;
}

export class FakeInvitations {
  /** Household id → its invitation. */
  private readonly byHousehold = new Map<string, StoredInvitation>();
  /** Idempotency-Key → the send's reply (D-33). */
  readonly sendKeys = new Map<string, Reply>();
  /** The token generation of every link revealed, in order (the URL itself is built per reveal). */
  readonly reveals: string[] = [];

  constructor(private readonly guests: FakeGuests) {}

  /** Every household's invitation, created on first sight (households are created with one, INV-1). */
  private all(): StoredInvitation[] {
    const result: StoredInvitation[] = [];
    for (const household of this.guests.households.values()) {
      let stored = this.byHousehold.get(household.id);
      if (stored === undefined) {
        stored = {
          id: newId(),
          householdId: household.id,
          deliveryStatus: 'NOT_SENT',
          lastSentAt: null,
          lastFailureCode: null,
          firstOpenedAt: null,
          lastRespondedAt: null,
          revokedAt: null,
          tokenGeneration: 1,
          anonymized: false,
        };
        this.byHousehold.set(household.id, stored);
      }
      result.push(stored);
    }
    return result;
  }

  /** The invitation of a household (for test setup). */
  of(householdId: string): StoredInvitation {
    const found = this.all().find((invitation) => invitation.householdId === householdId);
    if (found === undefined) throw new Error(`no household ${householdId}`);
    return found;
  }

  /** Invitations per display state (the dashboard's `invitations`, API.md §B8). */
  stateCounts(): InvitationStateCounts {
    const counts: InvitationStateCounts = { NOT_SENT: 0, SENDING: 0, SENT: 0, OPENED: 0, RESPONDED: 0, FAILED: 0, REVOKED: 0 };
    for (const stored of this.all()) counts[this.view(stored).displayState] += 1;
    return counts;
  }

  /** The delivery outcome of a SENDING invitation (EmailDispatched / EmailFailed). */
  deliver(householdId: string, outcome: 'SENT' | { failure: string }): void {
    const invitation = this.of(householdId);
    if (invitation.deliveryStatus !== 'SENDING') return;
    invitation.deliveryStatus = outcome === 'SENT' ? 'SENT' : 'FAILED';
    invitation.lastFailureCode = outcome === 'SENT' ? null : outcome.failure;
  }

  private view(stored: StoredInvitation): Invitation {
    const household = this.guests.households.get(stored.householdId);
    const members = [...this.guests.guests.values()].filter((guest) => guest.householdId === stored.householdId);
    const displayState =
      stored.revokedAt !== null ? 'REVOKED' : stored.lastRespondedAt !== null ? 'RESPONDED' : stored.firstOpenedAt !== null ? 'OPENED' : stored.deliveryStatus;
    return {
      id: stored.id,
      householdId: stored.householdId,
      householdName: household?.displayName ?? '',
      hasContactEmail: (household?.contactEmail ?? null) !== null,
      displayState,
      deliveryStatus: stored.deliveryStatus,
      lastSentAt: stored.lastSentAt,
      lastFailureCode: stored.lastFailureCode,
      firstOpenedAt: stored.firstOpenedAt,
      lastRespondedAt: stored.lastRespondedAt,
      revokedAt: stored.revokedAt,
      tokenGeneration: stored.tokenGeneration,
      memberCount: members.length,
      attendingCount: 0,
      anonymized: household?.anonymized ?? false,
      personalLinks: false,
      personalInvitations: [],
    };
  }

  handle(context: InvitationRequestContext): Reply | undefined {
    const { method, rest, body, wedding } = context;
    const write = () => context.requireRole('EDITOR') ?? context.requireWritable();
    const links = () => write() ?? (wedding.status === 'PLANNING' ? undefined : problem(409, 'WEDDING_NOT_PLANNING', { weddingStatus: wedding.status }));

    if (rest === 'invitations' && method === 'GET') return this.list(context.url, undefined);
    if (rest === 'invitations/search' && method === 'POST') return invalidBody(body, SEARCH) ?? this.list(context.url, (body as SearchRequest).q);
    if (rest === 'invitations/send' && method === 'POST') {
      return invalidBody(body, SEND) ?? links() ?? this.send(body as SendInvitationsRequest, context.request.headers()['idempotency-key']);
    }
    const match = /^invitations\/([^/]+)(?:\/(link|revoke|regenerate))?$/.exec(rest);
    if (match === null) return undefined;
    const stored = this.all().find((invitation) => invitation.id === match[1]);
    const action = match[2];
    if (action === undefined && method === 'GET') return stored === undefined ? problem(404, 'NOT_FOUND') : { status: 200, body: this.view(stored) };
    if (method !== 'POST' || action === undefined) return undefined;
    const refused = action === 'revoke' ? write() : links();
    if (refused !== undefined) return refused;
    if (stored === undefined) return problem(404, 'NOT_FOUND');
    if (action === 'link') {
      if (stored.revokedAt !== null) return problem(409, 'INVITATION_REVOKED');
      this.reveals.push(String(stored.tokenGeneration));
      const token = `E2eRsvpToken${String(stored.tokenGeneration)}`.padEnd(43, 'x');
      return { status: 200, body: { url: `https://app.weddingflow.test/rsvp#${token}`, tokenGeneration: stored.tokenGeneration }, headers: { 'Cache-Control': 'no-store' } };
    }
    if (action === 'revoke') {
      if (stored.revokedAt === null) {
        stored.revokedAt = NOW;
        if (stored.deliveryStatus === 'SENDING') stored.deliveryStatus = 'NOT_SENT';
      }
      return { status: 200, body: this.view(stored) };
    }
    if (stored.anonymized) return problem(409, 'ANONYMIZED', { type: 'https://weddingflow.test/problems/conflict' });
    stored.revokedAt = null;
    stored.tokenGeneration += 1;
    if (stored.deliveryStatus === 'SENDING') stored.deliveryStatus = 'NOT_SENT';
    // D-86: the new link can be sent again (LLD §5.2).
    if (stored.lastFailureCode === 'LINK_UNREADABLE') {
      stored.deliveryStatus = 'NOT_SENT';
      stored.lastFailureCode = null;
    }
    return { status: 200, body: this.view(stored) };
  }

  private list(url: URL, q: string | undefined): Reply {
    const states = url.searchParams.getAll('state');
    const [field = 'householdName', direction = 'asc'] = (url.searchParams.get('sort') ?? 'householdName').split(',');
    const page = Number(url.searchParams.get('page') ?? '0');
    const size = Number(url.searchParams.get('size') ?? '50');
    const householdId = url.searchParams.get('householdId');
    const needle = q?.toLowerCase();
    const sign = direction === 'desc' ? -1 : 1;
    const items = this.all()
      .map((stored) => this.view(stored))
      .filter((invitation) => states.length === 0 || states.includes(invitation.displayState))
      .filter((invitation) => householdId === null || invitation.householdId === householdId)
      .filter((invitation) => needle === undefined || invitation.householdName.toLowerCase().includes(needle))
      .sort((a, b) => {
        if (field === 'householdName') return sign * a.householdName.localeCompare(b.householdName);
        const left = field === 'lastSentAt' ? a.lastSentAt : a.lastRespondedAt;
        const right = field === 'lastSentAt' ? b.lastSentAt : b.lastRespondedAt;
        if (left === right) return 0;
        if (left === null) return 1;
        if (right === null) return -1;
        return sign * left.localeCompare(right);
      });
    return { status: 200, body: { items: items.slice(page * size, (page + 1) * size), page, size, totalItems: items.length } };
  }

  private send(request: SendInvitationsRequest, key: string | undefined): Reply {
    if (key === undefined || !/^[A-Za-z0-9._:-]{1,255}$/.test(key)) {
      return problem(400, 'VALIDATION_FAILED', { errors: [{ pointer: '#/header/Idempotency-Key', code: 'IDEMPOTENCY_KEY_REQUIRED', detail: 'x' }] });
    }
    const replay = this.sendKeys.get(key);
    if (replay !== undefined) return replay;
    const all = this.all();
    const response: SendInvitationsResponse = { requestId: newId(), queued: [], skipped: [], queuedGuests: [] };
    for (const id of request.invitationIds ?? []) {
      const stored = all.find((invitation) => invitation.id === id);
      if (stored === undefined) return problem(404, 'NOT_FOUND');
      const view = this.view(stored);
      if (stored.revokedAt !== null) response.skipped.push({ invitationId: id, reason: 'REVOKED', guestId: null });
      else if (stored.deliveryStatus === 'FAILED' && stored.lastFailureCode === 'LINK_UNREADABLE') response.skipped.push({ invitationId: id, reason: 'LINK_UNREADABLE', guestId: null });
      else if (!view.hasContactEmail) response.skipped.push({ invitationId: id, reason: 'NO_CONTACT_EMAIL', guestId: null });
      else if (stored.deliveryStatus === 'SENDING') response.skipped.push({ invitationId: id, reason: 'ALREADY_SENDING', guestId: null });
      else {
        stored.deliveryStatus = 'SENDING';
        stored.lastSentAt = NOW;
        stored.lastFailureCode = null;
        response.queued.push(id);
      }
    }
    const reply: Reply = { status: 202, body: response };
    this.sendKeys.set(key, reply);
    return reply;
  }

  /** Marks a household's link as removed for good (erasure, retention). */
  anonymize(householdId: string): void {
    const invitation = this.of(householdId);
    invitation.anonymized = true;
    invitation.revokedAt = NOW;
  }
}
