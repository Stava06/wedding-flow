package com.weddingflow.audit;

import java.util.Objects;
import java.util.Optional;

import com.weddingflow.shared.WeddingId;

/**
 * One audit entry (LLD §3.7, DATABASE_DESIGN §4.8). Every component is typed, so free text, and
 * with it PII or tokens, has no place to go (TM-I10). {@code weddingId} is empty for actions
 * outside any wedding ({@code ACCOUNT_DELETED}).
 */
public record AuditEntry(Optional<WeddingId> weddingId, Actor actor, AuditAction action,
                         Optional<TargetRef> target, AuditDetails details) {

    public AuditEntry {
        Objects.requireNonNull(weddingId, "weddingId");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(details, "details");
    }
}
