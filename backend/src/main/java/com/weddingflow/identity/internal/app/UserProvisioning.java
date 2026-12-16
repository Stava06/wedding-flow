package com.weddingflow.identity.internal.app;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.identity.internal.domain.OidcIdentity;
import com.weddingflow.identity.internal.domain.PersonalWorkspace;
import com.weddingflow.identity.internal.persistence.IdentityRepository;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;

/**
 * First-login provisioning (IAM-3, US-01; CONCURRENCY §1; LLD §6.1). One transaction:
 * upsert the profile on {@code (issuer, subject)}, bind {@code app.user_id}, upsert the personal
 * workspace on {@code personal_for_user_id} and the {@code OWNER} membership, then refresh the
 * profile copy. Concurrent first requests converge on the unique indexes; the order
 * {@code app_user → workspace → workspace_member} is the same in every transaction.
 */
@Service
public class UserProvisioning {

    private final IdentityRepository repository;
    private final TenantContext tenantContext;
    private final Clock clock;

    UserProvisioning(IdentityRepository repository, TenantContext tenantContext, Clock clock) {
        this.repository = repository;
        this.tenantContext = tenantContext;
        this.clock = clock;
    }

    @Transactional
    public UserId ensureProvisioned(OidcIdentity identity) {
        repository.insertUserIfAbsent(Ids.newId(), identity);
        UUID userId = repository.findUserId(identity.subject().issuer(), identity.subject().subject())
                // Only if the row was deleted concurrently (account deletion): no user, no session.
                .orElseThrow(() -> new IllegalStateException("user vanished during provisioning"));
        UserId user = new UserId(userId);
        tenantContext.bindUser(user);

        repository.insertPersonalWorkspaceIfAbsent(Ids.newId(), userId, PersonalWorkspace.NAME);
        UUID workspaceId = repository.findPersonalWorkspaceId(userId)
                .orElseThrow(() -> new IllegalStateException("personal workspace vanished during provisioning"));
        repository.insertOwnerMembershipIfAbsent(workspaceId, userId);

        repository.refreshProfile(userId, identity, clock.instant());
        return user;
    }
}
