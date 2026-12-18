package com.weddingflow.guest.internal.app;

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
 * The {@code guest} module's audit entries (PRV-5, LLD §3.7), written in the use case's own
 * transaction. Ids and counts only: never a name, an email address or a phone number.
 */
@Component
class GuestAudit {

    static final String GUEST = "GUEST";
    static final String HOUSEHOLD = "HOUSEHOLD";

    private final AuditLog log;

    GuestAudit(AuditLog log) {
        this.log = log;
    }

    void record(WeddingId wedding, UserId actor, AuditAction action, String targetType, UUID targetId,
                Map<String, UUID> ids, Map<String, Integer> counts) {
        log.record(new AuditEntry(Optional.of(wedding), new Actor.User(actor), action,
                Optional.of(new TargetRef(targetType, targetId)), new AuditDetails(ids, counts)));
    }
}
