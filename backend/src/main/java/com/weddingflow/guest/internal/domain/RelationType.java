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

import com.weddingflow.guest.RelationCategory;

/**
 * An owner-defined relation type of one wedding (D-116): a name ("Army", "Neighbours") and the
 * built-in category it belongs to, which the seating helpers use. Names are unique per wedding,
 * case-insensitively ({@code uq_relation_type_name} → 409 {@code name-taken}), and may not be a
 * built-in code; at most {@value #MAX_PER_WEDDING} per wedding.
 */
@Entity
@Table(schema = "guest", name = "relation_type")
public class RelationType {

    public static final int MAX_PER_WEDDING = 50;

    @Id
    private UUID id;

    @Column(name = "wedding_id", nullable = false, updatable = false)
    private UUID weddingId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, columnDefinition = "text")
    private RelationCategory category;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected RelationType() {
    }

    public static RelationType create(UUID id, UUID weddingId, String name, RelationCategory category, Instant now) {
        RelationType type = new RelationType();
        type.id = id;
        type.weddingId = weddingId;
        type.name = name;
        type.category = category;
        type.createdAt = now;
        type.updatedAt = now;
        return type;
    }

    /** Applies the edit; {@code true} when anything changed. */
    public boolean update(String newName, RelationCategory newCategory, Instant now) {
        if (newName.equals(name) && newCategory == category) {
            return false;
        }
        name = newName;
        category = newCategory;
        updatedAt = now;
        return true;
    }

    public UUID id() {
        return id;
    }

    public String name() {
        return name;
    }

    public RelationCategory category() {
        return category;
    }

    public long version() {
        return version == null ? 0 : version;
    }
}
