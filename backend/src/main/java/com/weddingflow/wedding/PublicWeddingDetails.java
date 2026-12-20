package com.weddingflow.wedding;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import com.weddingflow.shared.WeddingStatus;

/**
 * What a guest may see of a wedding (LLD §3.2): the invitation email (slice 7.4) and the RSVP
 * page (slice 7.5). No member, workspace or budget data. {@code status} lets the caller apply
 * INV-7 (links work only while {@code PLANNING}); {@code rsvpDeadline} is the last day answers are
 * accepted, in the wedding's zone (RSVP-5).
 */
public record PublicWeddingDetails(String displayName, String partner1, Optional<String> partner2,
                                   LocalDate eventDate, Optional<LocalTime> startTime, ZoneId zone,
                                   Optional<String> venueName, Optional<String> venueAddress, Locale locale,
                                   Optional<String> invitationMessage, WeddingStatus status,
                                   Optional<LocalDate> rsvpDeadline) {

    public PublicWeddingDetails {
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(partner1, "partner1");
        Objects.requireNonNull(partner2, "partner2");
        Objects.requireNonNull(eventDate, "eventDate");
        Objects.requireNonNull(startTime, "startTime");
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(venueName, "venueName");
        Objects.requireNonNull(venueAddress, "venueAddress");
        Objects.requireNonNull(locale, "locale");
        Objects.requireNonNull(invitationMessage, "invitationMessage");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(rsvpDeadline, "rsvpDeadline");
    }
}
