package com.weddingflow.invitation.internal.app;

/** {@code sort} of the invitation list (API.md §B6); timestamps sort {@code null} last either way. */
public enum InvitationSort {
    HOUSEHOLD_NAME_ASC, HOUSEHOLD_NAME_DESC, LAST_SENT_AT_ASC, LAST_SENT_AT_DESC, LAST_RESPONDED_AT_ASC,
    LAST_RESPONDED_AT_DESC
}
