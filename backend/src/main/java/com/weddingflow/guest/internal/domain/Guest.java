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
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;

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

    /** D-106: how many plus-ones this person may bring; only an adult who isn't a plus-one (V15 CHECK). */
    @Column(name = "plus_one_allowance", nullable = false)
    private short plusOneAllowance;

    /**
     * D-106: the member who brought this plus-one. Written once at insert; later changes (a move
     * that detaches a plus-one, D-38; the bringer's deletion) are set-based SQL, never this entity.
     */
    @Column(name = "brought_by_guest_id", updatable = false)
    private UUID broughtByGuestId;

    /** D-116: whose guest (V19); null = not set. */
    @Enumerated(EnumType.STRING)
    @Column(name = "side", columnDefinition = "text")
    private GuestSide side;

    /** D-116: a built-in relation; null when not set or when {@link #relationTypeId} is set. */
    @Enumerated(EnumType.STRING)
    @Column(name = "relation", columnDefinition = "text")
    private RelationCategory relation;

    /** D-116: an owner-defined relation type of the same wedding (composite FK). */
    @Column(name = "relation_type_id")
    private UUID relationTypeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "closeness", columnDefinition = "text")
    private Closeness closeness;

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
        return create(id, weddingId, householdId, fields, origin, 0, null, now);
    }

    /** D-106: with a plus-one allowance, and for a plus-one the member who brought them ({@code null} = the household's pool). */
    public static Guest create(UUID id, UUID weddingId, UUID householdId, GuestFields fields, GuestOrigin origin,
                               int plusOneAllowance, UUID broughtByGuestId, Instant now) {
        Guest guest = new Guest();
        guest.plusOneAllowance = (short) plusOneAllowance;
        guest.broughtByGuestId = broughtByGuestId;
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

    /** D-106: sets the plus-one allowance; {@code true} when it changed. */
    public boolean updatePlusOneAllowance(int allowance, Instant now) {
        if (allowance == plusOneAllowance) {
            return false;
        }
        plusOneAllowance = (short) allowance;
        updatedAt = now;
        return true;
    }

    /** D-116: sets side, relation and closeness; {@code true} when anything changed. */
    public boolean updateRelations(GuestRelations relations, Instant now) {
        if (relations.equals(relations())) {
            return false;
        }
        side = relations.side();
        relation = relations.relation();
        relationTypeId = relations.relationTypeId();
        closeness = relations.closeness();
        updatedAt = now;
        return true;
    }

    public GuestRelations relations() {
        return new GuestRelations(side, relation, relationTypeId, closeness);
    }

    public int plusOneAllowance() {
        return plusOneAllowance;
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
