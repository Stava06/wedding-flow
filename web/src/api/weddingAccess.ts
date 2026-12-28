// What the signed-in member may do on a wedding (UX.md §5.1, THREAT_MODEL §5). The UI hides what
// the role can't do; the backend still enforces every rule (API.md §B0).
import type { Wedding } from './generated/model';
import { addMonths, instantDateIn } from '../i18n/format';

type Role = Wedding['myRole'];
type Status = Wedding['status'];

const RANK: Record<string, number> = { VIEWER: 1, EDITOR: 2, OWNER: 3 };

export function hasRole(role: Role, minimum: Role): boolean {
  return (RANK[role] ?? 0) >= (RANK[minimum] ?? Number.POSITIVE_INFINITY);
}

/** `ARCHIVED` and `CANCELLED` weddings are read-only (WED-4, D-37). Unknown statuses count as read-only. */
export function isReadOnly(status: Status): boolean {
  return status !== 'PLANNING' && status !== 'COMPLETED';
}

export interface WeddingPermissions {
  readOnly: boolean;
  /** WRITE intent, EDITOR+: wedding details, meal options, guests, households, tags, import. */
  canEdit: boolean;
  /** EDITOR+ on every status: the guest CSV export (D-42) and guest erasure (DELETE intent, PRV-3, D-37). */
  canExport: boolean;
  canErase: boolean;
  /** OWNER: co-owner invites (list, create, revoke). Creating needs a writable wedding. */
  canSeeInvites: boolean;
  canInvite: boolean;
  /** MEMBERSHIP intent (D-47): OWNER changes roles and removes members on every status. */
  canManageMembers: boolean;
  /** OWNER, `PLANNING` only (WED-3). */
  canCancel: boolean;
  /** OWNER, DELETE intent, every status (WED-6). */
  canDelete: boolean;
  /** The danger page (`/settings/danger`) is for owners only. */
  canSeeDanger: boolean;
  /** WRITE intent, EDITOR+ (INV-4…INV-6): revoke on a writable wedding. */
  canManageInvitations: boolean;
  /** Send, copy and regenerate need links that work: `PLANNING` only (INV-7; `COMPLETED` → 409). */
  canUseInvitationLinks: boolean;
  /** D-125: EDITOR+ record a household's answer, `PLANNING` only (also after the RSVP deadline). */
  canRecordAnswers: boolean;
}

export function permissionsOf(wedding: Pick<Wedding, 'myRole' | 'status'>): WeddingPermissions {
  const readOnly = isReadOnly(wedding.status);
  const owner = wedding.myRole === 'OWNER';
  return {
    readOnly,
    canEdit: !readOnly && hasRole(wedding.myRole, 'EDITOR'),
    canExport: hasRole(wedding.myRole, 'EDITOR'),
    canErase: hasRole(wedding.myRole, 'EDITOR'),
    canSeeInvites: owner,
    canInvite: owner && !readOnly,
    canManageMembers: owner,
    canCancel: owner && wedding.status === 'PLANNING',
    canDelete: owner,
    canSeeDanger: owner,
    canManageInvitations: !readOnly && hasRole(wedding.myRole, 'EDITOR'),
    canUseInvitationLinks: wedding.status === 'PLANNING' && hasRole(wedding.myRole, 'EDITOR'),
    canRecordAnswers: wedding.status === 'PLANNING' && hasRole(wedding.myRole, 'EDITOR'),
  };
}

/**
 * The date an ownerless read-only wedding is anonymized (UX.md §5.2, D-23): `ARCHIVED` →
 * eventDate + 12 months; `CANCELLED` → min(cancelledAt, eventDate) + 12 months.
 */
export function anonymizationDate(wedding: Wedding): string | undefined {
  if (wedding.status === 'ARCHIVED') return addMonths(wedding.eventDate, 12);
  if (wedding.status === 'CANCELLED') {
    const cancelled = wedding.cancelledAt === null ? wedding.eventDate : instantDateIn(wedding.cancelledAt, wedding.timeZone);
    return addMonths(cancelled < wedding.eventDate ? cancelled : wedding.eventDate, 12);
  }
  return undefined;
}
