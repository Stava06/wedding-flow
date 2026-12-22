// Dashboard helpers (UX.md §6.4, API.md §B8, DSH-1…4): the shared polled query, the derived
// figures and the getting-started checklist state. The dashboard and the invitations screen use the
// same query (one cache entry per wedding), so the filter-chip counts poll with it (UX.md §6.9).
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { getDashboard, getDashboardActivity, getGetDashboardActivityQueryKey, getGetDashboardQueryKey } from './generated/endpoints/dashboard/dashboard';
import type { ActivityChanges, Dashboard, InvitationStateCounts } from './generated/model';

/** Polling interval of the dashboard (UX.md §4, A-11); never cached by the server (DSH-6). */
export const DASHBOARD_POLL_MS = 15_000;

/**
 * `getDashboard`, polled every 15 s while the tab is visible (the query client's default turns
 * background polling off). `poll: false` pauses it, for example while a dialog is open.
 */
export function useDashboard(weddingId: string, { poll = true }: { poll?: boolean } = {}) {
  return useQuery({
    queryKey: getGetDashboardQueryKey(weddingId),
    queryFn: ({ signal }) => getDashboard(weddingId, { signal }),
    refetchInterval: poll ? DASHBOARD_POLL_MS : false,
  });
}

/** Recent activity (DSH-5): the first page's size, and how many more "Show more" adds, up to the API's maximum. */
export const ACTIVITY_PAGE_SIZE = 20;
export const ACTIVITY_MAX_SIZE = 100;

/**
 * `getDashboardActivity` (DSH-5), newest first, polled with the dashboard (D-58). "Show more" asks for
 * a larger first page instead of the next page, so a poll never shifts entries between pages as new
 * answers arrive; the previous list stays on screen while the larger one loads.
 */
export function useDashboardActivity(weddingId: string, size: number) {
  const params = { size };
  return useQuery({
    queryKey: getGetDashboardActivityQueryKey(weddingId, params),
    queryFn: ({ signal }) => getDashboardActivity(weddingId, params, { signal }),
    refetchInterval: DASHBOARD_POLL_MS,
    placeholderData: keepPreviousData,
  });
}

/** The parts of an activity summary worth a phrase, in display order; empty when nothing visible changed. */
export type ActivityPart = 'attending' | 'declined' | 'plusOnesAdded' | 'plusOnesRemoved' | 'mealChanges';

export function activityParts(changes: ActivityChanges): { part: ActivityPart; count: number }[] {
  const order: ActivityPart[] = ['attending', 'declined', 'plusOnesAdded', 'plusOnesRemoved', 'mealChanges'];
  return order.filter((part) => changes[part] > 0).map((part) => ({ part, count: changes[part] }));
}

/** The current time, re-read every `intervalMs` (the "Updated 12 s ago" indicator, UX.md §4). */
export function useNow(intervalMs = 1000): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => {
      setNow(Date.now());
    }, intervalMs);
    return () => {
      clearInterval(timer);
    };
  }, [intervalMs]);
  return now;
}

/** Invitations that went out (the checklist's "Send invitations" step, UX.md §6.4). */
export function invitationsSent(counts: InvitationStateCounts): number {
  return counts.SENT + counts.OPENED + counts.RESPONDED;
}

export type ChecklistStep = 'meals' | 'guests' | 'partner' | 'invitations' | 'tables';

/**
 * The getting-started checklist (UX.md §6.4), in display order. `meals` reads `Dashboard.meals`
 * (every option, retired ones included) instead of a second `listMealOptions` request. `partner` is
 * for owners only, so it is left out when `memberCount` is undefined (not an owner, or not loaded).
 */
export function checklistOf(dashboard: Dashboard, memberCount: number | undefined): { step: ChecklistStep; done: boolean }[] {
  const steps: { step: ChecklistStep; done: boolean }[] = [
    { step: 'meals', done: dashboard.meals.length > 0 },
    { step: 'guests', done: dashboard.guests.invited > 0 },
  ];
  if (memberCount !== undefined) steps.push({ step: 'partner', done: memberCount > 1 });
  steps.push(
    { step: 'invitations', done: invitationsSent(dashboard.invitations) > 0 },
    { step: 'tables', done: dashboard.seating.totalCapacity > 0 },
  );
  return steps;
}

const dismissedKey = (weddingId: string) => `wf.checklist.dismissed.${weddingId}`;

/** Whether the checklist was dismissed for this wedding (UX.md §6.4: `localStorage`, per wedding id). */
export function isChecklistDismissed(weddingId: string): boolean {
  try {
    return localStorage.getItem(dismissedKey(weddingId)) === '1';
  } catch {
    return false;
  }
}

export function dismissChecklist(weddingId: string): void {
  try {
    localStorage.setItem(dismissedKey(weddingId), '1');
  } catch {
    // Storage full or disabled: the checklist stays dismissed only while the page is open.
  }
}

/** A share of a total as a 0–100 bar width; 0 when the total is 0. */
export function percentOf(part: number, total: number): number {
  if (total <= 0) return 0;
  return Math.min(100, Math.max(0, (part / total) * 100));
}

/** Whole seconds between an instant and now, never negative (a server clock ahead of ours). */
export function secondsSince(instant: string, now: number): number {
  const at = Date.parse(instant);
  if (Number.isNaN(at)) return 0;
  return Math.max(0, Math.floor((now - at) / 1000));
}

/** `YYYY-MM-DD` plus whole days (the archive date, eventDate + 30 days, WED-4). */
export function addDays(value: string, days: number): string {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (match === null) return value;
  return new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3]) + days)).toISOString().slice(0, 10);
}
