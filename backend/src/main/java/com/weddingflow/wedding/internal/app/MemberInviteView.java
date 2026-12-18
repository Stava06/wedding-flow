package com.weddingflow.wedding.internal.app;

import java.time.Instant;
import java.util.UUID;

import com.weddingflow.shared.WeddingRole;

/** API.md §B2 {@code MemberInvite}: open invites only; {@code status} is computed, not stored. */
public record MemberInviteView(UUID id, String email, WeddingRole role, Status status, Instant expiresAt,
                               Instant createdAt, UUID invitedByUserId) {

    public enum Status { PENDING, EXPIRED }
}
