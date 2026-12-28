import { describe, expect, it } from 'vitest';
import { hasRole, isReadOnly, permissionsOf } from './weddingAccess';

describe('role and status rules (UX.md §5.1, §5.2; D-37, D-47)', () => {
  it('ranks roles', () => {
    expect(hasRole('OWNER', 'EDITOR')).toBe(true);
    expect(hasRole('EDITOR', 'EDITOR')).toBe(true);
    expect(hasRole('VIEWER', 'EDITOR')).toBe(false);
  });

  it('treats ARCHIVED, CANCELLED and unknown statuses as read-only; COMPLETED is not', () => {
    expect(isReadOnly('PLANNING')).toBe(false);
    expect(isReadOnly('COMPLETED')).toBe(false);
    expect(isReadOnly('ARCHIVED')).toBe(true);
    expect(isReadOnly('CANCELLED')).toBe(true);
    expect(isReadOnly('SOMETHING_NEW' as 'PLANNING')).toBe(true);
  });

  it('gives an OWNER of a planning wedding everything', () => {
    expect(permissionsOf({ myRole: 'OWNER', status: 'PLANNING' })).toEqual({
      readOnly: false,
      canEdit: true,
      canExport: true,
      canErase: true,
      canSeeInvites: true,
      canInvite: true,
      canManageMembers: true,
      canCancel: true,
      canDelete: true,
      canSeeDanger: true,
      canManageInvitations: true,
      canUseInvitationLinks: true,
      canRecordAnswers: true,
    });
  });

  it('keeps membership and deletion, but not writes or invites, on a read-only wedding', () => {
    const p = permissionsOf({ myRole: 'OWNER', status: 'CANCELLED' });
    expect(p).toMatchObject({ readOnly: true, canEdit: false, canInvite: false, canManageMembers: true, canDelete: true, canCancel: false });
    // Export and erasure stay available to EDITOR+ on a read-only wedding (D-37, D-42).
    expect(permissionsOf({ myRole: 'EDITOR', status: 'ARCHIVED' })).toMatchObject({ canEdit: false, canExport: true, canErase: true });
    expect(permissionsOf({ myRole: 'VIEWER', status: 'PLANNING' })).toMatchObject({ canExport: false, canErase: false });
  });

  it('lets an EDITOR edit but not manage members; a VIEWER only reads', () => {
    expect(permissionsOf({ myRole: 'EDITOR', status: 'PLANNING' })).toMatchObject({
      canEdit: true,
      canSeeInvites: false,
      canManageMembers: false,
      canSeeDanger: false,
    });
    expect(permissionsOf({ myRole: 'VIEWER', status: 'PLANNING' })).toMatchObject({ canEdit: false, canManageMembers: false });
  });

  it('keeps revoke on a COMPLETED wedding but not send, copy or regenerate (INV-7); a VIEWER gets none', () => {
    expect(permissionsOf({ myRole: 'EDITOR', status: 'COMPLETED' })).toMatchObject({ canManageInvitations: true, canUseInvitationLinks: false });
    expect(permissionsOf({ myRole: 'OWNER', status: 'ARCHIVED' })).toMatchObject({ canManageInvitations: false, canUseInvitationLinks: false });
    expect(permissionsOf({ myRole: 'VIEWER', status: 'PLANNING' })).toMatchObject({ canManageInvitations: false, canUseInvitationLinks: false });
    // D-125: recording an answer is EDITOR+ on a planning wedding only.
    expect(permissionsOf({ myRole: 'EDITOR', status: 'PLANNING' })).toMatchObject({ canRecordAnswers: true });
    expect(permissionsOf({ myRole: 'VIEWER', status: 'PLANNING' })).toMatchObject({ canRecordAnswers: false });
    expect(permissionsOf({ myRole: 'OWNER', status: 'COMPLETED' })).toMatchObject({ canRecordAnswers: false });
  });

  it('allows cancelling only while PLANNING', () => {
    expect(permissionsOf({ myRole: 'OWNER', status: 'COMPLETED' }).canCancel).toBe(false);
  });
});
