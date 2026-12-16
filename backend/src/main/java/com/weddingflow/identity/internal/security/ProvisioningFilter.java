package com.weddingflow.identity.internal.security;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.filter.OncePerRequestFilter;

import com.weddingflow.identity.internal.app.UserProvisioning;
import com.weddingflow.platform.web.ProblemResponseWriter;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;

/**
 * Runs after authorization on the BFF chain (LLD §6.1, §9.1). For an OIDC session it makes sure
 * the user is provisioned (once per session: {@code WF_USER_ID} is the flag, ADR-004 §5) and
 * binds the user id as tenant context ({@code app.user_id}, LLD §8.2) for the rest of the request,
 * clearing it afterwards. This merges LLD §9.1's {@code tenantUserFilter} into the provisioning
 * filter, because only {@code identity} knows how the session maps to a user.
 */
final class ProvisioningFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ProvisioningFilter.class);

    private final UserProvisioning provisioning;
    private final TenantContext tenantContext;
    private final ProblemResponseWriter problems;

    ProvisioningFilter(UserProvisioning provisioning, TenantContext tenantContext, ProblemResponseWriter problems) {
        this.provisioning = provisioning;
        this.tenantContext = tenantContext;
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof OidcUser user)) {
            chain.doFilter(request, response);
            return;
        }
        HttpSession session = request.getSession();
        UserId userId;
        if (session.getAttribute(SessionAttributes.USER_ID) instanceof String stored) {
            userId = new UserId(UUID.fromString(stored));
        } else {
            try {
                userId = provisioning.ensureProvisioned(OidcIdentities.from(user));
            } catch (RuntimeException e) {
                log.error("Provisioning failed", e);
                problems.write(request, response, ProblemType.INTERNAL_ERROR,
                        "Something went wrong. Quote the trace id when reporting it.");
                return;
            }
            session.setAttribute(SessionAttributes.USER_ID, userId.value().toString());
        }
        tenantContext.bindUser(userId);
        try {
            chain.doFilter(request, response);
        } finally {
            tenantContext.clear();
        }
    }
}
