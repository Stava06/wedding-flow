package com.weddingflow.identity.internal.security;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * D-24: Spring Session only has an idle timeout (24 h); this filter adds the 7-day absolute
 * lifetime (LLD §9.1). It runs right after the security context is loaded: an authenticated
 * session older than the limit, counted from {@code WF_AUTH_TIME} (set at login; the ID token's
 * {@code iat} as fallback), is invalidated and the request continues unauthenticated, so the API
 * answers 401 {@code unauthenticated}. A session with no known login time is treated as expired
 * (fails closed).
 */
final class AbsoluteSessionLifetimeFilter extends OncePerRequestFilter {

    private final Clock clock;
    private final Duration lifetime;
    private final SecurityContextHolderStrategy contextHolder = SecurityContextHolder.getContextHolderStrategy();

    AbsoluteSessionLifetimeFilter(Clock clock, Duration lifetime) {
        this.clock = clock;
        this.lifetime = lifetime;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        Authentication authentication = contextHolder.getContext().getAuthentication();
        if (session != null && authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)) {
            Instant loginAt = loginTime(session, authentication);
            if (loginAt == null || !clock.instant().isBefore(loginAt.plus(lifetime))) {
                session.invalidate();
                contextHolder.clearContext();
            }
        }
        chain.doFilter(request, response);
    }

    private static Instant loginTime(HttpSession session, Authentication authentication) {
        if (session.getAttribute(SessionAttributes.AUTH_TIME) instanceof Long millis) {
            return Instant.ofEpochMilli(millis);
        }
        if (authentication.getPrincipal() instanceof OidcUser user) {
            return user.getIssuedAt();
        }
        return null;
    }
}
