package com.weddingflow.seating.internal.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * A fixed item of the hall on the floor map (D-99, SEAT-16; LLD §3.5): dance floor, stage, bar,
 * entrance. Placed and moved like a table, guarded by {@code @Version} only (no invariant spans
 * rows). Holds no PII.
 */
@Entity
@Table(schema = "seating", name = "venue_item")
public class VenueItem {

    public static final int MAX_PER_PLAN = 30;

    @Id
    private UUID id;

    @Column(name = "wedding_id", nullable = false, updatable = false)
    private UUID weddingId;

    @Column(name = "plan_id", nullable = false, updatable = false)
    private UUID planId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, columnDefinition = "text")
    private VenueItemKind kind;

    @Column(name = "label", columnDefinition = "text")
    private String label;

    @Column(name = "pos_x", nullable = false)
    private int posX;

    @Column(name = "pos_y", nullable = false)
    private int posY;

    @Column(name = "width", nullable = false)
    private int width;

    @Column(name = "height", nullable = false)
    private int height;

    @Column(name = "rotation", nullable = false)
    private short rotation;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected VenueItem() {
    }

    public static VenueItem create(UUID id, UUID weddingId, UUID planId, VenueItemFields fields, Instant now) {
        VenueItem item = new VenueItem();
        item.id = id;
        item.weddingId = weddingId;
        item.planId = planId;
        item.apply(fields);
        item.createdAt = now;
        item.updatedAt = now;
        return item;
    }

    public boolean update(VenueItemFields fields, Instant now) {
        if (fields.equals(fields())) {
            return false;
        }
        apply(fields);
        updatedAt = now;
        return true;
    }

    private void apply(VenueItemFields fields) {
        kind = fields.kind();
        label = fields.label();
        posX = fields.posX();
        posY = fields.posY();
        width = fields.width();
        height = fields.height();
        rotation = (short) fields.rotation();
    }

    public VenueItemFields fields() {
        return new VenueItemFields(kind, label, posX, posY, width, height, rotation);
    }

    public UUID id() {
        return id;
    }

    public long version() {
        return version == null ? 0 : version;
    }
}
