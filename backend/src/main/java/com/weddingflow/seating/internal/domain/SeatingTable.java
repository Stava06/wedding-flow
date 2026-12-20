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
 * A table of a wedding's seating plan (SEAT-2; LLD §3.5). {@code @Version} guards the couple's
 * edits (ADR-005 §4). Capacity is 1–30 (DB CHECK); lowering it below the seat-taking guests is
 * refused under the table's L6 lock (SEAT-8, CONCURRENCY §4), which the service takes before it
 * loads this entity. The assignments are {@code JdbcClient} rows, never mapped here.
 */
@Entity
@Table(schema = "seating", name = "seating_table")
public class SeatingTable {

    public static final int NAME_MAX = 50;
    public static final int CAPACITY_MIN = 1;
    public static final int CAPACITY_MAX = 30;
    public static final int POSITION_LIMIT = 100_000;

    @Id
    private UUID id;

    @Column(name = "wedding_id", nullable = false, updatable = false)
    private UUID weddingId;

    @Column(name = "plan_id", nullable = false, updatable = false)
    private UUID planId;

    @Column(name = "name", nullable = false, columnDefinition = "text")
    private String name;

    @Column(name = "capacity", nullable = false)
    private short capacity;

    @Enumerated(EnumType.STRING)
    @Column(name = "shape", nullable = false, columnDefinition = "text")
    private TableShape shape;

    @Column(name = "pos_x", nullable = false)
    private int posX;

    @Column(name = "pos_y", nullable = false)
    private int posY;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // null until persisted: Spring Data's isNew() then persists instead of merging

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SeatingTable() {
    }

    public static SeatingTable create(UUID id, UUID weddingId, UUID planId, TableFields fields, Instant now) {
        SeatingTable table = new SeatingTable();
        table.id = id;
        table.weddingId = weddingId;
        table.planId = planId;
        table.apply(fields);
        table.createdAt = now;
        table.updatedAt = now;
        return table;
    }

    /** Applies the edit; {@code false} when nothing changed (the version then stays). */
    public boolean update(TableFields fields, Instant now) {
        if (fields.equals(fields())) {
            return false;
        }
        apply(fields);
        updatedAt = now;
        return true;
    }

    private void apply(TableFields fields) {
        name = fields.name();
        capacity = (short) fields.capacity();
        shape = fields.shape();
        posX = fields.posX();
        posY = fields.posY();
    }

    public TableFields fields() {
        return new TableFields(name, capacity, shape, posX, posY);
    }

    public UUID id() {
        return id;
    }

    public long version() {
        return version == null ? 0 : version;
    }
}
