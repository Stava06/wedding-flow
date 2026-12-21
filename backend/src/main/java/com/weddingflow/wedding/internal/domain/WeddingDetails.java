package com.weddingflow.wedding.internal.domain;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Set;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.TextInput;

/**
 * The editable details of a wedding (WED-1, API.md §B3), normalized per API.md §A4 (trimmed,
 * NFC). {@link #validate} applies the domain rules that Bean Validation can't express; the
 * limits repeat the V6 and V12 CHECKs, so a {@code 23514} can only mean a bug (LLD §10).
 * {@code contactEmail} is the couple's address, the {@code Reply-To} of guest emails (A-09, D-85).
 */
public record WeddingDetails(String displayName, String partner1Name, String partner2Name, LocalDate eventDate,
                             LocalTime startTime, String timeZone, String venueName, String venueAddress,
                             String currency, LocalDate rsvpDeadline, Integer expectedGuestCount, String locale,
                             String invitationMessage, String contactEmail) {

    public static final Set<String> LOCALES = Set.of("en", "he");

    public WeddingDetails {
        displayName = TextInput.normalize(displayName);
        partner1Name = TextInput.normalize(partner1Name);
        partner2Name = emptyToNull(TextInput.normalize(partner2Name));
        timeZone = TextInput.normalize(timeZone);
        venueName = emptyToNull(TextInput.normalize(venueName));
        venueAddress = emptyToNull(TextInput.normalize(venueAddress));
        currency = TextInput.normalize(currency);
        locale = TextInput.normalize(locale);
        invitationMessage = emptyToNull(TextInput.normalize(invitationMessage));
        contactEmail = emptyToNull(TextInput.normalize(contactEmail));
        startTime = startTime == null ? null : startTime.withSecond(0).withNano(0);
    }

    /**
     * @param creating on create the event date must not be in the past in the wedding's zone
     *                 (API.md §B3); an edit may keep or set a past date
     */
    public void validate(boolean creating, Clock clock) {
        FieldErrors errors = new FieldErrors();
        text(errors, "/displayName", displayName, true, 200, false);
        text(errors, "/partner1Name", partner1Name, true, 200, false);
        text(errors, "/partner2Name", partner2Name, false, 200, false);
        text(errors, "/venueName", venueName, false, 200, false);
        text(errors, "/venueAddress", venueAddress, false, 500, false);
        text(errors, "/invitationMessage", invitationMessage, false, 2000, true);
        if (contactEmail != null && !ContactEmailAddress.isValid(contactEmail)) {
            errors.add("/contactEmail", FieldErrorCode.INVALID_EMAIL);
        }
        if (eventDate == null) {
            errors.add("/eventDate", FieldErrorCode.REQUIRED);
        }
        ZoneId zone = zone(timeZone);
        if (zone == null) {
            errors.add("/timeZone", timeZone == null ? FieldErrorCode.REQUIRED : FieldErrorCode.INVALID_TIME_ZONE);
        }
        if (currency == null) {
            errors.add("/currency", FieldErrorCode.REQUIRED);
        } else if (!isCurrency(currency)) {
            errors.add("/currency", FieldErrorCode.INVALID_CURRENCY);
        }
        if (locale == null || !LOCALES.contains(locale)) {
            errors.add("/locale", locale == null ? FieldErrorCode.REQUIRED : FieldErrorCode.UNKNOWN_VALUE);
        }
        if (expectedGuestCount != null && (expectedGuestCount < 0 || expectedGuestCount > 5000)) {
            errors.add("/expectedGuestCount", FieldErrorCode.OUT_OF_RANGE);
        }
        if (eventDate != null && rsvpDeadline != null && rsvpDeadline.isAfter(eventDate)) {
            errors.add("/rsvpDeadline", FieldErrorCode.DEADLINE_AFTER_EVENT);
        }
        if (creating && eventDate != null && zone != null && eventDate.isBefore(LocalDate.ofInstant(clock.instant(), zone))) {
            errors.add("/eventDate", FieldErrorCode.DATE_IN_PAST);
        }
        errors.throwIfAny();
    }

    public ZoneId zone() {
        return ZoneId.of(timeZone);
    }

    /** A region id from {@code ZoneId.getAvailableZoneIds()}; fixed offsets are rejected (D-23, DST). */
    static ZoneId zone(String id) {
        if (id == null || !ZoneId.getAvailableZoneIds().contains(id)) {
            return null;
        }
        try {
            ZoneId zone = ZoneId.of(id);
            return zone instanceof ZoneOffset ? null : zone;
        } catch (DateTimeException e) {
            return null;
        }
    }

    static boolean isCurrency(String code) {
        if (!code.matches("[A-Z]{3}")) {
            return false;
        }
        try {
            Currency.getInstance(code);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static void text(FieldErrors errors, String pointer, String value, boolean required, int max,
                             boolean multiline) {
        if (value == null || value.isEmpty()) {
            if (required) {
                errors.add(pointer, FieldErrorCode.REQUIRED);
            }
            return;
        }
        if (value.codePointCount(0, value.length()) > max) {
            errors.add(pointer, FieldErrorCode.TOO_LONG);
        } else if (TextInput.hasForbiddenControlCharacters(value, multiline)) {
            errors.add(pointer, FieldErrorCode.INVALID_CHARACTERS);
        }
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
