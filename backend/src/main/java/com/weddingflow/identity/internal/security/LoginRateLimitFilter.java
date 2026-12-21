package com.weddingflow.identity.internal.security;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import com.weddingflow.platform.ratelimit.ClientAddress;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.ratelimit.TokenBuckets.Decision;
import com.weddingflow.platform.web.ProblemResponseWriter;

/**
 * L1 and L2 of API.md §A8: the login start ({@code /oauth2/authorization/**}) and the OIDC
 * callback ({@code /login/oauth2/code/**}), 20 per IP with one back every 6 s each. Each start
 * writes a pre-auth session row and each callback costs a token exchange (ADR-004 risks), so the
 * filter runs ahead of Spring's {@code OAuth2AuthorizationRequestRedirectFilter} and
 * {@code OAuth2LoginAuthenticationFilter}, before either touches the session. Refused → 429
 * {@code rate-limited} with {@code Retry-After}; these are top-level navigations, so the browser
 * shows the Problem as it is.
 */
final class LoginRateLimitFilter extends OncePerRequestFilter {

    private static final RequestMatcher START = PathPatternRequestMatcher.withDefaults()
            .matcher("/oauth2/authorization/**");
    private static final RequestMatcher CALLBACK = PathPatternRequestMatcher.withDefaults()
            .matcher("/login/oauth2/code/**");

    private final RateLimiter limits;
    private final ProblemResponseWriter problems;

    LoginRateLimitFilter(RateLimiter limits, ProblemResponseWriter problems) {
        this.limits = limits;
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        RateLimit limit = START.matches(request) ? RateLimit.L1 : CALLBACK.matches(request) ? RateLimit.L2 : null;
        if (limit != null) {
            Decision decision = limits.tryConsume(limit, ClientAddress.key(request.getRemoteAddr()));
            if (!decision.allowed()) {
                problems.writeRateLimited(request, response, decision.retryAfterSeconds());
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
