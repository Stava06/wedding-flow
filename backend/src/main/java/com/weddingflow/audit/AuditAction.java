package com.weddingflow.audit;

/**
 * Audited actions (LLD §3.7, DATABASE_DESIGN §4.8, PRV-5, INV-5). Stored by name in
 * {@code audit_entry.action} (checked against {@code ^[A-Z_]{3,64}$}), so renaming a constant
 * changes stored data: add new constants, never rename or remove one.
 */
public enum AuditAction {
    MEMBER_ADDED,
    MEMBER_ROLE_CHANGED,
    MEMBER_REMOVED,
    INVITE_CREATED,
    INVITE_REVOKED,
    INVITE_ACCEPTED,
    LINK_REVEALED,
    LINK_REVOKED,
    LINK_REGENERATED,
    GUESTS_EXPORTED,
    GUEST_DELETED,
    GUEST_ERASED,
    GUESTS_MOVED,
    HOUSEHOLD_DELETED,
    WEDDING_CANCELLED,
    WEDDING_DELETED,
    WEDDING_TRANSFERRED,
    IMPORT_COMMITTED,
    /** D-106: a household's switch "each adult answers separately" turned on or off. */
    PERSONAL_LINKS_ENABLED,
    PERSONAL_LINKS_DISABLED,
    ACCOUNT_DELETED,
    /** SEAT-18: an AI seating suggestion was requested (D-101). */
    SEATING_SUGGESTION_REQUESTED,
    /** SEAT-20: an AI seating suggestion was applied to the plan (D-103). */
    SEATING_SUGGESTION_APPLIED,
    /** SEAT-10: the seating chart was exported as CSV for the caterer or venue. */
    SEATING_EXPORTED
}
