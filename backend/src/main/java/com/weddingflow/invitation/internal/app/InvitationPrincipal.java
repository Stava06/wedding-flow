package com.weddingflow.invitation.internal.app;

import java.util.Objects;
import java.util.UUID;

/**
 * Who a public RSVP request acts for (LLD §9.3): the household behind a resolved token, and the
 * token generation it resolved to (re-checked under L2, CONCURRENCY §5 step 2). Ids only: the
 * token itself is dropped once hashed.
 */
public record InvitationPrincipal(UUID weddingId, UUID invitationId, UUID householdId, int tokenGeneration) {

    public InvitationPrincipal {
        Objects.requireNonNull(weddingId, "weddingId");
        Objects.requireNonNull(invitationId, "invitationId");
        Objects.requireNonNull(householdId, "householdId");
    }
}
