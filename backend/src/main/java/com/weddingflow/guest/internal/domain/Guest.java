package com.weddingflow.guest.internal.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;

/**
 * A guest (GST-2, D-19): belongs to one household of the same wedding (composite FK), may take a
 * seat ({@code needsSeat}, always true for adults and children). The normalized keys (GST-6) are
 * recomputed on every change. The household changes only through {@code moveGuests} (D-27), which
 * is set-based SQL, never through this entity.
 */
@Entity
@Table(schema = "guest", name = "guest")
public class Guest {

    @Id
    private UUID id;

    @Column(name = "wedding_id", nullable = false, updatable = false)
    private UUID weddingId;

    @Column(name = "household_id", nullable = false, updatable = false)
    private UUID householdId;

    @Column(name = "first_name", nullable = false, columnDefinition = "text")
    private String firstName;

    @Column(name = "last_name", columnDefinition = "text")
    private String lastName;

    @Enumerated(EnumType.STRING)
    @Column(name = "age_group", nullable = false, columnDefinition = "text")
    private AgeGroup ageGroup;

    @Column(name = "needs_seat", nullable = false)
    private boolean needsSeat;

    @Column(name = "email", columnDefinition = "text")
    private String email;

    @Column(name = "phone", columnDefinition = "text")
    private String phone;

    @Column(name = "notes", columnDefinition = "text")
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, updatable = false, columnDefinition = "text")
    private GuestOrigin origin;

    @Column(name = "name_key", nullable = false, columnDefinition = "text")
    private String nameKey;

    @Column(name = "email_key", columnDefinition = "text")
    private String emailKey;

    @Column(name = "phone_key", columnDefinition = "text")
    private String phoneKey;

    @Column(name = "anonymized_at")
    private Instant anonymizedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // null until persisted: Spring Data's isNew() then persists instead of merging

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Guest() {
    }

    public static Guest create(UUID id, UUID weddingId, UUID householdId, GuestFields fields, GuestOrigin origin,
                               Instant now) {
        Guest guest = new Guest();
        guest.id = id;
        guest.weddingId = weddingId;
        guest.householdId = householdId;
        guest.origin = origin;
        guest.apply(fields);
        guest.createdAt = now;
        guest.updatedAt = now;
        return guest;
    }

    /** Applies the edit; {@code true} when anything changed. */
    public boolean update(GuestFields fields, Instant now) {
        if (fields.equals(fields())) {
            return false;
        }
        apply(fields);
        updatedAt = now;
        return true;
    }

    /** Marks the guest as changed (a tag edit) so its version moves too. */
    public void touch(Instant now) {
        updatedAt = now;
    }

    private void apply(GuestFields fields) {
        firstName = fields.firstName();
        lastName = fields.lastName();
        ageGroup = fields.ageGroup();
        needsSeat = fields.needsSeat();
        email = fields.email();
        phone = fields.phone();
        notes = fields.notes();
        nameKey = NormalizedKeys.name(firstName, lastName);
        emailKey = NormalizedKeys.email(email);
        phoneKey = NormalizedKeys.phone(phone);
    }

    public GuestFields fields() {
        return new GuestFields(firstName, lastName, ageGroup, needsSeat, email, phone, notes);
    }

    public UUID id() {
        return id;
    }

    public UUID weddingId() {
        return weddingId;
    }

    public UUID householdId() {
        return householdId;
    }

    public GuestOrigin origin() {
        return origin;
    }

    public boolean needsSeat() {
        return needsSeat;
    }

    public boolean anonymized() {
        return anonymizedAt != null;
    }

    public long version() {
        return version == null ? 0 : version;
    }
}
