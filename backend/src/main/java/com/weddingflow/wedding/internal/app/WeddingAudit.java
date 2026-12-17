package com.weddingflow.wedding.internal.app;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditAction;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.audit.AuditEntry;
import com.weddingflow.audit.AuditLog;
import com.weddingflow.audit.TargetRef;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;

/**
 * The {@code wedding} module's audit entries (PRV-5, LLD §3.7), written in the use case's own
 * transaction. Ids and counts only: never an email address, a name or a token.
 */
@Component
class WeddingAudit {

    static final String WEDDING = "WEDDING";
    static final String WEDDING_MEMBER = "WEDDING_MEMBER";
    static final String MEMBER_INVITE = "MEMBER_INVITE";

    private final AuditLog log;

    WeddingAudit(AuditLog log) {
        this.log = log;
    }

    void record(WeddingId wedding, UserId actor, AuditAction action, String targetType, UUID targetId,
                Map<String, UUID> ids, Map<String, Integer> counts) {
        log.record(new AuditEntry(Optional.of(wedding), new Actor.User(actor), action,
                Optional.of(new TargetRef(targetType, targetId)), new AuditDetails(ids, counts)));
    }

    void record(WeddingId wedding, UserId actor, AuditAction action, String targetType, UUID targetId) {
        record(wedding, actor, action, targetType, targetId, Map.of(), Map.of());
    }
}
