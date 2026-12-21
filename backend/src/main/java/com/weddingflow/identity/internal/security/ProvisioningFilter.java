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
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.ratelimit.TokenBuckets.Decision;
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
 *
 * <p>It also enforces U1 (API.md §A8): every {@code /api/v1/**} request of a signed-in user takes
 * a token from the user's bucket (600, ten back per second, keyed by {@code app_user.id}); none
 * left → 429 {@code rate-limited} with {@code Retry-After}, before the tenant is bound or any
 * controller runs. Far above the SPA's polling (A-11); it stops a runaway client.
 */
final class ProvisioningFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ProvisioningFilter.class);
    private static final String API = "/api/v1/";

    private final UserProvisioning provisioning;
    private final TenantContext tenantContext;
    private final ProblemResponseWriter problems;
    private final RateLimiter limits;

    ProvisioningFilter(UserProvisioning provisioning, TenantContext tenantContext, ProblemResponseWriter problems,
                       RateLimiter limits) {
        this.limits = limits;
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
        if (request.getRequestURI().startsWith(API)) {
            Decision decision = limits.tryConsume(RateLimit.U1, userId.value().toString());
            if (!decision.allowed()) {
                problems.writeRateLimited(request, response, decision.retryAfterSeconds());
                return;
            }
        }
        tenantContext.bindUser(userId);
        try {
            chain.doFilter(request, response);
        } finally {
            tenantContext.clear();
        }
    }
}
