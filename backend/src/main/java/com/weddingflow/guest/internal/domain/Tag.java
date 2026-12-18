package com.weddingflow.guest.internal.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * A tag of one wedding (GST-4). Names are unique per wedding, case-insensitively (the
 * {@code uq_tag_name} index → 409 {@code name-taken}); at most {@value #MAX_PER_WEDDING} per
 * wedding (PROBLEM_TYPES §5 {@code LIMIT_REACHED}).
 */
@Entity
@Table(schema = "guest", name = "tag")
public class Tag {

    public static final int MAX_PER_WEDDING = 200;

    @Id
    private UUID id;

    @Column(name = "wedding_id", nullable = false, updatable = false)
    private UUID weddingId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Tag() {
    }

    public static Tag create(UUID id, UUID weddingId, String name, Instant now) {
        Tag tag = new Tag();
        tag.id = id;
        tag.weddingId = weddingId;
        tag.name = name;
        tag.createdAt = now;
        tag.updatedAt = now;
        return tag;
    }

    public boolean rename(String newName, Instant now) {
        if (newName.equals(name)) {
            return false;
        }
        name = newName;
        updatedAt = now;
        return true;
    }

    public UUID id() {
        return id;
    }

    public String name() {
        return name;
    }

    public long version() {
        return version == null ? 0 : version;
    }
}
