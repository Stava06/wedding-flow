package com.weddingflow.audit.internal.persistence;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * All SQL of the {@code audit} schema (LLD §1.2). Statements are constants with bind parameters
 * only (TENANCY §3.5) and reference only {@code audit.*} (LLD §11.2 R6). The runtime role can
 * only insert, so there is no read here: no {@code RETURNING}, and {@code occurred_at} takes the
 * column default ({@code now()}, the transaction start, the same clock as the purge).
 */
@Repository
public class AuditRepository {

    private final JdbcClient jdbc;

    AuditRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(AuditRow row) {
        jdbc.sql("""
                INSERT INTO audit.audit_entry
                       (id, wedding_id, actor_kind, actor_user_id, action, target_type, target_id,
                        details, correlation_id)
                VALUES (:id, :weddingId, :actorKind, :actorUserId, :action, :targetType, :targetId,
                        CAST(:details AS jsonb), :correlationId)
                """)
                .param("id", row.id())
                .param("weddingId", row.weddingId())
                .param("actorKind", row.actorKind())
                .param("actorUserId", row.actorUserId())
                .param("action", row.action())
                .param("targetType", row.targetType())
                .param("targetId", row.targetId())
                .param("details", row.detailsJson())
                .param("correlationId", row.correlationId())
                .update();
    }

    /** {@code audit.purge_expired_audit_entries()} (D-30, TENANCY §4.3); returns the count. */
    public int purgeExpired() {
        return jdbc.sql("SELECT audit.purge_expired_audit_entries()").query(Integer.class).single();
    }

    /** One {@code audit.audit_entry} row as bound; nullable columns are null. */
    public record AuditRow(UUID id, UUID weddingId, String actorKind, UUID actorUserId, String action,
                           String targetType, UUID targetId, String detailsJson, String correlationId) { }
}
