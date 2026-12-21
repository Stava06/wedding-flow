package com.weddingflow.invitation.internal.app;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Who a public RSVP request acts for (LLD §9.3): the household behind a resolved token, and the
 * token generation it resolved to (re-checked under L2, CONCURRENCY §5 step 2). Ids only: the
 * token itself is dropped once hashed. {@code invitationId} is always the household's invitation;
 * for a personal link (D-106) {@code personalInvitationId} and {@code guestId} name the link and
 * the one person it answers for, and {@code tokenGeneration} is that link's.
 */
public record InvitationPrincipal(UUID weddingId, UUID invitationId, UUID householdId, int tokenGeneration,
                                  Optional<UUID> personalInvitationId, Optional<UUID> guestId) {

    public InvitationPrincipal {
        Objects.requireNonNull(weddingId, "weddingId");
        Objects.requireNonNull(invitationId, "invitationId");
        Objects.requireNonNull(householdId, "householdId");
        Objects.requireNonNull(personalInvitationId, "personalInvitationId");
        Objects.requireNonNull(guestId, "guestId");
        if (personalInvitationId.isPresent() != guestId.isPresent()) {
            throw new IllegalArgumentException("a personal principal names both the link and the guest");
        }
    }

    /** A household link's principal. */
    public InvitationPrincipal(UUID weddingId, UUID invitationId, UUID householdId, int tokenGeneration) {
        this(weddingId, invitationId, householdId, tokenGeneration, Optional.empty(), Optional.empty());
    }

    /** D-106: the link answers for one person only. */
    public boolean personal() {
        return personalInvitationId.isPresent();
    }

    /** The rate-limit key of the link (P3/P4, API.md §A8): its own id and generation, one per live token. */
    public String linkKey() {
        return personalInvitationId.orElse(invitationId) + ":" + tokenGeneration;
    }
}
