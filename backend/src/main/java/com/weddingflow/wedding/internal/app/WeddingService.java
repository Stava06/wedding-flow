package com.weddingflow.wedding.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.identity.CurrentUserProvider;
import com.weddingflow.identity.Workspaces;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.internal.domain.AccessPolicy;
import com.weddingflow.wedding.internal.domain.Wedding;
import com.weddingflow.wedding.internal.domain.WeddingDetails;
import com.weddingflow.wedding.internal.domain.WeddingMember;
import com.weddingflow.wedding.internal.persistence.WeddingMemberRepository;
import com.weddingflow.wedding.internal.persistence.WeddingRepository;

/** {@code createWedding}, {@code getWedding}, {@code updateWedding} (WED-1, WED-2, WED-7; API.md §B3). */
@Service
public class WeddingService {

    private final WeddingAccess access;
    private final CurrentUserProvider currentUser;
    private final Workspaces workspaces;
    private final TenantContext tenant;
    private final WeddingRepository weddings;
    private final WeddingMemberRepository members;
    private final Clock clock;

    WeddingService(WeddingAccess access, CurrentUserProvider currentUser, Workspaces workspaces, TenantContext tenant,
                   WeddingRepository weddings, WeddingMemberRepository members, Clock clock) {
        this.access = access;
        this.currentUser = currentUser;
        this.workspaces = workspaces;
        this.tenant = tenant;
        this.weddings = weddings;
        this.members = members;
        this.clock = clock;
    }

    /**
     * A new {@code PLANNING} wedding in the caller's personal workspace (an app rule, TENANCY
     * §3.3), with the caller as {@code OWNER}. The id is generated and bound as the tenant context
     * before the insert (DATABASE_DESIGN §1), so the RLS {@code WITH CHECK} of slice 7.6 passes.
     */
    @RetryOnTransientDbError
    @Transactional
    public WeddingView create(WeddingDetails details) {
        details.validate(true, clock);
        UserId self = currentUser.current().id();
        UUID workspace = workspaces.personalWorkspaceOf(self).value();
        UUID id = Ids.newId();
        tenant.bindWedding(WeddingId.of(id));
        Instant now = clock.instant();
        Wedding wedding = weddings.saveAndFlush(Wedding.plan(id, workspace, details, now));
        members.saveAndFlush(WeddingMember.join(id, self.value(), WeddingRole.OWNER, now));
        return WeddingView.of(wedding, WeddingRole.OWNER);
    }

    @Transactional(readOnly = true)
    public WeddingView get(WeddingId id) {
        WeddingContext ctx = access.require(id, WeddingRole.VIEWER, AccessIntent.READ);
        return WeddingView.of(load(id), ctx.role());
    }

    /** WED-2: JSON Merge Patch with the version check of CONCURRENCY §10. */
    @RetryOnTransientDbError
    @Transactional
    public WeddingView update(WeddingId id, WeddingChanges changes) {
        WeddingContext ctx = access.require(id, WeddingRole.EDITOR, AccessIntent.WRITE);
        Wedding wedding = load(id);
        Versions.require(changes.version(), wedding.version());
        WeddingDetails updated = changes.apply().apply(wedding.details());
        updated.validate(false, clock);
        if (!updated.equals(wedding.details())) {
            wedding.apply(updated, clock.instant());
            weddings.saveAndFlush(wedding);
        }
        return WeddingView.of(wedding, ctx.role());
    }

    private Wedding load(WeddingId id) {
        return weddings.findById(id.value()).orElseThrow(AccessPolicy::notFound);
    }
}
