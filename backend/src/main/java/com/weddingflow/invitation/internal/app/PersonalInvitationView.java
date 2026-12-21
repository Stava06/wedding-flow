package com.weddingflow.invitation.internal.app;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.guest.GuestQueries.Member;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql.PersonalRow;

/**
 * One adult's personal link as the couple sees it (API.md §B6 {@code PersonalInvitation}, D-106).
 * A member whose link was never issued has no row yet: {@code id} is empty, the state is
 * {@code NOT_SENT} and {@code tokenGeneration} is 0; the first reveal, send or regenerate issues
 * it. No email address and no token: only whether the person has an email. {@code attending}: the
 * member's current answer, empty without one.
 */
public record PersonalInvitationView(Optional<UUID> id, UUID guestId, String firstName, Optional<String> lastName,
                                     boolean hasEmail, int plusOneAllowance, DisplayState displayState,
                                     String deliveryStatus, Instant lastSentAt, String lastFailureCode,
                                     Instant firstOpenedAt, Instant lastRespondedAt, Instant revokedAt,
                                     int tokenGeneration, boolean anonymized, Optional<Boolean> attending) {

    static PersonalInvitationView of(Member member, Optional<PersonalRow> row, Optional<Boolean> attending) {
        if (row.isEmpty()) {
            return new PersonalInvitationView(Optional.empty(), member.id().value(), member.firstName(),
                    member.lastName(), member.email().isPresent(), member.plusOneAllowance(), DisplayState.NOT_SENT,
                    "NOT_SENT", null, null, null, null, null, 0, false, attending);
        }
        PersonalRow r = row.get();
        return new PersonalInvitationView(Optional.of(r.id()), member.id().value(), member.firstName(),
                member.lastName(), member.email().isPresent(), member.plusOneAllowance(), DisplayState.of(r),
                r.deliveryStatus(), r.lastSentAt(), r.lastFailureCode(), r.firstOpenedAt(), r.lastRespondedAt(),
                r.revokedAt() != null ? r.revokedAt() : r.anonymizedAt(), r.tokenGeneration(),
                r.anonymizedAt() != null, attending);
    }

    @Override
    public String toString() {
        return "PersonalInvitationView[guestId=" + guestId + ", displayState=" + displayState + "]";
    }
}
