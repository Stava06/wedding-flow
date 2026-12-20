package com.weddingflow.invitation.internal.app;

import java.time.Instant;
import java.util.UUID;

import com.weddingflow.guest.GuestQueries.HouseholdSummary;
import com.weddingflow.invitation.internal.persistence.InvitationSql.InvitationRow;

/**
 * One invitation as the couple sees it (API.md §B6). No contact address and no token: only the
 * household's name and whether it has an email. {@code revokedAt} is also set for a link
 * anonymized for good (PRV-2, D-77); {@code anonymized} tells that case apart, so the SPA can hide
 * Regenerate (D-86). {@code attendingCount}: un-erased members answered attending (G-5, D-84).
 */
public record InvitationView(UUID id, UUID householdId, String householdName, boolean hasContactEmail,
                             DisplayState displayState, String deliveryStatus, Instant lastSentAt,
                             String lastFailureCode, Instant firstOpenedAt, Instant lastRespondedAt,
                             Instant revokedAt, int tokenGeneration, int memberCount, int attendingCount,
                             boolean anonymized) {

    static InvitationView of(InvitationRow row, HouseholdSummary household, int attendingCount) {
        return new InvitationView(row.id(), row.householdId(), household.displayName(), household.hasContactEmail(),
                DisplayState.of(row), row.deliveryStatus(), row.lastSentAt(), row.lastFailureCode(),
                row.firstOpenedAt(), row.lastRespondedAt(),
                row.revokedAt() != null ? row.revokedAt() : row.anonymizedAt(), row.tokenGeneration(),
                household.memberCount(), attendingCount, row.anonymizedAt() != null);
    }
}
