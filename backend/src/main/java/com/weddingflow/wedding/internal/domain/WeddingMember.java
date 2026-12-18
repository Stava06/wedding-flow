package com.weddingflow.wedding.internal.domain;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import com.weddingflow.shared.WeddingRole;

/**
 * A user's membership of one wedding ({@code wedding.wedding_member}, IAM-5). Access is always
 * checked through this row ({@code WeddingAccess}), never through the workspace (ADR-003).
 */
@Entity
@Table(schema = "wedding", name = "wedding_member")
@IdClass(WeddingMember.Key.class)
public class WeddingMember {

    @Id
    @Column(name = "wedding_id", nullable = false, updatable = false)
    private UUID weddingId;

    @Id
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, columnDefinition = "text")
    private WeddingRole role;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // null until persisted: Spring Data's isNew() then persists instead of merging

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected WeddingMember() {
    }

    public static WeddingMember join(UUID weddingId, UUID userId, WeddingRole role, Instant now) {
        WeddingMember member = new WeddingMember();
        member.weddingId = weddingId;
        member.userId = userId;
        member.role = role;
        member.createdAt = now;
        member.updatedAt = now;
        return member;
    }

    public void changeRole(WeddingRole newRole, Instant now) {
        role = newRole;
        updatedAt = now;
    }

    public UUID weddingId() {
        return weddingId;
    }

    public UUID userId() {
        return userId;
    }

    public WeddingRole role() {
        return role;
    }

    public long version() {
        return version == null ? 0 : version;
    }

    public Instant createdAt() {
        return createdAt;
    }

    /** Composite id {@code (wedding_id, user_id)}. */
    public record Key(UUID weddingId, UUID userId) implements Serializable {

        @SuppressWarnings("unused")
        Key() {
            this(null, null);
        }
    }
}
