package com.weddingflow.invitation.internal.app;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.wedding.PublicWeddingDetails;

/**
 * The public RSVP page (API.md §B7 {@code RsvpPage}): built only from the resolved household (RSVP-2).
 * No contact details, notes of the couple or other households; ids are the members' guest ids
 * and the meal option ids only. {@code plusOneAllowance} is what the form may still use (erased
 * plus-ones keep their slot). {@code confirmationEmailSent} is empty on {@code GET} (G-7).
 */
public record RsvpPage(PublicWeddingDetails wedding, boolean closed, Optional<LocalDate> deadline,
                       String householdName, int plusOneAllowance, long rsvpVersion, List<Member> members,
                       List<MealOption> mealOptions, Optional<Boolean> confirmationEmailSent) {

    public record Member(UUID guestId, String firstName, Optional<String> lastName, AgeGroup ageGroup,
                         GuestOrigin origin, Optional<Answer> answer) {
    }

    public record Answer(boolean attending, Optional<UUID> mealOptionId, Optional<String> dietaryNotes) {
    }

    public record MealOption(UUID id, String name) {
    }

    RsvpPage withConfirmation(boolean sent) {
        return new RsvpPage(wedding, closed, deadline, householdName, plusOneAllowance, rsvpVersion, members,
                mealOptions, Optional.of(sent));
    }
}
