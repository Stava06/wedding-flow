package com.weddingflow.invitation.internal.publicweb;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;

import com.weddingflow.invitation.internal.app.RsvpService;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.web.ApiSecurityHeaders;
import com.weddingflow.platform.web.ProblemResponseWriter;

/**
 * The public RSVP filter chain (LLD §9.1 order 1, §9.3; D-22, TM-E3): {@code /api/v1/public/**}
 * only, STATELESS with a request-attribute context repository (the couple's session is never read
 * or written), no CSRF (no cookie authenticates here), the BFF chain's API headers, and
 * {@link InvitationTokenFilter} before the anonymous filter. Every request needs a resolved link;
 * every failure is the generic 404 {@code invalid-invitation}, never 401/403 (RSVP-7).
 */
@Configuration(proxyBeanMethods = false)
class PublicRsvpSecurityConfiguration {

    @Bean
    @Order(1)
    SecurityFilterChain publicRsvpChain(HttpSecurity http, RsvpService rsvp, RateLimiter limits,
                                        ProblemResponseWriter problems) throws Exception {
        InvalidInvitationEntryPoint invalidInvitation = new InvalidInvitationEntryPoint(problems);
        RequestAttributeSecurityContextRepository contexts = new RequestAttributeSecurityContextRepository();
        http.securityMatcher("/api/v1/public/**")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(c -> c.securityContextRepository(contexts))
                .requestCache(c -> c.requestCache(new NullRequestCache()))
                .csrf(c -> c.disable())
                .headers(ApiSecurityHeaders::apply)
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .addFilterBefore(new InvitationTokenFilter(rsvp, limits, problems, contexts),
                        AnonymousAuthenticationFilter.class)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(invalidInvitation)
                        .accessDeniedHandler(invalidInvitation));
        return http.build();
    }
}
