package com.weddingflow.notification;

/** What an email is about; selects the {@link EmailContentProvider} that renders it (LLD §3.6). */
public enum EmailKind {
    /** Guest invitation (INV-1…8), rendered by {@code invitation}. */
    INVITATION,
    /** Co-owner invite (IAM-6), rendered by {@code wedding}. */
    MEMBER_INVITE,
    /** Guest RSVP confirmation (NTF-5, D-18), rendered by {@code invitation}. */
    RSVP_CONFIRMATION
}
