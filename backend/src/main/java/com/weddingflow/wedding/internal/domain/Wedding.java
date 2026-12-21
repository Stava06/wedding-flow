package com.weddingflow.wedding.internal.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import com.weddingflow.shared.WeddingStatus;

/**
 * The wedding aggregate root ({@code wedding.wedding}, DATABASE_DESIGN §4.2). JPA owns the
 * editable details and {@code version} (CONC §10). The lifecycle columns ({@code status} and its
 * timestamps, {@code retention_published_at}) are written only by the conditional updates of
 * LLD §5.1, never by a JPA flush, so a stale entity can't overwrite a transition.
 */
@Entity
@Table(schema = "wedding", name = "wedding")
public class Wedding {

    @Id
    private UUID id;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "display_name", nullable = false, columnDefinition = "text")
    private String displayName;

    @Column(name = "partner1_name", nullable = false, columnDefinition = "text")
    private String partner1Name;

    @Column(name = "partner2_name", columnDefinition = "text")
    private String partner2Name;

    @Column(name = "event_date", nullable = false)
    private LocalDate eventDate;

    @Column(name = "start_time")
    private LocalTime startTime;

    @Column(name = "time_zone", nullable = false, columnDefinition = "text")
    private String timeZone;

    @Column(name = "venue_name", columnDefinition = "text")
    private String venueName;

    @Column(name = "venue_address", columnDefinition = "text")
    private String venueAddress;

    @Column(name = "currency", nullable = false, columnDefinition = "text")
    private String currency;

    @Column(name = "rsvp_deadline")
    private LocalDate rsvpDeadline;

    @Column(name = "expected_guest_count")
    private Integer expectedGuestCount;

    @Column(name = "locale", nullable = false, columnDefinition = "text")
    private String locale;

    @Column(name = "invitation_message", columnDefinition = "text")
    private String invitationMessage;

    @Column(name = "contact_email", columnDefinition = "text")
    private String contactEmail;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, updatable = false, columnDefinition = "text")
    private WeddingStatus status;

    @Column(name = "completed_at", insertable = false, updatable = false)
    private Instant completedAt;

    @Column(name = "archived_at", insertable = false, updatable = false)
    private Instant archivedAt;

    @Column(name = "cancelled_at", insertable = false, updatable = false)
    private Instant cancelledAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // null until persisted: Spring Data's isNew() then persists instead of merging

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Wedding() {
    }

    /** A new {@code PLANNING} wedding with an id generated before the insert (bound as tenant first). */
    public static Wedding plan(UUID id, UUID workspaceId, WeddingDetails details, Instant now) {
        Wedding wedding = new Wedding();
        wedding.id = id;
        wedding.workspaceId = workspaceId;
        wedding.status = WeddingStatus.PLANNING;
        wedding.createdAt = now;
        wedding.apply(details, now);
        return wedding;
    }

    public void apply(WeddingDetails details, Instant now) {
        displayName = details.displayName();
        partner1Name = details.partner1Name();
        partner2Name = details.partner2Name();
        eventDate = details.eventDate();
        startTime = details.startTime();
        timeZone = details.timeZone();
        venueName = details.venueName();
        venueAddress = details.venueAddress();
        currency = details.currency();
        rsvpDeadline = details.rsvpDeadline();
        expectedGuestCount = details.expectedGuestCount();
        locale = details.locale();
        invitationMessage = details.invitationMessage();
        contactEmail = details.contactEmail();
        updatedAt = now;
    }

    public WeddingDetails details() {
        return new WeddingDetails(displayName, partner1Name, partner2Name, eventDate, startTime, timeZone, venueName,
                venueAddress, currency, rsvpDeadline, expectedGuestCount, locale, invitationMessage, contactEmail);
    }

    public UUID id() {
        return id;
    }

    public UUID workspaceId() {
        return workspaceId;
    }

    public String displayName() {
        return displayName;
    }

    public WeddingStatus status() {
        return status;
    }

    public Instant completedAt() {
        return completedAt;
    }

    public Instant archivedAt() {
        return archivedAt;
    }

    public Instant cancelledAt() {
        return cancelledAt;
    }

    public long version() {
        return version == null ? 0 : version;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }
}
