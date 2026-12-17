package com.weddingflow.wedding.internal.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * A meal option of one wedding (WED-5, DATABASE_DESIGN §4.2). "Deleting" retires it, so RSVP
 * answers and meal totals keep pointing at it. Active names are unique per wedding,
 * case-insensitively (the {@code uq_meal_option_active_name} index → 409 {@code name-taken}).
 */
@Entity
@Table(schema = "wedding", name = "meal_option")
public class MealOption {

    public static final int MAX_ACTIVE_PER_WEDDING = 20;

    @Id
    private UUID id;

    @Column(name = "wedding_id", nullable = false, updatable = false)
    private UUID weddingId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "sort_order", nullable = false)
    private short sortOrder;

    @Column(name = "retired_at")
    private Instant retiredAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // null until persisted: Spring Data's isNew() then persists instead of merging

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected MealOption() {
    }

    public static MealOption create(UUID id, UUID weddingId, String name, int sortOrder, Instant now) {
        MealOption option = new MealOption();
        option.id = id;
        option.weddingId = weddingId;
        option.name = name;
        option.sortOrder = (short) sortOrder;
        option.createdAt = now;
        option.updatedAt = now;
        return option;
    }

    public void rename(String newName, Instant now) {
        name = newName;
        updatedAt = now;
    }

    public void reorder(int newSortOrder, Instant now) {
        sortOrder = (short) newSortOrder;
        updatedAt = now;
    }

    /** Idempotent: a retired option stays retired with its first retirement time. */
    public boolean retire(Instant now) {
        if (retiredAt != null) {
            return false;
        }
        retiredAt = now;
        updatedAt = now;
        return true;
    }

    public UUID id() {
        return id;
    }

    public UUID weddingId() {
        return weddingId;
    }

    public String name() {
        return name;
    }

    public int sortOrder() {
        return sortOrder;
    }

    public boolean retired() {
        return retiredAt != null;
    }

    public long version() {
        return version == null ? 0 : version;
    }
}
