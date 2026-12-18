package com.weddingflow.guest.internal.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * A household (GST-1, D-07): the unit that gets one invitation and may name up to
 * {@code plusOneAllowance} extra guests (RSVP-4). Field rules are applied by the service through
 * {@link HouseholdFields}; the DB CHECKs repeat them.
 */
@Entity
@Table(schema = "guest", name = "household")
public class Household {

    @Id
    private UUID id;

    @Column(name = "wedding_id", nullable = false, updatable = false)
    private UUID weddingId;

    @Column(name = "display_name", nullable = false, columnDefinition = "text")
    private String displayName;

    @Column(name = "contact_email", columnDefinition = "text")
    private String contactEmail;

    @Column(name = "contact_phone", columnDefinition = "text")
    private String contactPhone;

    @Column(name = "plus_one_allowance", nullable = false)
    private short plusOneAllowance;

    @Column(name = "notes", columnDefinition = "text")
    private String notes;

    @Column(name = "anonymized_at")
    private Instant anonymizedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // null until persisted: Spring Data's isNew() then persists instead of merging

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Household() {
    }

    public static Household create(UUID id, UUID weddingId, HouseholdFields fields, Instant now) {
        Household household = new Household();
        household.id = id;
        household.weddingId = weddingId;
        household.apply(fields);
        household.createdAt = now;
        household.updatedAt = now;
        return household;
    }

    /** Applies the edit; {@code true} when anything changed. */
    public boolean update(HouseholdFields fields, Instant now) {
        if (fields.equals(fields())) {
            return false;
        }
        apply(fields);
        updatedAt = now;
        return true;
    }

    private void apply(HouseholdFields fields) {
        displayName = fields.displayName();
        contactEmail = fields.contactEmail();
        contactPhone = fields.contactPhone();
        plusOneAllowance = (short) fields.plusOneAllowance();
        notes = fields.notes();
    }

    public HouseholdFields fields() {
        return new HouseholdFields(displayName, contactEmail, contactPhone, plusOneAllowance, notes);
    }

    public UUID id() {
        return id;
    }

    public UUID weddingId() {
        return weddingId;
    }

    public boolean anonymized() {
        return anonymizedAt != null;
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
