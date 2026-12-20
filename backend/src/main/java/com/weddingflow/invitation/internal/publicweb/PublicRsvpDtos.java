package com.weddingflow.invitation.internal.publicweb;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonFormat;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.invitation.internal.app.RsvpPage;
import com.weddingflow.invitation.internal.app.RsvpSubmission;
import com.weddingflow.wedding.PublicWeddingDetails;

/**
 * Bodies of API.md §B7. The page carries no contact details, no couple notes and no ids other than
 * the household's guest ids and the meal option ids (RSVP-2, TM-I3).
 */
final class PublicRsvpDtos {

    private PublicRsvpDtos() {
    }

    @Schema(name = "RsvpPage")
    record RsvpPageResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) PublicWedding wedding,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Deadline passed: read-only form (RSVP-5)")
            boolean closed,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "date") LocalDate deadline,
            @Schema(requiredMode = RequiredMode.REQUIRED) String householdName,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Plus-ones the form may name (RSVP-4)")
            int plusOneAllowance,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Send it back with the submission (RSVP-6)")
            long rsvpVersion,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<RsvpMember> members,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Active options only") List<RsvpMealOption> mealOptions,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"boolean", "null"},
                    description = "null on GET; on PUT, true iff this save queued (or merged into) the summary email "
                            + "(G-7, D-18)")
            Boolean confirmationEmailSent) {

        static RsvpPageResponse of(RsvpPage page) {
            PublicWeddingDetails w = page.wedding();
            return new RsvpPageResponse(
                    new PublicWedding(w.displayName(), w.partner1(), w.partner2().orElse(null), w.eventDate(),
                            w.startTime().orElse(null), w.zone().getId(), w.venueName().orElse(null),
                            w.venueAddress().orElse(null), w.locale().toLanguageTag(),
                            w.invitationMessage().orElse(null)),
                    page.closed(), page.deadline().orElse(null), page.householdName(), page.plusOneAllowance(),
                    page.rsvpVersion(),
                    page.members().stream().map(m -> new RsvpMember(m.guestId(), m.firstName(), m.lastName().orElse(null),
                            m.ageGroup(), m.origin(), m.answer().map(a -> new RsvpAnswer(a.attending(),
                                    a.mealOptionId().orElse(null), a.dietaryNotes().orElse(null))).orElse(null)))
                            .toList(),
                    page.mealOptions().stream().map(o -> new RsvpMealOption(o.id(), o.name())).toList(),
                    page.confirmationEmailSent().orElse(null));
        }
    }

    @Schema(name = "RsvpWedding")
    record PublicWedding(
            @Schema(requiredMode = RequiredMode.REQUIRED) String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED) String partner1Name,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String partner2Name,
            @Schema(requiredMode = RequiredMode.REQUIRED) LocalDate eventDate,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, pattern = "^\\d{2}:\\d{2}$")
            @JsonFormat(pattern = "HH:mm") LocalTime startTime,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "IANA region id") String timeZone,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String venueName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String venueAddress,
            @Schema(requiredMode = RequiredMode.REQUIRED, allowableValues = {"en", "he"}) String locale,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String invitationMessage) {
    }

    @Schema(name = "RsvpMember")
    record RsvpMember(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String lastName,
            @Schema(requiredMode = RequiredMode.REQUIRED) AgeGroup ageGroup,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "PLUS_ONE members are answered through plusOnes") GuestOrigin origin,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"object", "null"},
                    description = "null = not answered yet") RsvpAnswer answer) {
    }

    @Schema(name = "RsvpAnswer")
    record RsvpAnswer(
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean attending,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid") UUID mealOptionId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String dietaryNotes) {
    }

    @Schema(name = "RsvpMealOption")
    record RsvpMealOption(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                          @Schema(requiredMode = RequiredMode.REQUIRED) String name) {
    }

    @Schema(name = "RsvpSubmission")
    record RsvpSubmissionRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The page's rsvpVersion (RSVP-6)")
            Long rsvpVersion,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Each member except PLUS_ONE members exactly once") List<AnswerRequest> answers,
            @Schema(description = "The full desired set of plus-ones: existing ones left out are removed (RSVP-4)")
            List<PlusOneRequest> plusOnes) {

        RsvpSubmission toSubmission() {
            return new RsvpSubmission(rsvpVersion,
                    answers == null ? null : answers.stream().map(a -> a == null ? null
                            : new RsvpSubmission.AnswerInput(a.guestId(), a.attending(), a.mealOptionId(),
                                    a.dietaryNotes())).toList(),
                    plusOnes == null ? null : plusOnes.stream().map(p -> p == null ? null
                            : new RsvpSubmission.PlusOneInput(p.existingId(), p.firstName(), p.lastName(), p.ageGroup(),
                                    p.attending(), p.mealOptionId(), p.dietaryNotes())).toList());
        }
    }

    @Schema(name = "RsvpAnswerInput")
    record AnswerRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) Boolean attending,
            @Schema(description = "Only when attending; an active option") UUID mealOptionId,
            @Schema(maxLength = 500, description = "Only when attending") String dietaryNotes) {

        @Override
        public String toString() {
            return "AnswerRequest[guestId=" + guestId + "]";
        }
    }

    @Schema(name = "RsvpPlusOneInput")
    record PlusOneRequest(
            @Schema(description = "An existing PLUS_ONE member's guestId; absent for a new plus-one") UUID existingId,
            @Schema(requiredMode = RequiredMode.REQUIRED, minLength = 1, maxLength = 100) String firstName,
            @Schema(maxLength = 100) String lastName,
            @Schema(requiredMode = RequiredMode.REQUIRED) AgeGroup ageGroup,
            @Schema(requiredMode = RequiredMode.REQUIRED) Boolean attending,
            @Schema(description = "Only when attending; an active option") UUID mealOptionId,
            @Schema(maxLength = 500, description = "Only when attending") String dietaryNotes) {

        @Override
        public String toString() {
            return "PlusOneRequest[existingId=" + existingId + "]";
        }
    }
}
