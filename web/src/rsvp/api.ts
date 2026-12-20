// The two public RSVP calls (API.md §B7), straight over the shared fetch wrapper: no TanStack Query
// in this entry (D-63). Every error is an ApiProblemError (RFC 9457) or an ApiNetworkError.
import type { RsvpPage, RsvpSubmission } from '../api/generated/model';
import { apiFetch } from '../api/http/fetcher';

const PATH = '/api/v1/public/rsvp';

function authorization(token: string): Record<string, string> {
  return { Authorization: `Invitation ${token}` };
}

export function getRsvp(token: string): Promise<RsvpPage> {
  return apiFetch<RsvpPage>(PATH, { method: 'GET', headers: authorization(token), cache: 'no-store' });
}

export function submitRsvp(token: string, submission: RsvpSubmission): Promise<RsvpPage> {
  return apiFetch<RsvpPage>(PATH, {
    method: 'PUT',
    headers: { ...authorization(token), 'Content-Type': 'application/json' },
    body: JSON.stringify(submission),
    cache: 'no-store',
  });
}
