package com.weddingflow.invitation.internal.app;

import java.util.List;
import java.util.UUID;

import com.weddingflow.guest.AgeGroup;

/**
 * {@code PUT /public/rsvp} (API.md §B7 {@code RsvpSubmission}, LLD §3.4), raw from the client:
 * every member except plus-ones answered exactly once; {@code plusOnes} is the full desired set
 * (existing ones absent from it are removed). Validated by {@link RsvpService}.
 */
public record RsvpSubmission(Long rsvpVersion, List<AnswerInput> answers, List<PlusOneInput> plusOnes) {

    public record AnswerInput(UUID guestId, Boolean attending, UUID mealOptionId, String dietaryNotes) {

        @Override
        public String toString() {
            return "AnswerInput[guestId=" + guestId + "]";
        }
    }

    /**
     * {@code broughtByGuestId} (D-106): the member who brings a new plus-one (absent = the
     * household's pool on the household link, the link's own person on a personal link); for an
     * existing plus-one it may only repeat its current bringer.
     */
    public record PlusOneInput(UUID existingId, String firstName, String lastName, AgeGroup ageGroup,
                               Boolean attending, UUID mealOptionId, String dietaryNotes, UUID broughtByGuestId) {

        public PlusOneInput(UUID existingId, String firstName, String lastName, AgeGroup ageGroup, Boolean attending,
                            UUID mealOptionId, String dietaryNotes) {
            this(existingId, firstName, lastName, ageGroup, attending, mealOptionId, dietaryNotes, null);
        }

        @Override
        public String toString() {
            return "PlusOneInput[existingId=" + existingId + "]";
        }
    }
}
