package com.weddingflow.wedding.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.AuditAction;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.WeddingRetentionDue;
import com.weddingflow.wedding.WeddingStatusChanged;
import com.weddingflow.wedding.internal.domain.AccessPolicy;
import com.weddingflow.wedding.internal.domain.WeddingStatusTransitions;
import com.weddingflow.wedding.internal.persistence.WeddingRepository;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * Wedding lifecycle (LLD §5.1; WED-3, WED-4, D-23, D-37): the owner's cancellation and the jobs'
 * transitions, each a conditional {@code UPDATE … WHERE status = :from}. Cancellation and the
 * {@code → ARCHIVED} transition revoke every open co-owner invite and cancel its queued email in
 * the same transaction, in lock order L1 → L1a → L8 (CONC §0.2).
 */
@Service
public class WeddingLifecycleService {

    private final WeddingAccess access;
    private final WeddingSql sql;
    private final WeddingRepository weddings;
    private final InviteEmails emails;
    private final WeddingAudit audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    WeddingLifecycleService(WeddingAccess access, WeddingSql sql, WeddingRepository weddings, InviteEmails emails,
                            WeddingAudit audit, ApplicationEventPublisher events, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.weddings = weddings;
        this.emails = emails;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /** {@code cancelWedding}: {@code PLANNING → CANCELLED}, irreversible (D-23); afterwards read-only (D-37). */
    @RetryOnTransientDbError
    @Transactional
    public WeddingView cancel(WeddingId id, long version) {
        WeddingContext ctx = access.require(id, WeddingRole.OWNER, AccessIntent.WRITE);
        Instant now = clock.instant();
        if (sql.cancel(id.value(), version, now) == 0) {                         // L1
            WeddingSql.LockedWedding current = sql.current(id.value()).orElseThrow(AccessPolicy::notFound);
            if (current.status() != WeddingStatus.PLANNING) {
                throw new DomainProblem(ProblemType.WEDDING_NOT_PLANNING, "Only a wedding in planning can be cancelled.",
                        Map.of("weddingStatus", current.status().name()));
            }
            throw new DomainProblem(ProblemType.STALE_VERSION, "The wedding was changed by someone else.",
                    Map.of("currentVersion", current.version()));
        }
        List<UUID> revoked = sql.revokeOpenInvites(id.value(), now);             // L1a
        emails.cancel(id, revoked);                                              // L8
        events.publishEvent(new WeddingStatusChanged(id, WeddingStatus.PLANNING, WeddingStatus.CANCELLED, now));
        audit.record(id, ctx.userId(), AuditAction.WEDDING_CANCELLED, WeddingAudit.WEDDING, id.value(),
                Map.of(), Map.of("invitesRevoked", revoked.size()));
        return WeddingView.of(weddings.findById(id.value()).orElseThrow(AccessPolicy::notFound), ctx.role());
    }

    /** Lifecycle job discovery (TENANCY §4.3): ids and transitions only, no wedding context needed. */
    @Transactional(readOnly = true)
    public List<WeddingSql.DueTransition> lifecycleDue() {
        return sql.lifecycleDue();
    }

    /**
     * One job transition in its own transaction, bound to the wedding by the caller
     * ({@code TenantContext.callAs}). A repeat or an overlapping run matches 0 rows and does
     * nothing (HLD §10).
     *
     * @return whether this call made the transition
     */
    @RetryOnTransientDbError
    @Transactional
    public boolean transition(WeddingSql.DueTransition due) {
        if (!WeddingStatusTransitions.isAllowed(due.from(), due.to()) || due.to() == WeddingStatus.CANCELLED) {
            throw new IllegalArgumentException("not a job transition: " + due.from() + " -> " + due.to());
        }
        WeddingId id = WeddingId.of(due.weddingId());
        Instant now = clock.instant();
        if (sql.transition(due.weddingId(), due.from(), due.to(), now) == 0) {   // L1
            return false;
        }
        if (due.to() == WeddingStatus.ARCHIVED) {
            emails.cancel(id, sql.revokeOpenInvites(due.weddingId(), now));      // L1a → L8
        }
        events.publishEvent(new WeddingStatusChanged(id, due.from(), due.to(), now));
        return true;
    }

    @Transactional(readOnly = true)
    public List<UUID> retentionDue() {
        return sql.retentionDue();
    }

    /** Publishes {@code WeddingRetentionDue} exactly once per wedding (CONC §11). */
    @RetryOnTransientDbError
    @Transactional
    public boolean publishRetentionDue(WeddingId id) {
        Instant now = clock.instant();
        if (sql.markRetentionPublished(id.value(), now) == 0) {
            return false;
        }
        events.publishEvent(new WeddingRetentionDue(id, sql.retentionAnchor(id.value()), now));
        return true;
    }

    /** Daily purge of invites closed more than 30 days ago (TENANCY §4.3). */
    @Transactional
    public int purgeClosedInvites() {
        return sql.purgeClosedInvites();
    }
}
