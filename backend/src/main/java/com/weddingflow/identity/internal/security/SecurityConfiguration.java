package com.weddingflow.identity.internal.security;

import java.time.Clock;

import jakarta.servlet.DispatcherType;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.oidc.session.OidcSessionRegistry;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

import com.weddingflow.identity.internal.app.UserProvisioning;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.web.ApiSecurityHeaders;
import com.weddingflow.platform.web.ProblemResponseWriter;
import com.weddingflow.platform.web.RequestBodyLimitFilter;
import com.weddingflow.shared.TenantContext;

/**
 * The BFF filter chain of LLD §9.1 (ADR-004, HLD §7). The public RSVP chain
 * ({@code /api/v1/public/**}, order 1) lives with the token logic in {@code invitation}
 * ({@code PublicRsvpSecurityConfiguration}, slice 7.5).
 *
 * <ol>
 *   <li><b>BFF</b> (everything else, order 2): {@code oauth2Login} with no stored tokens, back-channel
 *       logout deleting JDBC sessions, RP-initiated logout, {@code csrf.spa()} with the
 *       {@code __Host-XSRF-TOKEN} cookie (D-45), 401 Problems for the API, the absolute session
 *       lifetime, the L1/L2 login rate limits ({@link LoginRateLimitFilter}), per-request
 *       provisioning and tenant binding, and the body limits ({@link RequestBodyLimitFilter}).</li>
 * </ol>
 * The Bearer chain for mobile (Phase 11) is not registered.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    static final String CSRF_COOKIE = "__Host-XSRF-TOKEN";

    @Bean
    @Order(2)
    SecurityFilterChain bffChain(HttpSecurity http, ClientRegistrationRepository clientRegistrations,
                                 OidcSessionRegistry oidcSessionRegistry,
                                 FindByIndexNameSessionRepository<? extends Session> sessions,
                                 UserProvisioning provisioning, TenantContext tenantContext,
                                 ProblemResponseWriter problems, AuthProperties properties, Clock clock,
                                 RateLimiter limits,
                                 @Value("${springdoc.api-docs.enabled:false}") boolean apiDocsEnabled)
            throws Exception {
        OidcClientInitiatedLogoutSuccessHandler rpLogout =
                new OidcClientInitiatedLogoutSuccessHandler(clientRegistrations);
        // {baseUrl} is resolved from the request's scheme and host, and from X-Forwarded-* only when
        // the TCP peer is a trusted proxy (server.tomcat.remoteip.internal-proxies = WF_TRUSTED_PROXIES:
        // Caddy's fixed address in the Compose stack, nobody by default; ForwardedHeadersIT). No
        // client-supplied redirect parameter is used (AT-16). Keycloak's exact
        // post.logout.redirect.uris list is the real guard against a forged host.
        // D-68: sign-out lands on the SPA's fixed signed-out confirmation (UX.md §2.2 `/signed-out`).
        rpLogout.setPostLogoutRedirectUri("{baseUrl}/signed-out");

        http.securityMatcher("/**")
                .authorizeHttpRequests(a -> {
                    a.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    a.requestMatchers("/oauth2/authorization/**", "/login/oauth2/code/**").permitAll();
                    a.requestMatchers(HttpMethod.POST, "/logout/connect/back-channel/**").permitAll();
                    if (apiDocsEnabled) {
                        // Contract generation only; springdoc.api-docs.enabled is off by default.
                        a.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs.yaml").permitAll();
                    }
                    a.requestMatchers("/api/v1/**").authenticated();
                    a.anyRequest().denyAll();   // the SPA is served by Caddy, not by the app
                })
                .oauth2Login(o -> o
                        // Disables the generated login page: login starts only by top-level navigation.
                        .loginPage("/oauth2/authorization/" + KeycloakClientRegistration.REGISTRATION_ID)
                        .authorizedClientRepository(new NoOpAuthorizedClientRepository())
                        .successHandler(new LoginSuccessHandler(provisioning, clock))
                        .failureHandler(new SimpleUrlAuthenticationFailureHandler("/")))
                .oidcLogout(o -> o
                        .oidcSessionRegistry(oidcSessionRegistry)
                        .backChannel(b -> b.logoutHandler(
                                new SessionDeletingBackChannelLogoutHandler(oidcSessionRegistry, sessions))))
                .logout(l -> l
                        .logoutUrl("/logout")
                        .logoutSuccessHandler(rpLogout))
                // spa() resolves a header token as plain but a _csrf form field as XOR-masked, which
                // the SPA can't produce from the cookie; logout is a top-level form POST (API.md
                // §A10). So both are compared plain against the cookie (double submit). The token is
                // never rendered into a response body, so BREACH masking buys nothing here.
                .csrf(c -> c.spa()
                        .csrfTokenRepository(csrfTokenRepository())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .sessionManagement(s -> s.sessionFixation(f -> f.changeSessionId()))
                .requestCache(c -> c.requestCache(new NullRequestCache()))
                .headers(ApiSecurityHeaders::apply)
                .exceptionHandling(e -> e
                        .defaultAuthenticationEntryPointFor(new ProblemAuthenticationEntryPoint(problems),
                                PathPatternRequestMatcher.withDefaults().matcher("/api/**"))
                        .accessDeniedHandler(new ProblemAccessDeniedHandler(problems)))
                .addFilterAfter(new AbsoluteSessionLifetimeFilter(clock, properties.absoluteSessionLifetime()),
                        SecurityContextHolderFilter.class)
                // L1/L2 (API.md §A8): ahead of the login start and callback filters.
                .addFilterBefore(new LoginRateLimitFilter(limits, problems),
                        OAuth2AuthorizationRequestRedirectFilter.class)
                // Before Spring's back-channel logout filter (registered just before CsrfFilter).
                .addFilterAfter(new BackChannelLogoutErrorFilter(), HeaderWriterFilter.class)
                .addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class)
                .addFilterAfter(new ProvisioningFilter(provisioning, tenantContext, problems, limits),
                        AuthorizationFilter.class)
                // API.md §A4: 256 KB JSON, on the bytes received; after authorization and the U1
                // limit, so nobody gets a body read before being let in.
                .addFilterAfter(new RequestBodyLimitFilter(problems), ProvisioningFilter.class);
        return http.build();
    }

    /**
     * D-45: {@code __Host-XSRF-TOKEN}, Secure, {@code Path=/}, no Domain; readable by the SPA.
     * {@code SameSite=Lax} like the session cookie (TM-S1): defence in depth, so a cross-site
     * subrequest never carries the token either (the SPA and the logout form are same-origin).
     */
    static CookieCsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieName(CSRF_COOKIE);
        repository.setCookieCustomizer(cookie -> cookie.secure(true).path("/").sameSite("Lax"));
        return repository;
    }
}
