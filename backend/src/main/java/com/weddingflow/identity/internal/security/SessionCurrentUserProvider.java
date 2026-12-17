package com.weddingflow.identity.internal.security;

import java.util.Locale;
import java.util.Optional;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;

import com.weddingflow.identity.CurrentUser;
import com.weddingflow.identity.CurrentUserProvider;
import com.weddingflow.identity.OidcSubject;
import com.weddingflow.identity.internal.domain.OidcIdentity;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;

/**
 * {@link CurrentUserProvider} for the BFF session: the user id bound by {@link ProvisioningFilter}
 * plus the claims of the session's ID token.
 */
@Component
class SessionCurrentUserProvider implements CurrentUserProvider {

    private final TenantContext tenantContext;

    SessionCurrentUserProvider(TenantContext tenantContext) {
        this.tenantContext = tenantContext;
    }

    @Override
    public CurrentUser current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Optional<UserId> id = tenantContext.user();
        if (authentication == null || !(authentication.getPrincipal() instanceof OidcUser user) || id.isEmpty()) {
            throw new DomainProblem(ProblemType.UNAUTHENTICATED, "Sign-in required.");
        }
        OidcIdentity identity = OidcIdentities.from(user);
        return new SessionUser(id.get(), identity);
    }

    private record SessionUser(UserId id, OidcIdentity identity) implements CurrentUser {

        @Override
        public OidcSubject subject() {
            return identity.subject();
        }

        @Override
        public Optional<String> verifiedEmail() {
            return identity.verifiedEmail();
        }

        @Override
        public Optional<String> displayName() {
            return identity.displayName();
        }

        @Override
        public Locale locale() {
            return identity.locale().toLocale();
        }
    }
}
