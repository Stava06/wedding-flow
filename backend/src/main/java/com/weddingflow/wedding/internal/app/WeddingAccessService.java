package com.weddingflow.wedding.internal.app;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.identity.CurrentUserProvider;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.internal.domain.AccessPolicy;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * {@link WeddingAccess} (LLD §3.2). Joins the caller's transaction ({@code MANDATORY}, LLD §7.1),
 * so the membership read and the use case's work see the same transaction, and binds the wedding
 * as tenant context on success (LLD §8.2).
 */
@Service
class WeddingAccessService implements WeddingAccess {

    private final CurrentUserProvider currentUser;
    private final WeddingSql sql;
    private final TenantContext tenant;

    WeddingAccessService(CurrentUserProvider currentUser, WeddingSql sql, TenantContext tenant) {
        this.currentUser = currentUser;
        this.sql = sql;
        this.tenant = tenant;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public WeddingContext require(WeddingId wedding, WeddingRole minRole, AccessIntent intent) {
        UserId user = currentUser.current().id();
        WeddingSql.AccessRow row = sql.access(wedding.value(), user.value()).orElseThrow(AccessPolicy::notFound);
        AccessPolicy.check(row.role(), row.status(), minRole, intent).ifPresent(problem -> {
            throw problem;
        });
        tenant.bindWedding(wedding);
        return new WeddingContext(wedding, user, row.role().orElseThrow(), row.status(), row.zone());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public WeddingContext requireUnderWeddingLock(WeddingId wedding, WeddingRole minRole, AccessIntent intent) {
        WeddingContext ctx = require(wedding, minRole, intent);
        WeddingSql.LockedWedding locked = sql.lockForUpdate(wedding.value())
                .orElseThrow(AccessPolicy::notFound);                                      // L1
        if (intent == AccessIntent.WRITE && locked.status().isReadOnly()) {
            throw AccessPolicy.readOnly(locked.status());
        }
        return ctx;
    }
}
