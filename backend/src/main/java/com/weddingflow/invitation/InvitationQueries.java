package com.weddingflow.invitation;

import com.weddingflow.shared.WeddingId;

/**
 * Read API of the invitation module for other modules (LLD §3.4): the dashboard's invitation
 * counts (J3, DSH-3, slice 7.7). Joins the caller's transaction and reads only the given wedding.
 */
public interface InvitationQueries {

    /** The wedding's invitations (one per household, INV-1) by display state, in one aggregate query. */
    InvitationCounts counts(WeddingId wedding);

    /**
     * Invitations per display state ({@code REVOKED > RESPONDED > OPENED > delivery status}, INV-3;
     * every invitation is in exactly one), plus {@code householdsResponded}: the invitations whose
     * household submitted at least once (D-44), revoked ones included.
     */
    record InvitationCounts(int notSent, int sending, int sent, int failed, int opened, int responded,
                            int revoked, int householdsResponded) {

        /** Every invitation of the wedding, i.e. every household (INV-1). */
        public int total() {
            return notSent + sending + sent + failed + opened + responded + revoked;
        }
    }
}
