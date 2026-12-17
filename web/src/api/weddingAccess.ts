// What the signed-in member may do on a wedding (UX.md §5.1, THREAT_MODEL §5). The UI hides what
// the role can't do; the backend still enforces every rule (API.md §B0).
import type { Wedding } from './generated/model';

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
  /** WRITE intent, EDITOR+: wedding details, meal options. */
  canEdit: boolean;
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
}

export function permissionsOf(wedding: Pick<Wedding, 'myRole' | 'status'>): WeddingPermissions {
  const readOnly = isReadOnly(wedding.status);
  const owner = wedding.myRole === 'OWNER';
  return {
    readOnly,
    canEdit: !readOnly && hasRole(wedding.myRole, 'EDITOR'),
    canSeeInvites: owner,
    canInvite: owner && !readOnly,
    canManageMembers: owner,
    canCancel: owner && wedding.status === 'PLANNING',
    canDelete: owner,
    canSeeDanger: owner,
  };
}
