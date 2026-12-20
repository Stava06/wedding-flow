package com.weddingflow.invitation.internal.app;

import com.weddingflow.invitation.internal.persistence.InvitationSql.InvitationRow;

/**
 * INV-3: the state shown for an invitation, derived from its independent facts (DBD §4.4, LLD
 * §5.2): {@code REVOKED > RESPONDED > OPENED > delivery_status}. An anonymized link (PRV-2, D-77)
 * shows as {@code REVOKED}. {@code OPENED} and {@code RESPONDED} are written by the public RSVP
 * (slice 7.5); until then the facts are never set.
 */
public enum DisplayState {
    NOT_SENT, SENDING, SENT, FAILED, OPENED, RESPONDED, REVOKED;

    static DisplayState of(InvitationRow row) {
        if (row.linkDead()) {
            return REVOKED;
        }
        if (row.lastRespondedAt() != null) {
            return RESPONDED;
        }
        if (row.firstOpenedAt() != null) {
            return OPENED;
        }
        return valueOf(row.deliveryStatus());
    }
}
