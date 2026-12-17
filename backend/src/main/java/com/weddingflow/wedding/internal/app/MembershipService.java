package com.weddingflow.wedding.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.AuditAction;
import com.weddingflow.identity.UserDirectory;
import com.weddingflow.identity.UserSummary;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.MembershipChanged;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.internal.domain.AccessPolicy;
import com.weddingflow.wedding.internal.domain.MembershipRules;
import com.weddingflow.wedding.internal.domain.WeddingMember;
import com.weddingflow.wedding.internal.persistence.WeddingMemberRepository;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * Wedding members (IAM-5, IAM-6; API.md §B2). Role changes and removals use
 * {@link AccessIntent#MEMBERSHIP} (D-47), so they work on read-only weddings too; this is the only
 * service that may pass it (ArchUnit R15). Both follow CONCURRENCY §12: L1
 * {@code FOR NO KEY UPDATE} on the wedding, count owners, change, audit.
 */
@Service
public class MembershipService {

    private final WeddingAccess access;
    private final WeddingSql sql;
    private final WeddingMemberRepository members;
    private final UserDirectory users;
    private final WeddingAudit audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    MembershipService(WeddingAccess access, WeddingSql sql, WeddingMemberRepository members, UserDirectory users,
                      WeddingAudit audit, ApplicationEventPublisher events, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.members = members;
        this.users = users;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<MemberView> list(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        List<WeddingMember> found = members.listInWedding(wedding.value());
        Map<UserId, UserSummary> profiles = users.summaries(found.stream()
                .map(m -> UserId.of(m.userId())).collect(Collectors.toSet()));
        return found.stream().map(m -> view(m, profiles.get(UserId.of(m.userId())))).toList();
    }

    /** {@code updateMemberRole}: OWNER only; demoting the last OWNER → 409 {@code last-owner} on every status. */
    @RetryOnTransientDbError
    @Transactional
    public MemberView updateRole(WeddingId wedding, UserId target, WeddingRole role, long version) {
        WeddingContext ctx = access.require(wedding, WeddingRole.OWNER, AccessIntent.MEMBERSHIP);
        WeddingSql.LockedWedding locked = sql.lockForUpdate(wedding.value()).orElseThrow(AccessPolicy::notFound); // L1
        WeddingMember member = members.findInWedding(wedding.value(), target.value())
                .orElseThrow(AccessPolicy::notFound);
        Versions.require(version, member.version());
        WeddingRole previous = member.role();
        if (previous != role) {
            MembershipRules.checkRoleChange(previous, role, sql.countOwners(wedding.value()), wedding.value(),
                    locked.displayName()).ifPresent(problem -> {
                        throw problem;
                    });
            Instant now = clock.instant();
            member.changeRole(role, now);
            members.saveAndFlush(member);
            audit.record(wedding, ctx.userId(), AuditAction.MEMBER_ROLE_CHANGED, WeddingAudit.WEDDING_MEMBER,
                    target.value(), Map.of("userId", target.value()), Map.of());
            events.publishEvent(new MembershipChanged(wedding, target, Optional.of(role),
                    MembershipChanged.Change.ROLE_CHANGED, now));
        }
        return view(member, users.summaries(Set.of(target)).get(target));
    }

    /**
     * {@code removeMember}: an OWNER removes anyone; any member may remove themselves (leave).
     * Removing or leaving as the last OWNER → 409 {@code last-owner}, except on a read-only wedding,
     * where the last OWNER may leave (D-47).
     */
    @RetryOnTransientDbError
    @Transactional
    public void remove(WeddingId wedding, UserId target) {
        UserId self = access.require(wedding, WeddingRole.VIEWER, AccessIntent.MEMBERSHIP).userId();
        WeddingContext ctx = self.equals(target) ? null
                : access.require(wedding, WeddingRole.OWNER, AccessIntent.MEMBERSHIP);
        WeddingSql.LockedWedding locked = sql.lockForUpdate(wedding.value()).orElseThrow(AccessPolicy::notFound); // L1
        WeddingMember member = members.findInWedding(wedding.value(), target.value())
                .orElseThrow(AccessPolicy::notFound);
        MembershipRules.checkRemoval(member.role(), sql.countOwners(wedding.value()), locked.status(),
                wedding.value(), locked.displayName()).ifPresent(problem -> {
                    throw problem;
                });
        members.delete(member);
        members.flush();
        UserId actor = ctx == null ? self : ctx.userId();
        audit.record(wedding, actor, AuditAction.MEMBER_REMOVED, WeddingAudit.WEDDING_MEMBER, target.value(),
                Map.of("userId", target.value()), Map.of());
        events.publishEvent(new MembershipChanged(wedding, target, Optional.empty(), MembershipChanged.Change.REMOVED,
                clock.instant()));
    }

    private static MemberView view(WeddingMember member, UserSummary profile) {
        return new MemberView(member.userId(),
                profile == null ? Optional.empty() : profile.displayName(),
                profile == null ? Optional.empty() : profile.email(),
                member.role(), member.createdAt(), member.version());
    }
}
