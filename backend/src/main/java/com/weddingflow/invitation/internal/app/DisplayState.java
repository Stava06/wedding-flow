package com.weddingflow.invitation.internal.app;

import com.weddingflow.invitation.internal.persistence.InvitationSql.InvitationRow;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql;

/**
 * INV-3: the state shown for an invitation, derived from its independent facts (DBD §4.4, LLD
 * §5.2): {@code REVOKED > RESPONDED > OPENED > delivery_status}. An anonymized link (PRV-2, D-77)
 * shows as {@code REVOKED}. {@code OPENED} and {@code RESPONDED} are written by the public RSVP
 * (slice 7.5).
 */
public enum DisplayState {
    NOT_SENT, SENDING, SENT, FAILED, OPENED, RESPONDED, REVOKED;

    static DisplayState of(InvitationRow row) {
        return of(row.linkDead(), row.lastRespondedAt() != null, row.firstOpenedAt() != null, row.deliveryStatus());
    }

    /** D-106: a personal link's state, by the same rule. */
    static DisplayState of(PersonalInvitationSql.PersonalRow row) {
        return of(row.linkDead(), row.lastRespondedAt() != null, row.firstOpenedAt() != null, row.deliveryStatus());
    }

    private static DisplayState of(boolean dead, boolean responded, boolean opened, String deliveryStatus) {
        if (dead) {
            return REVOKED;
        }
        if (responded) {
            return RESPONDED;
        }
        if (opened) {
            return OPENED;
        }
        return valueOf(deliveryStatus);
    }
}
