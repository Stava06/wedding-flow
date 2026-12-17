package com.weddingflow.identity.internal.security;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Loads the deferred CSRF token on every BFF response (spike S10). {@code csrf.spa()} in Spring
 * Security 7.2 configures the cookie repository and the SPA request handler but no such filter,
 * and the token cookie is cleared at login and logout; without this the SPA would not get a fresh
 * {@code __Host-XSRF-TOKEN} from {@code GET /api/v1/users/me}. Runs right after {@code CsrfFilter},
 * so even a 401 response carries the cookie.
 */
final class CsrfCookieFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token) {
            token.getToken();   // generating a missing token saves it as a cookie
        }
        chain.doFilter(request, response);
    }
}
