package com.weddingflow.wedding.internal.web;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonFormat;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.internal.app.WeddingView;
import com.weddingflow.wedding.internal.domain.WeddingDetails;

/** Request and response bodies of API.md §B3 (weddings). Optional response fields are present with {@code null}. */
final class WeddingDtos {

    private WeddingDtos() {
    }

    static final String CONTACT_EMAIL = "The couple's contact email: the Reply-To of invitation and RSVP confirmation "
            + "emails (A-09, D-85). Never shown to guests on the RSVP page.";

    @Schema(name = "Wedding")
    record WeddingResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED) String partner1Name,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String partner2Name,
            @Schema(requiredMode = RequiredMode.REQUIRED) LocalDate eventDate,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, pattern = "^\\d{2}:\\d{2}$")
            @JsonFormat(pattern = "HH:mm") LocalTime startTime,
            @Schema(requiredMode = RequiredMode.REQUIRED) String timeZone,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String venueName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String venueAddress,
            @Schema(requiredMode = RequiredMode.REQUIRED) String currency,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "date")
            LocalDate rsvpDeadline,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}) Integer expectedGuestCount,
            @Schema(requiredMode = RequiredMode.REQUIRED, allowableValues = {"en", "he"}) String locale,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String invitationMessage,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "email",
                    description = CONTACT_EMAIL) String contactEmail,
            @Schema(requiredMode = RequiredMode.REQUIRED) WeddingStatus status,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "date-time")
            Instant completedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "date-time")
            Instant archivedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "date-time")
            Instant cancelledAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) WeddingRole myRole,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant updatedAt) {

        static WeddingResponse of(WeddingView view) {
            WeddingDetails d = view.details();
            return new WeddingResponse(view.id(), d.displayName(), d.partner1Name(), d.partner2Name(), d.eventDate(),
                    d.startTime(), d.timeZone(), d.venueName(), d.venueAddress(), d.currency(), d.rsvpDeadline(),
                    d.expectedGuestCount(), d.locale(), d.invitationMessage(), d.contactEmail(), view.status(), view.completedAt(),
                    view.archivedAt(), view.cancelledAt(), view.myRole(), view.version(), view.createdAt(),
                    view.updatedAt());
        }
    }

    @Schema(name = "CreateWeddingRequest")
    record CreateWeddingRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 200) String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 200) String partner1Name,
            @Schema(types = {"string", "null"}, maxLength = 200) String partner2Name,
            @Schema(requiredMode = RequiredMode.REQUIRED) LocalDate eventDate,
            @Schema(types = {"string", "null"}, pattern = "^\\d{2}:\\d{2}$") @JsonFormat(pattern = "HH:mm")
            LocalTime startTime,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "IANA region id") String timeZone,
            @Schema(types = {"string", "null"}, maxLength = 200) String venueName,
            @Schema(types = {"string", "null"}, maxLength = 500) String venueAddress,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "ISO 4217") String currency,
            @Schema(types = {"string", "null"}, format = "date") LocalDate rsvpDeadline,
            @Schema(types = {"integer", "null"}, minimum = "0", maximum = "5000") Integer expectedGuestCount,
            @Schema(allowableValues = {"en", "he"}, defaultValue = "en") String locale,
            @Schema(types = {"string", "null"}, maxLength = 2000) String invitationMessage,
            @Schema(types = {"string", "null"}, format = "email", maxLength = 320, description = CONTACT_EMAIL)
            String contactEmail) {

        WeddingDetails toDetails() {
            return new WeddingDetails(displayName, partner1Name, partner2Name, eventDate, startTime, timeZone,
                    venueName, venueAddress, currency, rsvpDeadline, expectedGuestCount,
                    locale == null ? "en" : locale, invitationMessage, contactEmail);
        }
    }

    /** JSON Merge Patch (API.md §A5): absent = unchanged, {@code null} = cleared. */
    @Schema(name = "UpdateWeddingRequest")
    record UpdateWeddingRequest(
            @Schema(maxLength = 200) String displayName,
            @Schema(maxLength = 200) String partner1Name,
            @Schema(types = {"string", "null"}, maxLength = 200) String partner2Name,
            LocalDate eventDate,
            @Schema(types = {"string", "null"}, pattern = "^\\d{2}:\\d{2}$") @JsonFormat(pattern = "HH:mm")
            LocalTime startTime,
            String timeZone,
            @Schema(types = {"string", "null"}, maxLength = 200) String venueName,
            @Schema(types = {"string", "null"}, maxLength = 500) String venueAddress,
            String currency,
            @Schema(types = {"string", "null"}, format = "date") LocalDate rsvpDeadline,
            @Schema(types = {"integer", "null"}, minimum = "0", maximum = "5000") Integer expectedGuestCount,
            @Schema(allowableValues = {"en", "he"}) String locale,
            @Schema(types = {"string", "null"}, maxLength = 2000) String invitationMessage,
            @Schema(types = {"string", "null"}, format = "email", maxLength = 320, description = CONTACT_EMAIL)
            String contactEmail,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    @Schema(name = "CancelWeddingRequest")
    record CancelWeddingRequest(@Schema(requiredMode = RequiredMode.REQUIRED) Long version) {
    }

    @Schema(name = "DeleteWeddingRequest")
    record DeleteWeddingRequest(@Schema(requiredMode = RequiredMode.REQUIRED) String confirmName) {
    }
}
