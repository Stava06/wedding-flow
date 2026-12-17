package com.weddingflow.identity.internal.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Turns a malformed logout token into the 400 that OIDC Back-Channel Logout 1.0 §2.8 asks for.
 *
 * <p>Spring Security 7.2.0's {@code OidcBackChannelLogoutTokenValidator} reads claims through
 * accessors such as {@code LogoutTokenClaimAccessor.getEvents()}, which assert instead of
 * returning {@code null}; the {@code IllegalArgumentException} is wrapped in an
 * {@code AuthenticationServiceException} and rethrown, so a token with malformed claims (e.g.
 * missing {@code events} or {@code iss}, or {@code events} not an object) got a 500 instead of
 * 400 (no session was ended either way). Only that shape (an
 * {@code IllegalArgumentException} cause) is mapped; other service errors, such as an unreachable
 * JWKS endpoint, still surface as 500. Runs before Spring's back-channel filter and only on its
 * path.
 */
final class BackChannelLogoutErrorFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(BackChannelLogoutErrorFilter.class);
    static final String PATH_PREFIX = "/logout/connect/back-channel/";
    private static final String BODY = """
            {"error":"invalid_request","error_description":"Invalid logout token",\
            "error_uri":"https://openid.net/specs/openid-connect-backchannel-1_0.html#Validation"}""";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !("POST".equals(request.getMethod()) && request.getRequestURI().startsWith(PATH_PREFIX));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (AuthenticationServiceException ex) {
            if (!(ex.getCause() instanceof IllegalArgumentException) || response.isCommitted()) {
                throw ex;
            }
            log.info("security_event=BACK_CHANNEL_LOGOUT_REJECTED reason=malformed_claims");
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            response.setContentType("application/json");
            response.setHeader("Cache-Control", "no-store");
            response.getOutputStream().write(BODY.getBytes(StandardCharsets.UTF_8));
        }
    }
}
